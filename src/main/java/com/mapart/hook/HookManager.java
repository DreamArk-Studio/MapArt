package com.mapart.hook;

import com.mapart.MapArtPlugin;
import com.mapart.renderer.MapArtRenderer;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * 软依赖钩子管理器：Vault 经济、PlayerPoints 点券、LuckPerms 配额。
 * <p>
 * 所有钩子不存在时均为「no-op」，不会破坏无依赖环境。
 * 对 PlayerPoints 全部走反射：避免编译期依赖 + 运行时兼容各版本。
 * </p>
 */
public class HookManager {

    private final MapArtPlugin plugin;

    private Economy vaultEconomy;
    private Object playerPointsApi; // 通过反射获取的 PlayerPoints API 对象（任意兼容实现）
    private Method ppLookMethod;    // look(UUID) -> int
    private Method ppGiveMethod;    // give(UUID, int) -> boolean
    private Method ppTakeMethod;    // take(UUID, int) -> boolean
    private LuckPermsBridge luckPerms;

    public HookManager(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    public void tryHookAll() {
        // 1. Vault economy
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("Vault")) {
                RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
                if (rsp != null) {
                    vaultEconomy = rsp.getProvider();
                    plugin.getLogger().info("[Hook] Vault Economy hooked: " + vaultEconomy.getName());
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().fine("[Hook] Vault unavailable: " + t);
        }

        // 2. PlayerPoints（完全反射：避免硬依赖 PlayerPoints 类库）
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("PlayerPoints")) {
                Object ppPlugin = Bukkit.getPluginManager().getPlugin("PlayerPoints");
                if (ppPlugin != null) {
                    Object api = null;
                    // 典型实现：PlayerPoints 插件提供 getAPI()
                    try {
                        Method getApi = ppPlugin.getClass().getMethod("getAPI");
                        getApi.setAccessible(true);
                        api = getApi.invoke(ppPlugin);
                    } catch (Throwable ignored) {}
                    if (api == null) api = ppPlugin;
                    // 查找 look(UUID) / take(UUID, int)
                    Method look = findMethod(api.getClass(), "look", UUID.class);
                    Method take = findMethod(api.getClass(), "take", UUID.class, int.class);
                    Method give = findMethod(api.getClass(), "give", UUID.class, int.class);
                    if (look != null && take != null && give != null) {
                        look.setAccessible(true);
                        take.setAccessible(true);
                        give.setAccessible(true);
                        this.playerPointsApi = api;
                        this.ppLookMethod = look;
                        this.ppTakeMethod = take;
                        this.ppGiveMethod = give;
                        plugin.getLogger().info("[Hook] PlayerPoints hooked");
                    }
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().fine("[Hook] PlayerPoints unavailable: " + t);
            this.playerPointsApi = null;
            this.ppLookMethod = null;
            this.ppTakeMethod = null;
            this.ppGiveMethod = null;
        }

        // 3. LuckPerms
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
                luckPerms = LuckPermsBridge.create(plugin);
                if (luckPerms != null) {
                    plugin.getLogger().info("[Hook] LuckPerms hooked");
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().fine("[Hook] LuckPerms unavailable: " + t);
        }

        // 4. PlaceholderAPI Expansion（使用反射构造，避免 MapArtExpansion 无 PAPI 时 ClassNotFoundException）
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
                Class<?> cls = Class.forName("com.mapart.hook.MapArtExpansion");
                Object expansion = cls.getConstructor(MapArtPlugin.class).newInstance(plugin);
                Boolean ok = (Boolean) cls.getMethod("register").invoke(expansion);
                if (Boolean.TRUE.equals(ok)) {
                    plugin.getLogger().info("[Hook] PlaceholderAPI expansion registered");
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().fine("[Hook] PlaceholderAPI unavailable: " + t);
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            for (Method m : cls.getMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != params.length) continue;
                boolean ok = true;
                for (int i = 0; i < params.length; i++) {
                    if (!pts[i].isAssignableFrom(params[i])) { ok = false; break; }
                }
                if (ok) return m;
            }
            return null;
        }
    }

