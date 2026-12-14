package com.mapart.version;

import com.mapart.MapArtPlugin;
import com.mapart.util.FoliaScheduler;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;

public class VersionChecker {

    private static final String API_URL = "https://dreamark.club/api/versions.php";
    private static final String DOWNLOAD_URL = "https://dreamark.club/work.php?id=16";
    private static final String PLUGIN_NAME = "MapArt";

    private final MapArtPlugin plugin;

    /** 失败状态快照：只有从"成功→失败"或"失败→成功"或"失败类型变化"才打日志，避免刷屏 */
    private static final Object STATE_LOCK = new Object();
    private static boolean lastFailed = false;
    private static String lastFailCategory = "";

    public VersionChecker(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    public void check() {
        if (!plugin.getPluginConfig().isVersionCheckEnabled()) return;

        FoliaScheduler.runAsync(plugin, () -> {
            try {
                String remoteVersion = fetchRemoteVersion();

                if (remoteVersion == null) {
                    logTransition("parse", new IOException("version payload missing MapArt entry"));
                    return;
                }

                String localVersion = plugin.getDescription().getVersion();
                int result = compareVersions(localVersion, remoteVersion);

                // Logger 线程安全，可直接在异步线程调用
                if (result < 0) {
                    plugin.getLogger().warning("========== " + plugin.getMessageManager().get("version.update_header") + " ==========");
                    plugin.getLogger().warning(String.format(plugin.getMessageManager().get("version.update_current"), localVersion, remoteVersion));
                    plugin.getLogger().warning(String.format(plugin.getMessageManager().get("version.update_download"), DOWNLOAD_URL));
                    plugin.getLogger().warning("========================================");
                } else if (result == 0) {
                    plugin.getLogger().info(String.format(plugin.getMessageManager().get("version.up_to_date"), localVersion));
                } else {
                    plugin.getLogger().info(String.format(plugin.getMessageManager().get("version.snapshot"), localVersion, remoteVersion));
                }

                logTransitionSuccess();
            } catch (Exception e) {
                String category = classifyException(e);
                logTransition(category, e);
                // 静默失败，不影响服务器运行
            }
        });
    }

    private String classifyException(Exception e) {
        if (e instanceof UnknownHostException) return "dns";
        if (e instanceof ConnectException) return "connect";
        if (e instanceof SocketTimeoutException) return "timeout";
        if (e instanceof IOException) return "io";
        return "unknown";
    }

    /** 仅在状态变化时输出一行 WARN，避免每 3 分钟连续刷屏 */
    private void logTransition(String category, Exception e) {
        synchronized (STATE_LOCK) {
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
            case "timeout": friendly = "Connection/Read timeout"; break;
            case "io":      friendly = "I/O error"; break;
            default:        friendly = "Unexpected error";
        }
        plugin.getLogger().warning("Version check: " + friendly + " (" + e.getClass().getSimpleName() + ": " + e.getMessage() + "). Retrying on next check.");
    }

    private void logTransitionSuccess() {
        synchronized (STATE_LOCK) {
            if (!lastFailed) return;
            lastFailed = false;
            lastFailCategory = "";
        }
        plugin.getLogger().info("Version check: connection restored.");
    }

    private String fetchRemoteVersion() throws Exception {
        URL url = new URL(API_URL);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(plugin.getPluginConfig().getVersionCheckConnectTimeoutMs());
        conn.setReadTimeout(plugin.getPluginConfig().getVersionCheckReadTimeoutMs());
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "MapArt/" + plugin.getDescription().getVersion());
        conn.setInstanceFollowRedirects(true);

        StringBuilder response = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
        } finally {
            conn.disconnect();
        }

        return parseMapArtVersion(response.toString());
    }

    private String parseMapArtVersion(String json) {
        int mapArtIdx = json.indexOf("\"name\":\"" + PLUGIN_NAME + "\"");
        if (mapArtIdx < 0) {
            mapArtIdx = json.indexOf("\"name\": \"" + PLUGIN_NAME + "\"");
        }
        if (mapArtIdx < 0) return null;

        int versionIdx = json.indexOf("\"version\":", mapArtIdx);
        if (versionIdx < 0) {
            versionIdx = json.indexOf("\"version\" :", mapArtIdx);
        }
        if (versionIdx < 0) return null;

        int start = json.indexOf("\"", versionIdx + 11);
        if (start < 0) return null;
        int end = json.indexOf("\"", start + 1);
        if (end < 0) return null;

        return json.substring(start + 1, end);
    }

    private int compareVersions(String local, String remote) {
        String localClean = local.replace("v", "").trim();
        String remoteClean = remote.replace("v", "").trim();

        String[] localParts = localClean.split("\\.");
        String[] remoteParts = remoteClean.split("\\.");

        int maxLen = Math.max(localParts.length, remoteParts.length);
        for (int i = 0; i < maxLen; i++) {
            int localNum = i < localParts.length ? parseVersionPart(localParts[i]) : 0;
            int remoteNum = i < remoteParts.length ? parseVersionPart(remoteParts[i]) : 0;
            if (localNum < remoteNum) return -1;
            if (localNum > remoteNum) return 1;
        }
        return 0;
    }

    private int parseVersionPart(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}