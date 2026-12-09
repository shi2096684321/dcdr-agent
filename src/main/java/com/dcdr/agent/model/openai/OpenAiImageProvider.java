package com.dcdr.agent.model.openai;

import com.dcdr.agent.common.constant.ModelType;
import com.dcdr.agent.model.provider.ImageModelProvider;
import com.dcdr.agent.model.provider.ModelCallFailures;
import com.dcdr.agent.dto.ImageRequest;
import com.dcdr.agent.dto.ImageResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

/**
 * OpenAI 图片生成 Provider(模型名由配置提供)
 */
@Slf4j
public class OpenAiImageProvider implements ImageModelProvider {

    /** 单次生成请求的最大等待时长, 超时判定为失败以释放线程池线程 */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);

    private final WebClient webClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String name;
    private final String model;
    private final String defaultSize;

    public OpenAiImageProvider(String baseUrl, String apiKey, String model, String defaultSize, String name) {
        this(WebClient.builder().baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .defaultHeader("Content-Type", "application/json").build(), model, defaultSize, name);
    }

    /**
     * 复用外部构建的 WebClient（动态的自定义模型必须由 WebClientFactory 提供，
     * 避免每个用户配置各自建一套连接池）。
     */
    public OpenAiImageProvider(WebClient webClient, String model, String defaultSize, String name) {
        this.webClient = webClient;
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("图片模型未配置: agent.models.image 条目缺少 name");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("图片模型未配置: " + name + " 需在 agent.models.image 指定 model");
        }
        this.name = name;
        this.model = model;
        this.defaultSize = defaultSize != null ? defaultSize : "1024x1024";
    }

    @Override public String getName() { return name; }
    @Override public ModelType getType() { return ModelType.IMAGE; }
    @Override public String getLabel() { return model; }
    @Override public String getProvider() { return "openai"; }

    @Override
    public ImageResponse generate(ImageRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("prompt", request.getPrompt());
        body.put("n", 1);
        body.put("size", request.getSize() != null ? request.getSize() : defaultSize);
        if (request.getStyle() != null && !request.getStyle().isBlank()) {
            body.put("style", request.getStyle());
        }
        try {
            String resp = webClient.post().uri("/images/generations")
                    .bodyValue(body.toString())
                    .retrieve().bodyToMono(String.class)
                    .timeout(REQUEST_TIMEOUT)
                    .block();
            JsonNode root = mapper.readTree(resp);
            String imageUrl = root.path("data").path(0).path("url").asText();
            ImageResponse response = new ImageResponse();
            response.setId("gen_" + System.currentTimeMillis());
            response.setImageUrl(imageUrl);
            response.setThumbnailUrl(imageUrl);
            response.setPrompt(request.getPrompt());
            response.setModel(model);
            return response;
        } catch (Exception e) {
            if (ModelCallFailures.isInterrupted(e)) {
                Thread.currentThread().interrupt();
                log.info("OpenAI图片生成被中断: 原因={}", ModelCallFailures.reason(e));
                throw new RuntimeException("图片生成已取消", e);
            }
            if (ModelCallFailures.isTimeout(e)) {
                log.error("OpenAI图片生成超时({}s), 判定失败: 原因={}", REQUEST_TIMEOUT.getSeconds(),
                        ModelCallFailures.reason(e), e);
                throw new RuntimeException("图片生成超时, 请稍后重试", e);
            }
            log.error("OpenAI图片生成失败: 原因={}", ModelCallFailures.reason(e), e);
            throw new RuntimeException("图片生成失败: " + e.getMessage(), e);
        }
    }
}
