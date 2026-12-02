package com.heima.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 绑定 agentscope.ai.*，配置见 application-ai.yml。
 * AI 写作默认不启用记忆与压缩，开关集中放在配置文件里。
 */
@Data
@Component
@ConfigurationProperties(prefix = "agentscope.ai")
public class GaussianAiProperties {

    private Llm llm = new Llm();
    private Memory memory = new Memory();
    private Writing writing = new Writing();
    private Image image = new Image();

    /** OpenAI 兼容模型（vLLM / Ollama / DeepSeek 等） */
    @Data
    public static class Llm {
        private String baseUrl = "http://192.168.1.62:8000/v1";
        private String apiKey = "EMPTY";
        private String modelName = "Qwen3.5-35B-A3B-GPTQ-Int4";
        private boolean stream = true;
        private double temperature = 0.8;
        private int maxTokens = 4096;
    }

    /** 记忆与对话压缩，写作场景默认全部关闭 */
    @Data
    public static class Memory {
        /** true=保留会话记忆；写作场景建议 false */
        private boolean enabled = false;
        /** true=开启上下文压缩（仅记忆开启时有意义） */
        private boolean compactionEnabled = false;
        private int compactionTriggerMessages = 30;
        private int compactionKeepMessages = 10;
    }

    /** 写作行为配置 */
    @Data
    public static class Writing {
        private String workspace = "./.agentscope/glasses-guide";
        /** SSE 超时时间（秒） */
        private long timeoutSeconds = 300;
        /** 单次写作要求最大字数 */
        private int maxRequirementChars = 2000;
    }

    /** 封面 / 配图生成，使用 DashScope 多模态生成接口 */
    @Data
    public static class Image {
        /** 完整接口地址，例如 .../api/v1/services/aigc/multimodal-generation/generation */
        private String baseUrl = "https://token-plan.maas.qianwenaiapi.com/api/v1/services/aigc/multimodal-generation/generation";
        /** 留空时复用 LLM 的 api-key */
        private String apiKey = "";
        /** wan2.7-image-pro 更擅长生成无文字的均衡构图；qwen-image-3.0-pro 容易把标题画进图里 */
        private String modelName = "wan2.7-image-pro";
        /** 输出尺寸，微信封面建议 16:9，前端再按 2.35:1 裁切 */
        private String size = "1664*928";
        /** 一次生成的候选数量 */
        private int candidateCount = 4;
        /** 生成超时时间（秒） */
        private long timeoutSeconds = 240;
    }
}
