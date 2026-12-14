package com.mapart.renderer;

import java.awt.*;
import java.awt.image.BufferedImage;

/**
 * 将图片转换为 Minecraft 地图颜色（使用自写的 MapColorMatcher，无 deprecated MapPalette）
 */
public class MapArtRenderer {

    public enum Mode {
        /** 缩放到单张地图（128×128） */
        SCALE,
        /** 按 128px 网格切分原图，不缩放直接用像素 */
        TILE,
        /** 先按固定宽高（单位：地图数）裁剪/居中画布，再按 TILE 切分 */
        CROP
    }

    /**
     * 将 BufferedImage 转换为 Minecraft 地图字节数组
     *
     * @param image 输入图片
     * @param mapSize 地图尺寸 (默认 128)
     * @return 地图颜色字节数组
     */
    public byte[] renderToMap(BufferedImage image, int mapSize) {
        byte[] result = new byte[mapSize * mapSize];

        BufferedImage scaled = resizeImage(image, mapSize, mapSize);

        for (int y = 0; y < mapSize; y++) {
            for (int x = 0; x < mapSize; x++) {
                int rgb = scaled.getRGB(x, y);
                byte mapColor = MapColorMatcher.matchRgb(rgb);
                result[y * mapSize + x] = mapColor;
            }
        }

        return result;
    }

    /**
     * 根据模式渲染图片。
     * <p>
     * CROP 模式必须通过 {@link #renderImage(BufferedImage, int, Mode, int, int)} 提供画布尺寸；
     * 若通过本方法调用 CROP，则按原图的自然切分（等价于 TILE）。
     * </p>
     */
    public byte[][] renderImage(BufferedImage image, int mapSize, Mode mode) {
        if (mode == Mode.TILE || mode == Mode.CROP) {
            return renderTileImage(image, mapSize);
        }
        BufferedImage scaled = resizeImage(image, mapSize, mapSize);
        return new byte[][]{renderToMap(scaled, mapSize)};
    }

    /**
     * CROP 模式：将原图等比缩放到 mapsX × mapsY 张地图的画布大小。
     * <p>
     * 行为：
     * - 画布总像素尺寸 = mapsX * mapSize, mapsY * mapSize
     * - 将整张原图按宽高比缩放到画布内（等比缩放，不拉伸变形）
     * - 缩放后不足画布的部分居中放置，周围透明（byte 0）
     * </p>
     */
    public byte[][] renderImage(BufferedImage image, int mapSize, Mode mode, int mapsX, int mapsY) {
        if (mode != Mode.CROP) {
            return renderImage(image, mapSize, mode);
        }
        mapsX = Math.max(1, mapsX);
        mapsY = Math.max(1, mapsY);
        int canvasW = mapsX * mapSize;
        int canvasH = mapsY * mapSize;

        BufferedImage canvas = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        try {
            int imgW = image.getWidth();
            int imgH = image.getHeight();
            // 等比缩放到画布内（不超出）
            double scale = Math.min((double) canvasW / imgW, (double) canvasH / imgH);
            int drawW = (int) Math.round(imgW * scale);
            int drawH = (int) Math.round(imgH * scale);
            int dstX = (canvasW - drawW) / 2;
            int dstY = (canvasH - drawH) / 2;
            g.drawImage(image, dstX, dstY, drawW, drawH, null);
        } finally {
            g.dispose();
        }

        return renderTileImage(canvas, mapSize);
    }

    /**
     * 将图片按 mapSize 切分为多个地图块（不缩放，不足部分透明填充）
     */
    private byte[][] renderTileImage(BufferedImage image, int mapSize) {
        int imageWidth = image.getWidth();
        int imageHeight = image.getHeight();

        int mapsX = (int) Math.ceil((double) imageWidth / mapSize);
        int mapsY = (int) Math.ceil((double) imageHeight / mapSize);

        byte[][][] result = new byte[mapsY][mapsX][mapSize * mapSize];

        for (int mapY = 0; mapY < mapsY; mapY++) {
            for (int mapX = 0; mapX < mapsX; mapX++) {
                int x = mapX * mapSize;
                int y = mapY * mapSize;
                int width = Math.min(mapSize, imageWidth - x);
                int height = Math.min(mapSize, imageHeight - y);

                BufferedImage tile;
                if (width <= 0 || height <= 0) {
                    tile = new BufferedImage(mapSize, mapSize, BufferedImage.TYPE_INT_ARGB);
                } else {
                    BufferedImage subImage = image.getSubimage(x, y, width, height);
                    if (width < mapSize || height < mapSize) {
                        tile = new BufferedImage(mapSize, mapSize, BufferedImage.TYPE_INT_ARGB);
                        Graphics2D gg = tile.createGraphics();
                        gg.drawImage(subImage, 0, 0, null);
                        gg.dispose();
                    } else {
                        tile = subImage;
                    }
                }
                result[mapY][mapX] = renderToMap(tile, mapSize);
            }
        }

        int totalMaps = mapsX * mapsY;
        byte[][] flatResult = new byte[totalMaps][];
        int index = 0;
        for (int mapY = 0; mapY < mapsY; mapY++) {
            for (int mapX = 0; mapX < mapsX; mapX++) {
                flatResult[index++] = result[mapY][mapX];
            }
        }
        return flatResult;
    }

    /**
     * 缩放图片
     */
    private BufferedImage resizeImage(BufferedImage originalImage, int targetWidth, int targetHeight) {
        Image resultingImage = originalImage.getScaledInstance(targetWidth, targetHeight, Image.SCALE_SMOOTH);
        BufferedImage outputImage = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2d = outputImage.createGraphics();
        g2d.drawImage(resultingImage, 0, 0, null);
        g2d.dispose();
        return outputImage;
    }

    /**
     * 获取需要的总地图数量
     * 
     * @param image 输入图片
     * @param mapSize 地图尺寸
     * @param mode SCALE: 始终 1 张, TILE: 按实际切分计算
     */
    public int getRequiredMapCount(BufferedImage image, int mapSize, Mode mode) {
        if (mode == Mode.TILE) {
            int mapsX = (int) Math.ceil((double) image.getWidth() / mapSize);
            int mapsY = (int) Math.ceil((double) image.getHeight() / mapSize);
            return mapsX * mapsY;
        }
        return 1;
    }
}
