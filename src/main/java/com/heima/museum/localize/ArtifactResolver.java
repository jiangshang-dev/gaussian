package com.heima.museum.localize;

import com.heima.museum.catalog.Artifact;
import com.heima.museum.catalog.MuseumMap;
import com.heima.museum.catalog.Pose;
import com.heima.museum.dto.LocalizationResult;

/**
 * 由估计位姿在静态地图里找正前方的文物。人挡住时仍按地图判断，并标成遮挡。
 */
public final class ArtifactResolver {

    private static final double MAX_DISTANCE = 4.8;
    private static final double MAX_ANGLE = Math.toRadians(34);

    private final MuseumMap map;

    public ArtifactResolver(MuseumMap map) {
        this.map = map;
    }

    public LocalizationResult.ArtifactHit resolve(Pose pose, Observation observation) {
        Artifact best = null;
        double bestScore = 0;
        double bestDistance = 0;
        for (Artifact artifact : map.artifacts()) {
            double dx = artifact.x() - pose.x();
            double dy = artifact.y() - pose.y();
            double forward = dx * Math.cos(pose.yaw()) + dy * Math.sin(pose.yaw());
            double right = -dx * Math.sin(pose.yaw()) + dy * Math.cos(pose.yaw());
            double distance = Math.hypot(dx, dy);
            if (forward < 0.6 || distance > MAX_DISTANCE) {
                continue;
            }
            double angle = Math.abs(Math.atan2(right, forward));
            if (angle > MAX_ANGLE) {
                continue;
            }
            double score = (1 - distance / MAX_DISTANCE) * (1 - angle / MAX_ANGLE);
            if (score > bestScore) {
                bestScore = score;
                best = artifact;
                bestDistance = distance;
            }
        }
        if (best == null) {
            return null;
        }
        boolean occluded = observation.personRatio() > 0.55 || observation.visibility().artifact() < 0.45;
        double confidence = bestScore * (occluded ? 0.72 : 1);
        confidence *= Math.max(0.35, 1 - observation.blur() * 0.4);
        return new LocalizationResult.ArtifactHit(
                best.id(),
                best.name(),
                best.era(),
                best.summary(),
                round(bestDistance),
                round(confidence),
                occluded
        );
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}
