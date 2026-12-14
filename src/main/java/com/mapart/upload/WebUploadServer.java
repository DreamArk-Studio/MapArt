package com.mapart.upload;

import com.mapart.MapArtPlugin;
import com.mapart.config.PluginConfig;
import com.mapart.message.MessageManager;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public class WebUploadServer {

    private static final int MAX_REQUEST_BYTES = 20 * 1024 * 1024;
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "bmp", "webp");
    private static final byte[][] MAGIC_BYTES = {
        {(byte) 0x89, 0x50, 0x4E, 0x47},           // PNG
        {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF},    // JPEG
        {0x47, 0x49, 0x46, 0x38},                   // GIF89a/GIF87a
        {0x42, 0x4D},                                // BMP
        {0x52, 0x49, 0x46, 0x46}                     // WEBP (RIFF)
    };

    private static final String[] EXTENSIONS = {"png", "jpg", "gif", "bmp", "webp"};

    private final MapArtPlugin plugin;
    private final UploadTokenManager tokenManager;
    private HttpServer server;
    private String bindHost;
    private int bindPort;
    private volatile MessageManager messageManagerSnapshot;

    public WebUploadServer(MapArtPlugin plugin, UploadTokenManager tokenManager) {
        this.plugin = plugin;
        this.tokenManager = tokenManager;
        this.messageManagerSnapshot = plugin.getMessageManager();
    }

    public boolean isRunning() { return server != null; }

    public void start(PluginConfig cfg, MessageManager messages) throws IOException {
        if (!cfg.isWebServerEnabled()) return;

        String host = cfg.getWebServerHost();
        int port = cfg.getWebServerPort();
        this.bindHost = host;
        this.bindPort = port;
        this.messageManagerSnapshot = messages;
        InetSocketAddress addr = new InetSocketAddress(host, port);
        HttpServer next = HttpServer.create(addr, 0);
        try {
            next.createContext("/upload", this::handleUpload);
            next.setExecutor(null);
            next.start();
            server = next;
        } catch (RuntimeException e) {
            next.stop(0);
            throw e;
        }
        plugin.getLogger().info("Web upload server started on " + host + ":" + port);
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            plugin.getLogger().info("Web upload server stopped");
            server = null;
        }
    }

    /** 当前绑定的端口（-1 表示未启动） */
    public int getPort() {
        return server == null ? -1 : bindPort;
    }

    /** 当前绑定的主机地址 */
    public String getHost() {
        return bindHost;
    }

    /** reload 时刷新 MessageManager 快照，保证下一次请求用新消息 */
    public void refreshMessageManager() {
        this.messageManagerSnapshot = plugin.getMessageManager();
    }

    private MessageManager msg() {
        MessageManager s = messageManagerSnapshot;
        return s != null ? s : plugin.getMessageManager();
    }

    private void handleUpload(HttpExchange exchange) {
        try {
            String method = exchange.getRequestMethod().toUpperCase();
            if ("GET".equals(method)) {
                handleGetUploadPage(exchange);
            } else if ("POST".equals(method)) {
                handlePostUpload(exchange);
            } else {
                sendResponse(exchange, 405, "Method not allowed");
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Upload error: " + e.getMessage());
            try {
                sendResponse(exchange, 500, "Internal server error");
            } catch (IOException ignored) {
            }
        }
    }

    private void handleGetUploadPage(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getQuery();
        String token = "";
        String message = "";
        String messageType = "";

        if (query != null) {
            Map<String, String> params = parseQuery(query);
            token = params.getOrDefault("token", "");
            String msg = params.getOrDefault("msg", "");
            if ("success".equals(msg)) {
                message = msg().get("web.success");
                messageType = "success";
            } else if ("invalid".equals(msg)) {
                message = msg().get("web.invalid_token");
                messageType = "error";
            } else if ("type".equals(msg)) {
                message = msg().get("web.invalid_type");
                messageType = "error";
            } else if ("size".equals(msg)) {
                message = msg().get("web.size_exceeded");
                messageType = "error";
            } else if ("virus".equals(msg)) {
                message = msg().get("web.virus_detected");
                messageType = "error";
            }
        }

        String html = buildUploadPage(token, message, messageType);
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void rejectOversize(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Connection", "close");
        try {
            exchange.sendResponseHeaders(413, -1);
        } finally {
            exchange.close();
        }
    }

    private static String validateImage(byte[] bytes, PluginConfig config) {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) return "virus";
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) return "virus";
                if (width > config.getMaxImageWidth() || height > config.getMaxImageHeight()) return "size";
                return reader.read(0) == null ? "virus" : null;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return "virus";
        }
    }

    private void handlePostUpload(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.startsWith("multipart/form-data")) {
            redirect(exchange, "?msg=invalid");
            return;
        }

        String boundary = extractBoundary(contentType);
        if (boundary == null) {
            redirect(exchange, "?msg=invalid");
            return;
        }

        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                long declared = Long.parseLong(length);
                if (declared < 0) {
                    exchange.sendResponseHeaders(400, -1);
                    exchange.close();
                    return;
                }
                if (declared > MAX_REQUEST_BYTES) {
                    rejectOversize(exchange);
                    return;
                }
            } catch (NumberFormatException e) {
                exchange.sendResponseHeaders(400, -1);
                exchange.close();
                return;
            }
        }

        byte[] body;
        try (InputStream is = exchange.getRequestBody()) {
            body = is.readNBytes(MAX_REQUEST_BYTES + 1);
            if (body.length > MAX_REQUEST_BYTES) {
                rejectOversize(exchange);
                return;
            }
        }

        Map<String, Part> parts = parseMultipart(body, boundary);
        Part filePart = parts.get("file");
        Part tokenPart = parts.get("token");

        if (filePart == null || tokenPart == null || filePart.data.length == 0) {
            redirect(exchange, "?msg=invalid");
            return;
        }

        String token = new String(tokenPart.data, StandardCharsets.UTF_8).trim();
        UploadTokenManager.TokenInfo tokenInfo = tokenManager.peekToken(token);
        if (tokenInfo == null) {
            redirect(exchange, "?msg=invalid");
            return;
        }

        String fileName = filePart.fileName;
        if (fileName == null || fileName.isEmpty()) {
            fileName = "upload.png";
        }

        String ext = getExtension(fileName).toLowerCase();
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            redirectWithToken(exchange, token, "type");
            return;
        }

        if (!validateMagicBytes(filePart.data, ext)) {
            redirectWithToken(exchange, token, "virus");
            return;
        }

        String invalidImage = validateImage(filePart.data, plugin.getPluginConfig());
        if (invalidImage != null) {
            redirectWithToken(exchange, token, invalidImage);
            return;
        }

        String safeName = System.currentTimeMillis() + "." + ext;
        File dest = new File(plugin.getPluginConfig().getPlayerImageDirectory(tokenInfo.playerUuid), safeName);
        java.nio.file.Path destPath = dest.toPath();
        Files.write(destPath, filePart.data);
        try {
            Runtime.getRuntime().exec(new String[]{"attrib", "+P", dest.getAbsolutePath()});
        } catch (Exception ignored) {
        }

        // 全部校验通过且文件落盘成功后，才真正消费（删除）token
        tokenManager.consumeToken(token);

        plugin.getLogger().info("Image uploaded by " + tokenInfo.playerName + ": " + safeName + " -> " + dest.getAbsolutePath());

        redirect(exchange, "?token=" + token + "&msg=success");
    }

    /**
     * 校验失败时重定向回上传页，并保留原 token，
     * 这样用户可直接在同一页面重新选择文件再次上传，
     * 无需回到游戏重新执行 /mapart upload 获取新链接。
     */
    private void redirectWithToken(HttpExchange exchange, String token, String msg) throws IOException {
        redirect(exchange, "?token=" + token + "&msg=" + msg);
    }

    private boolean validateMagicBytes(byte[] data, String ext) {
        if (data.length < 16) return false;
        int idx = getMagicIndex(ext);
        if (idx < 0) return false;
        byte[] magic = MAGIC_BYTES[idx];
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) return false;
        }
        return true;
    }

    private int getMagicIndex(String ext) {
        for (int i = 0; i < EXTENSIONS.length; i++) {
            if (EXTENSIONS[i].equals(ext)) return i;
        }
        return -1;
    }

    private String getExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) return "";
        return fileName.substring(dot + 1);
    }

    private String extractBoundary(String contentType) {
        for (String part : contentType.split(";")) {
            part = part.trim();
            if (part.startsWith("boundary=")) {
                return part.substring("boundary=".length());
            }
        }
        return null;
    }

    private Map<String, Part> parseMultipart(byte[] body, String boundary) {
        Map<String, Part> result = new HashMap<>();
        byte[] delim = ("--" + boundary).getBytes(StandardCharsets.UTF_8);
        byte[] endDelim = ("--" + boundary + "--").getBytes(StandardCharsets.UTF_8);

        int pos = 0;
        while (pos < body.length) {
            int start = indexOf(body, delim, pos);
            if (start < 0) break;
            int partStart = skipLine(body, start + delim.length);

            int next = indexOf(body, delim, partStart);
            if (next < 0) {
                int endIdx = indexOf(body, endDelim, partStart);
                if (endIdx < 0) break;
                next = endIdx;
            }

            int partEnd = next;
            if (partEnd > partStart) {
                Part part = parsePart(Arrays.copyOfRange(body, partStart, partEnd));
                if (part != null) {
                    result.put(part.name, part);
                }
            }
            pos = next;
        }
        return result;
    }

    private Part parsePart(byte[] data) {
        int headerEnd = indexOf(data, "\r\n\r\n".getBytes(StandardCharsets.UTF_8), 0);
        if (headerEnd < 0) return null;

        String header = new String(data, 0, headerEnd, StandardCharsets.UTF_8);
        byte[] content = Arrays.copyOfRange(data, headerEnd + 4, data.length);

        String name = null;
        String fileName = null;

        for (String line : header.split("\r\n")) {
            if (line.toLowerCase().contains("content-disposition")) {
                for (String attr : line.split(";")) {
                    attr = attr.trim();
                    if (attr.startsWith("name=")) {
                        name = attr.substring(5).replace("\"", "");
                    } else if (attr.startsWith("filename=")) {
                        fileName = attr.substring(9).replace("\"", "");
                    }
                }
            }
        }

        if (name == null) return null;
        return new Part(name, fileName, content);
    }

    private int indexOf(byte[] data, byte[] pattern, int start) {
        outer:
        for (int i = start; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private int skipLine(byte[] data, int pos) {
        while (pos < data.length) {
            if (data[pos] == '\r' && pos + 1 < data.length && data[pos + 1] == '\n') {
                return pos + 2;
            }
            if (data[pos] == '\n') return pos + 1;
            pos++;
        }
        return pos;
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> params = new HashMap<>();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String val = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.put(key, val);
            }
        }
        return params;
    }

    private void sendResponse(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void redirect(HttpExchange exchange, String query) throws IOException {
        String base = plugin.getPluginConfig().getWebPublicUrl() + "/upload";
        String location = base + query;
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
    }

    private String buildUploadPage(String token, String message, String messageType) {
        PluginConfig cfg = plugin.getPluginConfig();
        String baseUrl = cfg.getWebPublicUrl();
        MessageManager mm = msg();
        String template = loadUploadTemplate();
        if (template == null) {
            // fallback 到硬编码，保证不会空指针
            return buildUploadPageFallback(token, message, messageType);
        }

        // 消息块：{{#if message}}...{{/if}} → 有 message 就展示 div，没消息就移除
        String messageBlock;
        String messageClass = "success".equals(messageType) ? "success" : "error";
        if (message == null || message.isEmpty()) {
            messageBlock = "";
        } else {
            messageBlock = "<div class=\"message " + messageClass + "\">" + escapeHtml(message) + "</div>";
        }
        // 去除 if 块，把位置替换为真正的 div
        String ifRegex = "\\{\\{#if message\\}\\}.*?\\{\\{/if\\}\\}";
        // 需要处理跨行的 if，用 DOTALL。Java String#replaceAll 不支持 flag，我用 (?s)
        template = template.replaceAll("(?s)" + ifRegex, java.util.regex.Matcher.quoteReplacement(messageBlock));

        // 剩余占位符
        return template
                .replace("{{title}}", escapeAttr(mm.get("web.title")))
                .replace("{{subtitle}}", escapeHtml(mm.get("web.subtitle")))
                .replace("{{dropText}}", escapeHtml(mm.get("web.drop_text")))
                .replace("{{dropHint}}", escapeHtml(mm.get("web.drop_hint")))
                .replace("{{uploadBtn}}", escapeHtml(mm.get("web.upload_btn")))
                .replace("{{uploading}}", escapeHtml(mm.get("web.uploading")))
                .replace("{{footer}}", escapeHtml(mm.get("web.footer")))
                .replace("{{success}}", escapeHtml(mm.get("web.success")))
                .replace("{{invalidToken}}", escapeHtml(mm.get("web.invalid_token")))
                .replace("{{invalidType}}", escapeHtml(mm.get("web.invalid_type")))
                .replace("{{sizeExceeded}}", escapeHtml(mm.get("web.size_exceeded")))
                .replace("{{virusDetected}}", escapeHtml(mm.get("web.virus_detected")))
                .replace("{{alertInvalidType}}", escapeJs(mm.get("web.alert_invalid_type")))
                .replace("{{alertFileTooLarge}}", escapeJs(mm.get("web.alert_file_too_large")))
                .replace("{{uploadEndpoint}}", escapeAttr(baseUrl + "/upload"))
                .replace("{{token}}", escapeAttr(token));
    }

    /** 加载用户自定义或内置的上传页 HTML 模板（找不到返回 null） */
    private String loadUploadTemplate() {
        PluginConfig cfg = plugin.getPluginConfig();
        String custom = cfg.getCustomUploadPage();
        if (custom != null && !custom.isEmpty()) {
            File f = new File(custom);
            if (!f.isAbsolute()) f = new File(plugin.getDataFolder(), custom);
            String s = readFileIfExists(f);
            if (s != null) return s;
            plugin.getLogger().warning("custom-upload-page not found: " + f.getAbsolutePath());
        }
        // 从 jar 资源读
        try (InputStream in = plugin.getResource("web/upload.html")) {
            if (in == null) return null;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static String readFileIfExists(File f) {
        if (f == null || !f.isFile()) return null;
        try {
            return Files.readString(f.toPath(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '<':  sb.append("&lt;"); break;
                case '>':  sb.append("&gt;"); break;
                case '&':  sb.append("&amp;"); break;
                case '"':  sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default:   sb.append(c);
            }
        }
        return sb.toString();
    }
    private static String escapeAttr(String s) { return escapeHtml(s); }
    private static String escapeJs(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\'': sb.append("\\'"); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '"':  sb.append("\\\""); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 旧的硬编码 HTML（兜底，防止资源丢失时空白页面） */
    private String buildUploadPageFallback(String token, String message, String messageType) {
        String baseUrl = plugin.getPluginConfig().getWebPublicUrl();
        MessageManager mm = msg();
        String msgHtml = "";
        if (!message.isEmpty()) {
            String color = "success".equals(messageType) ? "#4CAF50" : "#f44336";
            msgHtml = "<div style='padding:16px;margin-bottom:20px;background:" + color + ";color:#fff;border-radius:8px;font-size:16px;'>"
                    + message + "</div>";
        }
        return "<!DOCTYPE html>"
                + "<html lang='zh-CN'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1.0'>"
                + "<title>" + mm.get("web.title") + "</title>"
                + "<style>"
                + "*{margin:0;padding:0;box-sizing:border-box;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;}"
                + "body{min-height:100vh;display:flex;align-items:center;justify-content:center;background:linear-gradient(135deg,#0f172a,#1e293b,#0b132b);color:#fff;}"
                + ".card{background:rgba(255,255,255,0.06);backdrop-filter:blur(16px);padding:36px 32px;border-radius:18px;width:520px;max-width:94vw;box-shadow:0 10px 40px rgba(0,0,0,0.35);border:1px solid rgba(255,255,255,0.08);}"
                + "h1{text-align:center;font-size:26px;margin-bottom:6px;letter-spacing:0.5px;}"
                + ".subtitle{text-align:center;color:rgba(255,255,255,0.6);margin-bottom:26px;font-size:14px;}"
                + ".drop-zone{position:relative;border:2px dashed rgba(255,255,255,0.25);border-radius:14px;padding:36px 20px;text-align:center;cursor:pointer;transition:all 0.3s ease;margin-bottom:18px;background:rgba(255,255,255,0.03);}"
                + ".drop-zone-icon{font-size:44px;margin-bottom:10px;opacity:0.75;}"
                + ".drop-zone-text{font-size:15px;color:rgba(255,255,255,0.85);}"
                + ".drop-zone-hint{font-size:12px;color:rgba(255,255,255,0.45);margin-top:8px;}"
                + "button{width:100%;padding:13px;border:none;border-radius:10px;font-size:15px;cursor:pointer;font-weight:600;}"
                + "button.upload-btn{background:linear-gradient(135deg,#43a047,#66bb6a);color:#fff;}"
                + "button.upload-btn:disabled{background:rgba(76,175,80,0.25);cursor:not-allowed;}"
                + ".footer{text-align:center;margin-top:22px;font-size:12px;color:rgba(255,255,255,0.3);}"
                + "input[type=file]{display:none;}"
                + "</style></head><body>"
                + "<div class='card'>"
                + "<h1>🎨 MapArt</h1>"
                + "<p class='subtitle'>" + mm.get("web.subtitle") + "</p>"
                + msgHtml
                + "<form id='uploadForm' enctype='multipart/form-data' method='post' action='" + baseUrl + "/upload'>"
                + "<input type='hidden' name='token' value='" + escapeAttr(token) + "'>"
                + "<div class='drop-zone' id='dropZone' onclick='document.getElementById(\"fileInput\").click()'>"
                + "<div class='drop-zone-icon'>📁</div>"
                + "<div class='drop-zone-text'>" + mm.get("web.drop_text") + "</div>"
                + "<div class='drop-zone-hint'>" + mm.get("web.drop_hint") + "</div>"
                + "</div>"
                + "<input type='file' id='fileInput' name='file' accept='image/png,image/jpeg,image/gif,image/bmp,image/webp'>"
                + "<button type='submit' class='upload-btn' id='submitBtn' disabled>" + mm.get("web.upload_btn") + "</button>"
                + "</form>"
                + "<div class='footer'>" + mm.get("web.footer") + "</div>"
                + "</div>"
                + "<script>"
                + "const dropZone=document.getElementById('dropZone');const fileInput=document.getElementById('fileInput');"
                + "const submitBtn=document.getElementById('submitBtn');const form=document.getElementById('uploadForm');"
                + "fileInput.addEventListener('change',function(){updateBtn()});"
                + "dropZone.addEventListener('dragover',function(e){e.preventDefault();this.style.borderColor='#66bb6a'});"
                + "dropZone.addEventListener('dragleave',function(){this.style.borderColor=''});"
                + "dropZone.addEventListener('drop',function(e){e.preventDefault();this.style.borderColor='';if(e.dataTransfer.files[0]){fileInput.files=e.dataTransfer.files;updateBtn();}});"
                + "function updateBtn(){if(!fileInput.files||!fileInput.files.length){submitBtn.disabled=true;return;}"
                + "const f=fileInput.files[0];"
                + "const valid=['image/png','image/jpeg','image/gif','image/bmp','image/webp'];"
                + "if(valid.indexOf(f.type)===-1){alert('" + escapeJs(mm.get("web.alert_invalid_type")) + "');fileInput.value='';submitBtn.disabled=true;return;}"
                + "if(f.size>10*1024*1024){alert('" + escapeJs(mm.get("web.alert_file_too_large")) + "');fileInput.value='';submitBtn.disabled=true;return;}"
                + "submitBtn.disabled=false;}"
                + "form.addEventListener('submit',function(){submitBtn.disabled=true;});"
                + "</script></body></html>";
    }

    private static class Part {
        final String name;
        final String fileName;
        final byte[] data;

        Part(String name, String fileName, byte[] data) {
            this.name = name;
            this.fileName = fileName;
            this.data = data;
        }
    }
}