package com.dcdr.agent.model.zhipu;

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
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;

/**
 * 智谱图片生成 Provider(模型名由配置提供)
 */
@Slf4j
public class ZhipuImageProvider implements ImageModelProvider {

    /** 单次生成请求的最大等待时长, 超时判定为失败以释放线程池线程 */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(120);

    private final WebClient webClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String name;
    private final String model;

    public ZhipuImageProvider(String baseUrl, String apiKey, String model, String name) {
        this.webClient = WebClient.builder().baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .defaultHeader("Content-Type", "application/json").build();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("图片模型未配置: agent.models.image 条目缺少 name");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("图片模型未配置: " + name + " 需在 agent.models.image 指定 model");
        }
        this.name = name;
        this.model = model;
    }

    @Override public String getName() { return name; }
    @Override public ModelType getType() { return ModelType.IMAGE; }
    @Override public String getLabel() { return model; }
    @Override public String getProvider() { return "zhipu"; }

    @Override
    public ImageResponse generate(ImageRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("prompt", request.getPrompt());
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
                log.info("智谱图片生成被中断: 原因={}", ModelCallFailures.reason(e));
                throw new RuntimeException("图片生成已取消", e);
            }
            if (ModelCallFailures.isTimeout(e)) {
                log.error("智谱图片生成超时({}s), 判定失败: 原因={}", REQUEST_TIMEOUT.getSeconds(),
                        ModelCallFailures.reason(e), e);
                throw new RuntimeException("图片生成超时, 请稍后重试", e);
            }
            String raw = extractResponseBody(e);
            String bizMsg = parseBusinessError(raw);
            log.error("智谱图片生成失败: 原因={}{}", ModelCallFailures.reason(e), raw, e);
            throw new RuntimeException("图片生成失败: " + (bizMsg != null ? bizMsg : e.getMessage()), e);
        }
    }

    /** 从 WebClient 异常中提取服务端返回的原始错误体(纯文本), 便于排查 401 等 */
    private String extractResponseBody(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof WebClientResponseException wcre) {
                String b = wcre.getResponseBodyAsString();
                if (b != null && !b.isBlank()) {
                    return " [服务端返回: " + b + "]";
                }
                return " [HTTP " + wcre.getStatusCode() + "]";
            }
            t = t.getCause();
        }
        return "";
    }

    /** 解析平台返回的结构化业务错误(code+message); 非业务错误(如网络异常)返回 null, 继续走演示兜底 */
    private String parseBusinessError(String detail) {
        if (detail == null || detail.isBlank() || !detail.startsWith(" [服务端返回: ")) {
            return null;
        }
        String json = detail.substring(" [服务端返回: ".length(), detail.length() - 1);
        try {
            JsonNode root = mapper.readTree(json);
            if (root.has("code") && root.path("code").asText(null) != null) {
                return root.path("message").asText(root.path("code").asText());
            }
        } catch (Exception ignore) {
            // 非 JSON, 视为非结构化错误, 继续演示兜底
        }
        return null;
    }
}