    public boolean isVaultAvailable() { return vaultEconomy != null; }
    public boolean isPlayerPointsAvailable() { return playerPointsApi != null && ppLookMethod != null && ppTakeMethod != null && ppGiveMethod != null; }
    public boolean isLuckPermsAvailable() { return luckPerms != null; }

    public LuckPermsBridge getLuckPermsBridge() { return luckPerms; }

    public record ChargeResult(String error, Runnable commit, Runnable rollback) {
        private static ChargeResult rejected(String error) {
            return new ChargeResult(error, () -> {}, () -> {});
        }
    }

    // Called exclusively in the player's entity task, which also commits the quota
    // before another delivery task for the same player can run.
    public ChargeResult beginCharge(Player player, MapArtRenderer.Mode mode, int mapCount) {
        var cfg = plugin.getPluginConfig();
        UUID id = player.getUniqueId();
        double coins = cfg.isVaultCharging() ? cfg.computeVaultCost(mode, mapCount) : 0.0;
        int points = cfg.isPlayerPointsCharging() ? cfg.computePlayerPointsCost(mode, mapCount) : 0;
        LuckPermsBridge quota = cfg.isLuckPermsQuotaEnabled() ? luckPerms : null;

        if (coins > 0 && !isVaultAvailable()) {
            return ChargeResult.rejected(plugin.getMessageManager().get("mgr.vault_unavailable"));
        }
        if (points > 0 && !isPlayerPointsAvailable()) {
            return ChargeResult.rejected(plugin.getMessageManager().get("mgr.points_unavailable"));
        }
        if (cfg.isLuckPermsQuotaEnabled() && quota == null) {
            return ChargeResult.rejected(plugin.getMessageManager().get("mgr.quota_unavailable"));
        }
        if (coins > 0 && !vaultEconomy.has(player, coins)) {
            return ChargeResult.rejected("§c金币不足：需要 " + String.format("%.2f", coins) + " "
                    + vaultEconomy.currencyNamePlural());
        }
        if (points > 0 && ppLook(id) < points) {
            return ChargeResult.rejected("§c点券不足或余额暂时不可用：需要 " + points + " 点");
        }
        if (quota != null) {
            int limit = quota.getDailyQuota(player);
            int used = quota.getUsedToday(id);
            if (limit >= 0 && mapCount > Math.max(0, limit - used)) {
                return ChargeResult.rejected("§c今日地图画配额不足（剩余 " + Math.max(0, limit - used) + " 张）");
            }
        }

        if (coins > 0) {
            EconomyResponse r = vaultEconomy.withdrawPlayer(player, coins);
            if (r == null || !r.transactionSuccess()) {
                return ChargeResult.rejected("§c金币扣费失败，请联系管理员");
            }
        }
        if (points > 0 && !ppTake(id, points)) {
            refund(player, coins, 0);
            return ChargeResult.rejected("§c点券扣费失败，请联系管理员");
        }
        return new ChargeResult(null, () -> {
            if (quota != null) quota.incrementUsed(id, mapCount);
        }, () -> refund(player, coins, points));
    }

    private void refund(Player player, double coins, int points) {
        UUID id = player.getUniqueId();
        if (coins > 0) {
            try {
                EconomyResponse r = vaultEconomy.depositPlayer(player, coins);
                if (r == null || !r.transactionSuccess()) throw new IllegalStateException("Vault rejected refund");
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "MapArt refund failed: Vault " + coins + " for " + id, e);
            }
        }
        if (points > 0) {
            try {
                if (!Boolean.TRUE.equals(ppGiveMethod.invoke(playerPointsApi, id, points))) {
                    throw new IllegalStateException("PlayerPoints rejected refund");
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "MapArt refund failed: PlayerPoints " + points + " for " + id, e);
            }
        }
    }

    private int ppLook(UUID uuid) {
        try {
            Object v = ppLookMethod.invoke(playerPointsApi, uuid);
            if (v instanceof Number n) return n.intValue();
        } catch (Throwable ignored) {}
        return -1; // 查询失败不能视作有余额
    }

    private boolean ppTake(UUID uuid, int n) {
        try {
            Object v = ppTakeMethod.invoke(playerPointsApi, uuid, n);
            if (v instanceof Boolean b) return b;
        } catch (Throwable ignored) {}
        return false;
    }
}
