package com.mapart.config;

import com.mapart.MapArtPlugin;
import com.mapart.renderer.MapArtRenderer;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.UUID;

public class PluginConfig {

    private final MapArtPlugin plugin;

    // image & render
    private int maxImageWidth;
    private int maxImageHeight;
    private int mapSize;
    private boolean asyncProcessing;
    private int maxConcurrentTasks;
    private File imageDirectory;
    private String language;

    // web server
    private boolean webServerEnabled;
    private String webServerHost;
    private int webServerPort;
    private String webPublicUrl;
    private String customUploadPage;

    // tile mode display
    private boolean tileLoreLabel;

    // crop mode safety limits
    private int maxCropMapsPerAxis;
    private int maxCropTotalMaps;

    // rate limit (per player)
    private boolean rateLimitEnabled;
    private int rateLimitPerHour;
    private int rateLimitCooldownSeconds;

    // economy charges (Vault / PlayerPoints; 默认关闭，玩家免费)
    private boolean vaultEnabled;
    private double vaultCostScale;
    private double vaultCostPerTile;
    private boolean playerPointsEnabled;
    private int    playerPointsCostScale;
    private int    playerPointsCostPerTile;

    // LuckPerms 每日配额（按权限组名，键大小写不敏感；default = -1 无限制）
    private java.util.Map<String, Integer> luckPermsDailyQuota;
    private int luckPermsDefaultDailyQuota;
    private boolean luckPermsQuotaEnabled;

    // network (version checker + telemetry)
    private boolean versionCheckEnabled;
    private int versionCheckConnectTimeoutMs;
    private int versionCheckReadTimeoutMs;

    private boolean telemetryEnabled;
    private boolean telemetryExtended;
    private int telemetryConnectTimeoutMs;
    private int telemetryReadTimeoutMs;

