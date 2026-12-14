package com.mapart.listener;

import com.mapart.MapArtPlugin;
import com.mapart.renderer.MapArtMapRenderer;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.MapInitializeEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapView;

/** Restores the renderer for existing MapArt maps without changing ordinary maps. */
public class MapRenderListener implements Listener {

    private final MapArtPlugin plugin;

    public MapRenderListener(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        restoreFrames(event.getEntities());
    }

    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        // The first spawn chunks can already have entities before our listeners are registered.
        // Only take a snapshot here; inspect entities on the region that owns each chunk.
        for (World world : plugin.getServer().getWorlds()) {
            for (Chunk loaded : world.getLoadedChunks()) {
                int x = loaded.getX();
                int z = loaded.getZ();
                plugin.getServer().getRegionScheduler().run(plugin, world, x, z, task -> {
                    if (!world.isChunkLoaded(x, z)) return;
                    Chunk chunk = world.getChunkAt(x, z);
                    if (chunk.isEntitiesLoaded()) restoreFrames(java.util.Arrays.asList(chunk.getEntities()));
                });
            }
        }
    }

    @EventHandler
    public void onMapInitialize(MapInitializeEvent event) {
        restoreRenderer(event.getMap());
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        scanInventory(event.getPlayer().getInventory());
    }

    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player) scanInventory(event.getInventory());
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        attachRenderer(event.getCurrentItem());
        attachRenderer(event.getCursor());
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        event.getNewItems().values().forEach(this::attachRenderer);
    }

    private void restoreFrames(Iterable<? extends Entity> entities) {
        for (Entity entity : entities) {
            if (!(entity instanceof ItemFrame frame)) continue;
            // Wait until the frame can be inspected on its owning region.
            frame.getScheduler().run(plugin, task -> {
                if (frame.isValid()) attachRenderer(frame.getItem());
            }, null);
        }
    }

    private void scanInventory(Inventory inventory) {
        for (ItemStack item : inventory.getContents()) attachRenderer(item);
    }

    private void attachRenderer(ItemStack item) {
        if (item == null || item.getType() != Material.FILLED_MAP) return;
        if (!(item.getItemMeta() instanceof MapMeta meta) || !meta.hasMapView()) return;
        restoreRenderer(meta.getMapView());
    }

    private void restoreRenderer(MapView mapView) {
        if (mapView == null) return;
        var store = plugin.getManager().getDataStore();
        int mapId = mapView.getId();
        if (!store.hasData(mapId)) return;

        // The same map ID can be in several frames and inventories across Folia regions.
        synchronized (mapView) {
            var renderers = mapView.getRenderers();
            if (renderers.stream().anyMatch(r -> r instanceof MapArtMapRenderer)) return;
            byte[] data = store.loadMapData(mapId);
            if (data == null) return;
            int size = (int) Math.sqrt(data.length);
            if (size < 1 || size > 128 || size * size != data.length) return;

            mapView.setScale(MapView.Scale.CLOSEST);
            mapView.setTrackingPosition(false);
            mapView.setUnlimitedTracking(false);
            renderers.forEach(mapView::removeRenderer);
            mapView.addRenderer(new MapArtMapRenderer(data, size));
        }
    }
}
