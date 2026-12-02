package com.heima.museum.localize;

/**
 * 光照越偏离正常展陈，颜色通道的权重越低，结构通道越占主导。
 */
public record FusionWeights(double lightingPenalty, double appearanceWeight, double structureWeight) {

    public static FusionWeights of(Observation observation) {
        double penalty = clamp(
                Math.abs(observation.brightness() - 0.55) * 1.35
                        + observation.colorCast() * 0.85
                        + observation.glare() * 0.45
        );
        double appearance = clamp(1 - penalty, 0.12, 1);
        double structure = 1 - appearance * 0.25;
        return new FusionWeights(penalty, appearance, structure);
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
