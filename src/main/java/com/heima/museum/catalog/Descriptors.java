package com.heima.museum.catalog;

import java.util.Random;

/**
 * 演示用静态地图描述子。每个区域一组固定频率的傅里叶特征，
 * 近处位姿连续、远处位姿分开。正式环境换成 SuperPoint / 3DGS 描述子。
 */
public final class Descriptors {

    public static final int REGION_DIM = 16;
    public static final int REGIONS = 4;
    public static final int STRUCTURE_DIM = REGION_DIM * REGIONS;
    public static final int APPEARANCE_DIM = 8;

    private static final double[] FREQ_X = new double[STRUCTURE_DIM];
    private static final double[] FREQ_Y = new double[STRUCTURE_DIM];
    private static final double[] FREQ_YAW = new double[STRUCTURE_DIM];

    static {
        Random random = new Random(20260321L);
        for (int i = 0; i < STRUCTURE_DIM; i++) {
            FREQ_X[i] = random.nextGaussian() * 0.62;
            FREQ_Y[i] = random.nextGaussian() * 0.62;
            FREQ_YAW[i] = random.nextGaussian() * 0.85;
        }
    }

    private Descriptors() {
    }

    public static double[] structure(int hallIndex, double x, double y, double yaw) {
        double[] value = new double[STRUCTURE_DIM];
        for (int i = 0; i < STRUCTURE_DIM; i++) {
            int region = i / REGION_DIM;
            value[i] = Math.sin(
                    FREQ_X[i] * x
                            + FREQ_Y[i] * y
                            + FREQ_YAW[i] * yaw
                            + hallIndex * 2.15
                            + region * 0.83
                            + (i % REGION_DIM) * 0.17);
        }
        for (int region = 0; region < REGIONS; region++) {
            int base = region * REGION_DIM;
            value[base] += 0.85 * Math.tanh(x * 0.18);
            value[base + 1] += 0.85 * Math.tanh(y * 0.18);
            value[base + 2] += 0.95 * Math.sin(yaw);
            value[base + 3] += 0.95 * Math.cos(yaw);
        }
        return value;
    }

    public static double[] appearance(int hallIndex, double x, double y) {
        double[] value = new double[APPEARANCE_DIM];
        for (int i = 0; i < APPEARANCE_DIM; i++) {
            value[i] = Math.cos(hallIndex * 1.85 + i * 0.73 + x * 0.04 + y * 0.03);
        }
        return value;
    }
}
