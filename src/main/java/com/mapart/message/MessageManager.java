package com.mapart.message;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 外置消息管理器：从 plugins/MapArt/lang/messages_<locale>.yml 读取。
 * <p>
 * 规则：
 * - 默认语言文件：lang/messages_zh_cn.yml 与 lang/messages_en_us.yml
 * - 用户配置 language: zh_cn / en_us / ...；未匹配的语言或 key 缺失时 fallback 到 zh_cn
 * - 首次启动会将两种默认语言从 jar 释放到插件目录，方便用户修改
 * - /mapart reload 会重新创建 MessageManager 并重载
 * - 若外部文件加载失败，使用内置硬编码消息作为后备，确保功能正常
 * </p>
 */
public class MessageManager {

    private static final String FALLBACK_LOCALE = "zh_cn";
    private static final String[] KNOWN_LOCALES = {"zh_cn", "en_us"};

    private final Plugin plugin;
    private final Map<String, String> messages = new HashMap<>();
    private final String language;

    public MessageManager(String language) {
        this(null, language);
    }

    public MessageManager(Plugin plugin, String language) {
        this.plugin = plugin;
        String clean = (language == null ? FALLBACK_LOCALE : language)
                .trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (clean.startsWith("zh"))       clean = "zh_cn";
        else if (clean.startsWith("en"))  clean = "en_us";
        this.language = clean;
        loadMessages();
    }

    private void loadMessages() {
        // 先加载硬编码后备消息（确保即使文件加载失败也有消息显示）
        loadHardcodedMessages();

        if (plugin != null) {
            for (String known : KNOWN_LOCALES) {
                String resource = "lang/messages_" + known + ".yml";
                try {
                    File localFile = resolveFile(known);
                    if (localFile != null && !localFile.exists()) plugin.saveResource(resource, false);
                } catch (IllegalArgumentException e) {
                    plugin.getLogger().warning("[MapArt] Cannot find language resource: " + resource + " (using built-in defaults)");
                }
            }
        }

        // 1. 先加载 fallback 作为基础
        loadBundledLanguage(FALLBACK_LOCALE);
        File fallbackFile = resolveFile(FALLBACK_LOCALE);
        if (fallbackFile != null && fallbackFile.exists()) {
            int loaded = loadFile(fallbackFile, true);
            if (plugin != null) {
                plugin.getLogger().info("[MapArt] Loaded " + loaded + " messages from " + fallbackFile.getName());
            }
        } else {
            if (plugin != null) {
                plugin.getLogger().warning("[MapArt] Fallback language file not found: " + (fallbackFile != null ? fallbackFile.getPath() : "null"));
            }
        }

        // 2. 用户选择的语言覆盖基础
        if (!language.equals(FALLBACK_LOCALE)) {
            loadBundledLanguage(language);
            File userFile = resolveFile(language);
            if (userFile != null && userFile.exists()) {
                int loaded = loadFile(userFile, true);
                if (plugin != null) {
                    plugin.getLogger().info("[MapArt] Loaded " + loaded + " messages from " + userFile.getName());
                }
            } else if (plugin != null) {
                plugin.getLogger().warning("[MapArt] User language file not found: " + language + " (using fallback)");
            }
        }
    }

    private void loadBundledLanguage(String locale) {
        if (plugin == null) return;
        try (var resource = plugin.getResource("lang/messages_" + locale + ".yml")) {
            if (resource == null) return;
            try (var reader = new java.io.InputStreamReader(resource, java.nio.charset.StandardCharsets.UTF_8)) {
                var cfg = YamlConfiguration.loadConfiguration(reader);
                for (Map.Entry<String, Object> e : flatten(cfg).entrySet()) {
                    if (e.getValue() instanceof String value) messages.put(e.getKey(), value);
                }
            }
        } catch (java.io.IOException e) {
            plugin.getLogger().warning("[MapArt] Could not read bundled language " + locale + ": " + e.getMessage());
        }
    }

    private File resolveFile(String locale) {
        if (plugin == null) return null;
        File langDir = new File(plugin.getDataFolder(), "lang");
        if (!langDir.exists()) {
            langDir.mkdirs();
        }
        return new File(langDir, "messages_" + locale + ".yml");
    }

    private int loadFile(File file, boolean overwrite) {
        int count = 0;
        try {
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(file);
            Map<String, Object> flat = flatten(cfg);
            for (Map.Entry<String, Object> e : flat.entrySet()) {
                if (!(e.getValue() instanceof String s)) continue;
                if (overwrite || !messages.containsKey(e.getKey())) {
                    messages.put(e.getKey(), s);
                    count++;
                }
            }
        } catch (Exception e) {
            if (plugin != null) {
                plugin.getLogger().warning("[MapArt] Failed to load messages file " + file.getName() + ": " + e.getMessage());
            }
        }
        return count;
    }

