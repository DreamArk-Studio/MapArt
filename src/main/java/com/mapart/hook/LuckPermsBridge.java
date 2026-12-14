package com.mapart.hook;

import com.mapart.MapArtPlugin;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import org.bukkit.entity.Player;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 运行时检测 LuckPerms，提供：
 * - 根据玩家所属组 + config 给出每日上限
 * - 记录玩家当日已消耗张数（内存级，重启清零，按 LocalDate 分区）
 */
public class LuckPermsBridge {

    private final MapArtPlugin plugin;
    private final LuckPerms api;
    private final Map<LocalDate, Map<UUID, Integer>> usedByDay = new HashMap<>();

    private LuckPermsBridge(MapArtPlugin plugin, LuckPerms api) {
        this.plugin = plugin;
        this.api = api;
    }

    public static LuckPermsBridge create(MapArtPlugin plugin) {
        LuckPerms lp;
        try {
            lp = LuckPermsProvider.get();
        } catch (Throwable t) {
            try {
                Class<?> lpClass = Class.forName("net.luckperms.api.LuckPerms");
                @SuppressWarnings({"rawtypes", "unchecked"})
                java.util.Collection<org.bukkit.plugin.RegisteredServiceProvider<?>> provs =
                        (java.util.Collection<org.bukkit.plugin.RegisteredServiceProvider<?>>)
                                (java.util.Collection<?>)
                                org.bukkit.Bukkit.getServicesManager().getRegistrations(lpClass);
                if (provs.isEmpty()) return null;
                lp = (LuckPerms) provs.iterator().next().getProvider();
            } catch (Throwable t2) {
                return null;
            }
        }
        return new LuckPermsBridge(plugin, lp);
    }

    public int getDailyQuota(Player player) {
        Set<String> groups = getInheritedGroups(player);
        return plugin.getPluginConfig().getLuckPermsQuotaForGroups(groups.toArray(new String[0]));
    }

    public Set<String> getInheritedGroups(Player player) {
        try {
            User user = api.getUserManager().getUser(player.getUniqueId());
            if (user == null) return Set.of();
            return user.getInheritedGroups(user.getQueryOptions())
                    .stream()
                    .map(Group::getName)
                    .collect(Collectors.toSet());
        } catch (Throwable t) {
            return Set.of();
        }
    }

    private LocalDate today() {
        return LocalDate.now(ZoneId.systemDefault());
    }

    public synchronized int getUsedToday(UUID playerUuid) {
        Map<UUID, Integer> today = usedByDay.get(today());
        Integer v = today == null ? null : today.get(playerUuid);
        return v == null ? 0 : v;
    }

    public synchronized void incrementUsed(UUID playerUuid, int n) {
        LocalDate d = today();
        // 清理旧日期
        usedByDay.keySet().removeIf(day -> !day.equals(d));
        Map<UUID, Integer> map = usedByDay.computeIfAbsent(d, k -> new HashMap<>());
        map.merge(playerUuid, Math.max(1, n), (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
    }
}
