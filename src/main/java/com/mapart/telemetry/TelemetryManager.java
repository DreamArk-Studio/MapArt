package com.mapart.telemetry;

import com.mapart.MapArtPlugin;
import com.mapart.util.FoliaScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;

import java.io.*;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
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
    private String serverUuid;

    /** 失败状态快照：只有状态/类别变化时才写日志，避免每 60 秒刷屏 */
    private final Object stateLock = new Object();
    private boolean lastFailed = false;
    private String lastFailCategory = "";

    public TelemetryManager(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * 初始化遥测系统
     */
    public void init() {
        if (!plugin.getPluginConfig().isTelemetryEnabled()) {
            return;
        }
        loadOrCreateUuid();
        startHeartbeat();
    }

    /**
     * 加载或生成 UUID
     */
    private void loadOrCreateUuid() {
        File serverRoot = plugin.getServer().getWorldContainer().getParentFile();
        File dreamArkDir = new File(serverRoot, DREAMARK_DIR_NAME);
        File uuidFile = new File(dreamArkDir, UUID_FILE_NAME);

        if (uuidFile.exists()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(uuidFile))) {
                String line = reader.readLine();
                if (line != null && !line.trim().isEmpty()) {
                    serverUuid = line.trim();
                    return;
                }
            } catch (IOException ignored) {
            }
        }

        serverUuid = UUID.randomUUID().toString();

        if (!dreamArkDir.exists()) {
            dreamArkDir.mkdirs();
        }

        try (BufferedWriter writer = new BufferedWriter(new FileWriter(uuidFile))) {
            writer.write(serverUuid);
        } catch (IOException ignored) {
        }
    }

    /**
     * 启动心跳定时任务（使用 Paper AsyncScheduler，Folia 兼容）
     */
    private void startHeartbeat() {
        heartbeatTask = FoliaScheduler.runAtFixedRateAsync(
                plugin, 0, HEARTBEAT_INTERVAL_TICKS, this::sendHeartbeat);
    }

    /**
     * 发送心跳
     */
    private void sendHeartbeat() {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(HEARTBEAT_URL);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("User-Agent", "MapArt/" + plugin.getDescription().getVersion());
            connection.setConnectTimeout(plugin.getPluginConfig().getTelemetryConnectTimeoutMs());
            connection.setReadTimeout(plugin.getPluginConfig().getTelemetryReadTimeoutMs());
            connection.setDoOutput(true);

            String jsonBody = "{\"uuid\":\"" + serverUuid + "\"}";

            try (OutputStream os = connection.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            int code = connection.getResponseCode();
            if (code < 200 || code >= 400) {
                // 非 2xx / 3xx 视为失败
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
        if (heartbeatTask != null) {
            try { heartbeatTask.cancel(); } catch (Exception ignored) {}
            heartbeatTask = null;
        }
    }

    public String getServerUuid() {
        return serverUuid;
    }
}