    public PluginConfig(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        // ========= image & render =========
        plugin.getConfig().addDefault("max-image-width", 2048);
        plugin.getConfig().addDefault("max-image-height", 2048);
        plugin.getConfig().addDefault("map-size", 128);
        plugin.getConfig().addDefault("async-processing", true);
        plugin.getConfig().addDefault("max-concurrent-tasks", 4);
        plugin.getConfig().addDefault("language", "zh_cn");

        // ========= web server =========
        plugin.getConfig().addDefault("web-server.enabled", true);
        plugin.getConfig().addDefault("web-server.host", "0.0.0.0");
        plugin.getConfig().addDefault("web-server.port", 8080);
        plugin.getConfig().addDefault("web-server.public-url", "http://127.0.0.1:8080");
        plugin.getConfig().addDefault("web-server.custom-upload-page", "");

        // ========= tile mode =========
        plugin.getConfig().addDefault("tile-mode.lore-label", true);

        // ========= rate limit =========
        plugin.getConfig().addDefault("rate-limit.enabled", false);
        plugin.getConfig().addDefault("rate-limit.per-hour", 20);
        plugin.getConfig().addDefault("rate-limit.cooldown-seconds", 5);

        // ========= economy (soft-depend: Vault, PlayerPoints; 默认关闭，玩家免费) =========
        plugin.getConfig().addDefault("economy.vault.enabled", false);
        plugin.getConfig().addDefault("economy.vault.scale-cost", 10.0);
        plugin.getConfig().addDefault("economy.vault.tile-cost-per-map", 5.0);
        plugin.getConfig().addDefault("economy.playerpoints.enabled", false);
        plugin.getConfig().addDefault("economy.playerpoints.scale-cost", 50);
        plugin.getConfig().addDefault("economy.playerpoints.tile-cost-per-map", 20);

        // ========= LuckPerms 每日配额 (soft-depend; -1 表示不限) =========
        plugin.getConfig().addDefault("luckperms-quota.enabled", false);
        plugin.getConfig().addDefault("luckperms-quota.default-per-day", -1);
        // 给默认两个组示例（第一次启动会写入注释）
        java.util.Map<String, Object> quotaSamples = new java.util.LinkedHashMap<>();
        quotaSamples.put("vip", 50);
        quotaSamples.put("default", 10);
        plugin.getConfig().addDefault("luckperms-quota.groups", quotaSamples);

        // ========= network =========
        plugin.getConfig().addDefault("version-check.enabled", true);
        plugin.getConfig().addDefault("version-check.connect-timeout-ms", 5000);
        plugin.getConfig().addDefault("version-check.read-timeout-ms", 5000);

        plugin.getConfig().addDefault("telemetry.enabled", true);
        plugin.getConfig().addDefault("telemetry.extended", true);
        plugin.getConfig().addDefault("telemetry.connect-timeout-ms", 5000);
        plugin.getConfig().addDefault("telemetry.read-timeout-ms", 5000);

        plugin.getConfig().options().copyDefaults(true);
        plugin.saveConfig();

        this.maxImageWidth = plugin.getConfig().getInt("max-image-width", 2048);
        this.maxImageHeight = plugin.getConfig().getInt("max-image-height", 2048);
        this.mapSize = plugin.getConfig().getInt("map-size", 128);
        this.asyncProcessing = plugin.getConfig().getBoolean("async-processing", true);
        this.maxConcurrentTasks = plugin.getConfig().getInt("max-concurrent-tasks", 4);
        this.language = plugin.getConfig().getString("language", "zh_cn");

        this.imageDirectory = new File(plugin.getDataFolder(), "images");
        if (!imageDirectory.exists()) {
            imageDirectory.mkdirs();
        }

        this.webServerEnabled = plugin.getConfig().getBoolean("web-server.enabled", true);
        this.webServerHost = plugin.getConfig().getString("web-server.host", "0.0.0.0");
        this.webServerPort = plugin.getConfig().getInt("web-server.port", 8080);
        this.webPublicUrl = plugin.getConfig().getString("web-server.public-url", "http://127.0.0.1:8080");
        this.customUploadPage = plugin.getConfig().getString("web-server.custom-upload-page", "");

        this.tileLoreLabel = plugin.getConfig().getBoolean("tile-mode.lore-label", true);

        this.maxCropMapsPerAxis = plugin.getConfig().getInt("crop-mode.max-per-axis", 16);
        this.maxCropTotalMaps  = plugin.getConfig().getInt("crop-mode.max-total", 64);

        this.rateLimitEnabled = plugin.getConfig().getBoolean("rate-limit.enabled", false);
        this.rateLimitPerHour = plugin.getConfig().getInt("rate-limit.per-hour", 20);
        this.rateLimitCooldownSeconds = plugin.getConfig().getInt("rate-limit.cooldown-seconds", 5);

        this.vaultEnabled = plugin.getConfig().getBoolean("economy.vault.enabled", false);
        this.vaultCostScale = plugin.getConfig().getDouble("economy.vault.scale-cost", 10.0);
        this.vaultCostPerTile = plugin.getConfig().getDouble("economy.vault.tile-cost-per-map", 5.0);
        this.playerPointsEnabled = plugin.getConfig().getBoolean("economy.playerpoints.enabled", false);
        this.playerPointsCostScale = plugin.getConfig().getInt("economy.playerpoints.scale-cost", 50);
        this.playerPointsCostPerTile = plugin.getConfig().getInt("economy.playerpoints.tile-cost-per-map", 20);

        this.luckPermsQuotaEnabled = plugin.getConfig().getBoolean("luckperms-quota.enabled", false);
        this.luckPermsDefaultDailyQuota = plugin.getConfig().getInt("luckperms-quota.default-per-day", -1);
        this.luckPermsDailyQuota = new java.util.HashMap<>();
        if (plugin.getConfig().isConfigurationSection("luckperms-quota.groups")) {
            org.bukkit.configuration.ConfigurationSection gs = plugin.getConfig().getConfigurationSection("luckperms-quota.groups");
            if (gs != null) {
                for (String k : gs.getKeys(false)) {
                    int v = gs.getInt(k, -1);
                    this.luckPermsDailyQuota.put(k.toLowerCase(java.util.Locale.ROOT), v);
                }
            }
        }

        this.versionCheckEnabled = plugin.getConfig().getBoolean("version-check.enabled", true);
        this.versionCheckConnectTimeoutMs = plugin.getConfig().getInt("version-check.connect-timeout-ms", 5000);
        this.versionCheckReadTimeoutMs = plugin.getConfig().getInt("version-check.read-timeout-ms", 5000);

        this.telemetryEnabled = plugin.getConfig().getBoolean("telemetry.enabled", true);
        this.telemetryExtended = plugin.getConfig().getBoolean("telemetry.extended", true);
        this.telemetryConnectTimeoutMs = plugin.getConfig().getInt("telemetry.connect-timeout-ms", 5000);
        this.telemetryReadTimeoutMs = plugin.getConfig().getInt("telemetry.read-timeout-ms", 5000);
    }

    // =============== image & render ===============

    public int getMaxImageWidth() {
        return maxImageWidth;
    }

    public int getMaxImageHeight() {
        return maxImageHeight;
    }

    public int getMapSize() {
        return mapSize;
    }

    public boolean isAsyncProcessing() {
        return asyncProcessing;
    }

    public int getMaxConcurrentTasks() {
        return maxConcurrentTasks;
    }

    public File getImageDirectory() {
        return imageDirectory;
    }

