package com.mapart.hook;

import com.mapart.MapArtPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;

import java.io.File;
import java.util.Map;
import java.util.UUID;

/**
 * PlaceholderAPI Expansion。占位符：
 * <ul>
 *   <li>%mapart_version%</li>
 *   <li>%mapart_images%</li>
 *   <li>%mapart_total_images%</li>
 *   <li>%mapart_count% —— 背包内有效地图画数量（来自 MapArtManager 已知 map id）</li>
 *   <li>%mapart_hourly_remaining% —— rate-limit 剩余小时次数（未开则 -1）</li>
 *   <li>%mapart_lp_quota_remaining% —— LP 配额当日剩余（没开则 -1）</li>
 * </ul>
 */
public class MapArtExpansion extends PlaceholderExpansion {

    private final MapArtPlugin plugin;

    public MapArtExpansion(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "mapart";
    }

    @Override
    public String getAuthor() {
        return "DreamArk Studio";
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onPlaceholderRequest(Player p, String params) {
        if (params == null) return "";
        String k = params.toLowerCase();
        switch (k) {
            case "version":
                return plugin.getDescription().getVersion();
            case "images":
                return String.valueOf(countPlayerImages(p == null ? null : p.getUniqueId()));
            case "total_images":
                return String.valueOf(countAllImages());
            case "count":
                return p == null ? "0" : String.valueOf(countMapsInInventory(p));
            case "hourly_remaining":
                return p == null ? "-1" : String.valueOf(hourlyRemaining(p.getUniqueId()));
            case "lp_quota_remaining":
                return p == null ? "-1" : String.valueOf(lpQuotaRemaining(p));
            default:
                return null;
        }
    }

    private static int countFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] arr = dir.listFiles((f, n) -> n.toLowerCase().endsWith(".png")
                || n.toLowerCase().endsWith(".jpg")
                || n.toLowerCase().endsWith(".jpeg")
                || n.toLowerCase().endsWith(".gif")
                || n.toLowerCase().endsWith(".bmp")
                || n.toLowerCase().endsWith(".webp"));
        return arr == null ? 0 : arr.length;
    }

    private int countPlayerImages(UUID uuid) {
        if (uuid == null) return 0;
        return countFiles(plugin.getPluginConfig().getPlayerImageDirectory(uuid));
    }

    private int countAllImages() {
        int total = 0;
        File imagesDir = plugin.getPluginConfig().getImageDirectory();
        if (imagesDir == null || !imagesDir.isDirectory()) return 0;
        total += countFiles(imagesDir);
        File[] subs = imagesDir.listFiles(File::isDirectory);
        if (subs != null) {
            for (File s : subs) total += countFiles(s);
        }
        return total;
    }

    private int countMapsInInventory(Player p) {
        Map<Integer, byte[]> data = plugin.getManager().getMapArtData();
        if (data == null || data.isEmpty()) return 0;
        int count = 0;
        for (ItemStack it : p.getInventory().getContents()) {
            if (it == null || !(it.getItemMeta() instanceof MapMeta mm)) continue;
            MapView mv = mm.getMapView();
            if (mv == null) continue;
            if (data.containsKey(mv.getId())) count += it.getAmount();
        }
        return count;
    }

    private int hourlyRemaining(UUID uuid) {
        if (!plugin.getPluginConfig().isRateLimitEnabled()) return -1;
        int limit = plugin.getPluginConfig().getRateLimitPerHour();
        int used = plugin.getManager().getRateLimitManager().getHourlyUsed(uuid);
        return Math.max(0, limit - used);
    }

    private int lpQuotaRemaining(Player p) {
        HookManager hm = plugin.getHookManager();
        if (hm == null || !hm.isLuckPermsAvailable()) return -1;
        if (!plugin.getPluginConfig().isLuckPermsQuotaEnabled()) return -1;
        LuckPermsBridge lp = hm.getLuckPermsBridge();
        if (lp == null) return -1;
        int limit = lp.getDailyQuota(p);
        if (limit < 0) return -1;
        int used = lp.getUsedToday(p.getUniqueId());
        return Math.max(0, limit - used);
    }
}
