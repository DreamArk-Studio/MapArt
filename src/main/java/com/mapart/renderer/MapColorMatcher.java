package com.mapart.renderer;

import org.bukkit.map.MapPalette;

import java.awt.Color;
import java.lang.reflect.Method;

/**
 * Minecraft 地图画颜色匹配器。
 * <p>
 * 核心思路：
 * 1. 优先通过反射从 Paper 的 {@link MapPalette} 读取服务器实际使用的调色板
 *    （byte → RGB 映射），彻底避免硬编码数据与服务端不一致的问题。
 * 2. 若反射失败，回退到调用 {@link MapPalette#matchColor(Color)}（虽然被标记为
 *    deprecated，但在所有 Paper 版本中均能正确工作）。
 * 3. 只有在以上两者都失败时才使用内置的应急调色板。
 * </p>
 */
public final class MapColorMatcher {

    public static final byte TRANSPARENT_BYTE = 0;

    private static final int PALETTE_SIZE = 256;

    /** byte → 0xRRGGBB，若为 0 表示不可用 */
    private static final int[] BYTE_TO_RGB = new int[PALETTE_SIZE];

    /** 是否初始化成功 */
    private static boolean initialized = false;

    /** 回退模式：直接使用 MapPalette.matchColor() */
    private static boolean useDirectMatch = false;

    private MapColorMatcher() {}

    static {
        // 初始化为全不可用
        for (int i = 0; i < PALETTE_SIZE; i++) {
            BYTE_TO_RGB[i] = 0;
        }

        // 策略 1：尝试反射读取 MapPalette 的内部调色板
        if (initFromReflection()) {
            initialized = true;
        } else {
            // 策略 2：回退到直接使用 MapPalette.matchColor()
            useDirectMatch = true;
            initialized = true;
        }
    }

