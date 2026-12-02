package com.heima.museum.localize;

/**
 * 一帧眼镜画面提完特征后的观测。定位器只看这份数据，看不到真实位姿。
 */
public record Observation(
        Origin origin,
        double[] structure,
        double[] appearance,
        double brightness,
        double contrast,
        double colorCast,
        double glare,
        double blur,
        double personRatio,
        Visibility visibility,
        Double prevX,
        Double prevY,
        Double prevYaw,
        String cameraNote
) {

    public enum Origin {
        SIMULATOR,
        CAMERA
    }
}
