package com.heima.museum.service;

import com.heima.museum.catalog.Artifact;
import com.heima.museum.dto.GuideRequest;
import com.heima.museum.dto.GuideResponse;
import com.heima.museum.dto.LocalizationResult;
import com.heima.museum.dto.MuseumMapView;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * 讲解走 AgentScope。位姿只来自几何定位，模型只看画面和词条，不负责算位置。
 */
@Slf4j
@Service
public class GlassesGuideService {

    private final HarnessAgent glassesGuideAgent;
    private final MuseumLocalizationService localizationService;

    public GlassesGuideService(HarnessAgent glassesGuideAgent, MuseumLocalizationService localizationService) {
        this.glassesGuideAgent = glassesGuideAgent;
        this.localizationService = localizationService;
    }

    public GuideResponse speak(GuideRequest request) {
        GuideResponse fallback = localizationService.fallback(request);
        String question = request == null || !StringUtils.hasText(request.question())
                ? "用两句话介绍我正对着的文物。"
                : request.question().trim();
        if (question.length() > 200) {
            question = question.substring(0, 200);
        }
        try {
            Msg reply = call(question, request, fallback);
            String text = reply == null ? "" : reply.getTextContent();
            if (!StringUtils.hasText(text)) {
                return fallback;
            }
            return new GuideResponse(text.trim(), "agent", fallback.artifactName());
        } catch (Exception ex) {
            log.warn("讲解模型不可用，改用馆方词条：{}", ex.getMessage());
            return fallback;
        }
    }

    private Msg call(String question, GuideRequest request, GuideResponse fallback) {
        Artifact artifact = localizationService.officialArtifact(request);
        StringBuilder prompt = new StringBuilder();
        prompt.append("佩戴者的问题：").append(question).append('\n');
        prompt.append("定位状态：").append(request == null ? "LOST" : request.status()).append('\n');
        prompt.append("展厅：").append(request == null || request.hallName() == null ? "未知" : request.hallName()).append('\n');
        if (request != null && request.confidence() != null) {
            prompt.append(String.format(Locale.CHINA, "置信度：%.2f%n", request.confidence()));
        }
        prompt.append("是否被挡住：").append(request != null && request.occluded() ? "是" : "否").append('\n');
        if (artifact == null) {
            prompt.append("馆方词条：无。不要猜测文物名称。\n");
        } else {
            prompt.append("文物名称：").append(artifact.name()).append('\n');
            prompt.append("时代：").append(artifact.era()).append('\n');
            prompt.append("馆方词条：").append(artifact.summary()).append('\n');
        }
        prompt.append("若你无法确认，就说：").append(fallback.text());
        UserMessage message = new UserMessage(List.of(TextBlock.builder().text(prompt.toString()).build()));
        synchronized (glassesGuideAgent) {
            return glassesGuideAgent.call(List.of(message)).block(Duration.ofSeconds(90));
        }
    }

    /**
     * 摄像头这一帧。模型能看见画面，用来讲解；位置仍然只认几何定位结果。
     */
    public GuideResponse look(byte[] image, String mediaType, String question, LocalizationResult localization) {
        String ask = StringUtils.hasText(question) ? question.trim() : "我现在看着什么？";
        if (ask.length() > 200) {
            ask = ask.substring(0, 200);
        }
        String type = StringUtils.hasText(mediaType) ? mediaType : "image/jpeg";
        try {
            Msg reply = callWithImage(image, type, ask, localization);
            String text = reply == null ? "" : reply.getTextContent();
            if (!StringUtils.hasText(text)) {
                return lostSpeech();
            }
            String name = localization != null && localization.getArtifact() != null
                    ? localization.getArtifact().name() : null;
            return new GuideResponse(text.trim(), "agent", name);
        } catch (Exception ex) {
            log.warn("看图讲解失败：{}", ex.getMessage());
            String message = ex.getMessage() == null ? "" : ex.getMessage();
            if (message.contains("image") || message.contains("multimodal") || message.contains("vision")
                    || message.contains("Invalid") || message.contains("不支持")) {
                if (localization != null && localization.getCoordinates() != null && localization.getCoordinates().known()) {
                    return new GuideResponse(localization.getAdvice(), "no-vision", null);
                }
                return new GuideResponse(
                        "摄像头已经接上，但这边配置的对话模型没有看图能力，所以我不能根据画面讲解。几何定位也不会把这帧硬安到某个展厅。",
                        "no-vision",
                        null);
            }
            return lostSpeech();
        }
    }

    private Msg callWithImage(byte[] image, String mediaType, String question, LocalizationResult localization) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("佩戴者的问题：").append(question).append('\n');
        prompt.append("几何定位状态：").append(localization == null ? "LOST" : localization.getStatus()).append('\n');
        if (localization == null || localization.getPose() == null || "LOST".equals(localization.getStatus())) {
            prompt.append("几何定位没有给出展厅。不要说佩戴者在某个展厅，也不要编造坐标。\n");
        } else {
            prompt.append("几何定位展厅：").append(localization.getHallName()).append('\n');
            if (localization.getArtifact() != null) {
                prompt.append("几何定位认为正对：").append(localization.getArtifact().name()).append('\n');
            }
        }
        prompt.append("已登记文物，只有画面里明显就是其中一件时才能说出名字：\n");
        for (MuseumMapView.ArtifactView artifact : localizationService.mapView().artifacts()) {
            prompt.append("- ").append(artifact.name()).append("：").append(artifact.summary()).append('\n');
        }
        prompt.append("先说画面里实际看到的东西。看不清登记文物时直接说认不出，不要把眼前的杂物说成馆藏。");
        List<ContentBlock> blocks = new ArrayList<>();
        blocks.add(ImageBlock.builder()
                .source(Base64Source.builder()
                        .mediaType(mediaType)
                        .data(Base64.getEncoder().encodeToString(image))
                        .build())
                .build());
        blocks.add(TextBlock.builder().text(prompt.toString()).build());
        UserMessage message = new UserMessage(blocks);
        synchronized (glassesGuideAgent) {
            return glassesGuideAgent.call(List.of(message)).block(Duration.ofSeconds(90));
        }
    }

    private GuideResponse lostSpeech() {
        return new GuideResponse("这帧还对不上馆里已经建好的地图。我对着画面看不清已登记的文物。", "fallback", null);
    }
}