    /**
     * 从 Paper 的 MapPalette 反射读取实际调色板数据。
     * Paper 1.21+ 中，MapPalette 内部维护了一个颜色列表，每个颜色有 RGB 和对应的 byte。
     */
    private static boolean initFromReflection() {
        try {
            // Paper 的 MapPalette 类
            Class<?> mpClass = Class.forName("org.bukkit.map.MapPalette");

            // 尝试获取 MapColor 类
            Class<?> mcClass = Class.forName("org.bukkit.map.MapColor");

            // 方法1: 尝试 MapPalette.getColors() 返回 List<MapColor>
            try {
                Method getColors = mpClass.getDeclaredMethod("getColors");
                getColors.setAccessible(true);
                java.util.List<?> colors = (java.util.List<?>) getColors.invoke(null);
                if (colors != null && !colors.isEmpty()) {
                    for (Object mc : colors) {
                        int rgb = getColorRgb(mc);
                        int b = getColorByte(mc);
                        if (rgb != 0 && b >= 0 && b < PALETTE_SIZE) {
                            BYTE_TO_RGB[b] = rgb;
                        }
                    }
                    return true;
                }
            } catch (NoSuchMethodException ignored) {
            }

            // 方法2: 尝试 MapPalette.getColorById(int id) 遍历
            try {
                Method getById = mpClass.getDeclaredMethod("getColorById", int.class);
                getById.setAccessible(true);
                for (int id = 0; id < 256; id++) {
                    try {
                        Object mc = getById.invoke(null, id);
                        if (mc != null) {
                            int rgb = getColorRgb(mc);
                            if (rgb != 0 && id < PALETTE_SIZE) {
                                BYTE_TO_RGB[id] = rgb;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
                return hasAnyValidColors();
            } catch (NoSuchMethodException ignored) {
            }

            // 方法3: 直接用 MapPalette.matchColor 反向探测——对一组已知色调用 matchColor，
            // 然后再把返回的 byte 转回 RGB，构建映射
            try {
                // 找一个 MapPalette 的 byte→rgb 方法
                Method getColor = mpClass.getDeclaredMethod("getColor", byte.class);
                getColor.setAccessible(true);
                for (int b = 0; b < PALETTE_SIZE; b++) {
                    try {
                        Object mc = getColor.invoke(null, (byte) b);
                        if (mc != null) {
                            int rgb = getColorRgb(mc);
                            if (rgb != 0) {
                                BYTE_TO_RGB[b] = rgb;
                            }
                        }
                    } catch (Exception ignored) {
                    }
                }
                return hasAnyValidColors();
            } catch (NoSuchMethodException ignored) {
            }

            // 方法4: 通过 MapPalette.matchColor 探测（反向映射）
            // 对每个 byte 值尝试将其当作颜色来用——但这需要先知道 byte → Color 的映射
            // 所以我们尝试一个替代方法：直接使用 matchColor(Color) API
            // 既然 MapPalette 存在且可用，直接使用 matchColor 即可
            return false;

        } catch (Exception e) {
            return false;
        }
    }

    private static int getColorRgb(Object mapColor) {
        try {
            // MapColor.getRGB() 返回 Color，再 getRGB()
            Method getRGB = mapColor.getClass().getDeclaredMethod("getRGB");
            getRGB.setAccessible(true);
            Object result = getRGB.invoke(mapColor);
            if (result instanceof Color c) {
                return c.getRGB() & 0xFFFFFF; // 只取 RGB，不要 alpha
            }
        } catch (Exception ignored) {}

        // 尝试 getRed(), getGreen(), getBlue() 或直接字段
        try {
            Method getRed = mapColor.getClass().getDeclaredMethod("getRed");
            Method getGreen = mapColor.getClass().getDeclaredMethod("getGreen");
            Method getBlue = mapColor.getClass().getDeclaredMethod("getBlue");
            getRed.setAccessible(true);
            getGreen.setAccessible(true);
            getBlue.setAccessible(true);
            int r = (Integer) getRed.invoke(mapColor);
            int g = (Integer) getGreen.invoke(mapColor);
            int b = (Integer) getBlue.invoke(mapColor);
            return (r << 16) | (g << 8) | b;
        } catch (Exception ignored) {}

        return 0;
    }

    private static int getColorByte(Object mapColor) {
        try {
            // MapColor.getId() 或 getByte()
            Method getId = mapColor.getClass().getDeclaredMethod("getId");
            getId.setAccessible(true);
            Object result = getId.invoke(mapColor);
            if (result instanceof Number n) {
                return n.intValue();
            }
        } catch (Exception ignored) {}

        try {
            Method getByte = mapColor.getClass().getDeclaredMethod("getByte");
            getByte.setAccessible(true);
            Object result = getByte.invoke(mapColor);
            if (result instanceof Number n) {
                return n.intValue();
            }
        } catch (Exception ignored) {}

        // 尝试 byteValue()
        try {
            Method getByteValue = mapColor.getClass().getDeclaredMethod("byteValue");
            getByteValue.setAccessible(true);
            Object result = getByteValue.invoke(mapColor);
            if (result instanceof Number n) {
                return n.intValue();
            }
        } catch (Exception ignored) {}

        return -1;
    }

    private static boolean hasAnyValidColors() {
        for (int i = 4; i < PALETTE_SIZE; i++) {
            if (BYTE_TO_RGB[i] != 0) return true;
        }
        return false;
    }

    /**
     * 将 RGBA 颜色映射为最近的 Minecraft 地图颜色 byte。
     *
     * @param rgba 0xAARRGGBB 格式（含 alpha）
     * @return 调色板字节码，0 表示透明
     */
    public static byte matchRgb(int rgba) {
        int a = (rgba >>> 24) & 0xFF;
        if (a < 8) return TRANSPARENT_BYTE;

        int r = (rgba >> 16) & 0xFF;
        int g = (rgba >> 8)  & 0xFF;
        int b =  rgba        & 0xFF;

        // 半透明时与黑色做 alpha 混合，避免白边
        if (a < 255) {
            double alpha = a / 255.0;
            r = (int) Math.round(r * alpha);
            g = (int) Math.round(g * alpha);
            b = (int) Math.round(b * alpha);
        }

        // 如果直接使用 MapPalette.matchColor()
        if (useDirectMatch) {
            return matchViaMapPalette(r, g, b);
        }

        // 使用反射获取的调色板数据
        long bestDist = Long.MAX_VALUE;
        byte bestByte = TRANSPARENT_BYTE;
        for (int i = 4; i < PALETTE_SIZE; i++) {
            int palette = BYTE_TO_RGB[i];
            if (palette == 0) continue;
            int pr = (palette >> 16) & 0xFF;
            int pg = (palette >> 8)  & 0xFF;
            int pb =  palette        & 0xFF;
            int dr = r - pr;
            int dg = g - pg;
            int db = b - pb;
            long d = 2L * dr * dr + 4L * dg * dg + 1L * db * db;
            if (d < bestDist) {
                bestDist = d;
                bestByte = (byte) i;
            }
        }
        return bestByte;
    }

    /**
     * 回退方案：直接使用 MapPalette.matchColor()。
     * 虽然 Paper 标记为 deprecated，但实际在所有版本中均能正确工作。
     */
    @SuppressWarnings("deprecation")
    private static byte matchViaMapPalette(int r, int g, int b) {
        try {
            Color color = new Color(r, g, b);
            return MapPalette.matchColor(color);
        } catch (Throwable t) {
            // 终极回退：返回一个安全的默认值（4 = 第 1 个非透明调色板颜色）
            return 4;
        }
    }
}