    public String getLanguage() {
        return language;
    }

    public File getPlayerImageDirectory(UUID playerUuid) {
        File dir = new File(imageDirectory, playerUuid.toString());
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public File getPlayerImageDirectory(Player player) {
        return getPlayerImageDirectory(player.getUniqueId());
    }

    public File getImageFile(String imageName) {
        File file = new File(imageDirectory, imageName);
        try {
            if (file.getCanonicalPath().startsWith(imageDirectory.getCanonicalPath())) {
                return file;
            }
        } catch (Exception ignored) {
        }
        return new File(imageDirectory, imageName);
    }

    // =============== web server ===============

    public boolean isWebServerEnabled() {
        return webServerEnabled;
    }

    public String getWebServerHost() {
        return webServerHost;
    }

    public int getWebServerPort() {
        return webServerPort;
    }

    public String getWebPublicUrl() {
        return webPublicUrl;
    }

    public String getCustomUploadPage() {
        return customUploadPage == null ? "" : customUploadPage;
    }

    // =============== tile mode ===============

    public boolean isTileLoreLabel() {
        return tileLoreLabel;
    }

    // =============== crop mode ===============

    public int getMaxCropMapsPerAxis() {
        return maxCropMapsPerAxis;
    }

    public int getMaxCropTotalMaps() {
        return maxCropTotalMaps;
    }

    // =============== rate limit ===============

    public boolean isRateLimitEnabled() {
        return rateLimitEnabled;
    }

    public int getRateLimitPerHour() {
        return rateLimitPerHour;
    }

    public int getRateLimitCooldownSeconds() {
        return rateLimitCooldownSeconds;
    }

    // =============== economy (Vault / PlayerPoints) ===============

    public double getVaultCostScale() { return Math.max(0.0, vaultCostScale); }
    public double getVaultCostPerTile() { return Math.max(0.0, vaultCostPerTile); }
    public int getPlayerPointsCostScale() { return Math.max(0, playerPointsCostScale); }
    public int getPlayerPointsCostPerTile() { return Math.max(0, playerPointsCostPerTile); }

    public boolean isVaultCharging() { return vaultEnabled && (getVaultCostScale() > 0 || getVaultCostPerTile() > 0); }
    public boolean isPlayerPointsCharging() { return playerPointsEnabled && (getPlayerPointsCostScale() > 0 || getPlayerPointsCostPerTile() > 0); }

    public double computeVaultCost(MapArtRenderer.Mode mode, int mapCount) {
        if (mode == MapArtRenderer.Mode.SCALE) return getVaultCostScale();
        return (double) mapCount * getVaultCostPerTile();
    }
    public int computePlayerPointsCost(MapArtRenderer.Mode mode, int mapCount) {
        if (mode == MapArtRenderer.Mode.SCALE) return getPlayerPointsCostScale();
        return mapCount * getPlayerPointsCostPerTile();
    }

    // =============== LuckPerms quota ===============

    public boolean isLuckPermsQuotaEnabled() {
        return luckPermsQuotaEnabled;
    }

    public int getLuckPermsDefaultDailyQuota() { return luckPermsDefaultDailyQuota; }

    /** 键全小写；找不到返回 null 请使用默认 */
    public Integer getLuckPermsGroupQuota(String groupName) {
        if (groupName == null) return null;
        return luckPermsDailyQuota.get(groupName.toLowerCase(java.util.Locale.ROOT));
    }

    public int getLuckPermsQuotaForGroups(String... groups) {
        if (groups == null || groups.length == 0) return getLuckPermsDefaultDailyQuota();
        int best = Integer.MIN_VALUE;
        boolean any = false;
        for (String g : groups) {
            Integer q = getLuckPermsGroupQuota(g);
            if (q == null) continue;
            any = true;
            // -1 无限制，遇到直接顶
            if (q < 0) return -1;
            if (q > best) best = q;
        }
        return any ? best : getLuckPermsDefaultDailyQuota();
    }

    // =============== version check ===============

    public boolean isVersionCheckEnabled() {
        return versionCheckEnabled;
    }

    public int getVersionCheckConnectTimeoutMs() {
        return versionCheckConnectTimeoutMs;
    }

    public int getVersionCheckReadTimeoutMs() {
        return versionCheckReadTimeoutMs;
    }

    // =============== telemetry ===============

    public boolean isTelemetryEnabled() {
        return telemetryEnabled;
    }

    public boolean isTelemetryExtended() {
        return telemetryExtended;
    }

    public int getTelemetryConnectTimeoutMs() {
        return telemetryConnectTimeoutMs;
    }

    public int getTelemetryReadTimeoutMs() {
        return telemetryReadTimeoutMs;
    }
}
