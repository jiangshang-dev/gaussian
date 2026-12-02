package com.heima.museum.localize;

import com.heima.museum.catalog.Angles;
import com.heima.museum.catalog.Descriptors;
import com.heima.museum.catalog.Hall;
import com.heima.museum.catalog.MuseumMap;
import com.heima.museum.catalog.Pose;
import com.heima.museum.catalog.Viewpoint;
import com.heima.museum.dto.LocalizationResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 粗定位到展厅，精定位到采样位姿。
 * 颜色通道按光照惩罚降权，人体和反光区域不参与结构打分。
 */
public final class VisualLocalizer {

    private static final double LOST_SCORE = 0.46;
    private static final double[] REGION_WEIGHT = {1.15, 1.05, 0.80, 0.55};
    private static final String[] REGION_NAME = {"地面", "墙面", "展柜", "文物"};

    private final MuseumMap map;
    private final ArtifactResolver artifacts;

    public VisualLocalizer(MuseumMap map) {
        this.map = map;
        this.artifacts = new ArtifactResolver(map);
    }

    public LocalizationResult localize(Observation observation) {
        if (observation.origin() == Observation.Origin.CAMERA) {
            return cameraDiagnostic(observation);
        }
        return match(observation);
    }

    private LocalizationResult match(Observation observation) {
        FusionWeights weights = FusionWeights.of(observation);
        List<Scored> scored = new ArrayList<>(map.viewpoints().size());
        for (Viewpoint viewpoint : map.viewpoints()) {
            double structure = structureScore(observation, viewpoint);
            double appearance = appearanceScore(observation, viewpoint);
            double temporal = temporalScore(observation, viewpoint);
            double score = weights.structureWeight() * structure
                    + 0.28 * weights.appearanceWeight() * appearance
                    + temporal;
            scored.add(new Scored(viewpoint, structure, appearance, temporal, score));
        }
        Scored best = scored.stream().max(Comparator.comparingDouble(Scored::score)).orElseThrow();
        List<HallScore> coarseHalls = rankBy(scored, true);
        List<HallScore> fineHalls = rankBy(scored, false);
        HallScore coarse = coarseHalls.get(0);
        double margin = coarseHalls.size() < 2 ? coarse.score : coarse.score - coarseHalls.get(1).score;
        boolean hallDisagree = !coarse.hallId.equals(best.viewpoint.hallId());

        boolean lost = best.score < LOST_SCORE || margin < 0.035;
        boolean tracking = best.temporal > 0.03;
        boolean interference = observation.personRatio() > 0.45
                || weights.lightingPenalty() > 0.45
                || observation.blur() > 0.45
                || observation.glare() > 0.45
                || hallDisagree;
        String status = lost ? "LOST" : (interference || margin < 0.08 ? "DEGRADED" : "OK");

        Pose pose = lost ? null : new Pose(best.viewpoint.x(), best.viewpoint.y(), best.viewpoint.yaw());
        Hall hall = lost ? null : map.hall(best.viewpoint.hallId());
        LocalizationResult.ArtifactHit artifact = pose == null ? null : artifacts.resolve(pose, observation);
        double confidence = confidence(best.score, margin, observation, lost);

        List<LocalizationResult.Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < Math.min(3, fineHalls.size()); i++) {
            HallScore item = fineHalls.get(i);
            Hall named = map.hall(item.hallId);
            candidates.add(new LocalizationResult.Candidate(
                    item.hallId,
                    named == null ? item.hallId : named.name(),
                    round(item.viewpoint.x()),
                    round(item.viewpoint.y()),
                    round(item.viewpoint.yaw()),
                    round(item.score)
            ));
        }

