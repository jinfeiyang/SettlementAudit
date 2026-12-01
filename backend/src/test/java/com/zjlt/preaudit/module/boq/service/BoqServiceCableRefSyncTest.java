package com.zjlt.preaudit.module.boq.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zjlt.preaudit.module.boq.dto.BoqDtos;
import com.zjlt.preaudit.module.boq.entity.BoqFixedSegment;
import com.zjlt.preaudit.module.boq.entity.CableDrawingMatch;
import com.zjlt.preaudit.module.boq.mapper.BoqFixedSegmentMapper;
import com.zjlt.preaudit.module.boq.mapper.CableDrawingMatchMapper;
import com.zjlt.preaudit.module.check.service.DrawingCheckService;
import com.zjlt.preaudit.module.issue.entity.Issue;
import com.zjlt.preaudit.module.issue.mapper.IssueMapper;
import com.zjlt.preaudit.module.project.entity.Project;
import com.zjlt.preaudit.module.project.entity.ProjectFile;
import com.zjlt.preaudit.module.project.mapper.ProjectFileMapper;
import com.zjlt.preaudit.module.project.mapper.ProjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 施工光缆人工关联变更后回写重复计费疑点的图元引用。
 *
 * <p>疑点「定位图元」和施工光缆「关联图纸」读的不是同一份数据：前者是核查时按段名写死的
 * figure_ref，后者是 cable_drawing_match 人工记录。两处不同步时，施工光缆里改了页，
 * 疑点还停在旧页或者根本点不动，所以这里的口径必须固定住。
 */
class BoqServiceCableRefSyncTest {

    private static final long PROJECT_ID = 36L;
    private static final long SEGMENT_ID = 606L;
    private static final int GROUP = 17;

    /** 核查时自动匹配到的精确图元：第 12 张 12F7BB，另有候选第 14 张 */
    private static final String AUTO_REF = """
            {"fileId":48,"fileName":"x.dwg","entityId":"12F7BB","entityType":"TEXT","frame":12,
             "bbox":{"minX":1,"minY":2,"maxX":3,"maxY":4},
             "related":[{"fileId":48,"entityId":"12F8F9","entityType":"TEXT","frame":14,
             "bbox":{"minX":5,"minY":6,"maxX":7,"maxY":8}}]}
            """;

    private final BoqFixedSegmentMapper segmentMapper = mock(BoqFixedSegmentMapper.class);
    private final CableDrawingMatchMapper matchMapper = mock(CableDrawingMatchMapper.class);
    private final IssueMapper issueMapper = mock(IssueMapper.class);
    private final ProjectFileMapper fileMapper = mock(ProjectFileMapper.class);
    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final DrawingCheckService drawingCheckService = mock(DrawingCheckService.class);

    private final BoqService service = new BoqService(null, null, null, null, segmentMapper,
            matchMapper, projectMapper, fileMapper, new ObjectMapper(), null, issueMapper,
            null, null, null, drawingCheckService);

    private BoqFixedSegment edited;
    private Issue issue;

