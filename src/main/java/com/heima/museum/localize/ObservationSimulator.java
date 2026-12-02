package com.heima.museum.localize;

import com.heima.museum.catalog.Angles;
import com.heima.museum.catalog.Descriptors;
import com.heima.museum.catalog.Hall;
import com.heima.museum.catalog.MuseumMap;

/**
 * 代替 3DGS 渲染器和特征网络。
 * 它知道真实位姿，只负责生成观测；定位器收不到真实位姿。
 */
public final class ObservationSimulator {

    private final MuseumMap map;

    public ObservationSimulator(MuseumMap map) {
        this.map = map;
    }

    public Observation simulate(double x, double y, double yaw,
                                double brightness, double contrast, double colorCast,
                                double glare, double blur, double personRatio,
                                Double prevX, Double prevY, Double prevYaw) {
        Hall hall = map.hallAt(x, y);
        double safeYaw = Angles.normalize(yaw);
        double person = clamp01(personRatio);
        double safeGlare = clamp01(glare);
        double safeBlur = clamp01(blur);
        Visibility visibility = Visibility.of(person, safeGlare);

        double[] structure = Descriptors.structure(hall.index(), x, y, safeYaw);
        for (int region = 0; region < Descriptors.REGIONS; region++) {
            double visible = visibility.region(region);
            for (int i = 0; i < Descriptors.REGION_DIM; i++) {
                int index = region * Descriptors.REGION_DIM + i;
                double noise = Math.sin(index * 2.2 + person * 6.5 + region) * (1 - visible);
                structure[index] = structure[index] * visible + noise * 0.25;
                structure[index] += Math.sin(index * 1.7 + safeBlur * 4) * safeBlur * 0.45;
            }
        }

        double[] appearance = Descriptors.appearance(hall.index(), x, y);
        double safeBrightness = clamp01(brightness);
        double safeCast = clamp01(colorCast);
        for (int i = 0; i < appearance.length; i++) {
            appearance[i] = appearance[i] * (0.35 + safeBrightness)
                    + safeCast * Math.cos(i)
                    + safeGlare * 0.35;
        }

        return new Observation(
                Observation.Origin.SIMULATOR,
                structure,
                appearance,
                safeBrightness,
                clamp01(contrast),
                safeCast,
                safeGlare,
                safeBlur,
                person,
                visibility,
                prevX,
                prevY,
                prevYaw,
                null
        );
    }

    private static double clamp01(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
