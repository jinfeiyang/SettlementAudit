package com.zjlt.preaudit.module.feedback.controller;

import com.zjlt.preaudit.common.api.PageResult;
import com.zjlt.preaudit.common.api.R;
import com.zjlt.preaudit.module.feedback.dto.FeedbackDtos;
import com.zjlt.preaudit.module.feedback.service.FeedbackService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Tag(name = "意见反馈")
@RestController
@RequestMapping("/feedback")
@RequiredArgsConstructor
public class FeedbackController {

    private final FeedbackService feedbackService;

    @Operation(summary = "提交反馈")
    @PostMapping
    public R<FeedbackDtos.FeedbackVO> submit(@Valid @RequestBody FeedbackDtos.CreateReq req) {
        return R.ok(feedbackService.submit(req));
    }

    @Operation(summary = "反馈分页（普通用户仅本人，项目经理可看全部）")
    @GetMapping
    public R<PageResult<FeedbackDtos.FeedbackVO>> page(@RequestParam(required = false) String status,
                                                       @RequestParam(required = false) String feedbackType,
                                                       @RequestParam(defaultValue = "false") boolean all,
                                                       @RequestParam(defaultValue = "1") long page,
                                                       @RequestParam(defaultValue = "10") long size) {
        return R.ok(feedbackService.page(status, feedbackType, all, page, size));
    }

    @Operation(summary = "回复反馈（仅项目经理）")
    @PostMapping("/{id}/reply")
    public R<FeedbackDtos.FeedbackVO> reply(@PathVariable Long id,
                                            @Valid @RequestBody FeedbackDtos.ReplyReq req) {
        return R.ok(feedbackService.reply(id, req));
    }

    @Operation(summary = "上传反馈截图")
    @PostMapping("/attachment")
    public R<FeedbackDtos.AttachmentVO> upload(@RequestParam("file") MultipartFile file) {
        return R.ok(feedbackService.uploadImage(file));
    }

    @Operation(summary = "读取反馈截图")
    @GetMapping("/attachment")
    public ResponseEntity<Resource> attachment(@RequestParam String path) {
        Path file = feedbackService.resolveAttachment(path);
        MediaType type = MediaType.APPLICATION_OCTET_STREAM;
        try {
            String probed = Files.probeContentType(file);
            if (probed != null) {
                type = MediaType.parseMediaType(probed);
            }
        } catch (IOException ignored) {
            // 类型探测失败时按二进制流返回，不影响图片内容
        }
        return ResponseEntity.ok()
                .contentType(type)
                .header("Cache-Control", "private, max-age=86400")
                .body(new FileSystemResource(file));
    }
}