    /** 纯单测里没有 MyBatis 启动过程，LambdaUpdateWrapper 需要手工装一次实体元数据 */
    @BeforeAll
    static void initLambdaCache() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                Issue.class);
    }

    @BeforeEach
    void setUp() {
        edited = new BoqFixedSegment();
        edited.setId(SEGMENT_ID);
        edited.setProjectId(PROJECT_ID);
        edited.setDupGroup(GROUP);
        edited.setSegmentName("罗佑宿舍1#楼光交-1#楼3F弱电井");

        BoqFixedSegment sibling = new BoqFixedSegment();
        sibling.setId(605L);
        sibling.setProjectId(PROJECT_ID);
        sibling.setDupGroup(GROUP);

        issue = new Issue();
        issue.setId(9L);
        issue.setProjectId(PROJECT_ID);
        issue.setRefType("SEGMENT_GROUP");
        issue.setRefValue(String.valueOf(GROUP));
        issue.setFigureRef(AUTO_REF);

        when(segmentMapper.selectById(SEGMENT_ID)).thenReturn(edited);
        when(segmentMapper.selectList(any())).thenReturn(List.of(edited, sibling));
        when(issueMapper.selectList(any())).thenReturn(List.of(issue));
        when(fileMapper.selectBatchIds(any())).thenReturn(List.of(file()));
        when(fileMapper.selectById(48L)).thenReturn(file());

        Project project = new Project();
        project.setId(PROJECT_ID);
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(project);
    }

    @Test
    @DisplayName("人工关联了自动没命中的页：疑点改指人工页，整页定位")
    void manualPageWins() {
        match(SEGMENT_ID, 11, "{\"minX\":10,\"minY\":20,\"maxX\":30,\"maxY\":40}");
        save(List.of(item(48L, 11)));

        String ref = writtenRef();
        assertTrue(ref.contains("FRAME-48-11"), ref);
        assertTrue(ref.contains("\"frame\":11"), ref);
        assertTrue(ref.contains("frameBBox"), "人工页没有精确图元，要带整页范围");
        assertFalse(ref.contains("related"), "自动算出的候选页不能带到人工结果里：" + ref);
    }

    @Test
    @DisplayName("人工页恰好是自动命中的页：沿用原精确图元框，不退化成整页")
    void keepsPreciseRefOfSamePage() {
        match(SEGMENT_ID, 12, null);
        save(List.of(item(48L, 12)));

        String ref = writtenRef();
        assertTrue(ref.contains("12F7BB"), ref);
        assertFalse(ref.contains("frameBBox"), ref);
    }

    @Test
    @DisplayName("人工确认不关联任何图纸：疑点清空图元引用，不回落自动匹配")
    void manualEmptySuppressesAuto() {
        CableDrawingMatch empty = new CableDrawingMatch();
        empty.setProjectId(PROJECT_ID);
        empty.setSegmentId(SEGMENT_ID);
        empty.setFileId(0L);
        empty.setFrame(BoqService.MANUAL_EMPTY_FRAME);
        when(matchMapper.selectList(any())).thenReturn(List.of(empty));

        save(List.of(new BoqDtos.CableDrawingMatchReq.CableMatchItem(0L,
                BoqService.MANUAL_EMPTY_FRAME, null)));

        LambdaUpdateWrapper<Issue> wrapper = capturedUpdate();
        assertTrue(wrapper.getSqlSet().contains("figure_ref"), wrapper.getSqlSet());
        assertFalse(wrapper.getParamNameValuePairs().values().stream()
                        .anyMatch(v -> v instanceof String s && s.contains("fileId")),
                "疑点不能回落到核查时算出的自动页");
    }

    @Test
    @DisplayName("恢复自动匹配：按核查口径重算，回到自动页")
    void restoreRecomputesAutoRefs() {
        when(matchMapper.selectList(any())).thenReturn(List.of());

        save(List.of());

        verify(drawingCheckService).attachFigureRefs(any(Project.class), any(), any());
        verify(issueMapper).update(isNull(), any());
    }

    private void match(long segmentId, int frame, String bbox) {
        CableDrawingMatch match = new CableDrawingMatch();
        match.setProjectId(PROJECT_ID);
        match.setSegmentId(segmentId);
        match.setFileId(48L);
        match.setFrame(frame);
        match.setBbox(bbox);
        when(matchMapper.selectList(any())).thenReturn(List.of(match));
    }

    private void save(List<BoqDtos.CableDrawingMatchReq.CableMatchItem> items) {
        service.saveCableDrawingMatches(PROJECT_ID,
                new BoqDtos.CableDrawingMatchReq(SEGMENT_ID, items));
    }

    private BoqDtos.CableDrawingMatchReq.CableMatchItem item(Long fileId, int frame) {
        return new BoqDtos.CableDrawingMatchReq.CableMatchItem(fileId, frame,
                new BoqDtos.BoundsVO(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN));
    }

    /** 取回写到 issue.figure_ref 的 JSON（update 的 set 值存在 wrapper 的参数表里） */
    private String writtenRef() {
        LambdaUpdateWrapper<Issue> wrapper = capturedUpdate();
        return wrapper.getParamNameValuePairs().values().stream()
                .filter(v -> v instanceof String s && s.contains("fileId"))
                .map(String.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("没有写入 figure_ref：" + wrapper.getSqlSet()));
    }

    @SuppressWarnings("unchecked")
    private LambdaUpdateWrapper<Issue> capturedUpdate() {
        ArgumentCaptor<Wrapper<Issue>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(issueMapper).update(isNull(), captor.capture());
        return (LambdaUpdateWrapper<Issue>) captor.getValue();
    }

    private ProjectFile file() {
        ProjectFile file = new ProjectFile();
        file.setId(48L);
        file.setProjectId(PROJECT_ID);
        file.setFileName("x.dwg");
        return file;
    }
}