    private static Map<String, Object> flatten(ConfigurationSection root) {
        Map<String, Object> result = new HashMap<>();
        for (String key : root.getKeys(true)) {
            Object val = root.get(key);
            if (val instanceof ConfigurationSection) continue;
            result.put(key, val);
        }
        return result;
    }

    public String get(String key) {
        String val = messages.get(key);
        return val != null ? val : key;
    }

    public String get(String key, Object... args) {
        String tpl = get(key);
        try {
            return String.format(tpl, args);
        } catch (Exception e) {
            return tpl;
        }
    }

    public String getLanguage() {
        return language;
    }

    /**
     * 硬编码后备消息（中文）。确保即使外部 YAML 文件加载失败也能正常显示。
     */
    private void loadHardcodedMessages() {
        Map<String, String> cn = new HashMap<>();
        // cmd
        cn.put("cmd.player_only", "§c该命令只能由玩家执行！");
        cn.put("cmd.no_permission", "§c你没有权限执行此命令。");
        cn.put("cmd.upload_connect_fail", "§c⚠ 无法连接到上传服务器，请检查端口和防火墙是否放行");
        cn.put("cmd.upload_click_link", "§a点击链接上传图片（有效期5分钟）：");
        cn.put("cmd.upload_click_url", "§6§n点击打开上传页面");
        cn.put("cmd.upload_hover", "点击打开上传链接\n");
        cn.put("cmd.upload_fallback", "§7如果链接不可点击，请复制下方网址到浏览器打开：");
        cn.put("cmd.upload_hint", "§7提示：上传成功后使用 §e/mapart gui §7查看并使用图片");
        cn.put("cmd.apply_usage_1", "§c用法: /mapart apply <图片文件名> [scale|tile|crop 宽x高]");
        cn.put("cmd.apply_usage_2", "§c  scale     - 缩放到单张地图（默认）");
        cn.put("cmd.apply_usage_3", "§c  tile      - 切分为多张地图");
        cn.put("cmd.apply_usage_crop", "§c  crop WxH  - 裁剪为 W×H 张地图的固定画布（例如 crop 4x3）");
        cn.put("cmd.apply_usage_4", "§c示例: /mapart apply myimage.png");
        cn.put("cmd.apply_usage_5", "§c示例: /mapart apply myimage.png tile");
        cn.put("cmd.apply_crop_usage", "§c裁剪模式需要提供尺寸，格式：/mapart apply <图片> crop 宽x高   例如 crop 4x3");
        cn.put("cmd.apply_invalid_mode", "§c无效模式，可用: scale, tile, crop WxH");
        cn.put("cmd.apply_not_found", "§c图片文件不存在: ");
        cn.put("cmd.apply_upload_hint", "§7请先通过 §e/mapart upload §7上传图片");
        cn.put("cmd.apply_processing", "§a正在处理图片: ");
        cn.put("cmd.clear_done", "§a已清除所有地图画！");
        cn.put("cmd.clearall_done_self", "§a已清空你背包中的地图画");
        cn.put("cmd.list_not_found", "§c没有找到可用的图片！");
        cn.put("cmd.list_upload_hint", "§7请先通过 §e/mapart upload §7上传图片");
        cn.put("cmd.list_available", "§a可用的图片文件（第 %d / %d 页，每页 %d 张，共 %d 张）:");
        cn.put("cmd.list_page_invalid", "§c无效页码，范围 1 - %d");
        cn.put("cmd.help_title", "§6§l=== MapArt 帮助 ===");
        cn.put("cmd.help_gui", "§e/mapart §7- 打开图形界面");
        cn.put("cmd.help_gui2", "§e/mapart gui §7- 打开图形界面");
        cn.put("cmd.help_upload", "§e/mapart upload §7- 获取网页上传链接");
        cn.put("cmd.help_apply", "§e/mapart apply <图片> [scale|tile|crop WxH] §7- 将图片转换为地图画");
        cn.put("cmd.help_clear", "§e/mapart clear §7- 清除所有地图画");
        cn.put("cmd.help_info", "§e/mapart info §7- 查看地图画信息");
        cn.put("cmd.help_list", "§e/mapart list [mine|global|all] [page] §7- 列出可用的图片");
        cn.put("cmd.help_reload", "§e/mapart reload §7- 重载配置和语言文件（需 mapart.admin）");
        cn.put("cmd.help_clearall", "§e/mapart clearall §7- 清空自己的地图画（需 mapart.admin）");
        cn.put("cmd.reload_done", "§aMapArt 配置、语言、Web 服务器已重载完成。");
        cn.put("cmd.reload_fail", "§cMapArt 重载失败：");
        cn.put("cmd.rate_limit_cooldown", "§c请稍等 %d 秒后再上传。");
        cn.put("cmd.rate_limit_per_hour", "§c每小时最多生成 %d 张地图画，你已达上限。");
        cn.put("cmd.search_usage", "§c用法: /mapart search <关键词>   （按文件名/路径关键字筛选打开GUI）");
        cn.put("cmd.list_search_empty", "§c没有找到包含关键字 \"%s\" 的图片。");
        cn.put("cmd.list_available_search", "§a搜索 \"%s\" 的结果（第 %d / %d 页，每页 %d 张，共 %d 张）:");
        cn.put("cmd.help_search", "§e/mapart search <关键词> §7- 按关键字筛选图片并打开GUI");

        // gui
        cn.put("gui.title", "§6§lMapArt 地图画");
        cn.put("gui.click_to_use", "§7点击使用此图片创建地图画");
        cn.put("gui.size", "§7大小: ");
        cn.put("gui.first_page", "§a⏮ 首页");
        cn.put("gui.prev_page", "§a◀ 上一页");
        cn.put("gui.next_page", "§a下一页 ▶");
        cn.put("gui.last_page", "§a末页 ⏭");
        cn.put("gui.upload_btn", "§a§l📤 上传图片");
        cn.put("gui.upload_lore1", "§7点击获取上传链接");
        cn.put("gui.upload_lore2", "§7通过网页上传新图片");
        cn.put("gui.page_info", "§e📄 ");
        cn.put("gui.total_images", "§7共 ");
        cn.put("gui.total_images_suffix", " 张图片");
        cn.put("gui.per_page", "§7每页 ");
        cn.put("gui.per_page_suffix", " 张");
        cn.put("gui.path_error", "§c无法获取图片路径，请重试");
        cn.put("gui.creating", "§a正在创建地图画: ");
        cn.put("gui.confirm_title", "§6§l选择模式 - %s");
        cn.put("gui.mode_scale_name", "§a缩放模式 (SCALE)");
        cn.put("gui.mode_scale_lore_1", "§7图片缩放为单张地图");
        cn.put("gui.mode_scale_lore_2", "§7适合小图标/头像");
        cn.put("gui.mode_tile_name", "§b切分模式 (TILE)");
        cn.put("gui.mode_tile_lore_1", "§7按 128px 每图切分为多张");
        cn.put("gui.mode_tile_lore_2", "§7适合高清大图、壁画");
        cn.put("gui.mode_tile_grid", "§e将切分为 %d × %d 网格（共 %d 张地图）");
        cn.put("gui.mode_crop_name", "§5缩放固定画布 (CROP)");
        cn.put("gui.mode_crop_lore_1", "§7点击此按钮后在聊天栏输入尺寸");
        cn.put("gui.mode_crop_lore_2", "§7例如输入 §e4x3 §7即缩放到 4列×3行 共12张地图");
        cn.put("gui.mode_crop_lore_3", "§7整张图等比缩放到画布内，不裁剪不变形");
        cn.put("gui.mode_crop_grid_selected", "§a已选尺寸：%d × %d 网格（共 %d 张地图）");
        cn.put("gui.mode_crop_pending", "§e⚠ 请点击按钮后在聊天栏输入尺寸（如 4x3）");
        cn.put("gui.crop_input_prompt", "§a请在聊天栏输入裁剪尺寸（单位：地图张数，最大每轴 %d 张，总 %d 张）");
        cn.put("gui.crop_input_format", "§7支持格式：§e4 3 §7/ §e4x3 §7/ §e4*3 §7/ §e4,3   （宽在前，高在后）");
        cn.put("gui.crop_input_cancel", "§7输入 §ecancel §7或 §e取消 §7放弃并返回");
        cn.put("gui.crop_input_cancelled", "§7已取消裁剪尺寸输入，返回选择界面。");
        cn.put("gui.crop_input_invalid", "§c格式不正确，请重新输入。示例：4x3（宽4张 × 高3张地图）");
        cn.put("gui.crop_input_accepted", "§a尺寸已确认：%d × %d 张（共 %d 张地图）。返回 GUI 点击确认即可生成。");
        cn.put("gui.crop_pending_hint", "§c你已选中裁剪模式，但尚未设置尺寸。请点击紫色「裁剪固定画布」按钮按提示操作。");
        cn.put("gui.confirm_name", "§a✔ 确认生成");
        cn.put("gui.confirm_lore", "§7按选定模式开始生成地图画");
        cn.put("gui.cancel_name", "§c✘ 取消");
        cn.put("gui.cancel_lore", "§7返回图片列表");
        cn.put("gui.info_title", "§e📄 文件信息: %s");
        cn.put("gui.info_lore_name", "§7文件名：%s");
        cn.put("gui.info_lore_size", "§7图片尺寸：%d × %d px");
        cn.put("gui.info_lore_tile_count", "§7TILE模式预计：%d 张地图 (%d×%d)");
        cn.put("gui.info_lore_file_size", "§7文件大小：%s");
        cn.put("gui.info_lore_selected_mode", "§a当前已选：%s");
        cn.put("gui.tile_lore_col_row", "§7行列位置：第 %d 列 · 第 %d 行 / 共 %d×%d");
        cn.put("gui.tile_lore_image_name", "§7来源图片：%s");
        cn.put("gui.filter_title", "§6当前过滤关键字：§f");
        cn.put("gui.filter_count", "§7命中数量：");
        cn.put("gui.filter_clear_lore", "§7点击此处清除过滤器，查看全部图片");
        cn.put("gui.search_title", "§a🔎 搜索图片");
        cn.put("gui.search_lore_1", "§7在聊天栏输入 §e/mapart search <关键词> §7进行筛选");
        cn.put("gui.search_lore_2", "§7或使用 §e/mapart gui <关键词>");
        cn.put("gui.search_hint_cmd", "§7请在聊天栏输入 §e/mapart search <关键词> §7或 §e/mapart gui <关键词>");

        // mgr
        cn.put("mgr.read_error", "无法读取图片文件: ");
        cn.put("mgr.read_unsupported", "无法读取图片，格式可能不支持: ");
        cn.put("mgr.size_too_large", "图片尺寸过大！最大允许: %dx%d");
        cn.put("mgr.mode_scale", "缩放");
        cn.put("mgr.mode_tile", "切分");
        cn.put("mgr.mode_crop", "裁剪(%d×%d)");
        cn.put("mgr.crop_too_large", "§c裁剪尺寸过大！每轴最多 %d 张，宽或高都不能超过 %d");
        cn.put("mgr.crop_total_too_large", "§c裁剪尺寸过大！一次最多只能生成 %d 张地图");
        cn.put("mgr.inventory_full_dropped", "§e背包已满，部分地图掉落在你脚下");
        cn.put("mgr.success", "成功创建地图画（%s模式）！共 %d 张地图");
        cn.put("mgr.error", "处理图片时出错: ");
        cn.put("mgr.info", "你持有 %d 张地图");

        // version
        cn.put("version.update_header", "========== MapArt 版本更新可用 ==========");
        cn.put("version.update_current", "当前版本: v%s | 最新版本: %s");
        cn.put("version.update_download", "请前往下载最新版本: %s");
        cn.put("version.up_to_date", "[MapArt] 您的插件已是最新版本 (%s)");
        cn.put("version.snapshot", "[MapArt] 您的插件为测试版插件 (当前: v%s, 官方: %s)");

        // web
        cn.put("web.title", "MapArt 图片上传");
        cn.put("web.subtitle", "上传图片到服务器生成地图画");
        cn.put("web.drop_text", "点击选择图片或拖拽到此处");
        cn.put("web.drop_hint", "支持 PNG / JPG / GIF / BMP / WEBP");
        cn.put("web.upload_btn", "上传图片");
        cn.put("web.uploading", "正在上传...");
        cn.put("web.footer", "MapArt Plugin &copy; 筑梦方舟网络科技工作室");
        cn.put("web.success", "上传成功！图片已保存，可以返回游戏使用 /mapart gui 查看");
        cn.put("web.invalid_token", "无效的令牌，请在游戏中执行 /mapart upload 获取新的链接");
        cn.put("web.invalid_type", "不支持的文件类型，请上传 PNG/JPG/GIF/BMP/WEBP 格式的图片");
        cn.put("web.size_exceeded", "图片尺寸超过限制 (最大 2048x2048)");
        cn.put("web.virus_detected", "文件验证失败，请确保上传的是有效的图片文件");
        cn.put("web.alert_invalid_type", "不支持的文件类型");
        cn.put("web.alert_file_too_large", "文件过大，最大 10MB");

        // 注入硬编码消息（作为后备）
        for (Map.Entry<String, String> e : cn.entrySet()) {
            if (!messages.containsKey(e.getKey())) {
                messages.put(e.getKey(), e.getValue());
            }
        }
    }
}
