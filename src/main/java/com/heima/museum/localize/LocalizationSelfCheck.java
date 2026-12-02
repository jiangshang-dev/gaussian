package com.heima.museum.localize;

import com.heima.museum.catalog.Angles;
import com.heima.museum.catalog.MuseumMap;
import com.heima.museum.dto.LocalizationResult;
import com.heima.museum.dto.SelfCheckCase;

import java.util.ArrayList;
import java.util.List;

/**
 * 固定场景自检：正常灯光、关灯、人流、两者叠加，以及一组不在地图上的随机特征。
 */
public final class LocalizationSelfCheck {

    private LocalizationSelfCheck() {
    }

    public static List<SelfCheckCase> run(MuseumMap map) {
        ObservationSimulator simulator = new ObservationSimulator(map);
        VisualLocalizer localizer = new VisualLocalizer(map);
        List<SelfCheckCase> cases = new ArrayList<>();
        cases.add(scripted(simulator, localizer, "正常展陈，正对后母戊鼎",
                6.2, 4.5, 0, 0.58, 0.06, 0.08, 0, 0, "houmuwu", 0.85, 26));
        cases.add(scripted(simulator, localizer, "局部关灯，颜色通道应降权",
                6.2, 4.5, 0, 0.16, 0.48, 0.08, 0.05, 0.05, "houmuwu", 0.85, 26));
        cases.add(scripted(simulator, localizer, "人流遮挡，改靠地面和墙面",
                6.2, 4.5, 0, 0.58, 0.06, 0.1, 0.05, 0.75, "houmuwu", 1.25, 30));
        cases.add(scripted(simulator, localizer, "关灯加人流，仍应留在青铜厅",
                6.2, 4.5, 0, 0.18, 0.4, 0.35, 0.15, 0.8, "houmuwu", 1.35, 35));
        cases.add(scripted(simulator, localizer, "书画厅，正对清明上河图",
                21.2, 4.5, 0, 0.6, 0.08, 0.1, 0, 0.1, "qingming", 0.85, 26));
        cases.add(scripted(simulator, localizer, "陶瓷厅，正对萧何梅瓶",
                6.0, 16.5, 0, 0.58, 0.06, 0.08, 0, 0, "xiaohe", 0.85, 26));
        cases.add(lostCase(localizer));
        return cases;
    }

    private static SelfCheckCase scripted(ObservationSimulator simulator, VisualLocalizer localizer,
                                          String name, double x, double y, double yaw,
                                          double brightness, double colorCast, double glare,
                                          double blur, double person, String artifactId,
                                          double maxPositionError, double maxYawError) {
        Observation observation = simulator.simulate(x, y, yaw, brightness, 0.5, colorCast, glare, blur, person, null, null, null);
        LocalizationResult result = localizer.localize(observation);
        Double positionError = null;
        Double yawError = null;
        if (result.getPose() != null) {
            positionError = Math.hypot(result.getPose().x() - x, result.getPose().y() - y);
            yawError = Math.toDegrees(Angles.diff(result.getPose().yaw(), yaw));
            result.setPositionError(round(positionError));
            result.setYawErrorDeg(round(yawError));
        }
        boolean located = !"LOST".equals(result.getStatus());
        boolean artifactOk = result.getArtifact() != null && artifactId.equals(result.getArtifact().id());
        boolean accurate = positionError != null && positionError <= maxPositionError
                && yawError != null && yawError <= maxYawError;
        boolean pass = located && artifactOk && accurate;
        String detail = result.getHallName() + " / "
                + (result.getArtifact() == null ? "未关联文物" : result.getArtifact().name())
                + " / score=" + result.getMatchScore()
                + " / " + result.getAdvice();
        return new SelfCheckCase(name, result.getStatus(), result.getHallName(),
                result.getArtifact() == null ? null : result.getArtifact().name(),
                positionError == null ? null : round(positionError),
                yawError == null ? null : round(yawError),
                result.getConfidence(), pass, detail);
    }

    private static SelfCheckCase lostCase(VisualLocalizer localizer) {
        double[] structure = new double[Descriptors()];
        double[] appearance = new double[8];
        for (int i = 0; i < structure.length; i++) {
            structure[i] = Math.sin(i * 12.3 + 2.2);
        }
        for (int i = 0; i < appearance.length; i++) {
            appearance[i] = Math.cos(i * 4.4);
        }
        Observation observation = new Observation(
                Observation.Origin.SIMULATOR,
                structure,
                appearance,
                0.5,
                0.4,
                0.1,
                0.05,
                0,
                0.1,
                Visibility.of(0.1, 0.05),
                null,
                null,
                null,
                null
        );
        LocalizationResult result = localizer.localize(observation);
        boolean pass = "LOST".equals(result.getStatus()) && result.getPose() == null;
        return new SelfCheckCase("随机特征，应该拒绝定位", result.getStatus(), result.getHallName(),
                null, null, null, result.getConfidence(), pass, result.getAdvice());
    }

    private static int Descriptors() {
        return com.heima.museum.catalog.Descriptors.STRUCTURE_DIM;
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}
