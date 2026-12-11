package com.heima.museum.localize;

import com.heima.museum.catalog.Pose;
import com.heima.museum.dto.Coordinates;
import com.heima.museum.dto.LocalizationResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 读取 COLMAP 已经配准的照片，按文件给出相机坐标。
 * 只有和某张已配准照片足够像时才返回坐标，新的办公室画面仍然失定位。
 */
@Slf4j
@Component
public class ColmapCaptureLibrary {

    private static final int HASH_BITS = 256;
    private static final int MAX_DISTANCE = 8;

    private static final double MAX_PIXEL_DISTANCE = 36;

    private final List<Shot> shots;
    private final Map<String, List<ObservedPoint>> observations;

    public ColmapCaptureLibrary(@Value("${museum.colmap-dir:maps/colmap}") String directory) {
        Loaded loaded = load(Path.of(directory));
        this.shots = loaded.shots;
        this.observations = loaded.observations;
        if (shots.isEmpty()) {
            log.warn("没有读到已配准的 COLMAP 照片：{}", directory);
        } else {
            log.info("已配准照片 {} 张，可按文件返回 COLMAP 坐标", shots.size());
        }
    }

    public List<View> views() {
        return shots.stream().map(Shot::view).toList();
    }

    public LocalizationResult localize(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("要指定一张已配准的照片");
        }
        for (Shot shot : shots) {
            if (shot.name.equals(name)) {
                return result(shot, "按文件名取到重建时的相机位置。");
            }
        }
        throw new IllegalArgumentException("这张照片没有配准成功：" + name);
    }

    public LocalizationResult match(byte[] image) throws IOException {
        if (shots.isEmpty() || image == null || image.length == 0) {
            return null;
        }
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(image));
        if (decoded == null) {
            return null;
        }
        long[] hash = fingerprint(decoded);
        Shot best = null;
        int bestDistance = HASH_BITS;
        for (Shot shot : shots) {
            int distance = distance(hash, shot.hash);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = shot;
            }
        }
        if (best == null || bestDistance > MAX_DISTANCE) {
            return null;
        }
        return result(best, "上传画面和已配准照片 " + best.label + " 一致。");
    }

    public Measure measure(String name, double pixelX, double pixelY) {
        List<ObservedPoint> points = observations.get(name);
        if (points == null || points.isEmpty()) {
            throw new IllegalArgumentException("这张照片没有可点击的重建点");
        }
        ObservedPoint nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (ObservedPoint point : points) {
            double distance = Math.hypot(point.pixelX - pixelX, point.pixelY - pixelY);
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = point;
            }
        }
        if (nearest == null || nearestDistance > MAX_PIXEL_DISTANCE) {
            return new Measure(false, 0, 0, 0, pixelX, pixelY, "这一点附近没有重建到的三维点");
        }
        return new Measure(true, nearest.x, nearest.y, nearest.height, nearest.pixelX, nearest.pixelY,
                String.format(Locale.CHINA, "x %.3f · y %.3f", nearest.x, nearest.y));
    }

    private LocalizationResult result(Shot shot, String how) {
        String advice = String.format(Locale.CHINA,
                "这张是重建时配准的 %s。相机在重建坐标系里 x %.2f，沿过道 y %.2f，朝向 %.1f°。在照片上点一下，可读那个位置的 x、y。这不是左侧演示馆平面图上的米。",
                shot.label, shot.x, shot.y, Math.toDegrees(shot.yaw));
        List<LocalizationResult.Stage> stages = List.of(
                new LocalizationResult.Stage("capture", "图像接入", how),
                new LocalizationResult.Stage("match", "COLMAP 配准",
                        shot.name + " 在稀疏模型里有相机位姿，共 " + shots.size() + " 张配准成功。"),
                new LocalizationResult.Stage("pose", "相机坐标",
                        String.format(Locale.CHINA, "x %.3f，y %.3f，朝向 %.1f°。y 取重建坐标的前后方向。",
                                shot.x, shot.y, Math.toDegrees(shot.yaw)))
        );
        Pose pose = new Pose(shot.x, shot.y, shot.yaw);
        return LocalizationResult.builder()
                .status("OK")
                .origin(Observation.Origin.CAMERA.name())
                .hallId("server-trial")
                .hallName("服务器试训展厅")
                .pose(pose)
                .coordinates(Coordinates.of(shot.x, shot.y, shot.yaw))
                .confidence(0.92)
                .matchScore(1d)
                .margin(1d)
                .tracking(false)
                .artifact(null)
                .candidates(List.of())
                .stages(stages)
                .strategy(null)
                .advice(advice)
                .referenceImage(shot.name)
                .build();
    }

    private static Loaded load(Path directory) {
        Path imagesBin = directory.resolve("images.bin");
        Path imageDir = directory.resolve("images");
        if (!Files.isRegularFile(imagesBin) || !Files.isDirectory(imageDir)) {
            return Loaded.empty();
        }
        Map<String, String> labels = readLabels(directory.resolve("names.txt"));
        Map<Long, double[]> world = readPoints(directory.resolve("points3D.bin"));
        try {
            byte[] data = Files.readAllBytes(imagesBin);
            ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            long count = buffer.getLong();
            List<Shot> loaded = new ArrayList<>();
            Map<String, List<ObservedPoint>> observed = new LinkedHashMap<>();
            for (long i = 0; i < count; i++) {
                buffer.getInt();
                double qw = buffer.getDouble();
                double qx = buffer.getDouble();
                double qy = buffer.getDouble();
                double qz = buffer.getDouble();
                double tx = buffer.getDouble();
                double ty = buffer.getDouble();
                double tz = buffer.getDouble();
                buffer.getInt();
                String name = readString(buffer);
                long pointCount = buffer.getLong();
                List<ObservedPoint> hits = new ArrayList<>();
                for (long p = 0; p < pointCount; p++) {
                    double pixelX = buffer.getDouble();
                    double pixelY = buffer.getDouble();
                    long pointId = buffer.getLong();
                    double[] xyz = pointId < 0 ? null : world.get(pointId);
                    if (xyz != null) {
                        hits.add(new ObservedPoint(pixelX, pixelY, round(xyz[0]), round(xyz[2]), round(xyz[1])));
                    }
                }
                Path file = imageDir.resolve(name);
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                BufferedImage image = ImageIO.read(file.toFile());
                if (image == null) {
                    continue;
                }
                double[] center = cameraCenter(qw, qx, qy, qz, tx, ty, tz);
                double yaw = yawOf(qw, qx, qy, qz);
                String label = labels.getOrDefault(name, name);
                loaded.add(new Shot(name, label, round(center[0]), round(center[2]), yaw, fingerprint(image)));
                observed.put(name, List.copyOf(hits));
            }
            loaded.sort((left, right) -> left.name.compareTo(right.name));
            return new Loaded(List.copyOf(loaded), Map.copyOf(observed));
        } catch (IOException | RuntimeException exception) {
            log.warn("读取 COLMAP 照片失败：{}", exception.getMessage());
            return Loaded.empty();
        }
    }

    private static Map<Long, double[]> readPoints(Path file) {
        Map<Long, double[]> points = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) {
            return points;
        }
        try {
            ByteBuffer buffer = ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
            long count = buffer.getLong();
            for (long i = 0; i < count; i++) {
                long id = buffer.getLong();
                double x = buffer.getDouble();
                double y = buffer.getDouble();
                double z = buffer.getDouble();
                buffer.position(buffer.position() + 3 + 8);
                long track = buffer.getLong();
                buffer.position(buffer.position() + Math.toIntExact(track * 8L));
                points.put(id, new double[]{x, y, z});
            }
        } catch (IOException | RuntimeException exception) {
            log.warn("读取三维点失败：{}", exception.getMessage());
        }
        return points;
    }

    private static Map<String, String> readLabels(Path names) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (!Files.isRegularFile(names)) {
            return labels;
        }
        try {
            for (String line : Files.readAllLines(names, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t");
                if (parts.length == 2) {
                    labels.put(parts[0], parts[1]);
                }
            }
        } catch (IOException exception) {
            log.warn("没有读到照片对照表：{}", exception.getMessage());
        }
        return labels;
    }

    private static String readString(ByteBuffer buffer) {
        StringBuilder name = new StringBuilder();
        while (buffer.hasRemaining()) {
            byte value = buffer.get();
            if (value == 0) {
                break;
            }
            name.append((char) (value & 0xff));
        }
        return name.toString();
    }

    /** COLMAP 的 q、t 是世界到相机。返回相机中心在世界坐标里的位置。 */
    private static double[] cameraCenter(double qw, double qx, double qy, double qz,
                                         double tx, double ty, double tz) {
        double[][] rotation = rotation(qw, qx, qy, qz);
        return new double[]{
                -(rotation[0][0] * tx + rotation[1][0] * ty + rotation[2][0] * tz),
                -(rotation[0][1] * tx + rotation[1][1] * ty + rotation[2][1] * tz),
                -(rotation[0][2] * tx + rotation[1][2] * ty + rotation[2][2] * tz)
        };
    }

    /** 相机朝向投到地面后，0 朝向 +x，逆时针为正。地面的 y 用重建坐标的前后方向。 */
    private static double yawOf(double qw, double qx, double qy, double qz) {
        double[][] rotation = rotation(qw, qx, qy, qz);
        double forwardX = rotation[2][0];
        double forwardZ = rotation[2][2];
        return Math.atan2(forwardZ, forwardX);
    }

    private static double[][] rotation(double w, double x, double y, double z) {
        return new double[][]{
                {1 - 2 * y * y - 2 * z * z, 2 * x * y - 2 * z * w, 2 * x * z + 2 * y * w},
                {2 * x * y + 2 * z * w, 1 - 2 * x * x - 2 * z * z, 2 * y * z - 2 * x * w},
                {2 * x * z - 2 * y * w, 2 * y * z + 2 * x * w, 1 - 2 * x * x - 2 * y * y}
        };
    }

    private static long[] fingerprint(BufferedImage source) {
        BufferedImage small = new BufferedImage(17, 16, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = small.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source, 0, 0, 17, 16, null);
        graphics.dispose();
        long[] hash = new long[4];
        int bit = 0;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                if (luma(small, x, y) > luma(small, x + 1, y)) {
                    hash[bit / 64] |= 1L << (bit % 64);
                }
                bit++;
            }
        }
        return hash;
    }

    private static int luma(BufferedImage image, int x, int y) {
        int rgb = image.getRGB(x, y);
        int red = (rgb >> 16) & 0xff;
        int green = (rgb >> 8) & 0xff;
        int blue = rgb & 0xff;
        return (red * 54 + green * 183 + blue * 19) >> 8;
    }

    private static int distance(long[] left, long[] right) {
        int count = 0;
        for (int i = 0; i < left.length; i++) {
            count += Long.bitCount(left[i] ^ right[i]);
        }
        return count;
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }

    private record Loaded(List<Shot> shots, Map<String, List<ObservedPoint>> observations) {
        static Loaded empty() {
            return new Loaded(List.of(), Map.of());
        }
    }

    private record ObservedPoint(double pixelX, double pixelY, double x, double y, double height) {
    }

    public record Measure(boolean found, double x, double y, double height,
                          double pixelX, double pixelY, String text) {
    }

    private record Shot(String name, String label, double x, double y, double yaw, long[] hash) {
        View view() {
            return new View(name, label, x, y, Math.round(Math.toDegrees(yaw) * 10d) / 10d);
        }
    }

    public record View(String name, String label, double x, double y, double yawDeg) {
    }
}
