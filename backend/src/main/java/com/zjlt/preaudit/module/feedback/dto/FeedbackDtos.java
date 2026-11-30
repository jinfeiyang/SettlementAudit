package com.zjlt.preaudit.module.feedback.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 意见反馈 DTO
 */
public final class FeedbackDtos {

    private FeedbackDtos() {
    }

    public record FeedbackVO(Long id, Long userId, String username, String realName,
                             String feedbackType, String feedbackTypeName,
                             String title, String content, String contact, String pageUrl,
                             List<String> attachments, String status, String statusName,
                             String reply, String replyBy, LocalDateTime replyTime,
                             LocalDateTime createTime) {
    }

    public record CreateReq(@NotBlank(message = "请选择反馈类型") String feedbackType,
                            @NotBlank(message = "请填写问题标题") @Size(max = 200, message = "标题不超过 200 字") String title,
                            @NotBlank(message = "请描述具体问题") @Size(max = 2000, message = "问题描述不超过 2000 字") String content,
                            @Size(max = 100, message = "联系方式不超过 100 字") String contact,
                            @Size(max = 255) String pageUrl,
                            List<String> attachments) {
    }

    public record ReplyReq(@NotBlank(message = "请选择处理结果") String status,
                           @Size(max = 1000, message = "回复不超过 1000 字") String reply) {
    }

    /** 图片上传结果：path 为存储相对路径，url 为可直接访问的接口地址 */
    public record AttachmentVO(String path, String name, long size, String url) {
    }
}
