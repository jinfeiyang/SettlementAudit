package com.zjlt.preaudit.module.ai.client;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.zjlt.preaudit.common.exception.BizException;
import com.zjlt.preaudit.common.util.JsonUtil;
import com.zjlt.preaudit.common.util.TextUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AI/解析服务客户端（FastAPI，独立进程）。
 * 设计原则：AI 不可用时主链路仍可跑通——解析/成文提供确定性降级。
 */
@Slf4j
@Component
public class AiServiceClient {

    private final RestClient restClient;
    /** 健康探测专用：短超时，避免 /settings 等管理接口被 AI 服务抖动拖慢 */
    private final RestClient probeClient;
    private final boolean enabled;

    public AiServiceClient(@Value("${preaudit.ai-service.base-url:http://localhost:8000}") String baseUrl,
                           @Value("${preaudit.ai-service.connect-timeout-ms:5000}") int connectTimeoutMs,
                           @Value("${preaudit.ai-service.read-timeout-ms:60000}") int readTimeoutMs,
                           @Value("${preaudit.ai-service.enabled:true}") boolean enabled) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();

        SimpleClientHttpRequestFactory probeFactory = new SimpleClientHttpRequestFactory();
        probeFactory.setConnectTimeout(Duration.ofMillis(Math.min(connectTimeoutMs, 1500)));
        probeFactory.setReadTimeout(Duration.ofMillis(3000));
        this.probeClient = RestClient.builder().baseUrl(baseUrl).requestFactory(probeFactory).build();
        this.enabled = enabled;
    }

    /**
     * AI 服务健康状态：区分「服务不可达」与「服务正常但 LLM 未配置」，
     * 供设置接口与前端提示定位问题，不参与任何核算逻辑。
     */
    public Health health() {
        if (!enabled) {
            return new Health(false, false, false, "AI 服务未启用（AI_SERVICE_ENABLED=false）");
        }
        try {
            Map<String, Object> body = probeClient.get()
                    .uri("/health")
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            boolean llm = body != null && Boolean.TRUE.equals(body.get("llm_configured"));
            boolean oda = body != null && Boolean.TRUE.equals(body.get("oda_configured"));
            return new Health(true, llm, oda, llm ? "AI 服务正常" : "AI 服务可达，但大模型未配置（AI_LLM_BASE_URL / AI_LLM_API_KEY）");
        } catch (Exception e) {
            log.warn("AI 服务健康探测失败: {}", e.getMessage());
            return new Health(false, false, false, "AI 服务不可达：" + e.getMessage());
        }
    }

    /** AI 服务健康探测结果 */
    public record Health(boolean reachable, boolean llmConfigured, boolean odaConfigured, String message) {
    }

    /** DXF/DWG 矢量解析与量算 */
    public Optional<Map<String, Object>> parseDrawing(Path file, String filename) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("file", new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            });
            Map<String, Object> result = restClient.post()
                    .uri("/parse/dxf")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            return Optional.ofNullable(result);
        } catch (IOException e) {
            log.warn("读取图纸失败: {}", e.getMessage());
            return Optional.empty();
        } catch (Exception e) {
            log.warn("AI 服务图纸解析不可用: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 按人工编辑后的材料表重新解析：AI 服务重新计算归纳统计、光缆长度与解析摘要。
     */
    public Optional<Map<String, Object>> parseDrawingEdited(Path file, String filename,
                                                             List<Map<String, Object>> materials) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("file", new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            });
            form.add("materials", JsonUtil.toJson(materials));
            Map<String, Object> result = restClient.post()
                    .uri("/parse/dxf-edited")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            return Optional.ofNullable(result);
        } catch (IOException e) {
            log.warn("读取图纸失败: {}", e.getMessage());
            return Optional.empty();
        } catch (Exception e) {
            log.warn("AI 服务材料表重算不可用: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 图纸出图：format=dxf 返回转换后的 DXF（前端交互渲染），format=svg 返回服务端渲染快照。
     * 转换失败（未装 ODA、图纸版本不兼容、加密）由 AI 服务返回 422 + 原因，此处转成可读异常。
     */
    public Optional<DrawingData> renderDrawing(Path file, String filename, String format,
                                               int widthMm, int heightMm) {
        if (!enabled) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("file", new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            });
            ResponseEntity<byte[]> resp = restClient.post()
                    .uri(builder -> builder.path("/render/drawing")
                            .queryParam("format", format)
                            .queryParam("width_mm", widthMm)
                            .queryParam("height_mm", heightMm)
                            .build())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .toEntity(byte[].class);
            MediaType contentType = resp.getHeaders().getContentType();
            String cache = resp.getHeaders().getFirst("X-Cache");
            return Optional.of(new DrawingData(resp.getBody(),
                    contentType == null ? MediaType.APPLICATION_OCTET_STREAM_VALUE : contentType.toString(),
                    cache));
        } catch (IOException e) {
            log.warn("读取图纸失败: {}", e.getMessage());
            return Optional.empty();
        } catch (RestClientResponseException e) {
            // 4xx/5xx：把 AI 服务给出的具体原因带回前端（例如未安装 ODA）
            throw new BizException(422, e.getResponseBodyAsString().isBlank()
                    ? "图纸转换失败" : TextUtil.truncate(e.getResponseBodyAsString(), 800));
        } catch (Exception e) {
            log.warn("AI 服务出图不可用: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 出图结果：字节内容 + MIME + AI 侧缓存命中标记（hit/miss） */
    public record DrawingData(byte[] data, String contentType, String cacheHit) {
    }

    /** LLM 网关（元景/vLLM）：失败返回 empty，由调用方降级为模板文案 */
    public Optional<ChatResp> chat(String taskType, String prompt, Map<String, Object> context) {
        return Optional.ofNullable(chatDetailed(taskType, prompt, context).resp());
    }

    /**
     * LLM 调用并带回失败原因，便于把「为什么没有 AI 归因」落库供运维定位。
     * 失败原因码：AI_SERVICE_DISABLED / SERVICE_UNAVAILABLE / LLM_NOT_CONFIGURED /
     * RATE_LIMITED / CALL_FAILED / EMPTY_RESPONSE。
     */
    public ChatOutcome chatDetailed(String taskType, String prompt, Map<String, Object> context) {
        if (!enabled) {
            return ChatOutcome.fail(ChatOutcome.AI_SERVICE_DISABLED, "AI 服务未启用（AI_SERVICE_ENABLED=false）");
        }
        try {
            ChatResp resp = restClient.post()
                    .uri("/llm/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("task_type", taskType, "prompt", prompt,
                            "context", context == null ? Map.of() : context))
                    .retrieve()
                    .body(ChatResp.class);
            if (resp == null || resp.content() == null || resp.content().isBlank()) {
                return ChatOutcome.fail(ChatOutcome.EMPTY_RESPONSE, "模型返回空内容");
            }
            return ChatOutcome.ok(resp);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String detail = detailOf(e.getResponseBodyAsString());
            // 503 由 AI 服务在 LLM 未配置时抛出；429 为网关限流；两者单独区分，避免和网络故障混为一谈
            if (status == 503) {
                return ChatOutcome.fail(ChatOutcome.LLM_NOT_CONFIGURED,
                        detail.isBlank() ? "大模型未配置（AI_LLM_BASE_URL / AI_LLM_API_KEY）" : detail);
            }
            if (status == 429) {
                return ChatOutcome.fail(ChatOutcome.RATE_LIMITED,
                        detail.isBlank() ? "大模型网关限流（429），请稍后重新核查" : detail);
            }
            log.warn("LLM 网关调用失败（{}）：HTTP {}", taskType, status);
            return ChatOutcome.fail(ChatOutcome.CALL_FAILED, detail.isBlank() ? "HTTP " + status : detail);
        } catch (Exception e) {
            log.warn("LLM 网关不可用（{}）：{}", taskType, e.getMessage());
            return ChatOutcome.fail(ChatOutcome.SERVICE_UNAVAILABLE,
                    "AI 服务不可达：" + TextUtil.truncate(e.getMessage(), 200));
        }
    }

    /** 解析 FastAPI 错误体 {"detail": "..."} 取可读原因；非 JSON 时回退原文 */
    private String detailOf(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            Object detail = JsonUtil.toMap(body).get("detail");
            if (detail != null && !String.valueOf(detail).isBlank()) {
                return TextUtil.truncate(String.valueOf(detail), 200);
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体，走下面的原文截断
        }
        return TextUtil.truncate(body, 200);
    }

    /** LLM 调用结果：成功带内容，失败带原因码与可读原因 */
    public record ChatOutcome(ChatResp resp, String errorCode, String errorMessage) {

        public static final String AI_SERVICE_DISABLED = "AI_SERVICE_DISABLED";
        public static final String SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE";
        public static final String LLM_NOT_CONFIGURED = "LLM_NOT_CONFIGURED";
        public static final String RATE_LIMITED = "RATE_LIMITED";
        public static final String CALL_FAILED = "CALL_FAILED";
        public static final String EMPTY_RESPONSE = "EMPTY_RESPONSE";

        public static ChatOutcome ok(ChatResp resp) {
            return new ChatOutcome(resp, null, null);
        }

        public static ChatOutcome fail(String code, String message) {
            return new ChatOutcome(null, code, message);
        }

        public boolean ok() {
            return resp != null;
        }
    }

    public record ChatResp(String content, String model,
                           @JsonProperty("tokens_used") Integer tokensUsed) {
    }

    public static Map<String, Object> asMap(Object value) {
        return JsonUtil.toMap(JsonUtil.toJson(value));
    }
}
