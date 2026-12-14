package com.mapart.manager;

import com.mapart.MapArtPlugin;
import com.mapart.message.MessageManager;
import com.mapart.hook.HookManager;
import com.mapart.renderer.MapArtMapRenderer;
import com.mapart.renderer.MapArtRenderer;
import com.mapart.util.FoliaScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 管理地图画的创建和应用
 */
public class MapArtManager {

    private final MapArtPlugin plugin;
    private final MapArtRenderer renderer;

    // 存储已创建的地图画数据
    private final Map<Integer, byte[]> mapArtData = new ConcurrentHashMap<>();
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final MapDataStore dataStore;
    private final RateLimitManager rateLimitManager;

    public MapArtManager(MapArtPlugin plugin) {
        this.plugin = plugin;
        this.renderer = new MapArtRenderer();
        this.dataStore = new MapDataStore(new File(plugin.getDataFolder(), "maps"));
        this.rateLimitManager = new RateLimitManager(plugin);
        this.dataStore.loadAll();
    }

    public RateLimitManager getRateLimitManager() {
        return rateLimitManager;
    }

    private MessageManager msg() {
        return plugin.getMessageManager();
    }

    /**
     * 从文件加载图片并创建地图画。
     * <p>
     * 本方法自动决定 CROP 是否需要外部尺寸：若 mode=CROP 但未单独指定 mapsX/mapsY，
     * 则按原图自然切分（等价于 TILE）。
     * </p>
     */
    public CompletableFuture<MapArtResult> createMapArt(Player player, String imageName, MapArtRenderer.Mode mode) {
        return createMapArt(player, imageName, mode, 0, 0);
    }

    /**
     * 从文件加载图片并创建地图画（支持 CROP 模式指定画布尺寸）。
     *
     * @param cropMapsX CROP 模式下画布的宽度（地图张数），1 或更多；<=0 表示自动
     * @param cropMapsY CROP 模式下画布的高度（地图张数），1 或更多；<=0 表示自动
     */
    public CompletableFuture<MapArtResult> createMapArt(Player player, String imageName,
                                                        MapArtRenderer.Mode mode,
                                                        int cropMapsX, int cropMapsY) {
        UUID playerId = player.getUniqueId();
        if (!inFlight.add(playerId)) return failed(msg().get("mgr.already_generating"));

        String rejectReason = rateLimitManager.check(playerId);
        if (rejectReason != null) {
            inFlight.remove(playerId);
            return failed(rejectReason);
        }

        try {
            CompletableFuture<CompletableFuture<MapArtResult>> rendering = CompletableFuture.supplyAsync(() -> {
                try {
                    File imageFile = plugin.getPluginConfig().getImageFile(imageName);

                    BufferedImage image;
                    try {
                        image = ImageIO.read(imageFile);
                    } catch (Exception e) {
                        plugin.getLogger().warning("Failed to read image: " + imageName + " -> " + imageFile.getAbsolutePath() + " : " + e.getMessage());
                        return failed(msg().get("mgr.read_error") + imageName);
                    }
                    if (image == null) {
                        plugin.getLogger().warning("Image returned null: " + imageName + " -> " + imageFile.getAbsolutePath());
                        return failed(msg().get("mgr.read_unsupported") + imageName);
                    }

                    if (image.getWidth() > plugin.getPluginConfig().getMaxImageWidth() ||
                        image.getHeight() > plugin.getPluginConfig().getMaxImageHeight()) {
                        return failed(
                            String.format(msg().get("mgr.size_too_large"),
                                plugin.getPluginConfig().getMaxImageWidth(),
                                plugin.getPluginConfig().getMaxImageHeight()));
                    }

                    int mapSize = plugin.getPluginConfig().getMapSize();

                    // 解析实际 mapsX / mapsY + mapCount
                    int mapsX, mapsY;
                    int mapCount;
                    if (mode == MapArtRenderer.Mode.CROP) {
                        mapsX = cropMapsX > 0 ? cropMapsX : (int) Math.ceil((double) image.getWidth()  / mapSize);
                        mapsY = cropMapsY > 0 ? cropMapsY : (int) Math.ceil((double) image.getHeight() / mapSize);
                        mapsX = Math.max(1, mapsX);
                        mapsY = Math.max(1, mapsY);
                        mapCount = mapsX * mapsY;
                    } else if (mode == MapArtRenderer.Mode.TILE) {
                        mapsX = (int) Math.ceil((double) image.getWidth()  / mapSize);
                        mapsY = (int) Math.ceil((double) image.getHeight() / mapSize);
                        mapCount = mapsX * mapsY;
                    } else {
                        mapsX = 1; mapsY = 1; mapCount = 1;
                    }

                    // 安全上限：防止用户输入 100x100 之类的夸张值打爆服务器
                    int maxMapsPerAxis = plugin.getPluginConfig().getMaxCropMapsPerAxis();
                    if (mode == MapArtRenderer.Mode.CROP) {
                        if (mapsX > maxMapsPerAxis || mapsY > maxMapsPerAxis) {
                            return failed(String.format(msg().get("mgr.crop_too_large"), maxMapsPerAxis, maxMapsPerAxis));
                        }
                        int maxTotal = plugin.getPluginConfig().getMaxCropTotalMaps();
                        if (mapCount > maxTotal) {
                            return failed(String.format(msg().get("mgr.crop_total_too_large"), maxTotal));
                        }
                    }

                    byte[][] mapData = mode == MapArtRenderer.Mode.CROP
                            ? renderer.renderImage(image, mapSize, mode, mapsX, mapsY)
                            : renderer.renderImage(image, mapSize, mode);
                    if (mapData.length == 0 || mapData.length != mapCount) {
                        return failed(msg().get("mgr.error") + "unexpected map count");
                    }
                    boolean label = mode != MapArtRenderer.Mode.SCALE && plugin.getPluginConfig().isTileLoreLabel();
                    return deliver(player, mode, imageName, mapsX, mapsY, mapSize, mapData, label);
                } catch (Exception e) {
                    return failed(msg().get("mgr.error") + e.getMessage());
                }
            }, FoliaScheduler.asyncExecutor(plugin));
            return rendering.thenCompose(result -> result)
                    .exceptionally(error -> new MapArtResult(false, msg().get("mgr.error") + error.getMessage()))
                    .whenComplete((result, error) -> inFlight.remove(playerId));
        } catch (RuntimeException e) {
            inFlight.remove(playerId);
            return failed(msg().get("mgr.error") + e.getMessage());
        }
    }

