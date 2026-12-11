package com.heima.museum.web;

import com.heima.museum.catalog.GaussianMapFiles;
import com.heima.museum.localize.ColmapCaptureLibrary;
import com.heima.museum.catalog.GaussianMapStore;
import com.heima.museum.dto.GuideRequest;
import com.heima.museum.dto.GuideResponse;
import com.heima.museum.dto.LocalizationResult;
import com.heima.museum.dto.LookResponse;
import com.heima.museum.dto.MuseumMapView;
import com.heima.museum.dto.SelfCheckCase;
import com.heima.museum.dto.SimulateRequest;
import com.heima.museum.service.GlassesGuideService;
import com.heima.museum.service.MuseumLocalizationService;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@AllArgsConstructor
@RestController
@RequestMapping("/api")
public class MuseumController {

    private final MuseumLocalizationService localizationService;
    private final GlassesGuideService guideService;
    private final GaussianMapStore gaussianMapStore;

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    @GetMapping("/museum/map")
    public MuseumMapView map() {
        return localizationService.mapView();
    }

    @GetMapping("/museum/gaussian-map")
    public GaussianMapFiles.Summary gaussianMap() {
        return gaussianMapStore.summary();
    }

    @PostMapping("/localize/simulate")
    public LocalizationResult simulate(@RequestBody SimulateRequest request) {
        return localizationService.simulate(request);
    }

    @GetMapping("/localize/registered")
    public List<ColmapCaptureLibrary.View> registered() {
        return localizationService.registeredViews();
    }

    @PostMapping("/localize/registered")
    public LocalizationResult registered(@RequestParam("name") String name) {
        return localizationService.registered(name);
    }

    @PostMapping("/localize/measure")
    public ColmapCaptureLibrary.Measure measure(@RequestParam("name") String name,
                                                @RequestParam("x") double x,
                                                @RequestParam("y") double y) {
        return localizationService.measure(name, x, y);
    }

    @PostMapping("/localize/frame")
    public LocalizationResult frame(@RequestParam("file") MultipartFile file) throws IOException {
        return localizationService.frame(file);
    }

    @PostMapping("/glasses/look")
    public LookResponse look(@RequestParam("file") MultipartFile file,
                             @RequestParam(value = "question", required = false) String question) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("没有拿到摄像头画面");
        }
        byte[] bytes = file.getBytes();
        LocalizationResult localization = localizationService.frame(bytes);
        String mediaType = file.getContentType() == null ? "image/jpeg" : file.getContentType();
        GuideResponse guide = guideService.look(bytes, mediaType, question, localization);
        return new LookResponse(localization.getCoordinates(), localization, guide);
    }

    @GetMapping("/localize/self-check")
    public List<SelfCheckCase> selfCheck() {
        return localizationService.selfCheck();
    }

    @PostMapping("/guide/speak")
    public GuideResponse speak(@RequestBody GuideRequest request) {
        return guideService.speak(request);
    }
}
