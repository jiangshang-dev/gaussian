package com.heima.museum.dto;

/**
 * 展厅平面坐标，单位米。yaw 为弧度，yawDeg 为角度，0 朝向 +x。
 * known 为 false 时，这一帧没有可靠坐标，x、y、yaw 都是 null。
 */
public record Coordinates(
        boolean known,
        Double x,
        Double y,
        Double yaw,
        Double yawDeg,
        String unit
) {

    public static Coordinates unknown() {
        return new Coordinates(false, null, null, null, null, "meter");
    }

    public static Coordinates of(double x, double y, double yaw) {
        return new Coordinates(true, round(x), round(y), round(yaw), round(Math.toDegrees(yaw)), "meter");
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}