    private CompletableFuture<MapArtResult> failed(String reason) {
        return CompletableFuture.completedFuture(new MapArtResult(false, reason));
    }

    private CompletableFuture<MapArtResult> deliver(Player player, MapArtRenderer.Mode mode,
            String imageName, int mapsX, int mapsY, int mapSize, byte[][] pixels, boolean label) {
        CompletableFuture<MapArtResult> result = new CompletableFuture<>();
        Runnable offline = () -> result.complete(new MapArtResult(false, msg().get("mgr.player_unavailable")));
        if (player.getScheduler().run(plugin, task -> {
            try {
                result.complete(player.isOnline()
                        ? deliverOnPlayer(player, mode, imageName, mapsX, mapsY, mapSize, pixels, label)
                        : new MapArtResult(false, msg().get("mgr.player_unavailable")));
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
        }, offline) == null) offline.run();
        return result;
    }

    private MapArtResult deliverOnPlayer(Player player, MapArtRenderer.Mode mode, String name,
            int mapsX, int mapsY, int mapSize, byte[][] pixels, boolean label) {
        UUID playerId = player.getUniqueId();
        String rejected = rateLimitManager.check(playerId);
        if (rejected != null) return new MapArtResult(false, rejected);
        String modeName = switch (mode) {
            case CROP -> String.format(msg().get("mgr.mode_crop"), mapsX, mapsY);
            case TILE -> msg().get("mgr.mode_tile");
            default -> msg().get("mgr.mode_scale");
        };
        String success = String.format(msg().get("mgr.success"), modeName, pixels.length);
        var inventory = player.getInventory();
        ItemStack[] backup = inventory.getStorageContents();
        for (int i = 0; i < backup.length; i++) {
            if (backup[i] != null) backup[i] = backup[i].clone();
        }

        HookManager hooks = plugin.getHookManager();
        HookManager.ChargeResult charge = hooks == null ? null : hooks.beginCharge(player, mode, pixels.length);
        if (charge != null && charge.error() != null) return new MapArtResult(false, charge.error());

        List<Integer> newIds = new ArrayList<>(pixels.length);
        List<ItemStack> items = new ArrayList<>(pixels.length);
        List<org.bukkit.entity.Item> drops = new ArrayList<>();
        boolean inventoryTouched = false;
        try {
            for (int i = 0; i < pixels.length; i++) {
                MapView view = Bukkit.createMap(player.getWorld());
                view.setScale(MapView.Scale.CLOSEST);
                view.setTrackingPosition(false);
                view.setUnlimitedTracking(false);
                view.getRenderers().forEach(view::removeRenderer);
                view.addRenderer(new MapArtMapRenderer(pixels[i], mapSize));
                int id = view.getId();
                newIds.add(id);
                dataStore.saveMapData(id, pixels[i]);
                mapArtData.put(id, pixels[i]);

                ItemStack item = new ItemStack(Material.FILLED_MAP);
                MapMeta meta = (MapMeta) item.getItemMeta();
                meta.setMapView(view);
                if (label) meta.setLore(List.of(
                        msg().get("gui.tile_lore_col_row", (i % mapsX) + 1, (i / mapsX) + 1, mapsX, mapsY),
                        msg().get("gui.tile_lore_image_name", name)));
                item.setItemMeta(meta);
                items.add(item);
            }

            inventoryTouched = true;
            var overflow = inventory.addItem(items.toArray(ItemStack[]::new));
            for (ItemStack item : overflow.values()) {
                var dropped = player.getWorld().dropItemNaturally(player.getLocation(), item);
                drops.add(dropped);
                if (!dropped.isValid()) throw new IllegalStateException("Map drop was cancelled");
            }
        } catch (Exception e) {
            if (inventoryTouched) rollbackStep(() -> inventory.setStorageContents(backup));
            for (var drop : drops) rollbackStep(drop::remove);
            for (int id : newIds) {
                mapArtData.remove(id);
                rollbackStep(() -> dataStore.removeMapData(id));
            }
            if (charge != null) rollbackStep(charge.rollback());
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not deliver MapArt for " + playerId, e);
            return new MapArtResult(false, msg().get("mgr.error") + e.getMessage());
        }

        if (charge != null) charge.commit().run();
        rateLimitManager.recordSuccess(playerId);
        if (!drops.isEmpty()) player.sendMessage(msg().get("mgr.inventory_full_dropped"));
        return new MapArtResult(true, success);
    }

    private void rollbackStep(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "MapArt delivery rollback failed", e);
        }
    }

    /**
     * 清空玩家的地图画
     */
    public void clearMapArt(Player player) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item != null && item.getType() == Material.FILLED_MAP) {
                MapMeta meta = (MapMeta) item.getItemMeta();
                MapView view = meta == null || !meta.hasMapView() ? null : meta.getMapView();
                if (view != null && dataStore.hasData(view.getId())) {
                    // The same map ID may be in a frame or another player's inventory.
                    player.getInventory().setItem(i, null);
                }
            }
        }
    }

    /**
     * 获取地图画信息
     */
    public String getMapArtInfo(Player player) {
        int mapCount = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() == Material.FILLED_MAP) {
                mapCount++;
            }
        }
        return String.format(msg().get("mgr.info"), mapCount);
    }

    /**
     * 获取地图数据持久化存储
     */
    public MapDataStore getDataStore() {
        return dataStore;
    }

    public Map<Integer, byte[]> getMapArtData() {
        return mapArtData;
    }

    /**
     * 关闭管理器（异步调度器由 Paper 管理，无需手动 shutdown）。
     * 此处仅做资源标记。
     */
    public void shutdown() {
        // 异步执行器由 Paper AsyncScheduler 管理，无需手动 shutdown
    }

    /**
     * 地图画操作结果
     */
    public record MapArtResult(boolean success, String message) {}
}
