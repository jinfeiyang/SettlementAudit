package com.zjlt.preaudit.module.system.controller;

import com.zjlt.preaudit.common.api.R;
import com.zjlt.preaudit.module.ai.client.AiServiceClient;
import com.zjlt.preaudit.module.system.service.AiSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI 功能运行时设置 */
@Tag(name = "系统设置")
@RestController
@RequestMapping("/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final AiSettingsService aiSettingsService;
    private final AiServiceClient aiClient;

    /** 开关状态 + AI 服务健康状态：让前端能区分「未启用 / 服务不可达 / 大模型未配置」 */
    @Operation(summary = "查询 AI 设置")
    @GetMapping
    public R<SettingsVO> get() {
        AiServiceClient.Health health = aiClient.health();
        SettingsVO vo = new SettingsVO();
        vo.setLlmAttributionEnabled(aiSettingsService.isLlmAttributionEnabled());
        vo.setReportAiEnabled(aiSettingsService.isReportAiEnabled());
        vo.setAiServiceReachable(health.reachable());
        vo.setLlmConfigured(health.llmConfigured());
        vo.setOdaConfigured(health.odaConfigured());
        vo.setAiStatus(aiStatusOf(health));
        vo.setAiStatusMessage(health.message());
        return R.ok(vo);
    }

    /** 状态码：OK 全部就绪 / AI_SERVICE_DISABLED 服务开关关闭 / SERVICE_UNAVAILABLE 服务不可达 / LLM_NOT_CONFIGURED 可达但无模型 */
    private String aiStatusOf(AiServiceClient.Health health) {
        if (!health.reachable()) {
            return aiSettingsService.isAiServiceEnabled() ? "SERVICE_UNAVAILABLE" : "AI_SERVICE_DISABLED";
        }
        return health.llmConfigured() ? "OK" : "LLM_NOT_CONFIGURED";
    }

    @Operation(summary = "更新 AI 设置")
    @PutMapping
    public R<SettingsVO> update(@RequestBody SettingsVO body) {
        aiSettingsService.setLlmAttributionEnabled(body.isLlmAttributionEnabled());
        aiSettingsService.setReportAiEnabled(body.isReportAiEnabled());
        return get();
    }

    @Data
    public static class SettingsVO {
        private boolean llmAttributionEnabled;
        private boolean reportAiEnabled;
        /** OK / AI_SERVICE_DISABLED / SERVICE_UNAVAILABLE / LLM_NOT_CONFIGURED */
        private String aiStatus;
        private String aiStatusMessage;
        private boolean aiServiceReachable;
        private boolean llmConfigured;
        private boolean odaConfigured;
    }
}
