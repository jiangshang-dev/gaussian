package com.heima.museum.localize;

import com.heima.museum.catalog.Descriptors;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;

/**
 * 上传图片时真正计算亮度、偏色、高光和肤色占比。
 * 梯度直方图只用于说明特征提取，不拿去和演示地图做误匹配。
 */
public final class FrameFeatureExtractor {

    public Observation extract(InputStream input) throws IOException {
        BufferedImage source = ImageIO.read(input);
        if (source == null) {
            throw new IllegalArgumentException("只能读取 jpg 或 png");
        }
        BufferedImage image = new BufferedImage(160, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source, 0, 0, 160, 120, null);
        graphics.dispose();

        int width = image.getWidth();
        int height = image.getHeight();
        double lumaSum = 0;
        double lumaSq = 0;
        double redSum = 0;
        double greenSum = 0;
        double blueSum = 0;
        int skin = 0;
        int glare = 0;
        int count = width * height;
        double[] orientation = new double[Descriptors.STRUCTURE_DIM];
        double[] hue = new double[Descriptors.APPEARANCE_DIM];

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(x, y);
                int red = (rgb >> 16) & 0xff;
                int green = (rgb >> 8) & 0xff;
                int blue = rgb & 0xff;
                double luma = (0.2126 * red + 0.7152 * green + 0.0722 * blue) / 255d;
                lumaSum += luma;
                lumaSq += luma * luma;
                redSum += red;
                greenSum += green;
                blueSum += blue;
                if (luma > 0.92) {
                    glare++;
                }
                if (isSkin(red, green, blue)) {
                    skin++;
                }
                hue[hueBin(red, green, blue)] += 1;

                if (x > 0 && y > 0 && x < width - 1 && y < height - 1) {
                    double gx = gray(image, x + 1, y) - gray(image, x - 1, y);
                    double gy = gray(image, x, y + 1) - gray(image, x, y - 1);
                    double mag = Math.hypot(gx, gy);
                    if (mag > 12) {
                        double angle = Math.atan2(gy, gx);
                        int bin = (int) Math.floor((angle + Math.PI) / (Math.PI * 2) * orientation.length);
                        bin = Math.max(0, Math.min(orientation.length - 1, bin));
                        orientation[bin] += mag;
                    }
                }
            }
        }

        double brightness = lumaSum / count;
        double variance = Math.max(0, lumaSq / count - brightness * brightness);
        double contrast = Math.min(1, Math.sqrt(variance) / 0.28);
        double meanRed = redSum / count;
        double meanGreen = greenSum / count;
        double meanBlue = blueSum / count;
        double colorCast = Math.min(1, (Math.abs(meanRed - meanGreen) + Math.abs(meanRed - meanBlue)) / 180d);
        double personRatio = skin / (double) count;
        double glareRatio = glare / (double) count;
        normalize(orientation);
        normalize(hue);

        return new Observation(
                Observation.Origin.CAMERA,
                orientation,
                hue,
                brightness,
                contrast,
                colorCast,
                glareRatio,
                0,
                personRatio,
                Visibility.of(personRatio, glareRatio),
                null,
                null,
                null,
                "图片缩放到 160×120 后统计，原始分辨率 " + source.getWidth() + "×" + source.getHeight()
        );
    }

    private static boolean isSkin(int red, int green, int blue) {
        return red > 95 && green > 40 && blue > 20
                && red > green && red > blue
                && Math.abs(red - green) > 15;
    }

    private static int hueBin(int red, int green, int blue) {
        float[] hsb = java.awt.Color.RGBtoHSB(red, green, blue, null);
        int bin = (int) Math.floor(hsb[0] * Descriptors.APPEARANCE_DIM);
        return Math.max(0, Math.min(Descriptors.APPEARANCE_DIM - 1, bin));
    }

    private static double gray(BufferedImage image, int x, int y) {
        int rgb = image.getRGB(x, y);
        int red = (rgb >> 16) & 0xff;
        int green = (rgb >> 8) & 0xff;
        int blue = rgb & 0xff;
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
    }

    private static void normalize(double[] value) {
        double sum = 0;
        for (double item : value) {
            sum += item;
        }
        if (sum < 1e-6) {
            return;
        }
        for (int i = 0; i < value.length; i++) {
            value[i] /= sum;
        }
    }
}
