package com.heima.museum.localize;

/**
 * 四个静态区域还能看见多少。人流和玻璃反光把对应区域的权重拉低。
 */
public record Visibility(double floor, double wall, double displayCase, double artifact) {

    public static Visibility of(double personRatio, double glare) {
        return new Visibility(
                clamp(1 - personRatio * 0.15),
                clamp(1 - personRatio * 0.35),
                clamp(1 - personRatio * 0.55 - glare * 0.30),
                clamp(1 - personRatio * 0.82 - glare * 0.25)
        );
    }

    public double region(int index) {
        return switch (index) {
            case 0 -> floor;
            case 1 -> wall;
            case 2 -> displayCase;
            default -> artifact;
        };
    }

    private static double clamp(double value) {
        return Math.max(0.02, Math.min(1, value));
    }
}
