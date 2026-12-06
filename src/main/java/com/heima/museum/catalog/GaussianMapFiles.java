package com.heima.museum.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 读取一份放在目录里的高斯地图：map.json、hall.ply、features.bin。
 * 演示文件由 tools/generate_synthetic_gaussian_map.py 生成。
 */
public final class GaussianMapFiles {

    private static final ObjectMapper JSON = new ObjectMapper();

    private GaussianMapFiles() {
    }

    public static Summary load(Path directory) {
        Path dir = directory.toAbsolutePath().normalize();
        Path metaPath = dir.resolve("map.json");
        if (!Files.isRegularFile(metaPath)) {
            return Summary.missing(dir);
        }
        try {
            JsonNode meta = JSON.readTree(metaPath.toFile());
            String plyName = meta.path("files").path("ply").asText("hall.ply");
            String featureName = meta.path("files").path("features").asText("features.bin");
            Path ply = dir.resolve(plyName);
            Path features = dir.resolve(featureName);
            int plyCount = readPlyVertexCount(ply);
            float[] first = readFirstVertex(ply);
            FeatureHeader featureHeader = readFeatureHeader(features);
            if (plyCount != featureHeader.count) {
                throw new IOException("ply 点数 " + plyCount + " 与特征条数 " + featureHeader.count + " 不一致");
            }
            int declared = meta.path("gaussians").asInt(-1);
            if (declared >= 0 && declared != plyCount) {
                throw new IOException("map.json 写了 " + declared + " 个点，文件里是 " + plyCount);
            }
            return new Summary(
                    true,
                    meta.path("synthetic").asBoolean(false),
                    meta.path("photoTrained").asBoolean(true),
                    meta.path("hallId").asText(""),
                    meta.path("hallName").asText(""),
                    plyCount,
                    featureHeader.dim,
                    new double[]{first[0], first[1], first[2]},
                    meta.path("coordinate").asText(""),
                    meta.path("note").asText(""),
                    dir.toString(),
                    plyName,
                    featureName
            );
        } catch (IOException exception) {
            return Summary.broken(dir, exception.getMessage());
        }
    }

    private static int readPlyVertexCount(Path ply) throws IOException {
        try (InputStream input = Files.newInputStream(ply)) {
            StringBuilder header = new StringBuilder();
            int value;
            while ((value = input.read()) >= 0) {
                header.append((char) value);
                if (header.length() >= 12 && header.toString().endsWith("end_header\n")) {
                    break;
                }
                if (header.length() > 200_000) {
                    throw new IOException("ply 头过长");
                }
            }
            String text = header.toString();
            if (!text.contains("format binary_little_endian 1.0")) {
                throw new IOException("只读取 binary_little_endian ply");
            }
            for (String line : text.split("\n")) {
                if (line.startsWith("element vertex ")) {
                    return Integer.parseInt(line.substring("element vertex ".length()).trim());
                }
            }
            throw new IOException("ply 头里没有 element vertex");
        }
    }

    private static float[] readFirstVertex(Path ply) throws IOException {
        byte[] file = Files.readAllBytes(ply);
        int headerEnd = indexOfHeaderEnd(file);
        ByteBuffer buffer = ByteBuffer.wrap(file, headerEnd, Float.BYTES * 3).order(ByteOrder.LITTLE_ENDIAN);
        return new float[]{buffer.getFloat(), buffer.getFloat(), buffer.getFloat()};
    }

    private static int indexOfHeaderEnd(byte[] file) throws IOException {
        byte[] marker = "end_header\n".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i + marker.length <= file.length && i < 200_000; i++) {
            boolean match = true;
            for (int j = 0; j < marker.length; j++) {
                if (file[i + j] != marker[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i + marker.length;
            }
        }
        throw new IOException("ply 头没有结束");
    }

    private static FeatureHeader readFeatureHeader(Path features) throws IOException {
        try (InputStream input = Files.newInputStream(features)) {
            byte[] magic = input.readNBytes(7);
            if (!"GFEAT1\n".equals(new String(magic, StandardCharsets.US_ASCII))) {
                throw new IOException("特征文件头不是 GFEAT1");
            }
            byte[] counts = input.readNBytes(8);
            ByteBuffer buffer = ByteBuffer.wrap(counts).order(ByteOrder.LITTLE_ENDIAN);
            int count = buffer.getInt();
            int dim = buffer.getInt();
            long expected = 7L + 8L + (long) count * dim * Float.BYTES;
            if (Files.size(features) != expected) {
                throw new IOException("特征文件长度不符，期望 " + expected + " 字节");
            }
            return new FeatureHeader(count, dim);
        }
    }

    private record FeatureHeader(int count, int dim) {
    }

    public record Summary(
            boolean present,
            boolean synthetic,
            boolean photoTrained,
            String hallId,
            String hallName,
            int gaussians,
            int featureDim,
            double[] firstPoint,
            String coordinate,
            String note,
            String directory,
            String ply,
            String features
    ) {
        static Summary missing(Path dir) {
            return new Summary(false, false, false, "", "", 0, 0, new double[0], "",
                    "目录里还没有 map.json", dir.toString(), "", "");
        }

        static Summary broken(Path dir, String message) {
            return new Summary(false, false, false, "", "", 0, 0, new double[0], "",
                    message, dir.toString(), "", "");
        }
    }
}
