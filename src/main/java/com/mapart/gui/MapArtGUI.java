package com.mapart.gui;

import com.mapart.MapArtPlugin;
import com.mapart.message.MessageManager;
import com.mapart.renderer.MapArtRenderer;
import com.mapart.util.FoliaScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;

public class MapArtGUI implements Listener {

    private static final int GUI_SIZE = 54;
    private static final int CONFIRM_SIZE = 27;
    private static final String CONFIRM_TITLE_PREFIX = "MapArt_Confirm:";

    private record ConfirmState(String imageName, MapArtRenderer.Mode selected,
                                Integer cropMapsX, Integer cropMapsY) {
        ConfirmState(String name, MapArtRenderer.Mode s) {
            this(name, s, null, null);
        }
    }

    /** 等待玩家在聊天栏输入裁剪尺寸：UUID → imageName */
    private final Map<UUID, String> awaitingCropInput = new java.util.concurrent.ConcurrentHashMap<>();

    private final MapArtPlugin plugin;
    private final Map<UUID, Integer> playerPages = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> filterKeyword = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Map<Integer, String>> playerSlotPaths = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, ConfirmState> confirmStates = new java.util.concurrent.ConcurrentHashMap<>();
    /** 标记：代码正在重新打开 confirm GUI，此时 onClose 不应清除 confirmStates */
    private final Set<UUID> reopening = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public MapArtGUI(MapArtPlugin plugin) {
        this.plugin = plugin;
    }

    private MessageManager msg() {
        return plugin.getMessageManager();
    }

    private String getGuiTitle() {
        return msg().get("gui.title");
    }

    public void open(Player player) {
        open(player, null);
    }

    public void open(Player player, String keyword) {
        UUID uuid = player.getUniqueId();
        if (keyword == null || keyword.isBlank()) {
            filterKeyword.remove(uuid);
        } else {
            filterKeyword.put(uuid, keyword);
        }
        playerPages.put(uuid, 0);
        openPage(player, 0);
    }

    private void openPage(Player player, int page) {
        UUID uuid = player.getUniqueId();
        File imagesRoot = plugin.getPluginConfig().getImageDirectory();
        File playerDir = plugin.getPluginConfig().getPlayerImageDirectory(player.getUniqueId());
        List<ImageEntry> entries = new ArrayList<>();
        collectImageFiles(imagesRoot, playerDir, entries);

        // 关键字过滤（忽略大小写、命中相对路径或文件名）
        String kw = filterKeyword.get(uuid);
        if (kw != null && !kw.isBlank()) {
            String lower = kw.toLowerCase();
            entries.removeIf(e -> !e.relativePath.toLowerCase().contains(lower)
                    && !e.file.getName().toLowerCase().contains(lower));
        }

        entries.sort(Comparator.comparingLong(e -> e.file.lastModified()));

        int itemsPerPage = 28;
        int totalPages = Math.max(1, (int) Math.ceil((double) entries.size() / itemsPerPage));
        int safePage = Math.max(0, Math.min(page, totalPages - 1));
        playerPages.put(uuid, safePage);

        Inventory inv = Bukkit.createInventory(null, GUI_SIZE, getGuiTitle() + " §7- " + (safePage + 1) + "/" + totalPages);

        int startIndex = safePage * itemsPerPage;
        int endIndex = Math.min(startIndex + itemsPerPage, entries.size());

        Map<Integer, String> slotMap = new HashMap<>();

        for (int i = startIndex, slot = 0; i < endIndex; i++, slot++) {
            ImageEntry entry = entries.get(i);
            ItemStack item = new ItemStack(Material.ITEM_FRAME);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName("§e" + entry.file.getName());
            List<String> lore = new ArrayList<>();
            lore.add(msg().get("gui.click_to_use"));
            lore.add(msg().get("gui.size") + formatFileSize(entry.file.length()));
            meta.setLore(lore);
            item.setItemMeta(meta);
            inv.setItem(slot, item);
            slotMap.put(slot, entry.relativePath);
        }

        playerSlotPaths.put(uuid, slotMap);

        // 顶部中心 slot 4：过滤器信息（或清除按钮）
        if (kw != null && !kw.isBlank()) {
            inv.setItem(4, buildItem(Material.HOPPER,
                    msg().get("gui.filter_title") + kw,
                    msg().get("gui.filter_count") + entries.size(),
                    msg().get("gui.filter_clear_lore")));
        } else {
            inv.setItem(4, buildItem(Material.COMPASS,
                    msg().get("gui.search_title"),
                    msg().get("gui.search_lore_1"),
                    msg().get("gui.search_lore_2")));
        }

        if (safePage > 0) {
            inv.setItem(45, buildItem(Material.BOOKSHELF, msg().get("gui.first_page")));
            inv.setItem(48, buildItem(Material.ARROW, msg().get("gui.prev_page")));
        }
        if (safePage < totalPages - 1) {
            inv.setItem(50, buildItem(Material.ARROW, msg().get("gui.next_page")));
            inv.setItem(53, buildItem(Material.BOOK, msg().get("gui.last_page")));
        }

        inv.setItem(49, buildItem(Material.LIME_WOOL, msg().get("gui.upload_btn"), msg().get("gui.upload_lore1"), msg().get("gui.upload_lore2")));
        String totalInfo = (kw == null || kw.isBlank())
                ? (msg().get("gui.total_images") + entries.size() + msg().get("gui.total_images_suffix"))
                : (msg().get("gui.total_images") + entries.size() + msg().get("gui.total_images_suffix")
                        + " §8(" + msg().get("gui.filter_title") + kw + "§8)");
        inv.setItem(52, buildItem(Material.PAPER, msg().get("gui.page_info") + (safePage + 1) + "/" + totalPages,
                totalInfo,
                msg().get("gui.per_page") + itemsPerPage + msg().get("gui.per_page_suffix")));

        player.openInventory(inv);
    }

