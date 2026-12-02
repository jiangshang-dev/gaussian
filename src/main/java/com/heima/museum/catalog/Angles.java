package com.heima.museum.catalog;

public final class Angles {

    private Angles() {
    }

    public static double normalize(double yaw) {
        double value = yaw;
        while (value > Math.PI) {
            value -= Math.PI * 2;
        }
        while (value < -Math.PI) {
            value += Math.PI * 2;
        }
        return value;
    }

    public static double diff(double a, double b) {
        return Math.abs(normalize(a - b));
    }
}
