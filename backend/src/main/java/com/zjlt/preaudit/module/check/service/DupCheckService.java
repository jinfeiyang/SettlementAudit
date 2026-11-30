package com.zjlt.preaudit.module.check.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.zjlt.preaudit.common.enums.Dict;
import com.zjlt.preaudit.common.util.TextUtil;
import com.zjlt.preaudit.module.boq.entity.BoqFixedSegment;
import com.zjlt.preaudit.module.boq.mapper.BoqFixedSegmentMapper;
import com.zjlt.preaudit.module.issue.entity.Issue;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * B4 重复计费识别：把表七逐段明细里标记为疑似重复的段落，汇总成疑点。
 *
 * <p>重复计费在通信结算里主要表现为同一段落被拆成两行报量：起止点反转（A→B 与 B→A）
 * 或名称高度相似。导入时已按去重键分组落到 {@code boq_fixed_segment.dup_group}，
 * 这里按组生成「低风险」提示疑点，只提示不核减金额——名称相似不等于一定重复，
 * 必须由复核人员确认后再调整。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DupCheckService {

    private final BoqFixedSegmentMapper fixedSegmentMapper;

    public List<Issue> check(Long projectId) {
        List<BoqFixedSegment> segments = fixedSegmentMapper.selectList(
                Wrappers.<BoqFixedSegment>lambdaQuery()
                        .eq(BoqFixedSegment::getProjectId, projectId)
                        .gt(BoqFixedSegment::getDupGroup, 0)
                        .orderByAsc(BoqFixedSegment::getDupGroup)
                        .orderByAsc(BoqFixedSegment::getRowNo));
        if (segments.isEmpty()) {
            return List.of();
        }
        Map<Integer, List<BoqFixedSegment>> groups = new LinkedHashMap<>();
        for (BoqFixedSegment segment : segments) {
            groups.computeIfAbsent(segment.getDupGroup(), k -> new ArrayList<>()).add(segment);
        }
        List<Issue> issues = new ArrayList<>();
        groups.forEach((group, rows) -> {
            if (rows.size() > 1) {
                issues.add(buildIssue(projectId, group, rows));
            }
        });
        log.info("项目 {} 表七疑似重复 {} 组，生成重复计费疑点 {} 条", projectId, groups.size(), issues.size());
        return issues;
    }

    private Issue buildIssue(Long projectId, Integer group, List<BoqFixedSegment> rows) {
        BoqFixedSegment first = rows.get(0);
        String name = TextUtil.nullToEmpty(first.getSegmentName());
        String dupType = rows.stream().map(BoqFixedSegment::getDupType)
                .filter(Objects::nonNull).findFirst().orElse("");
        if (dupType.isEmpty()) {
            dupType = first.getDedupKey() == null ? "" : first.getDedupKey();
        }
        String typeLabel = "REVERSED".equals(dupType) ? "起止点反转" : "名称高度相似";
        String rowRef = rows.stream().map(r -> String.valueOf(r.getRowNo())).reduce((a, b) -> a + "、" + b).orElse("-");
        BigDecimal amount = rows.stream().map(BoqFixedSegment::getAmount)
                .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal length = rows.stream().map(BoqFixedSegment::getLength)
                .filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);

        String title = "疑似重复计费：" + TextUtil.truncate(name, 40) + "（共 " + rows.size() + " 段）";
        String detail = "表七第 " + rowRef + " 行「" + TextUtil.truncate(name, 60) + "」段落疑似重复（" + typeLabel
                + "），合计长度 " + length.toPlainString() + " 米、施工费 " + amount.toPlainString()
                + " 元。系统只做提示，不自动核减金额，请人工确认是否为同一段重复报量。";

        Issue issue = new Issue();
        issue.setProjectId(projectId);
        issue.setIssueType(Dict.ISSUE_DUP);
        issue.setLevel(Dict.LEVEL_LOW);
        issue.setRuleCode("DUP-SEGMENT");
        issue.setRefType("SEGMENT_GROUP");
        issue.setRefValue(String.valueOf(group));
        issue.setTitle(TextUtil.truncate(title, 200));
        issue.setDetail(TextUtil.truncate(detail, 4000));
        issue.setReviewStatus(Dict.REVIEW_PENDING);
        return issue;
    }
}
