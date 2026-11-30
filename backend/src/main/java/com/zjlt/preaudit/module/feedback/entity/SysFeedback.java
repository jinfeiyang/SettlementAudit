package com.zjlt.preaudit.module.feedback.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.zjlt.preaudit.common.entity.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 意见反馈：用户上报问题，可附截图；项目经理回复并流转状态。
 */
@Getter
@Setter
@TableName("sys_feedback")
public class SysFeedback extends BaseEntity {

    private Long userId;
    private String username;
    private String realName;
    /** BUG 功能异常 / DATA 数据错误 / SUGGESTION 体验建议 / OTHER 其他 */
    private String feedbackType;
    private String title;
    private String content;
    private String contact;
    /** 提交时所在页面路由，便于复现 */
    private String pageUrl;
    /** 截图相对路径，逗号分隔 */
    private String attachments;
    /** PENDING 待处理 / PROCESSING 处理中 / DONE 已解决 */
    private String status;
    private String reply;
    private String replyBy;
    private LocalDateTime replyTime;
}
