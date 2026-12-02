package com.heima.museum.dto;

public record SimulateRequest(
        double x,
        double y,
        double yaw,
        double brightness,
        double colorCast,
        double glare,
        double blur,
        double personRatio,
        Double prevX,
        Double prevY,
        Double prevYaw
) {
}
