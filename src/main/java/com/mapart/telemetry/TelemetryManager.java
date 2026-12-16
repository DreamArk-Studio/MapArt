package com.mapart.telemetry;

import com.google.gson.JsonObject;
import com.mapart.MapArtPlugin;
import com.mapart.config.PluginConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import com.mapart.util.FoliaScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

import java.io.*;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 遥测管理器 - 负责 UUID 生成与心跳上报
 */
public class TelemetryManager {

    private static final String HEARTBEAT_URL = "https://tlm.dreamark.club/api/heartbeat.php";
    private static final String DREAMARK_DIR_NAME = "DreamArk";
    private static final String UUID_FILE_NAME = "server-uuid.txt";
    /** 60 秒 × 20 tick = 1200 tick */
    private static final long HEARTBEAT_INTERVAL_TICKS = 60 * 20L;

    private final MapArtPlugin plugin;
    private ScheduledTask heartbeatTask;
    private volatile PluginConfig active;

    /** 失败状态快照：只有状态/类别变化时才写日志，避免每 60 秒刷屏 */
    private final Object stateLock = new Object();
    private boolean lastFailed = false;
    private String lastFailCategory = "";

    public TelemetryManager(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    public void reload() {
        PluginConfig cfg = plugin.getPluginConfig();
        if (!cfg.isTelemetryEnabled()) {
            shutdown();
            return;
        }
        active = cfg;
        if (heartbeatTask == null) {
            heartbeatTask = FoliaScheduler.runAtFixedRateAsync(plugin, 20, HEARTBEAT_INTERVAL_TICKS, this::heartbeat);
        }
    }

    private void heartbeat() {
        PluginConfig cfg = active;
        if (cfg == null) return;
        if (!cfg.isTelemetryExtended()) {
            sendHeartbeat(cfg, new JsonObject());
            return;
        }
        FoliaScheduler.runOnGlobalRegion(plugin, task -> {
            if (active != cfg) return;
            JsonObject snapshot = ArkBeacon.snapshot(plugin.getServer());
            FoliaScheduler.runAsync(plugin, () -> sendHeartbeat(cfg, snapshot));
        });
    }

    static String serverId(Path root, Path legacy) throws IOException {
        Path file = root.resolve(UUID_FILE_NAME);
        if (!Files.exists(file)) {
            Files.createDirectories(root);
            Path previous = legacy.resolve(UUID_FILE_NAME);
            String id = Files.isRegularFile(previous) ? readId(previous) : UUID.randomUUID().toString();
            try {
                Files.writeString(file, id, StandardOpenOption.CREATE_NEW);
            } catch (java.nio.file.FileAlreadyExistsException ignored) {
                // Another DreamArk plugin created the shared ID first.
            }
        }
        return readId(file);
    }

    private static String readId(Path file) throws IOException {
        String value = Files.readString(file).strip();
        UUID id = UUID.fromString(value);
        if (id.version() != 4 || !id.toString().equalsIgnoreCase(value)) {
            throw new IOException("Invalid DreamArk server UUID");
        }
        return id.toString();
    }

    static long installedAt(Path directory) throws IOException {
        Path file = directory.resolve("installed-at.txt");
        long now = Instant.now().getEpochSecond();
        if (!Files.exists(file)) {
            Files.writeString(file, Long.toString(now), StandardOpenOption.CREATE_NEW);
        }
        long timestamp = Long.parseLong(Files.readString(file).strip());
        return timestamp > 0 && timestamp <= now ? timestamp : 0;
    }

    private void sendHeartbeat(PluginConfig cfg, JsonObject data) {
        if (active != cfg) return;
        HttpURLConnection connection = null;
        try {
            File legacy = new File(plugin.getServer().getWorldContainer().getParentFile(), DREAMARK_DIR_NAME);
            data.addProperty("uuid", serverId(Path.of(DREAMARK_DIR_NAME), legacy.toPath()));
            if (cfg.isTelemetryExtended()) {
                try {
                    long installed = installedAt(plugin.getDataFolder().toPath());
                    if (installed > 0) data.addProperty("installed_at", installed);
                } catch (IOException | NumberFormatException e) {
                    plugin.getLogger().fine("ArkBeacon installation time unavailable: " + e.getMessage());
                }
                ArkBeacon.addSystemInfo(data);
            }
            if (active != cfg) return;
            connection = (HttpURLConnection) java.net.URI.create(HEARTBEAT_URL).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "MapArt/" + plugin.getDescription().getVersion());
            connection.setConnectTimeout(cfg.getTelemetryConnectTimeoutMs());
            connection.setReadTimeout(cfg.getTelemetryReadTimeoutMs());
            connection.setDoOutput(true);

            String jsonBody = data.toString();
            if (active != cfg) return;
            try (OutputStream os = connection.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                logHeartbeatTransition("http_" + code,
                        new IOException("HTTP " + code));
                return;
            }
            logHeartbeatSuccess();
        } catch (Exception e) {
            String category = classify(e);
            logHeartbeatTransition(category, e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private String classify(Exception e) {
        if (e instanceof UnknownHostException) return "dns";
        if (e instanceof ConnectException) return "connect";
        if (e instanceof SocketTimeoutException) return "timeout";
        if (e instanceof IOException) return "io";
        return "unknown";
    }

    private void logHeartbeatTransition(String category, Exception e) {
        synchronized (stateLock) {
            if (lastFailed && category.equals(lastFailCategory)) {
                // 同类型重复失败 → 静默
                return;
            }
            lastFailed = true;
            lastFailCategory = category;
        }
        String friendly;
        switch (category) {
            case "dns":     friendly = "DNS resolution failed"; break;
            case "connect": friendly = "Connection refused"; break;
            case "timeout": friendly = "Read/Connect timeout"; break;
            case "io":      friendly = "I/O error"; break;
            default:
                if (category.startsWith("http_")) {
                    friendly = "HTTP error " + category.substring(5);
                } else {
                    friendly = "Unexpected error";
                }
        }
        // 仅输出一行 WARN 且之后同类错误不重复，不刷屏
        plugin.getLogger().warning("Telemetry heartbeat: " + friendly
                + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + "). Will keep retrying.");
    }

    private void logHeartbeatSuccess() {
        synchronized (stateLock) {
            if (!lastFailed) return;
            lastFailed = false;
            lastFailCategory = "";
        }
        plugin.getLogger().info("Telemetry heartbeat: connection restored.");
    }

    /**
     * 关闭遥测系统
     */
    public void shutdown() {
        active = null;
        if (heartbeatTask != null) {
            try { heartbeatTask.cancel(); } catch (Exception ignored) {}
            heartbeatTask = null;
        }
    }
}