    private void collectImageFiles(File root, File dir, List<ImageEntry> out) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                collectImageFiles(root, file, out);
                continue;
            }
            String lower = file.getName().toLowerCase();
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".gif") || lower.endsWith(".bmp") || lower.endsWith(".webp")) {
                String relative = root.toPath().relativize(file.toPath()).toString().replace("\\", "/");
                out.add(new ImageEntry(file, relative));
            }
        }
    }

    /** 打开二级 GUI：模式选择（SCALE / TILE / CROP）+ 确认 / 取消 */
    private void openConfirm(Player player, String imageName) {
        openConfirm(player, imageName, null, null, null);
    }

    private void openConfirm(Player player, String imageName, MapArtRenderer.Mode selected) {
        openConfirm(player, imageName, selected, null, null);
    }

    private void openConfirm(Player player, String imageName, MapArtRenderer.Mode selected,
                             Integer cropMapsX, Integer cropMapsY) {
        UUID uuid = player.getUniqueId();
        reopening.add(uuid);
        confirmStates.put(uuid, new ConfirmState(imageName, selected, cropMapsX, cropMapsY));

        String displayName = new File(imageName).getName();
        Inventory inv = Bukkit.createInventory(null, CONFIRM_SIZE,
                CONFIRM_TITLE_PREFIX + displayName);

        // 读取图片信息并计算切分网格
        List<String> infoLore = new ArrayList<>();
        infoLore.add(msg().get("gui.info_lore_name", displayName));
        File imgFile = plugin.getPluginConfig().getImageFile(imageName);
        int tileMapsX = 0, tileMapsY = 0;
        try {
            BufferedImage bi = ImageIO.read(imgFile);
            if (bi != null) {
                infoLore.add(msg().get("gui.info_lore_size", bi.getWidth(), bi.getHeight()));
                int mapSize = plugin.getPluginConfig().getMapSize();
                tileMapsX = (int) Math.ceil((double) bi.getWidth() / mapSize);
                tileMapsY = (int) Math.ceil((double) bi.getHeight() / mapSize);
                infoLore.add(msg().get("gui.info_lore_tile_count", tileMapsX * tileMapsY, tileMapsX, tileMapsY));
            }
        } catch (Exception ignored) {}
        if (imgFile != null && imgFile.exists()) {
            infoLore.add(msg().get("gui.info_lore_file_size", formatFileSize(imgFile.length())));
        }
        if (selected != null) {
            infoLore.add("");
            String modeName;
            switch (selected) {
                case CROP:
                    modeName = msg().get("gui.mode_crop_name");
                    break;
                case TILE:
                    modeName = msg().get("gui.mode_tile_name");
                    break;
                default:
                    modeName = msg().get("gui.mode_scale_name");
                    break;
            }
            infoLore.add(msg().get("gui.info_lore_selected_mode", modeName));
            if (selected == MapArtRenderer.Mode.CROP && cropMapsX != null && cropMapsY != null) {
                infoLore.add(msg().get("gui.mode_crop_grid_selected", cropMapsX, cropMapsY, cropMapsX * cropMapsY));
            } else if (selected == MapArtRenderer.Mode.CROP) {
                infoLore.add(msg().get("gui.mode_crop_pending"));
            }
        }
        inv.setItem(4, buildItem(Material.PAPER,
                msg().get("gui.info_title", displayName),
                infoLore.toArray(new String[0])));

        // SCALE 模式按钮（第一行中间 → slot 10）
        ItemStack scaleButton;
        if (selected == MapArtRenderer.Mode.SCALE) {
            scaleButton = buildItem(Material.LIME_CONCRETE,
                    "§l§a✔ " + msg().get("gui.mode_scale_name"),
                    msg().get("gui.mode_scale_lore_1"),
                    msg().get("gui.mode_scale_lore_2"));
        } else {
            scaleButton = buildItem(Material.CYAN_STAINED_GLASS_PANE,
                    msg().get("gui.mode_scale_name"),
                    msg().get("gui.mode_scale_lore_1"),
                    msg().get("gui.mode_scale_lore_2"));
        }
        inv.setItem(10, scaleButton);

        // TILE 模式按钮（slot 13）
        ItemStack tileButton;
        String[] tileLores;
        if (tileMapsX > 0 && tileMapsY > 0) {
            tileLores = new String[]{
                    msg().get("gui.mode_tile_lore_1"),
                    msg().get("gui.mode_tile_lore_2"),
                    msg().get("gui.mode_tile_grid", tileMapsX, tileMapsY, tileMapsX * tileMapsY)
            };
        } else {
            tileLores = new String[]{
                    msg().get("gui.mode_tile_lore_1"),
                    msg().get("gui.mode_tile_lore_2")
            };
        }
        if (selected == MapArtRenderer.Mode.TILE) {
            tileButton = buildItem(Material.LIME_CONCRETE,
                    "§l§a✔ " + msg().get("gui.mode_tile_name"),
                    tileLores);
        } else {
            tileButton = buildItem(Material.CYAN_STAINED_GLASS_PANE,
                    msg().get("gui.mode_tile_name"),
                    tileLores);
        }
        inv.setItem(13, tileButton);

        // CROP 模式按钮（slot 16）
        ItemStack cropButton;
        String[] cropLores;
        if (cropMapsX != null && cropMapsY != null) {
            cropLores = new String[]{
                    msg().get("gui.mode_crop_lore_1"),
                    msg().get("gui.mode_crop_lore_2"),
                    msg().get("gui.mode_crop_lore_3"),
                    msg().get("gui.mode_crop_grid_selected", cropMapsX, cropMapsY, cropMapsX * cropMapsY)
            };
        } else {
            cropLores = new String[]{
                    msg().get("gui.mode_crop_lore_1"),
                    msg().get("gui.mode_crop_lore_2"),
                    msg().get("gui.mode_crop_lore_3")
            };
        }
        if (selected == MapArtRenderer.Mode.CROP) {
            cropButton = buildItem(Material.LIME_CONCRETE,
                    "§l§a✔ " + msg().get("gui.mode_crop_name"),
                    cropLores);
        } else {
            cropButton = buildItem(Material.PURPLE_STAINED_GLASS_PANE,
                    msg().get("gui.mode_crop_name"),
                    cropLores);
        }
        inv.setItem(16, cropButton);

        // 取消（左） / 确认（右）
        inv.setItem(18, buildItem(Material.RED_WOOL,
                msg().get("gui.cancel_name"),
                msg().get("gui.cancel_lore")));
        inv.setItem(22, buildItem(Material.LIME_WOOL,
                msg().get("gui.confirm_name"),
                msg().get("gui.confirm_lore")));

        player.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        if (title.startsWith(CONFIRM_TITLE_PREFIX)) {
            event.setCancelled(true);
            handleConfirmClick(event, player);
            return;
        }
        if (!title.startsWith(getGuiTitle())) return;
        event.setCancelled(true);
        handleListClick(event, player);
    }

    private void handleListClick(InventoryClickEvent event, Player player) {
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;
        ItemMeta meta = clicked.getItemMeta();
        if (meta == null) return;

        int slot = event.getRawSlot();
        int page = playerPages.getOrDefault(player.getUniqueId(), 0);

        if (slot == 45 && clicked.getType() == Material.BOOKSHELF) {
            openPage(player, 0);
            return;
        }
        if (slot == 48 && clicked.getType() == Material.ARROW) {
            openPage(player, page - 1);
            return;
        }
        if (slot == 50 && clicked.getType() == Material.ARROW) {
            openPage(player, page + 1);
            return;
        }
        if (slot == 53 && clicked.getType() == Material.BOOK) {
            openPage(player, Integer.MAX_VALUE);
            return;
        }
        if (slot == 49 && clicked.getType() == Material.LIME_WOOL) {
            player.closeInventory();
            FoliaScheduler.runOnPlayer(plugin, player, () -> player.performCommand("mapart upload"));
            return;
        }
        // 点击 slot 4：清除过滤器（若当前有过滤器）
        if (slot == 4) {
            String kw = filterKeyword.get(player.getUniqueId());
            if (kw != null && !kw.isBlank()) {
                filterKeyword.remove(player.getUniqueId());
                openPage(player, 0);
            } else {
                player.closeInventory();
                player.sendMessage(msg().get("gui.search_hint_cmd"));
            }
            return;
        }

        if (slot >= 0 && slot < 45 && meta.getDisplayName().startsWith("§e")) {
            Map<Integer, String> slotMap = playerSlotPaths.get(player.getUniqueId());
            String relativePath = slotMap != null ? slotMap.get(slot) : null;
            if (relativePath == null) {
                player.sendMessage(msg().get("gui.path_error"));
                return;
            }
            // 不再直接生成，打开二级确认 GUI
            openConfirm(player, relativePath);
        }
    }

    private void handleConfirmClick(InventoryClickEvent event, Player player) {
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;
        ConfirmState state = confirmStates.get(player.getUniqueId());
        if (state == null) return;

        int slot = event.getRawSlot();
        if (slot == 10) {
            openConfirm(player, state.imageName(), MapArtRenderer.Mode.SCALE,
                    state.cropMapsX(), state.cropMapsY());
            return;
        }
        if (slot == 13) {
            openConfirm(player, state.imageName(), MapArtRenderer.Mode.TILE,
                    state.cropMapsX(), state.cropMapsY());
            return;
        }
        if (slot == 16) {
            // 点击 CROP 按钮：选中 CROP 模式并提示玩家在聊天栏输入尺寸
            if (state.cropMapsX() != null && state.cropMapsY() != null) {
                // 已经输入过尺寸，直接选中高亮即可
                openConfirm(player, state.imageName(), MapArtRenderer.Mode.CROP,
                        state.cropMapsX(), state.cropMapsY());
                return;
            }
            // 关闭 GUI，进入聊天栏输入尺寸
            UUID uuid = player.getUniqueId();
            awaitingCropInput.put(uuid, state.imageName());
            // 保留 confirmStates（但 CROP 还没设置）——重新打开 GUI 时会自动选中 CROP 高亮
            confirmStates.put(uuid, new ConfirmState(state.imageName(),
                    MapArtRenderer.Mode.CROP, null, null));
            player.closeInventory();
            int maxAxis = plugin.getPluginConfig().getMaxCropMapsPerAxis();
            int maxTotal = plugin.getPluginConfig().getMaxCropTotalMaps();
            player.sendMessage(msg().get("gui.crop_input_prompt", maxAxis, maxTotal));
            player.sendMessage(msg().get("gui.crop_input_format"));
            player.sendMessage(msg().get("gui.crop_input_cancel"));
            return;
        }
        if (slot == 18) {
            int page = playerPages.getOrDefault(player.getUniqueId(), 0);
            confirmStates.remove(player.getUniqueId());
            openPage(player, page);
            return;
        }
        if (slot == 22) {
            if (state.selected() == null) {
                player.sendMessage("§c请先选择生成模式（缩放 / 切分 / 裁剪）");
                return;
            }
            if (state.selected() == MapArtRenderer.Mode.CROP
                    && (state.cropMapsX() == null || state.cropMapsY() == null)) {
                player.sendMessage(msg().get("gui.crop_pending_hint"));
                return;
            }
            player.closeInventory();
            confirmStates.remove(player.getUniqueId());
            final String imageName = state.imageName();
            final MapArtRenderer.Mode mode = state.selected();
            final Integer cx = state.cropMapsX();
            final Integer cy = state.cropMapsY();
            player.sendMessage(msg().get("gui.creating") + imageName);
            plugin.getManager().createMapArt(player, imageName, mode,
                    cx == null ? 0 : cx, cy == null ? 0 : cy).thenAccept(result -> {
                FoliaScheduler.runOnPlayer(plugin, player, () -> {
                    if (result.success()) {
                        player.sendMessage("§a" + result.message());
                    } else {
                        player.sendMessage("§c" + result.message());
                    }
                });
            });
        }
    }

    /**
     * 监听聊天栏：当玩家被要求输入 CROP 尺寸时，解析宽×高。
     * 支持格式："4 3" / "4x3" / "4*3" / "4,3"（宽在前，高在后，单位：地图张数）
     */
    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String expected = awaitingCropInput.get(uuid);
        if (expected == null) return;

        String msg = event.getMessage().trim();
        if (msg.equalsIgnoreCase("cancel") || msg.equalsIgnoreCase("取消")) {
            awaitingCropInput.remove(uuid);
            FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(msg().get("gui.crop_input_cancelled")));
            event.setCancelled(true);
            // 把 GUI 再打开回来，方便重新选
            FoliaScheduler.runOnPlayer(plugin, player, () -> {
                ConfirmState old = confirmStates.get(uuid);
                openConfirm(player, expected,
                        old != null ? old.selected() : null,
                        old != null ? old.cropMapsX() : null,
                        old != null ? old.cropMapsY() : null);
            });
            return;
        }

        int[] parsed = parseCropSize(msg);
        if (parsed == null) {
            FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(msg().get("gui.crop_input_invalid")));
            event.setCancelled(true);
            return;
        }
        int mapsX = parsed[0], mapsY = parsed[1];
        int maxAxis = plugin.getPluginConfig().getMaxCropMapsPerAxis();
        int maxTotal = plugin.getPluginConfig().getMaxCropTotalMaps();
        if (mapsX > maxAxis || mapsY > maxAxis) {
            FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(String.format(msg().get("mgr.crop_too_large"), maxAxis, maxAxis)));
            event.setCancelled(true);
            return;
        }
        if (mapsX * mapsY > maxTotal) {
            FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(String.format(msg().get("mgr.crop_total_too_large"), maxTotal)));
            event.setCancelled(true);
            return;
        }

        // 合法尺寸，消费输入并重新打开 GUI 选中 CROP
        awaitingCropInput.remove(uuid);
        FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(msg().get("gui.crop_input_accepted", mapsX, mapsY)));
        event.setCancelled(true);
        ConfirmState old = confirmStates.get(uuid);
        FoliaScheduler.runOnPlayer(plugin, player, () ->
                openConfirm(player, expected, MapArtRenderer.Mode.CROP, mapsX, mapsY));
    }

    /**
     * 解析裁剪尺寸。支持 "4 3" / "4x3" / "4X3" / "4*3" / "4,3" / "4x 3"。
     * 返回 [mapsX, mapsY]，失败返回 null。
     */
    private static int[] parseCropSize(String input) {
        if (input == null) return null;
        String[] parts = input.trim().toLowerCase(Locale.ROOT)
                .replace('×', 'x').replace('*', 'x').replace(',', ' ')
                .split("[x\\s]+");
        if (parts.length < 2) return null;
        int[] out = new int[2];
        try {
            out[0] = Integer.parseInt(parts[0].trim());
            out[1] = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            return null;
        }
        if (out[0] <= 0 || out[1] <= 0) return null;
        return out;
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        String title = event.getView().getTitle();
        if (title.startsWith(getGuiTitle())) {
            playerPages.remove(uuid);
            playerSlotPaths.remove(uuid);
        }
        if (title.startsWith(CONFIRM_TITLE_PREFIX)) {
            // 如果是代码触发的重开（切换模式），跳过清除
            if (reopening.remove(uuid)) {
                return;
            }
            // 用户主动关闭（ESC等），清除状态
            confirmStates.remove(uuid);
        }
    }

    private ItemStack buildItem(Material material, String name, String... loreLines) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (loreLines.length > 0) {
            meta.setLore(Arrays.asList(loreLines));
        }
        item.setItemMeta(meta);
        return item;
    }

    private String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
    }

    private static class ImageEntry {
        final File file;
        final String relativePath;

        ImageEntry(File file, String relativePath) {
            this.file = file;
            this.relativePath = relativePath;
        }
    }
}