package com.mapart.manager;

import com.mapart.MapArtPlugin;
import com.mapart.config.PluginConfig;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 每玩家生成地图画限流：
 * - 冷却：两次生成之间至少间隔 cooldown-seconds
 * - 每小时上限：滑动 1 小时最多 per-hour 次
 * 均在 config.yml 中 rate-limit.* 配置，默认关闭。
 */
public class RateLimitManager {

    private final MapArtPlugin plugin;
    private final Map<UUID, Long> lastCreateAtMs = new HashMap<>();
    private final Map<UUID, ArrayDeque<Long>> hourlyWindows = new HashMap<>();

    public RateLimitManager(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * 尝试获取一次生成地图画的配额。
     *
     * @return null 表示通过；否则返回拒绝原因消息（已格式化）
     */
    public synchronized String check(UUID playerUuid) {
        PluginConfig cfg = plugin.getPluginConfig();
        if (!cfg.isRateLimitEnabled()) return null;

        long now = System.currentTimeMillis();
        int cdSec = Math.max(0, cfg.getRateLimitCooldownSeconds());
        if (cdSec > 0) {
            Long last = lastCreateAtMs.get(playerUuid);
            if (last != null) {
                long elapsed = now - last;
                long need = (long) cdSec * 1000L;
                if (elapsed < need) {
                    long waitSec = (need - elapsed + 999L) / 1000L;
                    return plugin.getMessageManager().get("cmd.rate_limit_cooldown", waitSec);
                }
            }
        }

        int perHour = cfg.getRateLimitPerHour();
        if (perHour > 0) {
            ArrayDeque<Long> q = hourlyWindows.computeIfAbsent(playerUuid, k -> new ArrayDeque<>());
            long oneHourAgo = now - 3600_000L;
            while (!q.isEmpty() && q.peekFirst() <= oneHourAgo) {
                q.pollFirst();
            }
            if (q.size() >= perHour) {
                return plugin.getMessageManager().get("cmd.rate_limit_per_hour", perHour);
            }
        }

        return null;
    }

    public synchronized void recordSuccess(UUID playerUuid) {
        PluginConfig cfg = plugin.getPluginConfig();
        if (!cfg.isRateLimitEnabled()) return;
        long now = System.currentTimeMillis();
        lastCreateAtMs.put(playerUuid, now);
        if (cfg.getRateLimitPerHour() > 0) {
            hourlyWindows.computeIfAbsent(playerUuid, k -> new ArrayDeque<>()).addLast(now);
        }
    }

    /** 用于占位符展示 */
    public synchronized int getHourlyUsed(UUID playerUuid) {
        ArrayDeque<Long> q = hourlyWindows.get(playerUuid);
        if (q == null) return 0;
        long oneHourAgo = System.currentTimeMillis() - 3600_000L;
        int c = 0;
        for (Long t : q) if (t != null && t > oneHourAgo) c++;
        return c;
    }

    public synchronized void cleanup() {
        long now = System.currentTimeMillis();
        long oneHourAgo = now - 3600_000L;
        lastCreateAtMs.entrySet().removeIf(e -> now - e.getValue() > 2L * 3600_000L);
        for (Map.Entry<UUID, ArrayDeque<Long>> e : hourlyWindows.entrySet()) {
            ArrayDeque<Long> q = e.getValue();
            while (!q.isEmpty() && q.peekFirst() <= oneHourAgo) q.pollFirst();
        }
        hourlyWindows.entrySet().removeIf(e -> e.getValue().isEmpty());
    }
}
