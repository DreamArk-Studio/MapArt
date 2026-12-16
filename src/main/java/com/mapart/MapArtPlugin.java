package com.mapart;

import com.mapart.command.MapArtCommand;
import com.mapart.config.PluginConfig;
import com.mapart.gui.MapArtGUI;
import com.mapart.hook.HookManager;
import com.mapart.listener.MapRenderListener;
import com.mapart.manager.MapArtManager;
import com.mapart.message.MessageManager;
import com.mapart.telemetry.TelemetryManager;
import com.mapart.upload.UploadTokenManager;
import com.mapart.upload.WebUploadServer;
import com.mapart.util.FoliaScheduler;
import com.mapart.version.VersionChecker;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.plugin.java.JavaPlugin;

public final class MapArtPlugin extends JavaPlugin {

    private static MapArtPlugin INSTANCE;

    private volatile PluginConfig config;
    private MapArtCommand mapArtCommand;
    private TelemetryManager telemetryManager;
    private MapArtManager manager;
    private MapArtGUI gui;
    private UploadTokenManager tokenManager;
    private WebUploadServer webUploadServer;
    private volatile MessageManager messageManager;
    private HookManager hookManager;
    private ScheduledTask tokenCleanupTask;

    public static MapArtPlugin getInstance() {
        return INSTANCE;
    }

    @Override
    public void onEnable() {
        INSTANCE = this;

        saveDefaultConfig();
        if (!reloadMapArtConfig()) {
            getLogger().warning("MapArt loaded without a working upload listener; check the bind address and port.");
        }

        // Hook Manager（Vault / PlayerPoints / LuckPerms / PlaceholderAPI 软依赖集成，保证在 manager/gui/webserver 初始化完成之后）
        hookManager = new HookManager(this);
        hookManager.tryHookAll();

        VersionChecker versionChecker = new VersionChecker(this);
        FoliaScheduler.runDelayedAsync(this, 20L * 3, versionChecker::check);

        // 每 60 秒清理一次过期 token，首次延迟 30 秒
        tokenCleanupTask = FoliaScheduler.runAtFixedRateAsync(this, 20L * 30, 20L * 60, () -> {
            try {
                tokenManager.cleanup();
                manager.getRateLimitManager().cleanup();
            } catch (Exception ignored) {
            }
        });

        getLogger().info("MapArt has been enabled!");
    }

    /**
     * 重载 config + messages + 重启 WebUploadServer（如果端口变化）。
     * /mapart reload 调用。
     */
    public synchronized boolean reloadMapArtConfig() {
        boolean success = reloadServices();
        // The upload listener may have rolled back the configuration.
        if (telemetryManager == null) telemetryManager = new TelemetryManager(this);
        telemetryManager.reload();
        return success;
    }

    private boolean reloadServices() {
        PluginConfig previousConfig = config;
        MessageManager previousMessages = messageManager;
        reloadConfig();

        // 配置
        PluginConfig newCfg = new PluginConfig(this);
        newCfg.load();
        this.config = newCfg;

        // 消息（需要 Plugin 引用，用于 saveResource 释放语言文件）
        MessageManager newMsg = new MessageManager(this, config.getLanguage());
        this.messageManager = newMsg;

        // 业务管理器 / GUI / token / webserver（首次 onEnable 才新建；reload 时仅替换引用）
        if (manager == null) {
            manager = new MapArtManager(this);
        }
        if (gui == null) {
            gui = new MapArtGUI(this);
            getServer().getPluginManager().registerEvents(gui, this);
        }
        if (tokenManager == null) {
            tokenManager = new UploadTokenManager();
        }

        if (mapArtCommand == null) {
            mapArtCommand = new MapArtCommand(this);
            getCommand("mapart").setExecutor(mapArtCommand);
            getCommand("mapart").setTabCompleter(mapArtCommand);
            getServer().getPluginManager().registerEvents(new MapRenderListener(this), this);
        }

        WebUploadServer previous = webUploadServer;
        if (!newCfg.isWebServerEnabled()) {
            if (previous != null) previous.stop();
            webUploadServer = null;
            return true;
        }
        if (previous != null && previous.isRunning()
                && previous.getPort() == newCfg.getWebServerPort()
                && java.util.Objects.equals(previous.getHost(), newCfg.getWebServerHost())) {
            previous.refreshMessageManager();
            return true;
        }

        WebUploadServer next = new WebUploadServer(this, tokenManager);
        boolean requiresRebind = previous != null && previous.isRunning()
                && previous.getPort() == newCfg.getWebServerPort();
        try {
            if (requiresRebind) previous.stop();
            next.start(newCfg, newMsg);
        } catch (Exception e) {
            config = previousConfig != null ? previousConfig : newCfg;
            messageManager = previousMessages != null ? previousMessages : newMsg;
            getLogger().warning("Upload listener reload failed: " + e.getMessage());
            if (requiresRebind) {
                try {
                    previous.start(previousConfig, previousMessages);
                } catch (Exception restoreError) {
                    getLogger().severe("Could not restore the previous upload listener: " + restoreError.getMessage());
                }
            }
            return false;
        }
        if (previous != null && !requiresRebind) previous.stop();
        webUploadServer = next;
        return true;
    }

    @Override
    public void onDisable() {
        if (tokenCleanupTask != null) {
            try { tokenCleanupTask.cancel(); } catch (Exception ignored) {}
            tokenCleanupTask = null;
        }
        if (webUploadServer != null) {
            webUploadServer.stop();
        }
        if (manager != null) {
            manager.shutdown();
        }
        if (telemetryManager != null) {
            telemetryManager.shutdown();
        }
        getLogger().info("MapArt has been disabled!");
        INSTANCE = null;
    }

    public PluginConfig getPluginConfig() {
        return config;
    }

    public MapArtManager getManager() {
        return manager;
    }

    public MapArtGUI getGui() {
        return gui;
    }

    public UploadTokenManager getTokenManager() {
        return tokenManager;
    }

    public MessageManager getMessageManager() {
        return messageManager;
    }

    public HookManager getHookManager() {
        return hookManager;
    }
}
