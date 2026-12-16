package com.mapart.telemetry;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.management.OperatingSystemMXBean;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

final class ArkBeacon {
    private static final long MB = 1024 * 1024;

    private ArkBeacon() {}

    // Read Bukkit state on the global region, before handing the snapshot to the IO task.
    static JsonObject snapshot(Server server) {
        JsonObject data = new JsonObject();
        text(data, "server_type", server.getName(), 200);
        text(data, "server_version", server.getVersion(), 200);
        text(data, "game_version", server.getMinecraftVersion(), 200);
        data.addProperty("players_online", server.getOnlinePlayers().size());
        try {
            double[] tps = server.getTPS();
            if (tps.length > 0) metric(data, "tps", tps[0]);
            metric(data, "mspt", server.getAverageTickTime());
        } catch (UnsupportedOperationException ignored) {
            // Region-threaded servers may not expose global tick statistics.
        }

        JsonArray plugins = new JsonArray();
        for (Plugin plugin : server.getPluginManager().getPlugins()) {
            JsonObject entry = new JsonObject();
            text(entry, "name", plugin.getName(), 200);
            text(entry, "version", plugin.getPluginMeta().getVersion(), 100);
            if (entry.size() == 2) plugins.add(entry);
            if (plugins.size() == 100) break;
        }
        if (!plugins.isEmpty()) data.add("plugins", plugins);
        return data;
    }

    static void addSystemInfo(JsonObject data) {
        text(data, "architecture", System.getProperty("os.arch"), 200);
        text(data, "os", System.getProperty("os.name"), 200);
        text(data, "cpu_model", cpuModel(), 200);
        boolean docker = Files.exists(Path.of("/.dockerenv"));
        boolean container = Files.exists(Path.of("/run/.containerenv")) || System.getenv("container") != null;
        data.addProperty("environment", docker ? "docker" : container ? "other" : "native");
        Runtime runtime = Runtime.getRuntime();
        data.addProperty("cpu_cores", runtime.availableProcessors());
        data.addProperty("server_memory_mb", (runtime.totalMemory() - runtime.freeMemory()) / MB);
        data.addProperty("process_uptime_seconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        if (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os) {
            double load = os.getCpuLoad();
            if (load <= 1) metric(data, "cpu_usage_percent", load * 100);
            long total = os.getTotalMemorySize();
            long available = os.getFreeMemorySize();
            if (total >= 0) data.addProperty("memory_total_mb", total / MB);
            if (available >= 0) data.addProperty("memory_available_mb", available / MB);
        }
    }

    private static String cpuModel() {
        Path cpuInfo = Path.of("/proc/cpuinfo");
        if (Files.isReadable(cpuInfo)) {
            try (Stream<String> lines = Files.lines(cpuInfo)) {
                return lines.filter(line -> line.startsWith("model name") && line.contains(":"))
                        .map(line -> line.substring(line.indexOf(':') + 1).trim()).findFirst().orElse(null);
            } catch (IOException | java.io.UncheckedIOException ignored) {}
        }
        return System.getenv("PROCESSOR_IDENTIFIER");
    }

    private static void metric(JsonObject data, String name, double value) {
        if (Double.isFinite(value) && value >= 0) data.addProperty(name, value);
    }

    private static void text(JsonObject data, String name, String value, int maxBytes) {
        if (value != null && !value.isBlank() && value.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            data.addProperty(name, value);
        }
    }
}
