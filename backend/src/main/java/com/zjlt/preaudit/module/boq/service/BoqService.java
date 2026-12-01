package com.zjlt.preaudit.module.boq.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zjlt.preaudit.common.api.PageResult;
import com.zjlt.preaudit.common.enums.Dict;
import com.zjlt.preaudit.common.exception.BizException;
import com.zjlt.preaudit.common.util.JsonUtil;
import com.zjlt.preaudit.common.util.TextUtil;
import com.zjlt.preaudit.module.boq.dto.BoqDtos;
import com.zjlt.preaudit.module.boq.entity.BoqDrawingEdit;
import com.zjlt.preaudit.module.boq.entity.BoqDrawingMatch;
import com.zjlt.preaudit.module.boq.entity.BoqDrawingMerge;
import com.zjlt.preaudit.module.boq.entity.BoqFixedSegment;
import com.zjlt.preaudit.module.boq.entity.CableDrawingMatch;
import com.zjlt.preaudit.module.boq.entity.BoqItem;
import com.zjlt.preaudit.module.boq.mapper.BoqDrawingEditMapper;
import com.zjlt.preaudit.module.boq.mapper.BoqDrawingMatchMapper;
import com.zjlt.preaudit.module.boq.mapper.BoqDrawingMergeMapper;
import com.zjlt.preaudit.module.boq.mapper.BoqFixedSegmentMapper;
import com.zjlt.preaudit.module.boq.mapper.CableDrawingMatchMapper;
import com.zjlt.preaudit.module.boq.mapper.BoqItemMapper;
import com.zjlt.preaudit.module.boq.parser.BoqExcelParser;
import com.zjlt.preaudit.module.check.dto.CheckDtos;
import com.zjlt.preaudit.module.check.service.DrawingCheckService;
import com.zjlt.preaudit.module.check.service.FeeCheckService;
import com.zjlt.preaudit.module.issue.entity.Issue;
import com.zjlt.preaudit.module.issue.mapper.IssueMapper;
import com.zjlt.preaudit.module.project.entity.Project;
import com.zjlt.preaudit.module.project.entity.ProjectFile;
import com.zjlt.preaudit.module.project.mapper.ProjectFileMapper;
import com.zjlt.preaudit.module.project.mapper.ProjectMapper;
import com.zjlt.preaudit.module.rule.entity.RuleFee;
import com.zjlt.preaudit.module.rule.entity.RuleQuota;
import com.zjlt.preaudit.module.rule.mapper.RuleQuotaMapper;
import com.zjlt.preaudit.module.rule.service.RuleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工程量清单导入与标准化（A2）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BoqService {

    /** 人工确认「该段不关联任何图纸」的哨兵图页号，用于压住按段名自动匹配的结果 */
    public static final int MANUAL_EMPTY_FRAME = -1;

    /** 重复计费疑点引用的是施工光缆重复组，人工关联变更后要回写到它的图元引用 */
    private static final String REF_SEGMENT_GROUP = "SEGMENT_GROUP";

    private final BoqItemMapper boqItemMapper;
    private final BoqDrawingMatchMapper drawingMatchMapper;
    private final BoqDrawingMergeMapper drawingMergeMapper;
    private final BoqDrawingEditMapper drawingEditMapper;
    private final BoqFixedSegmentMapper fixedSegmentMapper;
    private final CableDrawingMatchMapper cableDrawingMatchMapper;
    private final ProjectMapper projectMapper;
    private final ProjectFileMapper projectFileMapper;
    private final ObjectMapper objectMapper;
    private final RuleQuotaMapper ruleQuotaMapper;
    private final IssueMapper issueMapper;
    private final BoqExcelParser parser;
    private final RuleService ruleService;
    private final FeeCheckService feeCheckService;
    /** 施工光缆人工关联变更后，用它的图元匹配口径回写疑点 */
    private final DrawingCheckService drawingCheckService;

    /** 从 Excel 导入清单：解析 → 标准化 → 落库 → 重置核查结论 */
    @Transactional
    public BoqDtos.ImportResult importFromFile(Long projectId, Long fileId, InputStream in, String filename) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            throw new BizException(404, "项目不存在：" + projectId);
        }
        BoqExcelParser.ParseOutcome outcome = parser.parse(in, filename);
        // 重新导入视为清单整体替换：清理历史清单项、表七明细与疑点（结论不可追溯残留）
        boqItemMapper.delete(Wrappers.<BoqItem>lambdaQuery().eq(BoqItem::getProjectId, projectId));
        fixedSegmentMapper.delete(Wrappers.<BoqFixedSegment>lambdaQuery().eq(BoqFixedSegment::getProjectId, projectId));
        issueMapper.delete(Wrappers.<Issue>lambdaQuery().eq(Issue::getProjectId, projectId));
        // 表七段落明细随本次导入入库，并标记重复段（B4 识别数据源）
        persistFixedSegments(projectId, fileId, outcome.fixedSegments());

        if (outcome.rows().isEmpty()) {
            return new BoqDtos.ImportResult(fileId, outcome.candidateRows(), 0, BigDecimal.ZERO,
                    project.getEngType(), Dict.engType(project.getEngType()), outcome.message());
        }

        List<RuleQuota> quotas = ruleQuotaMapper.selectList(Wrappers.<RuleQuota>lambdaQuery()
                .eq(RuleQuota::getStatus, 1));
        Map<String, RuleQuota> quotaByName = indexQuotaByName(quotas);
        Map<String, RuleQuota> quotaByCode = indexQuotaByCode(quotas);
        List<BoqItem> items = new ArrayList<>(outcome.rows().size());
        Map<String, Integer> engTypeCount = new HashMap<>();
        for (BoqExcelParser.Row row : outcome.rows()) {
            BoqItem item = new BoqItem();
            item.setProjectId(projectId);
            item.setSourceFileId(fileId);
            item.setRowNo(row.rowNo());
            item.setItemType(row.itemType());
            item.setSourceSheet(row.sourceSheet());
            item.setItemCode(row.itemCode());
            item.setItemName(TextUtil.truncate(row.itemName(), 250));
            item.setFeatureDesc(row.featureDesc());
            item.setUnit(row.unit());
            item.setQuantity(row.quantity());
            item.setUnitPrice(row.unitPrice());
            item.setTotalPrice(row.totalPrice());
            String stdName = TextUtil.normalize(row.itemName());
            item.setStdItemName(TextUtil.truncate(stdName, 250));
            String engType = TextUtil.guessEngType(row.itemName(), row.featureDesc(), null);
            item.setEngType(engType);
            if (engType != null) {
                engTypeCount.merge(engType, 1, Integer::sum);
            }
            // 一级精确匹配：名称+单位一致即认定标准化成功。
            // 材料/甲供物资行不参与定额匹配（它们的名称是物资名，套不到定额子目上）
            RuleQuota exact = Dict.BOQ_QUOTA.equals(row.itemType())
                    ? quotaByName.get(quotaKey(stdName, row.unit()))
                    : null;
            if (exact == null && Dict.BOQ_QUOTA.equals(row.itemType())) {
                exact = quotaByName.get(quotaKey(stdName, null));
            }
            if (exact != null) {
                item.setStdItemCode(exact.getQuotaCode());
                item.setStdItemName(exact.getQuotaName());
                item.setMatchQuotaCode(exact.getQuotaCode());
                item.setMatchQuotaName(exact.getQuotaName());
                item.setMatchScore(new BigDecimal("1.0000"));
                item.setMatchLevel(1);
                if (item.getEngType() == null) {
                    item.setEngType(exact.getEngType());
                }
            } else if (Dict.BOQ_QUOTA.equals(row.itemType()) && TextUtil.isQuotaCode(row.itemCode())) {
                // 清单本身带定额编号（表三甲那类）：以清单为准，认定为已套用，
                // 规则库里有同编号就把定额名称补上，没有也照样算已套用，避免核查时误报缺套。
                String code = row.itemCode().trim();
                RuleQuota byCode = quotaByCode.get(TextUtil.normalize(code));
                item.setStdItemCode(code);
                item.setMatchQuotaCode(code);
                item.setMatchScore(new BigDecimal("1.0000"));
                item.setMatchLevel(1);
                if (byCode != null) {
                    item.setStdItemName(TextUtil.truncate(byCode.getQuotaName(), 250));
                    item.setMatchQuotaName(byCode.getQuotaName());
                    if (item.getEngType() == null) {
                        item.setEngType(byCode.getEngType());
                    }
                }
            }
            items.add(item);
        }
        items.forEach(boqItemMapper::insert);
        // 按当前生效的取费规则生成费用行，作为清单的一部分落库，使「清单合计」= 直接费 + 取费
        int feeRows = appendFeeRows(project, projectId, fileId, items, quotas);
        // 表二定额法建安费基准齐全时，补齐我们未覆盖的材料/机械/规费差额，使清单合计与送审对齐
        int diffRows = appendQuotaDiffRow(projectId, fileId, items, outcome.quotaBuildTotal());

        String projectEngType = engTypeCount.entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(project.getEngType());
        if (!StringUtils.hasText(project.getEngType()) && projectEngType != null) {
            project.setEngType(projectEngType);
        }
        if (!Dict.PROJ_CHECKING.equals(project.getStatus())) {
            project.setStatus(Dict.PROJ_IMPORTED);
        }
        projectMapper.updateById(project);

        String typeCounts = items.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        item -> Dict.boqItemType(item.getItemType()), java.util.LinkedHashMap::new,
                        java.util.stream.Collectors.counting()))
                .entrySet().stream()
                .map(e -> e.getKey() + " " + e.getValue() + " 条")
                .collect(java.util.stream.Collectors.joining("、"));
        BigDecimal rate = BigDecimal.valueOf(outcome.parseRate()).setScale(2, RoundingMode.HALF_UP);
        String message = outcome.summary() + (typeCounts.isEmpty() ? "" : "（" + typeCounts + "）")
                + (feeRows > 0 ? "；按取费规则生成费用行 " + feeRows + " 条" : "")
                + (diffRows > 0 ? "；定额法补差 1 条" : "")
                + (outcome.parseRate() < 95
                ? "；可解析率低于 95%，建议按模板整理表头后重传" : "");
        log.info("项目 {} 清单导入完成：{} 行 + {} 条取费行 + {} 条补差行，可解析率 {}%",
                projectId, items.size(), feeRows, diffRows, rate);
        return new BoqDtos.ImportResult(fileId, outcome.candidateRows(), items.size() + feeRows + diffRows, rate,
                project.getEngType(), Dict.engType(project.getEngType()), message);
    }

    /**
     * 表二定额法建安费（除税）含直接费、材料费、机械、措施、间接费、利润等完整造价。
     * 我们按工日折算的直接费 + 规则取费通常只覆盖其中一部分，差额补一条 OTHER 行，
     * 使清单合计与决算送审金额对齐。该行不参与定额匹配与取费（OTHER 已在 isPricedExtra 中排除）。
     */
    private int appendQuotaDiffRow(Long projectId, Long fileId, List<BoqItem> items, BigDecimal quotaBuildTotal) {
        if (quotaBuildTotal == null || quotaBuildTotal.compareTo(BigDecimal.ZERO) <= 0) {
            return 0;
        }
        BigDecimal covered = items.stream()
                .filter(i -> Dict.BOQ_QUOTA.equals(i.getItemType()))
                .map(i -> i.getTotalPrice() == null ? BigDecimal.ZERO : i.getTotalPrice())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // 取费行：按 feeCode 前缀无关，直接统计本次导入项目下已落库的 FEE 行
        BigDecimal feeTotal = boqItemMapper.selectList(Wrappers.<BoqItem>lambdaQuery()
                        .eq(BoqItem::getProjectId, projectId).eq(BoqItem::getItemType, Dict.BOQ_FEE))
                .stream()
                .map(i -> i.getTotalPrice() == null ? BigDecimal.ZERO : i.getTotalPrice())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal diff = quotaBuildTotal.subtract(covered).subtract(feeTotal)
                .setScale(2, RoundingMode.HALF_UP);
        if (diff.compareTo(BigDecimal.ZERO) <= 0) {
            return 0;
        }
        // 取费行在上面已经插到清单行之后（占用 maxRowNo+1 起的行号），
        // 补差行必须取项目内现有最大行号续排，否则会和费用行撞号
        int maxRowNo = boqItemMapper.selectList(Wrappers.<BoqItem>lambdaQuery()
                        .eq(BoqItem::getProjectId, projectId))
                .stream().map(BoqItem::getRowNo)
                .filter(java.util.Objects::nonNull).max(Integer::compareTo)
                .orElse(items.size());
        BoqItem diffItem = new BoqItem();
        diffItem.setProjectId(projectId);
        diffItem.setSourceFileId(fileId);
        diffItem.setRowNo(maxRowNo + 1);
        diffItem.setItemType(Dict.BOQ_OTHER);
        diffItem.setSourceSheet("表二");
        diffItem.setItemCode("QUOTA-DIFF");
        diffItem.setItemName("定额法造价补差");
        // 文案带等号与结果，避免只看到三个减数、算不出补差是怎么来的
        diffItem.setFeatureDesc("表二定额法建安费 " + quotaBuildTotal.toPlainString()
                + " 元 − 已计定额直接费 " + covered.toPlainString()
                + " 元 − 定额法取费 " + feeTotal.toPlainString()
                + " 元 = 补差 " + diff.toPlainString() + " 元");
        diffItem.setUnit("元");
        diffItem.setQuantity(BigDecimal.ONE);
        diffItem.setUnitPrice(diff);
        diffItem.setTotalPrice(diff);
        diffItem.setEngType(items.get(0).getEngType());
        boqItemMapper.insert(diffItem);
        return 1;
    }

    /**
     * 依据当前启用的取费规则，在清单落库后生成费用行。
     * 复用 FeeCheckService 的核算口径（直接费/人工费/基数×费率），保证与核查报告一致；
     * 这些行标记为 FEE，核查内核会跳过，避免把费用行当成清单行再套定额或重复计费。
     */
    private int appendFeeRows(Project project, Long projectId, Long fileId,
                              List<BoqItem> items, List<RuleQuota> quotas) {
        List<RuleFee> fees = ruleService.listEnabledFees(project.getEngType());
        if (fees.isEmpty()) {
            return 0;
        }
        CheckDtos.FeeResult result = feeCheckService.check(project, items, quotas, fees);
        int maxRowNo = items.stream().map(BoqItem::getRowNo)
                .filter(java.util.Objects::nonNull).max(Integer::compareTo).orElse(items.size());
        int created = 0;
        for (CheckDtos.FeeLine line : result.lines()) {
            if (line.amount() == null || line.amount().compareTo(BigDecimal.ZERO) == 0) {
                continue;
            }
            BoqItem feeItem = new BoqItem();
            feeItem.setProjectId(projectId);
            feeItem.setSourceFileId(fileId);
            feeItem.setRowNo(++maxRowNo);
            feeItem.setItemType(Dict.BOQ_FEE);
            feeItem.setSourceSheet("取费规则");
            feeItem.setItemCode(line.feeCode());
            feeItem.setItemName(TextUtil.truncate(line.feeName(), 250));
            feeItem.setFeatureDesc(feeFeature(line));
            feeItem.setUnit("元");
            feeItem.setQuantity(BigDecimal.ONE);
            feeItem.setUnitPrice(line.amount());
            feeItem.setTotalPrice(line.amount());
            feeItem.setEngType(project.getEngType());
            boqItemMapper.insert(feeItem);
            created++;
        }
        return created;
    }

    /** 取费行特征：基数公式 + 基数 × 费率，与导入时写入的口径一致 */
    private String feeFeature(CheckDtos.FeeLine line) {
        return line.baseFormula() + "（基数 " + line.base().toPlainString() + " × 费率 "
                + line.rate().multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "%）";
    }

    /**
     * 清单行改动后重算规则取费行：取费金额是「基数 × 费率」算出来的，
     * 数量或单价一改基数就变，留着旧金额会让顶部「取费合计 / 清单合计」与新数据脱节。
     * 只重算 FEE 行；其他费与定额法补差是按表五、表二口径拟合的差额，不随行金额联动。
     */
    private void refreshFeeRows(Project project, Long projectId) {
        List<RuleFee> fees = ruleService.listEnabledFees(project.getEngType());
        if (fees.isEmpty()) {
            return;
        }
        List<BoqItem> items = boqItemMapper.selectList(Wrappers.<BoqItem>lambdaQuery()
                        .eq(BoqItem::getProjectId, projectId).orderByAsc(BoqItem::getRowNo))
                .stream().filter(i -> !Dict.BOQ_FEE.equals(i.getItemType())).toList();
        CheckDtos.FeeResult result = feeCheckService.check(project, items,
                ruleService.listEnabledQuotas(), fees);

        // 同一 feeCode 正常只有一行；历史脏数据多行时保留首行、其余删掉
        Map<String, List<BoqItem>> feeRows = new java.util.LinkedHashMap<>();
        for (BoqItem row : boqItemMapper.selectList(Wrappers.<BoqItem>lambdaQuery()
                .eq(BoqItem::getProjectId, projectId)
                .eq(BoqItem::getItemType, Dict.BOQ_FEE)
                .orderByAsc(BoqItem::getRowNo))) {
            feeRows.computeIfAbsent(TextUtil.nullToEmpty(row.getItemCode()), k -> new ArrayList<>()).add(row);
        }
        int maxRowNo = items.stream().map(BoqItem::getRowNo)
                .filter(java.util.Objects::nonNull).max(Integer::compareTo).orElse(items.size());
        java.util.Set<String> applied = new java.util.HashSet<>();
        for (CheckDtos.FeeLine line : result.lines()) {
            String code = TextUtil.nullToEmpty(line.feeCode());
            List<BoqItem> rows = feeRows.getOrDefault(code, List.of());
            applied.add(code);
            // 基数变化后取费核算为 0 的费用行没有保留意义
            if (line.amount() == null || line.amount().compareTo(BigDecimal.ZERO) == 0) {
                rows.forEach(r -> boqItemMapper.deleteById(r.getId()));
                continue;
            }
            if (rows.isEmpty()) {
                BoqItem feeItem = new BoqItem();
                feeItem.setProjectId(projectId);
                feeItem.setRowNo(++maxRowNo);
                feeItem.setItemType(Dict.BOQ_FEE);
                feeItem.setSourceSheet("取费规则");
                feeItem.setItemCode(line.feeCode());
                feeItem.setItemName(TextUtil.truncate(line.feeName(), 250));
                feeItem.setFeatureDesc(feeFeature(line));
                feeItem.setUnit("元");
                feeItem.setQuantity(BigDecimal.ONE);
                feeItem.setUnitPrice(line.amount());
                feeItem.setTotalPrice(line.amount());
                feeItem.setEngType(project.getEngType());
                boqItemMapper.insert(feeItem);
                continue;
            }
            BoqItem first = rows.get(0);
            first.setItemName(TextUtil.truncate(line.feeName(), 250));
            first.setFeatureDesc(feeFeature(line));
            first.setUnitPrice(line.amount());
            first.setTotalPrice(line.amount());
            boqItemMapper.updateById(first);
            rows.stream().skip(1).forEach(r -> boqItemMapper.deleteById(r.getId()));
        }
        // 规则停用或改编码后遗留的费用行已无核算依据，一并清掉，避免重复计费
        feeRows.forEach((code, rows) -> {
            if (!applied.contains(code)) {
                rows.forEach(r -> boqItemMapper.deleteById(r.getId()));
            }
        });
    }

    public PageResult<BoqDtos.ItemVO> page(Long projectId, String keyword, long page, long size) {
        Page<BoqItem> p = new Page<>(Math.max(1, page), Math.min(200, Math.max(1, size)));
        var wrapper = Wrappers.<BoqItem>lambdaQuery()
                .eq(BoqItem::getProjectId, projectId)
                .orderByAsc(BoqItem::getRowNo);
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(q -> q.like(BoqItem::getItemName, kw)
                    .or().like(BoqItem::getItemCode, kw)
                    .or().like(BoqItem::getFeatureDesc, kw));
        }
        boqItemMapper.selectPage(p, wrapper);
        return PageResult.of(p, this::toVO);
    }

    public List<BoqDtos.ItemVO> listAll(Long projectId) {
        return boqItemMapper.selectList(Wrappers.<BoqItem>lambdaQuery()
                        .eq(BoqItem::getProjectId, projectId).orderByAsc(BoqItem::getRowNo))
                .stream().map(this::toVO).toList();
    }

    /** 行号回溯定位（D2）：疑点 → 清单行 */
    public BoqDtos.ItemVO getByRow(Long projectId, Integer rowNo) {
        BoqItem item = boqItemMapper.selectOne(Wrappers.<BoqItem>lambdaQuery()
                .eq(BoqItem::getProjectId, projectId)
                .eq(BoqItem::getRowNo, rowNo)
                .orderByAsc(BoqItem::getId)
                .last("LIMIT 1"));
        return item == null ? null : toVO(item);
    }

    @Transactional
    public void clear(Long projectId) {
        // 清单整体替换后行 id 全变，人工匹配结论一并清掉
        drawingMatchMapper.delete(Wrappers.<BoqDrawingMatch>lambdaQuery()
                .eq(BoqDrawingMatch::getProjectId, projectId));
        drawingMergeMapper.delete(Wrappers.<BoqDrawingMerge>lambdaQuery()
                .eq(BoqDrawingMerge::getProjectId, projectId));
        drawingEditMapper.delete(Wrappers.<BoqDrawingEdit>lambdaQuery()
                .eq(BoqDrawingEdit::getProjectId, projectId));
        // 段落 id 会随清单整体替换而变，人工图纸关联一并清掉
        cableDrawingMatchMapper.delete(Wrappers.<CableDrawingMatch>lambdaQuery()
                .eq(CableDrawingMatch::getProjectId, projectId));
        boqItemMapper.delete(Wrappers.<BoqItem>lambdaQuery().eq(BoqItem::getProjectId, projectId));
        fixedSegmentMapper.delete(Wrappers.<BoqFixedSegment>lambdaQuery().eq(BoqFixedSegment::getProjectId, projectId));
        issueMapper.delete(Wrappers.<Issue>lambdaQuery().eq(Issue::getProjectId, projectId));
    }

    /** 表七逐段明细入库：先做反转/相似重复分组，再逐段落库 */
    private void persistFixedSegments(Long projectId, Long fileId, List<BoqExcelParser.FixedSegment> segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        List<FixedSegmentDupDetector.Result> dups = FixedSegmentDupDetector.detect(
                segments.stream().map(BoqExcelParser.FixedSegment::segmentName).toList());
        for (int i = 0; i < segments.size(); i++) {
            BoqExcelParser.FixedSegment src = segments.get(i);
            FixedSegmentDupDetector.Result dup = dups.get(i);
            BoqFixedSegment seg = new BoqFixedSegment();
            seg.setProjectId(projectId);
            seg.setSourceFileId(fileId);
            seg.setRowNo(src.rowNo());
            seg.setSegmentName(src.segmentName());
            seg.setCoreCount(src.coreCount() == null ? null : src.coreCount().intValue());
            seg.setLength(src.length());
            seg.setFeeRate(src.feeRate());
            seg.setDiscount(src.discount());
            seg.setOtherFee(TextUtil.firstNumber(src.otherFeeRaw()));
            seg.setFuseCores(src.fuseCores());
            seg.setFuseRate(src.fuseRate());
            seg.setAmount(src.amount());
            seg.setDedupKey(dup.dedupKey());
            seg.setDupGroup(dup.dupGroup());
            seg.setDupType(dup.dupType());
            fixedSegmentMapper.insert(seg);
        }
        long dupRows = dups.stream().filter(d -> d.dupGroup() > 0).count();
        if (dupRows > 0) {
            log.warn("项目 {} 表七共 {} 段，疑似重复 {} 段（反转/相似），请人工复核",
                    projectId, segments.size(), dupRows);
        }
    }

    /** 表七段落列表（B4 重复计费数据源） */
    public List<BoqDtos.FixedSegmentVO> listFixedSegments(Long projectId) {
        return fixedSegmentMapper.selectList(Wrappers.<BoqFixedSegment>lambdaQuery()
                        .eq(BoqFixedSegment::getProjectId, projectId)
                        .orderByAsc(BoqFixedSegment::getRowNo))
                .stream()
                .map(s -> new BoqDtos.FixedSegmentVO(s.getId(), s.getRowNo(), s.getSegmentName(),
                        s.getCoreCount(), s.getLength(), s.getAmount(), s.getDedupKey(),
                        s.getDupGroup(), s.getDupType()))
                .toList();
    }

    /** 施工光缆段的人工图纸关联：全项目一次取出，前端按 segmentId 归组 */
    public List<BoqDtos.CableDrawingMatchVO> listCableDrawingMatches(Long projectId) {
        return cableDrawingMatchMapper.selectList(Wrappers.<CableDrawingMatch>lambdaQuery()
                        .eq(CableDrawingMatch::getProjectId, projectId)
                        .orderByAsc(CableDrawingMatch::getSegmentId, CableDrawingMatch::getId))
                .stream()
                .map(m -> new BoqDtos.CableDrawingMatchVO(m.getId(), m.getSegmentId(), m.getFileId(),
                        m.getFrame(), parseBounds(m.getBbox())))
                .toList();
    }

    /**
     * 保存施工光缆段的图纸关联：整段覆盖。
     * matches 为空表示「恢复自动匹配」，删除全部人工记录；
     * 传 frame=-1 的哨兵记录表示「人工确认不关联任何图纸」，用于压住自动匹配结果。
     */
    @Transactional
    public void saveCableDrawingMatches(Long projectId, BoqDtos.CableDrawingMatchReq req) {
        if (req == null || req.segmentId() == null) {
            throw new BizException("缺少施工光缆段");
        }
        BoqFixedSegment segment = fixedSegmentMapper.selectById(req.segmentId());
        if (segment == null || !projectId.equals(segment.getProjectId())) {
            throw new BizException(404, "施工光缆段不存在：" + req.segmentId());
        }
        // 整段覆盖：先删该段旧关联，再逐条插入
        cableDrawingMatchMapper.delete(Wrappers.<CableDrawingMatch>lambdaQuery()
                .eq(CableDrawingMatch::getProjectId, projectId)
                .eq(CableDrawingMatch::getSegmentId, req.segmentId()));
        if (req.matches() == null || req.matches().isEmpty()) {
            // 恢复自动匹配：疑点侧也回到核查时算出的自动页
            syncDupIssueFigureRefs(projectId, segment);
            return;
        }
        for (BoqDtos.CableDrawingMatchReq.CableMatchItem item : req.matches()) {
            if (item == null) {
                continue;
            }
            // 哨兵：人工确认该段不关联任何图纸
            if (item.frame() != null && item.frame() == MANUAL_EMPTY_FRAME) {
                CableDrawingMatch empty = new CableDrawingMatch();
                empty.setProjectId(projectId);
                empty.setSegmentId(req.segmentId());
                empty.setFileId(0L);
                empty.setFrame(MANUAL_EMPTY_FRAME);
                cableDrawingMatchMapper.insert(empty);
                continue;
            }
            if (item.fileId() == null) {
                continue;
            }
            ProjectFile file = projectFileMapper.selectById(item.fileId());
            if (file == null || !projectId.equals(file.getProjectId())) {
                throw new BizException(400, "图纸文件不属于本项目：" + item.fileId());
            }
            CableDrawingMatch match = new CableDrawingMatch();
            match.setProjectId(projectId);
            match.setSegmentId(req.segmentId());
            match.setFileId(item.fileId());
            match.setFrame(item.frame());
            match.setBbox(writeBounds(item.bbox()));
            cableDrawingMatchMapper.insert(match);
        }
        syncDupIssueFigureRefs(projectId, segment);
    }

    /**
     * 施工光缆段的图纸关联变更后，同步刷新该重复组疑点的图元引用。
     *
     * <p>疑点上的「定位图元」读的是 issue.figure_ref，核查时按段名自动匹配写死；
     * 人工在施工光缆里改过页后必须跟着重写，否则两处对不上（那边显示关联了第 N 张，
     * 疑点这边还是旧的页或者干脆没有）。口径与施工光缆一致：组内有一段存在人工记录时
     * 以人工页为准（含「人工确认不关联」的哨兵），没有人工记录的段沿用核查算出的自动页。
     */
    private void syncDupIssueFigureRefs(Long projectId, BoqFixedSegment edited) {
        Integer group = edited.getDupGroup();
        if (group == null || group <= 0) {
            return;
        }
        List<Issue> issues = issueMapper.selectList(Wrappers.<Issue>lambdaQuery()
                .eq(Issue::getProjectId, projectId)
                .eq(Issue::getRefType, REF_SEGMENT_GROUP)
                .eq(Issue::getRefValue, String.valueOf(group)));
        if (issues.isEmpty()) {
            return;
        }
        List<BoqFixedSegment> segments = fixedSegmentMapper.selectList(Wrappers.<BoqFixedSegment>lambdaQuery()
                .eq(BoqFixedSegment::getProjectId, projectId)
                .eq(BoqFixedSegment::getDupGroup, group));
        List<Long> segmentIds = segments.stream().map(BoqFixedSegment::getId).toList();
        List<CableDrawingMatch> matches = segmentIds.isEmpty() ? List.of()
                : cableDrawingMatchMapper.selectList(Wrappers.<CableDrawingMatch>lambdaQuery()
                        .eq(CableDrawingMatch::getProjectId, projectId)
                        .in(CableDrawingMatch::getSegmentId, segmentIds));
        Map<Long, List<CableDrawingMatch>> bySegment = matches.stream()
                .collect(java.util.stream.Collectors.groupingBy(CableDrawingMatch::getSegmentId));
        if (bySegment.isEmpty()) {
            // 组内已无人工记录（恢复自动匹配）：按图纸标注重算，回到核查时的结果
            restoreAutoFigureRefs(projectId, issues);
            return;
        }
        // 该段真有人工记录（哪怕只是一条「不关联」哨兵）时，不能再回落到自动页
        boolean editedManual = bySegment.containsKey(edited.getId());
        List<Long> fileIds = matches.stream()
                .map(CableDrawingMatch::getFileId)
                .filter(id -> id != null && id > 0)
                .distinct()
                .toList();
        Map<Long, ProjectFile> files = fileIds.isEmpty() ? Map.of()
                : projectFileMapper.selectBatchIds(fileIds).stream()
                        .collect(java.util.stream.Collectors.toMap(ProjectFile::getId, f -> f));
        // 刚编辑的段排最前：定位图元默认打开的就是用户刚关联的那一页
        List<Long> order = new ArrayList<>();
        order.add(edited.getId());
        segments.stream().map(BoqFixedSegment::getId)
                .filter(id -> !id.equals(edited.getId())).forEach(order::add);
        for (Issue issue : issues) {
            Map<String, Map<String, Object>> knownPages = new LinkedHashMap<>();
            for (Map<String, Object> ref : pageRefsOf(issue.getFigureRef())) {
                // entityType=FRAME 的是上一轮人工写入的整页引用，没有精确图元框，不能当已知页复用
                if ("FRAME".equals(String.valueOf(ref.get("entityType")))) {
                    continue;
                }
                knownPages.putIfAbsent(ref.get("fileId") + "|" + ref.get("frame"), ref);
            }
            Map<String, Map<String, Object>> pages = new LinkedHashMap<>();
            for (Long segmentId : order) {
                for (CableDrawingMatch match : bySegment.getOrDefault(segmentId, List.of())) {
                    Integer frame = match.getFrame();
                    if (match.getFileId() == null || match.getFileId() == 0
                            || frame == null || frame == MANUAL_EMPTY_FRAME) {
                        continue;
                    }
                    String key = match.getFileId() + "|" + frame;
                    // 这一页核查时已经按段名找到了标注，就沿用它的图元框，别退化成整页
                    pages.putIfAbsent(key, knownPages.getOrDefault(key,
                            manualPageRef(match, files, edited.getSegmentName())));
                }
            }
            if (!editedManual) {
                // 该段没有人工记录（刚恢复自动）：沿用疑点里核查时算出的自动页
                for (Map.Entry<String, Map<String, Object>> entry : knownPages.entrySet()) {
                    pages.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
            List<Map<String, Object>> refs = new ArrayList<>(pages.values());
            String json = null;
            if (!refs.isEmpty()) {
                Map<String, Object> payload = new LinkedHashMap<>(refs.get(0));
                if (refs.size() > 1) {
                    payload.put("related", refs.subList(1, Math.min(refs.size(), 13)));
                }
                json = JsonUtil.toJson(payload);
            }
            issueMapper.update(null, Wrappers.<Issue>lambdaUpdate()
                    .eq(Issue::getId, issue.getId())
                    .set(Issue::getFigureRef, json));
        }
    }

    /** 恢复自动匹配：清掉人工写入的整页引用，按图纸标注（段名自动匹配）重算回核查时的结果 */
    private void restoreAutoFigureRefs(Long projectId, List<Issue> issues) {
        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            return;
        }
        for (Issue issue : issues) {
            issue.setFigureRef(null);
        }
        drawingCheckService.attachFigureRefs(project, issues, Map.of());
        for (Issue issue : issues) {
            issueMapper.update(null, Wrappers.<Issue>lambdaUpdate()
                    .eq(Issue::getId, issue.getId())
                    .set(Issue::getFigureRef, issue.getFigureRef()));
        }
    }

    /** 人工关联页 → 图元引用：只确认了「这一段画在这一页」，没有精确图元框，按整页定位 */
    private Map<String, Object> manualPageRef(CableDrawingMatch match, Map<Long, ProjectFile> files,
                                              String segmentName) {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("fileId", match.getFileId());
        ProjectFile file = files.get(match.getFileId());
        if (file != null) {
            ref.put("fileName", file.getFileName());
        }
        ref.put("entityId", "FRAME-" + match.getFileId() + "-" + match.getFrame());
        ref.put("entityType", "FRAME");
        ref.put("frame", match.getFrame());
        ref.put("text", segmentName == null ? "" : segmentName);
        ref.put("canonical", TextUtil.canonicalName(segmentName));
        ref.put("spec", "");
        // 前端保存的就是图框范围，预览按它整页定位
        BoqDtos.BoundsVO frameBox = parseBounds(match.getBbox());
        if (frameBox != null) {
            ref.put("frameBBox", frameBox);
        }
        return ref;
    }

    /** 疑点已有图元引用里的页（首个 + related），恢复自动匹配时沿用；返回值不带 related，避免旧候选被带进新结果 */
    private List<Map<String, Object>> pageRefsOf(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            Map<String, Object> root = JsonUtil.toMap(json);
            List<Map<String, Object>> refs = new ArrayList<>();
            refs.add(singlePageRef(root));
            if (root.get("related") instanceof List<?> related) {
                for (Object item : related) {
                    if (item instanceof Map<?, ?> map) {
                        refs.add(singlePageRef(map));
                    }
                }
            }
            return refs;
        } catch (RuntimeException e) {
            log.warn("疑点图元引用不是合法 JSON，跳过：{}", json);
            return List.of();
        }
    }

    private Map<String, Object> singlePageRef(Map<?, ?> source) {
        Map<String, Object> ref = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (!"related".equals(String.valueOf(k))) {
                ref.put(String.valueOf(k), v);
            }
        });
        return ref;
    }

    private BoqDtos.BoundsVO parseBounds(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, BoqDtos.BoundsVO.class);
        } catch (Exception e) {
            log.warn("解析关联定位范围失败：{}", json, e);
            return null;
        }
    }

    private String writeBounds(BoqDtos.BoundsVO bbox) {
        if (bbox == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(bbox);
        } catch (Exception e) {
            log.warn("写入关联定位范围失败：{}", bbox, e);
            return null;
        }
    }

    /** 清单行的人工匹配结论（MATCH 指定图纸材料 / UNMATCH 取消匹配） */
    public List<BoqDtos.MatchOverrideVO> listDrawingMatches(Long projectId) {
        return drawingMatchMapper.selectList(Wrappers.<BoqDrawingMatch>lambdaQuery()
                        .eq(BoqDrawingMatch::getProjectId, projectId))
                .stream()
                .map(m -> new BoqDtos.MatchOverrideVO(m.getBoqItemId(), m.getDrawingKey(), m.getManualType()))
                .toList();
    }

    /** 保存人工匹配；drawingKey 为空表示手工取消匹配 */
    @Transactional
    public void saveDrawingMatch(Long projectId, BoqDtos.MatchOverrideReq req) {
        if (req == null || req.boqItemId() == null) {
            throw new BizException("缺少清单行");
        }
        BoqItem item = boqItemMapper.selectById(req.boqItemId());
        if (item == null || !projectId.equals(item.getProjectId())) {
            throw new BizException(404, "清单行不存在：" + req.boqItemId());
        }
        // 取消匹配时也保留材料键：图纸清单那边要靠它找回「这一行被谁取消了」
        String key = StringUtils.hasText(req.drawingKey()) ? req.drawingKey().trim() : null;
        boolean unmatch = "UNMATCH".equals(req.manualType());
        BoqDrawingMatch exist = drawingMatchMapper.selectOne(Wrappers.<BoqDrawingMatch>lambdaQuery()
                .eq(BoqDrawingMatch::getProjectId, projectId)
                .eq(BoqDrawingMatch::getBoqItemId, req.boqItemId())
                .last("LIMIT 1"));
        BoqDrawingMatch target = exist == null ? new BoqDrawingMatch() : exist;
        target.setProjectId(projectId);
        target.setBoqItemId(req.boqItemId());
        target.setDrawingKey(key);
        target.setManualType(unmatch ? "UNMATCH" : "MATCH");
        if (exist == null) {
            drawingMatchMapper.insert(target);
        } else {
            drawingMatchMapper.updateById(target);
        }
    }

    /** 恢复自动匹配 */
    @Transactional
    public void deleteDrawingMatch(Long projectId, Long boqItemId) {
        drawingMatchMapper.delete(Wrappers.<BoqDrawingMatch>lambdaQuery()
                .eq(BoqDrawingMatch::getProjectId, projectId)
                .eq(BoqDrawingMatch::getBoqItemId, boqItemId));
    }

    /** 图纸材料人工合并结论：成员键 → 合并组 */
    public List<BoqDtos.MaterialMergeVO> listDrawingMerges(Long projectId) {
        return drawingMergeMapper.selectList(Wrappers.<BoqDrawingMerge>lambdaQuery()
                        .eq(BoqDrawingMerge::getProjectId, projectId))
                .stream()
                .map(m -> new BoqDtos.MaterialMergeVO(m.getMemberKey(), m.getGroupKey(), m.getDisplayName()))
                .toList();
    }

    /**
     * 保存一个合并组：先把这批成员原有的合并记录撤掉（一个材料只能在一个组里），
     * 再按成员逐条写入，组内共享 groupKey 与展示名。
     */
    @Transactional
    public void saveDrawingMerges(Long projectId, BoqDtos.MaterialMergeReq req) {
        if (req == null || !StringUtils.hasText(req.groupKey())
                || req.memberKeys() == null || req.memberKeys().size() < 2) {
            throw new BizException("合并至少需要两条材料");
        }
        List<String> keys = req.memberKeys().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
        if (keys.size() < 2) {
            throw new BizException("合并至少需要两条不同的材料");
        }
        drawingMergeMapper.delete(Wrappers.<BoqDrawingMerge>lambdaQuery()
                .eq(BoqDrawingMerge::getProjectId, projectId)
                .in(BoqDrawingMerge::getMemberKey, keys)
                .or()
                .eq(BoqDrawingMerge::getProjectId, projectId)
                .eq(BoqDrawingMerge::getGroupKey, req.groupKey()));
        for (String key : keys) {
            BoqDrawingMerge merge = new BoqDrawingMerge();
            merge.setProjectId(projectId);
            merge.setGroupKey(req.groupKey().trim());
            merge.setDisplayName(req.displayName() == null ? null : req.displayName().trim());
            merge.setMemberKey(key);
            drawingMergeMapper.insert(merge);
        }
    }

    /** 拆分合并组：整组删除，成员恢复为独立材料 */
    @Transactional
    public void deleteDrawingMerges(Long projectId, String groupKey) {
        if (!StringUtils.hasText(groupKey)) {
            return;
        }
        drawingMergeMapper.delete(Wrappers.<BoqDrawingMerge>lambdaQuery()
                .eq(BoqDrawingMerge::getProjectId, projectId)
                .eq(BoqDrawingMerge::getGroupKey, groupKey));
    }

    /** 编辑清单行：名称/规格/单位/数量/单价，合价按数量 × 单价重算 */
    @Transactional
    public void updateItem(Long projectId, Long itemId, BoqDtos.ItemEditReq req) {
        BoqItem item = boqItemMapper.selectById(itemId);
        if (item == null || !projectId.equals(item.getProjectId())) {
            throw new BizException("清单行不存在");
        }
        if (req == null) {
            return;
        }
        if (StringUtils.hasText(req.itemName())) {
            item.setItemName(req.itemName().trim());
        }
        if (req.featureDesc() != null) {
            item.setFeatureDesc(req.featureDesc());
        }
        if (req.unit() != null) {
            item.setUnit(req.unit());
        }
        BigDecimal qty = req.quantity() != null ? req.quantity() : item.getQuantity();
        BigDecimal price = req.unitPrice() != null ? req.unitPrice() : item.getUnitPrice();
        if (qty != null && qty.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException("数量不能为负数");
        }
        item.setQuantity(qty);
        item.setUnitPrice(price);
        if (qty != null && price != null) {
            item.setTotalPrice(qty.multiply(price).setScale(2, RoundingMode.HALF_UP));
        }
        boqItemMapper.updateById(item);
        // 数量/单价变了，取费行的「基数 × 费率」跟着变，不重算就会留下旧的取费合计
        if (!Dict.BOQ_FEE.equals(item.getItemType())) {
            Project project = projectMapper.selectById(projectId);
            if (project != null) {
                refreshFeeRows(project, projectId);
            }
        }
    }

    /** 图纸材料的人工编辑结论：材料键 → 覆盖后的名称/规格/单位/数量 */
    public List<BoqDtos.MaterialEditVO> listDrawingEdits(Long projectId) {
        return drawingEditMapper.selectList(Wrappers.<BoqDrawingEdit>lambdaQuery()
                        .eq(BoqDrawingEdit::getProjectId, projectId))
                .stream()
                .map(e -> new BoqDtos.MaterialEditVO(e.getMaterialKey(), e.getName(), e.getSpec(),
                        e.getUnit(), e.getQuantity()))
                .toList();
    }

    /** 保存材料编辑：同一材料键只保留一条，重复保存即覆盖 */
    @Transactional
    public void saveDrawingEdit(Long projectId, BoqDtos.MaterialEditReq req) {
        if (req == null || !StringUtils.hasText(req.materialKey())) {
            throw new BizException("材料标识不能为空");
        }
        drawingEditMapper.delete(Wrappers.<BoqDrawingEdit>lambdaQuery()
                .eq(BoqDrawingEdit::getProjectId, projectId)
                .eq(BoqDrawingEdit::getMaterialKey, req.materialKey()));
        BoqDrawingEdit edit = new BoqDrawingEdit();
        edit.setProjectId(projectId);
        edit.setMaterialKey(req.materialKey());
        edit.setName(req.name());
        edit.setSpec(req.spec());
        edit.setUnit(req.unit());
        edit.setQuantity(req.quantity());
        drawingEditMapper.insert(edit);
    }

    /** 恢复图纸材料的原始解析结果 */
    @Transactional
    public void deleteDrawingEdit(Long projectId, String materialKey) {
        if (!StringUtils.hasText(materialKey)) {
            return;
        }
        drawingEditMapper.delete(Wrappers.<BoqDrawingEdit>lambdaQuery()
                .eq(BoqDrawingEdit::getProjectId, projectId)
                .eq(BoqDrawingEdit::getMaterialKey, materialKey));
    }

    public int count(Long projectId) {
        Long c = boqItemMapper.selectCount(Wrappers.<BoqItem>lambdaQuery().eq(BoqItem::getProjectId, projectId));
        return c == null ? 0 : c.intValue();
    }

    private Map<String, RuleQuota> indexQuotaByName(List<RuleQuota> quotas) {
        Map<String, RuleQuota> map = new HashMap<>();
        for (RuleQuota q : quotas) {
            String name = TextUtil.normalize(q.getQuotaName());
            map.putIfAbsent(quotaKey(name, q.getUnit()), q);
            map.putIfAbsent(quotaKey(name, null), q);
        }
        return map;
    }

    /** 定额编号索引：清单自带编号时用来补定额名称 */
    private Map<String, RuleQuota> indexQuotaByCode(List<RuleQuota> quotas) {
        Map<String, RuleQuota> map = new HashMap<>();
        for (RuleQuota q : quotas) {
            if (q.getQuotaCode() != null) {
                map.putIfAbsent(TextUtil.normalize(q.getQuotaCode()), q);
            }
        }
        return map;
    }

    private String quotaKey(String normalizedName, String unit) {
        return normalizedName + "|" + (unit == null ? "" : TextUtil.normalizeUnit(unit));
    }

    private BoqDtos.ItemVO toVO(BoqItem i) {
        return new BoqDtos.ItemVO(i.getId(), i.getProjectId(), i.getRowNo(), i.getItemType(),
                Dict.boqItemType(i.getItemType()), i.getSourceSheet(), i.getItemCode(), i.getItemName(),
                i.getFeatureDesc(), i.getUnit(), i.getQuantity(), i.getUnitPrice(), i.getTotalPrice(),
                i.getStdItemCode(), i.getStdItemName(), i.getEngType(), i.getMatchQuotaCode(),
                i.getMatchQuotaName(), i.getMatchScore(), i.getMatchLevel());
    }

    /** 清单导入模板（供前端下载） */
    public static List<String> templateHeaders() {
        return List.of("序号", "项目编码", "项目名称", "项目特征", "计量单位", "工程量", "综合单价", "合价");
    }

    public static List<List<String>> templateRows() {
        return List.of(
                List.of("1", "TXL1-001", "敷设室外光缆（架空）", "GYTA53-24芯 架空敷设", "百米", "12.5", "320", "4000"),
                List.of("2", "TYS2-011", "安装室内通信设备（机架式）", "机架式安装，含固定", "台", "8", "150", "1200"));
    }

    public static String templateName() {
        return "工程量清单导入模板.xlsx";
    }

    public static String templateSheet() {
        return "清单模板";
    }
}
