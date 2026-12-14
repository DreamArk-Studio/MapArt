package com.mapart.command;

import com.mapart.MapArtPlugin;
import com.mapart.manager.MapArtManager;
import com.mapart.message.MessageManager;
import com.mapart.renderer.MapArtRenderer;
import com.mapart.util.FoliaScheduler;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

public class MapArtCommand implements CommandExecutor, TabCompleter {

    private final MapArtPlugin plugin;
    private final MapArtManager manager;

    public MapArtCommand(MapArtPlugin plugin) {
        this.plugin = plugin;
        this.manager = plugin.getManager();
    }

    private MessageManager msg() {
        return plugin.getMessageManager();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String[] args) {
        if (args.length == 1 && "reload".equalsIgnoreCase(args[0])) {
            handleReload(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(msg().get("cmd.player_only"));
            return true;
        }

        if (args.length == 0) {
            player.performCommand("mapart gui");
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "gui" -> {
                String keyword = null;
                if (args.length >= 2) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 1; i < args.length; i++) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(args[i]);
                    }
                    keyword = sb.toString().trim();
                    if (keyword.isEmpty()) keyword = null;
                }
                handleGui(player, keyword);
            }
            case "search" -> {
                // /mapart search <关键词> 等价于 /mapart gui <关键词>
                if (args.length < 2) {
                    player.sendMessage(msg().get("cmd.search_usage"));
                    return true;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < args.length; i++) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(args[i]);
                }
                handleGui(player, sb.toString().trim());
            }
            case "upload" -> handleUpload(player);
            case "apply" -> handleApply(player, args);
            case "clear" -> handleClear(player);
            case "info" -> handleInfo(player);
            case "list" -> {
                String scope = "mine";
                String pageStr = null;
                String keyword = null;
                // 解析 list [scope] [page] [keyword...] 或 list [page] [keyword...]
                if (args.length >= 2) {
                    int idx = 1;
                    if (args[idx].matches("\\d+")) {
                        pageStr = args[idx++];
                    } else {
                        scope = args[idx++];
                        if (idx < args.length && args[idx].matches("\\d+")) {
                            pageStr = args[idx++];
                        }
                    }
                    if (idx < args.length) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = idx; i < args.length; i++) {
                            if (sb.length() > 0) sb.append(' ');
                            sb.append(args[i]);
                        }
                        keyword = sb.toString().trim();
                        if (keyword.isEmpty()) keyword = null;
                    }
                }
                int page = 1;
                if (pageStr != null) {
                    try { page = Integer.parseInt(pageStr); } catch (NumberFormatException ignored) { page = 1; }
                }
                handleList(player, scope, page, keyword);
            }
            case "clearall" -> handleClearAll(sender, player);
            default -> sendHelp(player);
        }

        return true;
    }

    private void handleGui(Player player) {
        handleGui(player, null);
    }

    private void handleGui(Player player, String keyword) {
        plugin.getGui().open(player, keyword);
    }

    private void handleUpload(Player player) {
        String token = plugin.getTokenManager().createToken(player.getUniqueId(), player.getName());
        String uploadUrl = plugin.getPluginConfig().getWebPublicUrl() + "/upload?token=" + token;
        FoliaScheduler.runAsync(plugin, () -> {
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(uploadUrl).openConnection();
                conn.setConnectTimeout(500);
                conn.setReadTimeout(500);
                conn.disconnect();
            } catch (Exception e) {
                FoliaScheduler.runOnPlayer(plugin, player, () -> player.sendMessage(msg().get("cmd.upload_connect_fail")));
            }
        });
        player.sendMessage(msg().get("cmd.upload_click_link"));
        var clickMsg = new net.md_5.bungee.api.chat.TextComponent(msg().get("cmd.upload_click_url"));
        clickMsg.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL, uploadUrl));
        clickMsg.setHoverEvent(new net.md_5.bungee.api.chat.HoverEvent(
                net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                new net.md_5.bungee.api.chat.hover.content.Text(msg().get("cmd.upload_hover") + uploadUrl)
        ));
        player.spigot().sendMessage(clickMsg);
        player.sendMessage(msg().get("cmd.upload_fallback"));
        player.sendMessage("§f" + uploadUrl);
        player.sendMessage(msg().get("cmd.upload_hint"));
    }

    private void handleApply(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage(msg().get("cmd.apply_usage_1"));
            player.sendMessage(msg().get("cmd.apply_usage_2"));
            player.sendMessage(msg().get("cmd.apply_usage_3"));
            player.sendMessage(msg().get("cmd.apply_usage_crop"));
            player.sendMessage(msg().get("cmd.apply_usage_4"));
            player.sendMessage(msg().get("cmd.apply_usage_5"));
            return;
        }

        MapArtRenderer.Mode mode = MapArtRenderer.Mode.SCALE;
        int cropMapsX = 0, cropMapsY = 0;
        if (args.length >= 3) {
            String modeArg = args[2].toLowerCase();
            switch (modeArg) {
                case "tile" -> mode = MapArtRenderer.Mode.TILE;
                case "scale" -> mode = MapArtRenderer.Mode.SCALE;
                case "crop" -> {
                    mode = MapArtRenderer.Mode.CROP;
                    // 格式：/mapart apply <name> crop 宽x高   或 crop 宽 高
                    if (args.length >= 4) {
                        int[] parsed = parseCropSize(args, 3);
                        if (parsed == null) {
                            player.sendMessage(msg().get("cmd.apply_crop_usage"));
                            return;
                        }
                        cropMapsX = parsed[0];
                        cropMapsY = parsed[1];
                    } else {
                        player.sendMessage(msg().get("cmd.apply_crop_usage"));
                        return;
                    }
                }
                default -> {
                    player.sendMessage(msg().get("cmd.apply_invalid_mode"));
                    return;
                }
            }
        }

        String input = args[1];
        String resolved = resolveImageName(player, input);
        if (resolved == null) {
            player.sendMessage(msg().get("cmd.apply_not_found") + input);
            player.sendMessage(msg().get("cmd.apply_upload_hint"));
            return;
        }

        player.sendMessage(msg().get("cmd.apply_processing") + resolved);

        final int fx = cropMapsX, fy = cropMapsY;
        manager.createMapArt(player, resolved, mode, fx, fy).thenAccept(result -> {
            FoliaScheduler.runOnPlayer(plugin, player, () -> {
                if (result.success()) {
                    player.sendMessage("§a" + result.message());
                } else {
                    player.sendMessage("§c" + result.message());
                }
            });
        });
    }

    private static int[] parseCropSize(String[] args, int fromIndex) {
        // 支持 crop 4x3 / crop 4X3 / crop 4 3 / crop 4*3 / crop 4,3
        StringBuilder joined = new StringBuilder();
        for (int i = fromIndex; i < args.length; i++) {
            if (joined.length() > 0) joined.append(' ');
            joined.append(args[i]);
        }
        String s = joined.toString().trim().toLowerCase()
                .replace('×', 'x').replace('*', 'x').replace(',', ' ');
        String[] parts = s.split("[x\\s]+");
        if (parts.length < 2) return null;
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            if (x <= 0 || y <= 0) return null;
            return new int[]{x, y};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void handleClear(Player player) {
        manager.clearMapArt(player);
        player.sendMessage(msg().get("cmd.clear_done"));
    }

    private void handleInfo(Player player) {
        player.sendMessage("§a" + manager.getMapArtInfo(player));
    }

    private void handleList(Player player, String scope) {
        handleList(player, scope, 1, null);
    }

    private static final int LIST_PAGE_SIZE = 15;

    private void handleList(Player player, String scope, int page) {
        handleList(player, scope, page, null);
    }

    private void handleList(Player player, String scope, int page, String keyword) {
        boolean isGlobal = "global".equalsIgnoreCase(scope) || "all".equalsIgnoreCase(scope);
        if (isGlobal && !player.hasPermission("mapart.admin")) {
            player.sendMessage(msg().get("cmd.no_permission"));
            return;
        }

        File playerDir = plugin.getPluginConfig().getPlayerImageDirectory(player);
        File globalDir = plugin.getPluginConfig().getImageDirectory();
        boolean showMine = scope.equalsIgnoreCase("mine") || scope.equalsIgnoreCase("all");
        boolean showGlobal = isGlobal;

        List<String> names = new ArrayList<>();
        if (showMine) {
            addImageFiles(playerDir, playerDir, names);
        }
        if (showGlobal) {
            addImageFiles(globalDir, globalDir, names);
        }

        // 关键字过滤（忽略大小写、命中文件名或相对路径）
        if (keyword != null && !keyword.isEmpty()) {
            String kw = keyword.toLowerCase();
            names.removeIf(n -> !n.toLowerCase().contains(kw));
        }

        if (names.isEmpty()) {
            if (keyword != null) {
                player.sendMessage(msg().get("cmd.list_search_empty", keyword));
            } else {
                player.sendMessage(msg().get("cmd.list_not_found"));
                player.sendMessage(msg().get("cmd.list_upload_hint"));
            }
            return;
        }

        int total = names.size();
        int totalPages = Math.max(1, (int) Math.ceil((double) total / LIST_PAGE_SIZE));
        int safePage = Math.max(1, Math.min(page, totalPages));
        int fromIdx = (safePage - 1) * LIST_PAGE_SIZE;
        int toIdx = Math.min(fromIdx + LIST_PAGE_SIZE, total);

        if (keyword != null) {
            player.sendMessage(msg().get("cmd.list_available_search", keyword, safePage, totalPages, LIST_PAGE_SIZE, total));
        } else {
            player.sendMessage(msg().get("cmd.list_available", safePage, totalPages, LIST_PAGE_SIZE, total));
        }
        for (int i = fromIdx; i < toIdx; i++) {
            player.sendMessage("§7- " + names.get(i));
        }
        if (totalPages > 1) {
            if (keyword != null) {
                player.sendMessage("§7使用 §e/mapart list " + scope + " <页码> " + keyword + " §7翻页");
            } else {
                player.sendMessage("§7使用 §e/mapart list " + scope + " <页码> §7翻页");
            }
        }
    }

    private void addImageFiles(File root, File dir, List<String> out) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File file : files) {
            if (file.isDirectory()) {
                addImageFiles(root, file, out);
                continue;
            }
            String lower = file.getName().toLowerCase();
            if (!(lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                  lower.endsWith(".gif") || lower.endsWith(".bmp") || lower.endsWith(".webp"))) {
                continue;
            }
            try {
                String relative = root.toPath().relativize(file.toPath()).toString();
                out.add(relative.replace("\\", "/"));
            } catch (Exception ignored) {
                out.add(file.getName());
            }
        }
    }

    private String resolveImageName(Player player, String input) {
        if (input == null || input.isBlank()) return null;
        String normalized = input.replace("\\", "/");

        if (normalized.contains("/")) {
            File direct = plugin.getPluginConfig().getImageFile(normalized);
            if (isFileAccessible(direct)) {
                return normalized;
            }
            return null;
        }

        File playerFile = new File(plugin.getPluginConfig().getPlayerImageDirectory(player), normalized);
        if (isFileAccessible(playerFile)) {
            return player.getUniqueId() + "/" + normalized;
        }

        File imagesRoot = plugin.getPluginConfig().getImageDirectory();
        File[] dirs = imagesRoot.listFiles(File::isDirectory);
        if (dirs != null) {
            for (File dir : dirs) {
                File candidate = new File(dir, normalized);
                if (isFileAccessible(candidate)) {
                    return dir.getName() + "/" + normalized;
                }
            }
        }

        File globalFile = new File(imagesRoot, normalized);
        if (isFileAccessible(globalFile)) {
            return normalized;
        }

        return null;
    }

    private boolean isFileAccessible(File file) {
        if (file.exists()) return true;
        try {
            return java.nio.file.Files.isReadable(file.toPath());
        } catch (Exception e) {
            return false;
        }
    }

    private void handleReload(CommandSender sender) {
        if (!sender.hasPermission("mapart.admin")) {
            sender.sendMessage(msg().get("cmd.no_permission"));
            return;
        }
        try {
            if (plugin.reloadMapArtConfig()) {
                sender.sendMessage(msg().get("cmd.reload_done"));
            } else {
                sender.sendMessage(msg().get("cmd.reload_fail")
                        + msg().get("cmd.reload_upload_error"));
            }
        } catch (Exception e) {
            sender.sendMessage(msg().get("cmd.reload_fail") + e.getMessage());
        }
    }

    private void handleClearAll(CommandSender sender, Player senderAsPlayer) {
        if (!sender.hasPermission("mapart.admin")) {
            sender.sendMessage(msg().get("cmd.no_permission"));
            return;
        }
        if (senderAsPlayer != null) {
            manager.clearMapArt(senderAsPlayer);
            senderAsPlayer.sendMessage(msg().get("cmd.clearall_done_self"));
        }
    }

    private void sendHelp(Player player) {
        player.sendMessage(msg().get("cmd.help_title"));
        player.sendMessage(msg().get("cmd.help_gui"));
        player.sendMessage(msg().get("cmd.help_gui2"));
        player.sendMessage(msg().get("cmd.help_search"));
        player.sendMessage(msg().get("cmd.help_upload"));
        player.sendMessage(msg().get("cmd.help_apply"));
        player.sendMessage(msg().get("cmd.help_clear"));
        player.sendMessage(msg().get("cmd.help_info"));
        player.sendMessage(msg().get("cmd.help_list"));
        if (player.hasPermission("mapart.admin")) {
            player.sendMessage(msg().get("cmd.help_reload"));
            player.sendMessage(msg().get("cmd.help_clearall"));
        }
    }

    @Nullable
    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String[] args) {
        if (!(sender instanceof Player player)) {
            return null;
        }

        if (args.length == 1) {
            List<String> subCommands = new ArrayList<>(Arrays.asList("gui", "upload", "apply", "clear", "info", "list", "search"));
            if (player.hasPermission("mapart.admin")) {
                subCommands.add("reload");
                subCommands.add("clearall");
            }
            return subCommands.stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase()))
                    .collect(Collectors.toList());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("list")) {
            List<String> listArgs = new ArrayList<>(Arrays.asList("mine", "all"));
            if (player.hasPermission("mapart.admin")) listArgs.add("global");
            return listArgs.stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(Collectors.toList());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("apply")) {
            File imageDir = plugin.getPluginConfig().getPlayerImageDirectory(player.getUniqueId());
            if (imageDir.exists() && imageDir.listFiles() != null) {
                return Arrays.stream(imageDir.listFiles())
                        .filter(File::isFile)
                        .map(File::getName)
                        .filter(name -> name.toLowerCase().startsWith(args[1].toLowerCase()))
                        .collect(Collectors.toList());
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("apply")) {
            return Arrays.asList("scale", "tile", "crop").stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase()))
                    .collect(Collectors.toList());
        } else if (args.length == 4 && args[0].equalsIgnoreCase("apply")
                && args[2].equalsIgnoreCase("crop")) {
            // 提供常见尺寸示例：2x2 3x2 4x3 5x4 8x6 16x10
            return Arrays.asList("2x2", "3x2", "3x3", "4x3", "5x4", "6x4", "8x6", "10x8", "16x10");
        }

        return new ArrayList<>();
    }

    public MapArtManager getManager() {
        return manager;
    }
}