        List<String> stable = stableRegions(observation);
        return LocalizationResult.builder()
                .status(status)
                .origin(observation.origin().name())
                .hallId(hall == null ? null : hall.id())
                .hallName(hall == null ? null : hall.name())
                .pose(pose)
                .confidence(round(confidence))
                .matchScore(round(best.score))
                .margin(round(margin))
                .tracking(tracking && !lost)
                .artifact(artifact)
                .candidates(candidates)
                .stages(stages(observation, weights, coarse, coarseHalls, best, stable, status, artifact))
                .strategy(new LocalizationResult.Strategy(
                        round(weights.lightingPenalty()),
                        round(weights.appearanceWeight()),
                        round(weights.structureWeight()),
                        round(observation.personRatio()),
                        round(observation.glare()),
                        stable
                ))
                .advice(advice(status, observation, weights, stable, artifact, hall))
                .build();
    }

    private LocalizationResult cameraDiagnostic(Observation observation) {
        FusionWeights weights = FusionWeights.of(observation);
        List<String> stable = stableRegions(observation);
        String note = observation.cameraNote() == null ? "已读取上传图片" : observation.cameraNote();
        List<LocalizationResult.Stage> stages = List.of(
                new LocalizationResult.Stage("capture", "图像接入", note),
                new LocalizationResult.Stage("mask", "人流估计",
                        String.format(Locale.CHINA, "肤色像素占比 %.0f%%。正式在线链路这里换成 YOLO11 的人员框，建图阶段再用 SAM 2 补掩码。",
                                observation.personRatio() * 100)),
                new LocalizationResult.Stage("light", "光照估计",
                        String.format(Locale.CHINA, "亮度 %.2f，偏色 %.2f，高光占比 %.0f%%，对比度 %.2f。",
                                observation.brightness(), observation.colorCast(), observation.glare() * 100, observation.contrast())),
                new LocalizationResult.Stage("fuse", "通道权重",
                        String.format(Locale.CHINA, "若这帧进入地图检索，颜色权重 %.2f，结构权重 %.2f。光照惩罚 %.2f。",
                                weights.appearanceWeight(), weights.structureWeight(), weights.lightingPenalty())),
                new LocalizationResult.Stage("match", "地图检索",
                        "演示地图的描述子来自采样位姿，和真实照片不在同一个特征空间，因此拒绝给出位姿，避免认错展厅。接入 SuperPoint 特征库后仍走上面的融合打分。")
        );
        return LocalizationResult.builder()
                .status("LOST")
                .origin(observation.origin().name())
                .confidence(0d)
                .matchScore(0d)
                .margin(0d)
                .tracking(false)
                .candidates(List.of())
                .stages(stages)
                .strategy(new LocalizationResult.Strategy(
                        round(weights.lightingPenalty()),
                        round(weights.appearanceWeight()),
                        round(weights.structureWeight()),
                        round(observation.personRatio()),
                        round(observation.glare()),
                        stable
                ))
                .advice("这张照片已经做了光照和人流估计。当前演示没有这张图对应的 3DGS 特征库，所以不输出位置。")
                .build();
    }

    private List<LocalizationResult.Stage> stages(Observation observation, FusionWeights weights,
                                                  HallScore coarse, List<HallScore> halls, Scored best,
                                                  List<String> stable, String status,
                                                  LocalizationResult.ArtifactHit artifact) {
        Hall coarseHall = map.hall(coarse.hallId);
        String second = halls.size() < 2 ? "无" : hallName(halls.get(1).hallId);
        String artifactText;
        if ("LOST".equals(status)) {
            artifactText = "位姿被拒绝，不根据地图猜文物。";
        } else if (artifact == null) {
            artifactText = "前方视锥里没有登记文物，可能正对着墙面或连廊。";
        } else if (artifact.occluded()) {
            artifactText = "文物区域被挡住，仍按估计位姿关联到「" + artifact.name() + "」，距离约 "
                    + artifact.distance() + " 米。";
        } else {
            artifactText = "视锥内最匹配的是「" + artifact.name() + "」，距离约 " + artifact.distance() + " 米。";
        }
        return List.of(
                new LocalizationResult.Stage("mask", "动态掩码",
                        String.format(Locale.CHINA, "人员占比 %.0f%%，玻璃反光 %.0f%%。参与打分的稳定区域：%s。",
                                observation.personRatio() * 100, observation.glare() * 100, String.join("、", stable))),
                new LocalizationResult.Stage("light", "光照归一",
                        String.format(Locale.CHINA, "亮度 %.2f，偏色 %.2f。颜色权重降到 %.2f，结构权重 %.2f。",
                                observation.brightness(), observation.colorCast(),
                                weights.appearanceWeight(), weights.structureWeight())),
                new LocalizationResult.Stage("coarse", "粗定位",
                        String.format(Locale.CHINA, "结构分最高的区域是%s（%.2f），次高是%s。展厅分差 %.2f。",
                                coarseHall == null ? coarse.hallId : coarseHall.name(),
                                coarse.score, second, halls.size() < 2 ? coarse.score : coarse.score - halls.get(1).score)),
                new LocalizationResult.Stage("fine", "特征融合",
                        String.format(Locale.CHINA, "最佳采样点结构分 %.2f，外观分 %.2f，跟踪加分 %.2f，融合分 %.2f。",
                                best.structure, best.appearance, best.temporal, best.score)),
                new LocalizationResult.Stage("pose", "位姿解算",
                        "LOST".equals(status)
                                ? "融合分或展厅分差不够，丢弃本帧位姿，等待下一帧重定位。"
                                : String.format(Locale.CHINA, "采用采样位姿 x=%.1f，y=%.1f，朝向 %.0f°。正式系统在这之后做 PnP 和高斯渲染优化。",
                                best.viewpoint.x(), best.viewpoint.y(), Math.toDegrees(best.viewpoint.yaw()))),
                new LocalizationResult.Stage("artifact", "文物关联", artifactText)
        );
    }

    private String advice(String status, Observation observation, FusionWeights weights,
                          List<String> stable, LocalizationResult.ArtifactHit artifact, Hall hall) {
        if ("LOST".equals(status)) {
            return "这一帧不可靠。请转向展柜边缘或墙面，站稳一秒再看，系统会只用还露出来的静态区域重定位。";
        }
        if (artifact != null && artifact.occluded()) {
            return "前面有人挡住了文物。位置是靠" + String.join("、", stable) + "认出来的，正前方按地图是「" + artifact.name() + "」。";
        }
        if (weights.lightingPenalty() > 0.45) {
            return "灯光和建图时不一样，颜色通道已经降权，当前主要靠结构和"
                    + String.join("、", stable) + "定位。";
        }
        if (hall != null && "corridor".equals(hall.kind())) {
            return "你在" + hall.name() + "。往展厅里走几步，正对展柜后再认文物。";
        }
        if ("DEGRADED".equals(status)) {
            return "这一帧有干扰，位置可用，但建议再看一帧确认。";
        }
        return "静态区域清楚，本帧可以用来更新眼镜上的位置。";
    }

    private double structureScore(Observation observation, Viewpoint viewpoint) {
        double acc = 0;
        double weightSum = 0;
        for (int region = 0; region < Descriptors.REGIONS; region++) {
            double visible = observation.visibility().region(region);
            if (visible < 0.4) {
                continue;
            }
            int offset = region * Descriptors.REGION_DIM;
            double cos = Math.max(0, cosine(observation.structure(), offset, viewpoint.structure(), offset, Descriptors.REGION_DIM));
            double weight = REGION_WEIGHT[region] * visible;
            acc += weight * cos;
            weightSum += weight;
        }
        if (weightSum < 1e-6) {
            return 0;
        }
        return acc / weightSum;
    }

    private double appearanceScore(Observation observation, Viewpoint viewpoint) {
        return Math.max(0, cosine(observation.appearance(), 0, viewpoint.appearance(), 0, Descriptors.APPEARANCE_DIM));
    }

    private double temporalScore(Observation observation, Viewpoint viewpoint) {
        if (observation.prevX() == null || observation.prevY() == null || observation.prevYaw() == null) {
            return 0;
        }
        double dist = Math.hypot(viewpoint.x() - observation.prevX(), viewpoint.y() - observation.prevY());
        double yaw = Angles.diff(viewpoint.yaw(), observation.prevYaw());
        if (dist > 3.5 || yaw > Math.toRadians(75)) {
            return 0;
        }
        return Math.exp(-dist / 1.5) * Math.exp(-yaw / 0.9) * 0.1;
    }

    private List<HallScore> rankBy(List<Scored> scored, boolean structure) {
        List<Scored> ordered = new ArrayList<>(scored);
        ordered.sort(Comparator.comparingDouble(item -> -(structure ? item.structure : item.score)));
        List<HallScore> ranking = new ArrayList<>();
        for (Scored item : ordered) {
            boolean seen = false;
            for (HallScore hallScore : ranking) {
                if (hallScore.hallId.equals(item.viewpoint.hallId())) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                double value = structure ? item.structure : item.score;
                ranking.add(new HallScore(item.viewpoint.hallId(), item.viewpoint, value));
            }
        }
        return ranking;
    }

    private List<String> stableRegions(Observation observation) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < REGION_NAME.length; i++) {
            if (observation.visibility().region(i) >= 0.45) {
                names.add(REGION_NAME[i]);
            }
        }
        if (names.isEmpty()) {
            names.add("几乎没有");
        }
        return names;
    }

    private String hallName(String hallId) {
        Hall hall = map.hall(hallId);
        return hall == null ? hallId : hall.name();
    }

    private double confidence(double score, double margin, Observation observation, boolean lost) {
        if (lost) {
            return Math.max(0, Math.min(0.35, score * 0.4));
        }
        double value = score * 0.62 + Math.min(margin, 0.22) * 0.9;
        value *= 1 - observation.blur() * 0.28;
        value *= 1 - observation.personRatio() * 0.36;
        value *= 1 - Math.min(0.85, Math.abs(observation.brightness() - 0.55) * 1.1 + observation.colorCast() * 0.45) * 0.22;
        value *= 0.78 + 0.22 * observation.visibility().floor();
        return Math.max(0.22, Math.min(0.96, value));
    }

    private static double cosine(double[] left, int leftOffset, double[] right, int rightOffset, int length) {
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < length; i++) {
            double a = left[leftOffset + i];
            double b = right[rightOffset + i];
            dot += a * b;
            leftNorm += a * a;
            rightNorm += b * b;
        }
        if (leftNorm < 1e-8 || rightNorm < 1e-8) {
            return 0;
        }
        return dot / Math.sqrt(leftNorm * rightNorm);
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }

    private record Scored(Viewpoint viewpoint, double structure, double appearance, double temporal, double score) {
    }

    private record HallScore(String hallId, Viewpoint viewpoint, double score) {
    }
}
