package com.zjlt.preaudit.module.feedback.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.zjlt.preaudit.common.api.PageResult;
import com.zjlt.preaudit.common.enums.Dict;
import com.zjlt.preaudit.common.exception.BizException;
import com.zjlt.preaudit.common.security.UserContext;
import com.zjlt.preaudit.common.security.UserPrincipal;
import com.zjlt.preaudit.module.feedback.dto.FeedbackDtos;
import com.zjlt.preaudit.module.feedback.entity.SysFeedback;
import com.zjlt.preaudit.module.feedback.mapper.SysFeedbackMapper;
import com.zjlt.preaudit.module.project.service.FileStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 意见反馈：提交（可附截图）、按人/按状态查询、项目经理回复处理。
 *
 * <p>权限口径：普通用户只能看到自己提交的反馈；项目经理可以查看全部并回复，
 * 避免反馈内容在项目之间横向传播。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FeedbackService {

    /** 截图允许的扩展名，其余一律拒绝，避免把可执行文件当图片存进附件目录 */
    private static final Set<String> IMAGE_EXT = Set.of("png", "jpg", "jpeg", "gif", "webp", "bmp");
    private static final long MAX_IMAGE_SIZE = 5L * 1024 * 1024;

    private final SysFeedbackMapper feedbackMapper;
    private final FileStorageService storage;

    @Transactional
    public FeedbackDtos.FeedbackVO submit(FeedbackDtos.CreateReq req) {
        UserPrincipal principal = UserContext.require();
        if (!Dict.FEEDBACK_BUG.equals(req.feedbackType()) && !Dict.FEEDBACK_DATA.equals(req.feedbackType())
                && !Dict.FEEDBACK_SUGGESTION.equals(req.feedbackType()) && !Dict.FEEDBACK_OTHER.equals(req.feedbackType())) {
            throw new BizException("不支持的反馈类型：" + req.feedbackType());
        }
        SysFeedback f = new SysFeedback();
        f.setUserId(principal.id());
        f.setUsername(principal.username());
        f.setRealName(principal.realName());
        f.setFeedbackType(req.feedbackType());
        f.setTitle(req.title().trim());
        f.setContent(req.content().trim());
        f.setContact(StringUtils.hasText(req.contact()) ? req.contact().trim() : null);
        f.setPageUrl(StringUtils.hasText(req.pageUrl()) ? req.pageUrl().trim() : null);
        f.setAttachments(joinPaths(req.attachments()));
        f.setStatus(Dict.FEEDBACK_PENDING);
        feedbackMapper.insert(f);
        log.info("收到反馈 id={} user={} type={}", f.getId(), principal.username(), f.getFeedbackType());
        return toVO(f);
    }

    public PageResult<FeedbackDtos.FeedbackVO> page(String status, String feedbackType, boolean all,
                                                    long page, long size) {
        UserPrincipal principal = UserContext.require();
        boolean scopeAll = principal.isManager() && all;
        Page<SysFeedback> p = new Page<>(Math.max(1, page), Math.min(100, Math.max(1, size)));
        LambdaQueryWrapper<SysFeedback> w = Wrappers.<SysFeedback>lambdaQuery()
                .eq(!scopeAll, SysFeedback::getUserId, principal.id())
                .eq(StringUtils.hasText(status), SysFeedback::getStatus, status)
                .eq(StringUtils.hasText(feedbackType), SysFeedback::getFeedbackType, feedbackType)
                .orderByDesc(SysFeedback::getId);
        feedbackMapper.selectPage(p, w);
        return PageResult.of(p, this::toVO);
    }

    @Transactional
    public FeedbackDtos.FeedbackVO reply(Long id, FeedbackDtos.ReplyReq req) {
        if (!UserContext.require().isManager()) {
            throw new BizException(403, "仅项目经理可处理反馈");
        }
        if (!Dict.FEEDBACK_PENDING.equals(req.status()) && !Dict.FEEDBACK_PROCESSING.equals(req.status())
                && !Dict.FEEDBACK_DONE.equals(req.status())) {
            throw new BizException("不支持的处理状态：" + req.status());
        }
        SysFeedback f = feedbackMapper.selectById(id);
        if (f == null) {
            throw new BizException(404, "反馈不存在：" + id);
        }
        f.setStatus(req.status());
        f.setReply(StringUtils.hasText(req.reply()) ? req.reply().trim() : null);
        f.setReplyBy(UserContext.username());
        f.setReplyTime(LocalDateTime.now());
        feedbackMapper.updateById(f);
        return toVO(f);
    }

    public FeedbackDtos.AttachmentVO uploadImage(MultipartFile file) {
        UserContext.require();
        if (file == null || file.isEmpty()) {
            throw new BizException(400, "请选择要上传的截图");
        }
        String original = StringUtils.hasText(file.getOriginalFilename()) ? file.getOriginalFilename() : "screenshot.png";
        String ext = ext(original);
        if (!IMAGE_EXT.contains(ext)) {
            throw new BizException(400, "仅支持 png/jpg/jpeg/gif/webp/bmp 格式的图片");
        }
        if (file.getSize() > MAX_IMAGE_SIZE) {
            throw new BizException(400, "图片不能超过 5MB");
        }
        String path;
        try (InputStream in = file.getInputStream()) {
            path = storage.save("feedback", original, in);
        } catch (IOException e) {
            throw new BizException("图片读取失败：" + e.getMessage());
        }
        return new FeedbackDtos.AttachmentVO(path, original, file.getSize(), "/api/feedback/attachment?path=" + path);
    }

    /** 读取截图文件；只允许访问 feedback 目录下的文件 */
    public Path resolveAttachment(String path) {
        if (!StringUtils.hasText(path) || !path.startsWith("feedback/")) {
            throw new BizException(400, "非法的附件路径");
        }
        Path file = storage.resolve(path);
        if (!file.toFile().exists()) {
            throw new BizException(404, "附件不存在");
        }
        return file;
    }

    private String joinPaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return null;
        }
        String joined = paths.stream().filter(StringUtils::hasText).map(String::trim)
                .filter(p -> p.startsWith("feedback/"))
                .reduce((a, b) -> a + "," + b).orElse("");
        return joined.isEmpty() ? null : (joined.length() > 1000 ? joined.substring(0, 1000) : joined);
    }

    private List<String> splitPaths(String paths) {
        if (!StringUtils.hasText(paths)) {
            return List.of();
        }
        return Arrays.stream(paths.split(",")).filter(StringUtils::hasText).toList();
    }

    private String ext(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private FeedbackDtos.FeedbackVO toVO(SysFeedback f) {
        return new FeedbackDtos.FeedbackVO(f.getId(), f.getUserId(), f.getUsername(), f.getRealName(),
                f.getFeedbackType(), Dict.feedbackType(f.getFeedbackType()),
                f.getTitle(), f.getContent(), f.getContact(), f.getPageUrl(),
                splitPaths(f.getAttachments()), f.getStatus(), Dict.feedbackStatus(f.getStatus()),
                f.getReply(), f.getReplyBy(), f.getReplyTime(), f.getCreateTime());
    }
}
