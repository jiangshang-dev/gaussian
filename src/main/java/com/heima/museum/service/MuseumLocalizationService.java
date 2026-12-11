package com.heima.museum.service;

import com.heima.museum.catalog.Angles;
import com.heima.museum.catalog.Artifact;
import com.heima.museum.catalog.Hall;
import com.heima.museum.catalog.MuseumMap;
import com.heima.museum.dto.Coordinates;
import com.heima.museum.dto.GuideRequest;
import com.heima.museum.dto.GuideResponse;
import com.heima.museum.dto.LocalizationResult;
import com.heima.museum.dto.MuseumMapView;
import com.heima.museum.dto.SelfCheckCase;
import com.heima.museum.dto.SimulateRequest;
import com.heima.museum.localize.ColmapCaptureLibrary;
import com.heima.museum.localize.FrameFeatureExtractor;
import com.heima.museum.localize.LocalizationSelfCheck;
import com.heima.museum.localize.Observation;
import com.heima.museum.localize.ObservationSimulator;
import com.heima.museum.localize.VisualLocalizer;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

@Slf4j
@Service
public class MuseumLocalizationService {

    private final MuseumMap map = MuseumMap.create();
    private final ObservationSimulator simulator = new ObservationSimulator(map);
    private final VisualLocalizer localizer = new VisualLocalizer(map);
    private final FrameFeatureExtractor frames = new FrameFeatureExtractor();
    private final ColmapCaptureLibrary captures;

    public MuseumLocalizationService(ColmapCaptureLibrary captures) {
        this.captures = captures;
    }

    @PostConstruct
    void logSelfCheck() {
        List<SelfCheckCase> cases = LocalizationSelfCheck.run(map);
        long pass = cases.stream().filter(SelfCheckCase::pass).count();
        log.info("视觉定位自检 {}/{}", pass, cases.size());
        for (SelfCheckCase item : cases) {
            log.info("自检 {} status={} artifact={} err={}m pass={}",
                    item.name(), item.status(), item.artifactName(), item.positionError(), item.pass());
        }
    }

    public MuseumMapView mapView() {
        List<MuseumMapView.HallView> halls = map.halls().stream()
                .map(hall -> new MuseumMapView.HallView(hall.id(), hall.name(), hall.kind(),
                        hall.x0(), hall.y0(), hall.x1(), hall.y1()))
                .toList();
        List<MuseumMapView.ArtifactView> artifacts = map.artifacts().stream()
                .map(item -> new MuseumMapView.ArtifactView(item.id(), item.hallId(), item.name(),
                        item.era(), item.x(), item.y(), item.summary()))
                .toList();
        return new MuseumMapView(MuseumMap.WIDTH, MuseumMap.HEIGHT, halls, artifacts);
    }

    public LocalizationResult simulate(SimulateRequest request) {
        validate(request.brightness(), "亮度");
        validate(request.colorCast(), "偏色");
        validate(request.glare(), "反光");
        validate(request.blur(), "模糊");
        validate(request.personRatio(), "人流比例");
        Observation observation = simulator.simulate(
                request.x(), request.y(), request.yaw(),
                request.brightness(), 0.5, request.colorCast(),
                request.glare(), request.blur(), request.personRatio(),
                request.prevX(), request.prevY(), request.prevYaw());
        LocalizationResult result = localizer.localize(observation);
        if (result.getPose() != null) {
            result.setPositionError(round(Math.hypot(result.getPose().x() - request.x(), result.getPose().y() - request.y())));
            result.setYawErrorDeg(round(Math.toDegrees(Angles.diff(result.getPose().yaw(), request.yaw()))));
        }
        return withCoordinates(result);
    }

    public LocalizationResult frame(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请上传一张 jpg 或 png");
        }
        return frame(file.getBytes());
    }

    public LocalizationResult frame(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("请上传一张 jpg 或 png");
        }
        LocalizationResult known = captures.match(bytes);
        if (known != null) {
            return known;
        }
        return withCoordinates(localizer.localize(frames.extract(new java.io.ByteArrayInputStream(bytes))));
    }

    private LocalizationResult withCoordinates(LocalizationResult result) {
        if (result.getPose() == null || "LOST".equals(result.getStatus())) {
            result.setCoordinates(Coordinates.unknown());
            result.setPose(null);
        } else {
            result.setCoordinates(Coordinates.of(result.getPose().x(), result.getPose().y(), result.getPose().yaw()));
        }
        return result;
    }

    public List<ColmapCaptureLibrary.View> registeredViews() {
        return captures.views();
    }

    public LocalizationResult registered(String name) {
        return captures.localize(name);
    }

    public ColmapCaptureLibrary.Measure measure(String name, double pixelX, double pixelY) {
        return captures.measure(name, pixelX, pixelY);
    }

    public List<SelfCheckCase> selfCheck() {
        return LocalizationSelfCheck.run(map);
    }

    public Artifact officialArtifact(GuideRequest request) {
        if (request == null || "LOST".equals(request.status())) {
            return null;
        }
        return map.artifact(request.artifactId());
    }

    public Hall hall(String hallId) {
        return map.hall(hallId);
    }

    public GuideResponse fallback(GuideRequest request) {
        Artifact artifact = officialArtifact(request);
        if (request == null || artifact == null || "LOST".equals(request.status())) {
            return new GuideResponse("我这会儿还没看清你在哪。对着展柜或者墙面停一下，我再认一次。", "fallback", null);
        }
        String summary = clip(artifact.summary(), 70);
        String text;
        if (request.occluded()) {
            text = "前面有人挡住了一部分。按地图看，你正对着的是" + artifact.name() + "。" + summary;
        } else if (request.confidence() != null && request.confidence() < 0.45) {
            text = "我大概认出来了，你在" + emptyHall(request.hallName()) + "，正前方像是" + artifact.name() + "。" + summary;
        } else {
            text = "你现在在" + emptyHall(request.hallName()) + "，正前方是" + artifact.name() + "。" + summary;
        }
        return new GuideResponse(text, "fallback", artifact.name());
    }

    private static String emptyHall(String hallName) {
        return hallName == null || hallName.isBlank() ? "展厅里" : hallName;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "。";
    }

    private static void validate(double value, String name) {
        if (Double.isNaN(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(name + "要在 0 到 1 之间");
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000d) / 1000d;
    }
}
