package com.mapart.util;

import com.mapart.MapArtPlugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Folia 友好的调度工具（Paper 1.19.4+ EntityScheduler / GlobalRegionScheduler / AsyncScheduler）。
 * <p>
 * 原则：
 * - 玩家相关操作（发物品、发消息、开GUI、执行performCommand）→ 实体调度 player.getScheduler()
 * - 纯异步 IO / 计算（图片处理、网络请求）→ getAsyncScheduler()
 * - 周期性定时任务 → AsyncScheduler.runAtFixedRate（使用 MILLISECONDS 时间单位）
 * - 不使用 Bukkit.getScheduler() 或裸 ExecutorService（Folia 没有全局主线程）
 * </p>
 */
public final class FoliaScheduler {

    /** 1 tick = 50 ms */
    private static final long MS_PER_TICK = 50L;

    private FoliaScheduler() {}

    /** 异步任务执行器（可直接传给 CompletableFuture::supplyAsync）；线程池由 Paper 管理，无需 shutdown */
    public static Executor asyncExecutor(Plugin plugin) {
        return runnable -> runAsync(plugin, runnable);
    }

    /** 立即调度一个异步任务（不占主线程，Folia 安全） */
    public static void runAsync(Plugin plugin, Runnable runnable) {
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> runSafe(runnable));
    }

    /** 延迟若干 tick 后执行异步任务（内部按 1 tick = 50 ms 换算为 TimeUnit.MILLISECONDS） */
    public static void runDelayedAsync(Plugin plugin, long delayTicks, Runnable runnable) {
        plugin.getServer().getAsyncScheduler()
                .runDelayed(plugin, task -> runSafe(runnable), delayTicks * MS_PER_TICK, TimeUnit.MILLISECONDS);
    }

    /** 周期性异步任务（返回可取消的 ScheduledTask，disable/shutdown 时需 cancel） */
    public static ScheduledTask runAtFixedRateAsync(Plugin plugin, long initialDelayTicks, long periodTicks, Runnable runnable) {
        return plugin.getServer().getAsyncScheduler()
                .runAtFixedRate(plugin, task -> runSafe(runnable),
                        initialDelayTicks * MS_PER_TICK, periodTicks * MS_PER_TICK, TimeUnit.MILLISECONDS);
    }

    /** 在玩家所属的实体调度线程上同步执行（修改背包/发消息/开inventory/performCommand 必须用这个） */
    public static void runOnPlayer(Plugin plugin, Player player, Runnable runnable) {
        if (player == null || !player.isOnline()) return;
        player.getScheduler().run(plugin, task -> runSafe(runnable), null);
    }

    /** 在玩家所属调度上延迟执行 */
    public static void runOnPlayerDelayed(Plugin plugin, Player player, long delayTicks, Runnable runnable) {
        if (player == null || !player.isOnline()) return;
        player.getScheduler().runDelayed(plugin, task -> runSafe(runnable), null, delayTicks);
    }

    /** 全局区域调度：需要与世界无关的同步操作时使用（慎用，Folia 下玩家操作尽量走 runOnPlayer） */
    public static void runOnGlobalRegion(Plugin plugin, Consumer<ScheduledTask> action) {
        plugin.getServer().getGlobalRegionScheduler().run(plugin, action);
    }

    private static void runSafe(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            try {
                MapArtPlugin.getInstance().getLogger().severe("Scheduled task threw exception: " + t.getMessage());
            } catch (Throwable ignored) {}
            t.printStackTrace();
        }
    }
}
