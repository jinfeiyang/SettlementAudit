package com.zjlt.preaudit.module.check.service;

import com.zjlt.preaudit.common.enums.Dict;
import com.zjlt.preaudit.common.util.JsonUtil;
import com.zjlt.preaudit.common.util.TextUtil;
import com.zjlt.preaudit.module.boq.entity.BoqDrawingMatch;
import com.zjlt.preaudit.module.boq.entity.BoqItem;
import com.zjlt.preaudit.module.check.service.DrawingCheckService.DrawingMaterial;
import com.zjlt.preaudit.module.issue.entity.Issue;
import com.zjlt.preaudit.module.project.entity.ProjectFile;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B3 图纸-清单核对：材料匹配与数量偏差的判定口径。
 */
class DrawingCheckServiceTest {

    private final DrawingCheckService service = new DrawingCheckService(null, null, null, null);

    @Test
    void 图纸材料与清单一致时不出疑点() {
        List<BoqItem> items = List.of(materialItem(1, "光缆接头盒", "48芯", "个", "10"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("光缆接头盒", "48芯", "个", "10.2"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));
        assertTrue(issues.isEmpty(), "偏差 2% 低于 5% 阈值不应出疑点");
    }

    @Test
    void 图纸数量偏小超过阈值出疑点() {
        List<BoqItem> items = List.of(materialItem(3, "光缆接头盒", "48芯", "个", "100"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("光缆接头盒", "48芯", "个", "94.6"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertEquals(1, issues.size());
        Issue issue = issues.get(0);
        assertEquals(Dict.ISSUE_DRAWING, issue.getIssueType());
        assertEquals("C1-QTY-LESS", issue.getRuleCode());
        assertTrue(issue.getTitle().contains("偏小 5.4%"), issue.getTitle());
        assertEquals(Dict.LEVEL_MEDIUM, issue.getLevel());
    }

    @Test
    void 图纸没有对应材料时出图纸无对应() {
        List<BoqItem> items = List.of(materialItem(5, "光分纤箱", "24芯", "个", "3"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("光缆接头盒", "48芯", "个", "10"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertEquals(1, issues.size());
        assertEquals("C1-NO-DRAWING", issues.get(0).getRuleCode());
        assertEquals("BOQ_ROW", issues.get(0).getRefType());
    }

    @Test
    void 芯数不同的同名材料不算匹配() {
        List<BoqItem> items = List.of(materialItem(7, "普通层绞式通信光缆", "GYTS-48B1", "米", "1000"));
        Map<String, DrawingMaterial> materials = Map.of("k",
                material("普通层绞式通信光缆", "GYTS-24B1", "米", "1000"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertEquals(1, issues.size());
        assertEquals("C1-NO-DRAWING", issues.get(0).getRuleCode());
    }

    @Test
    void 图纸简称光交能对上清单光缆交接箱且套个按一比一() {
        // 竣工图材料表写「新立光交 576芯 1个」，清单写「光缆交接箱 576芯 2套」——同一件器材
        List<BoqItem> items = List.of(materialItem(26, "光缆交接箱", "576芯", "套", "1"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("新立光交", "576芯", "个", "1"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertTrue(issues.isEmpty(), "简称与全称是同一件器材、套与个按 1:1，数量一致不应出疑点");
    }

    @Test
    void 光交简称匹配后数量偏小仍要出疑点() {
        List<BoqItem> items = List.of(materialItem(26, "光缆交接箱", "576芯", "套", "2"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("新立光交", "576芯", "个", "1"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertEquals(1, issues.size(), "匹配上之后要能按数量报偏差，不能停留在图纸无对应");
        assertEquals("C1-QTY-LESS", issues.get(0).getRuleCode());
        assertTrue(issues.get(0).getTitle().contains("偏小 50.0%"), issues.get(0).getTitle());
    }

    @Test
    void 定额的N芯以上不算芯数冲突() {
        // 定额写「288芯以上」是范围，图纸是 576 芯实物，不能因此判成两种材料
        BoqItem quota = materialItem(11, "安装落地式光缆交接箱 288芯以上", null, "套", "2");
        quota.setItemType(Dict.BOQ_QUOTA);
        List<Issue> issues = service.evaluate(1L, List.of(quota),
                Map.of("k", material("光缆交接箱", "576芯", "个", "2")), List.of("A.dwg"));

        assertTrue(issues.isEmpty(), issues.isEmpty() ? "" : issues.get(0).getTitle());
    }

    @Test
    void ODF子框与ODF框按同一设备匹配() {
        List<BoqItem> items = List.of(materialItem(15, "ODF框", "48芯", "套", "4"));
        Map<String, DrawingMaterial> materials = Map.of("k", material("安装ODF子框", "48芯", "个", "4"));
        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertTrue(issues.isEmpty(), issues.isEmpty() ? "" : issues.get(0).getTitle());
    }

    @Test
    void 图纸数量偏大也按偏差幅度分级() {
        List<Issue> high = service.evaluate(1L, List.of(materialItem(1, "光缆", "24芯", "米", "10")),
                Map.of("k", material("光缆", "24芯", "米", "13")), List.of("A.dwg"));
        assertEquals(1, high.size());
        assertEquals("C1-QTY-MORE", high.get(0).getRuleCode());
        assertEquals(Dict.LEVEL_HIGH, high.get(0).getLevel(), "偏大 30% 不能只给低风险");

        List<Issue> medium = service.evaluate(1L, List.of(materialItem(1, "光缆", "24芯", "米", "10")),
                Map.of("k", material("光缆", "24芯", "米", "11")), List.of("A.dwg"));
        assertEquals(Dict.LEVEL_MEDIUM, medium.get(0).getLevel());
    }

    @Test
    void 人工取消匹配后不再报图纸无对应() {
        BoqItem item = materialItem(1, "电缆", "", "米", "100");
        item.setId(11L);
        BoqDrawingMatch manual = new BoqDrawingMatch();
        manual.setBoqItemId(11L);
        manual.setManualType("UNMATCH");

        List<Issue> issues = service.evaluate(1L, List.of(item),
                Map.of("k", material("不相关材料", "", "米", "999")), List.of("A.dwg"),
                Map.of(11L, manual));

        assertTrue(issues.isEmpty(), issues.isEmpty() ? "" : issues.get(0).getTitle());
    }

    @Test
    void 人工指定匹配按指定材料比量而不是自动挑最像的() {
        BoqItem item = materialItem(1, "电缆", "", "米", "100");
        item.setId(12L);
        BoqDrawingMatch manual = new BoqDrawingMatch();
        manual.setBoqItemId(12L);
        manual.setManualType("MATCH");
        manual.setDrawingKey("forced");
        Map<String, DrawingMaterial> materials = Map.of(
                "auto", material("电缆", "", "米", "80"),
                "forced", material("人工确认的电缆", "", "米", "100"));

        List<Issue> issues = service.evaluate(1L, List.of(item), materials, List.of("A.dwg"),
                Map.of(12L, manual));

        assertTrue(issues.isEmpty(), issues.isEmpty() ? "" : issues.get(0).getTitle());
    }

    @Test
    void 定额子目行没有对应材料时也出图纸无对应() {
        BoqItem quota = materialItem(9, "打人(手)孔墙洞 砖砌人孔 3孔管以下", null, "处", "8");
        quota.setItemType(Dict.BOQ_QUOTA);
        List<Issue> issues = service.evaluate(1L, List.of(quota), Map.of("k",
                material("普通层绞式通信光缆", "GYTS-48B1", "米", "28344")), List.of("A.dwg"));

        assertEquals(1, issues.size(), "清单页对定额子目行也标「图纸无对应」，疑点必须对得上");
        assertEquals("C1-NO-DRAWING", issues.get(0).getRuleCode());
        assertEquals(9L, issues.get(0).getBoqItemId());
    }

    @Test
    void 定额子目行命中材料且单位可换算时也比数量() {
        BoqItem quota = materialItem(9, "光缆接头盒", "48芯", "个", "10");
        quota.setItemType(Dict.BOQ_QUOTA);
        List<Issue> issues = service.evaluate(1L, List.of(quota), Map.of("k",
                material("光缆接头盒", "48芯", "个", "5")), List.of("A.dwg"));

        assertEquals(1, issues.size(), "定额行同单位同口径时应与清单页一致报数量偏小");
        assertEquals("C1-QTY-LESS", issues.get(0).getRuleCode());
    }

    @Test
    void 定额子目行命中材料但单位不可比时不出数量疑点() {
        BoqItem quota = materialItem(9, "光缆接头盒", "48芯", "米", "10");
        quota.setItemType(Dict.BOQ_QUOTA);
        List<Issue> issues = service.evaluate(1L, List.of(quota), Map.of("k",
                material("光缆接头盒", "48芯", "个", "5")), List.of("A.dwg"));

        // 单位冲突时 score=0，按既有规则归到「图纸无对应」，但绝不能出数量偏差疑点
        assertEquals(1, issues.size());
        assertEquals("C1-NO-DRAWING", issues.get(0).getRuleCode());
    }

    @Test
    void 光缆数量偏差只按清单行出结论不另出总量疑点() {
        List<BoqItem> items = List.of(
                materialItem(4, "普通层绞式通信光缆", "GYTS-48B1", "米", "29973"),
                materialItem(5, "普通层绞式通信光缆", "GYTS-96B1", "米", "2658"));
        Map<String, DrawingMaterial> materials = new HashMap<>();
        materials.put("a", material("普通层绞式通信光缆", "GYTS-48B1", "米", "28344"));
        materials.put("b", material("普通层绞式通信光缆", "GYTS-96B1", "米", "2649"));

        List<Issue> issues = service.evaluate(1L, items, materials, List.of("A.dwg"));

        assertEquals(1, issues.size(), "总量口径的 5% 偏差落不到清单行，不应再单独出疑点");
        assertEquals("C1-QTY-LESS", issues.get(0).getRuleCode());
        assertEquals(4L, issues.get(0).getBoqItemId());
    }

    @Test
    void 疑点按清单行名称关联到图纸图元() {
        BoqItem item = materialItem(3, "光缆接头盒", "48芯", "个", "100");
        Issue issue = service.evaluate(1L, List.of(item),
                Map.of("k", material("光缆接头盒", "48芯", "个", "94.6")), List.of("A.dwg")).get(0);
        Map<String, Object> ref = new HashMap<>();
        ref.put("entityId", "2F1A");
        ref.put("canonical", TextUtil.canonicalName("光缆接头盒"));
        ref.put("bbox", Map.of("minX", 10, "minY", 20, "maxX", 30, "maxY", 24));

        service.applyFigureRefs(List.of(ref), List.of(issue), Map.of(item.getId(), item));

        assertNotNull(issue.getFigureRef(), "材料名一致时必须挂上图元引用");
        assertTrue(issue.getFigureRef().contains("2F1A"), issue.getFigureRef());
    }

    @Test
    void 同名不同规格的图元按规格选对() {
        BoqItem item = materialItem(4, "普通层绞式通信光缆", "GYTS-24B1", "米", "1000");
        Issue issue = service.evaluate(1L, List.of(item),
                Map.of("k", material("普通层绞式通信光缆", "GYTS-24B1", "米", "900")), List.of("A.dwg")).get(0);
        String canonical = TextUtil.canonicalName("普通层绞式通信光缆");
        Map<String, Object> wrong = figureRef(canonical, "GYTS-48B1", "48芯页", 6);
        Map<String, Object> right = figureRef(canonical, "GYTS-24B1", "24芯页", 9);

        service.applyFigureRefs(List.of(wrong, right), List.of(issue), Map.of(item.getId(), item));

        assertNotNull(issue.getFigureRef());
        assertTrue(issue.getFigureRef().contains("24芯页"), issue.getFigureRef());
        assertTrue(!issue.getFigureRef().contains("48芯页"), "规格对不上的页不能选中");
    }

    @Test
    void 同材料多页时把其它页作为多页候选带出() {
        BoqItem item = materialItem(3, "光缆接头盒", "48芯", "个", "100");
        Issue issue = service.evaluate(1L, List.of(item),
                Map.of("k", material("光缆接头盒", "48芯", "个", "94.6")), List.of("A.dwg")).get(0);
        String canonical = TextUtil.canonicalName("光缆接头盒");
        Map<String, Object> first = figureRef(canonical, "48芯", "第6页", 6);
        Map<String, Object> second = figureRef(canonical, "48芯", "第9页", 9);

        service.applyFigureRefs(List.of(first, second), List.of(issue), Map.of(item.getId(), item));

        Map<String, Object> payload = JsonUtil.toMap(issue.getFigureRef());
        assertEquals("第6页", payload.get("text"));
        assertTrue(payload.get("related") instanceof List<?> list && list.size() == 1,
                "同材料其它页应作为多页候选带出：" + issue.getFigureRef());
    }

    @Test
    void 材料名称对不上时不写图元引用() {
        BoqItem item = materialItem(5, "光缆接头盒", "48芯", "个", "3");
        Issue issue = service.evaluate(1L, List.of(item),
                Map.of("k", material("光缆接头盒", "48芯", "个", "10")), List.of("A.dwg")).get(0);
        Map<String, Object> ref = new HashMap<>();
        ref.put("entityId", "9C3D");
        ref.put("canonical", TextUtil.canonicalName("光缆交接箱"));

        service.applyFigureRefs(List.of(ref), List.of(issue), Map.of(item.getId(), item));

        assertNull(issue.getFigureRef(), "名称对不上宁可不定位，也不能指到别的图元");
    }

    @Test
    void 新解析结果的材料图元引用带图元ID与坐标框() {
        ProjectFile file = new ProjectFile();
        file.setId(7L);
        file.setFileName("A.dwg");
        Map<String, Object> root = JsonUtil.toMap("""
                {"materialSummary":[{"name":"光缆接头盒","quantity":10,"entityRefs":[
                  {"entityId":"2F1A","entityType":"TEXT","text":"光缆接头盒","x":1.5,"y":2.5,
                   "frame":3,"sheet":"S3","title":"材料表",
                   "bbox":{"minX":1.2,"minY":2.3,"maxX":6.8,"maxY":4.1}}]}]}
                """);
        List<Map<String, Object>> refs = new ArrayList<>();

        service.collectFigureRefs(root.get("materialSummary"), file, refs);

        assertEquals(1, refs.size());
        assertEquals(7L, refs.get(0).get("fileId"));
        assertEquals("2F1A", refs.get(0).get("entityId"));
        assertEquals(TextUtil.canonicalName("光缆接头盒"), refs.get(0).get("canonical"));
    }

    @Test
    void 旧解析结果没有图元ID时按图框与坐标生成稳定ID() {
        ProjectFile file = new ProjectFile();
        file.setId(7L);
        file.setFileName("A.dwg");
        Map<String, Object> root = JsonUtil.toMap("""
                {"textLabels":[{"text":"光缆接头盒","x":1.5,"y":2.5,"layer":"材料表","frame":3,
                  "bbox":{"minX":0,"minY":0,"maxX":100,"maxY":50}}]}
                """);
        List<Map<String, Object>> refs = new ArrayList<>();

        service.collectFigureRefs(root.get("textLabels"), file, refs);

        assertEquals(1, refs.size());
        assertEquals("TXT-7-3-1.5-2.5", refs.get(0).get("entityId"));
        assertNotNull(refs.get(0).get("bbox"), "没有图元坐标框时按文字坐标估一个");
        assertNotNull(refs.get(0).get("frameBBox"), "图框范围保留给整页标红用");
    }

    @Test
    void 材料表图元的整页范围取图框而不是文字框() {
        ProjectFile file = new ProjectFile();
        file.setId(7L);
        file.setFileName("A.dwg");
        Map<String, Object> root = JsonUtil.toMap("""
                {"materialSummary":[{"name":"光缆接头盒","quantity":10,"entityRefs":[
                  {"entityId":"2F1A","text":"光缆接头盒","x":1.5,"y":2.5,"frame":3,
                   "bbox":{"minX":1.2,"minY":2.3,"maxX":6.8,"maxY":4.1}}]}]}
                """);
        // frames 是解析结果里的图框列表，与图纸清单位置用同一套范围
        Map<Integer, Map<String, Object>> frameBoxes = Map.of(3,
                Map.of("minX", 0, "minY", 0, "maxX", 100, "maxY", 50));
        List<Map<String, Object>> refs = new ArrayList<>();

        service.collectFigureRefs(root.get("materialSummary"), file, frameBoxes, refs);

        assertEquals(1, refs.size());
        assertEquals(Map.of("minX", 0, "minY", 0, "maxX", 100, "maxY", 50),
                refs.get(0).get("frameBBox"),
                "材料表 entityRefs 的 bbox 是文字框，不能当整页范围");
    }

    // ------------------------------------------------------------------

    @Test
    void 重复计费段落按图上印的端点名定位图元() {
        Issue issue = new Issue();
        issue.setRefType("SEGMENT_GROUP");
        issue.setTitle("疑似重复计费：花木城地下室室分光交-2号楼2层弱电井（共 3 段）");
        Map<String, Object> label = figureRef(TextUtil.canonicalName("2号楼2层弱电井"), "",
                "2号楼2层弱电井", 18);

        service.applyFigureRefs(List.of(label), List.of(issue), Map.of());

        assertNotNull(issue.getFigureRef(), "施工光缆能关联到这一页，疑点也要能定位图元");
        assertTrue(issue.getFigureRef().contains("2号楼2层弱电井"), issue.getFigureRef());
    }

    @Test
    void 重复计费不认数字类短标注() {
        Issue issue = new Issue();
        issue.setRefType("SEGMENT_GROUP");
        issue.setTitle("疑似重复计费：4号楼B1F弱电井-2号楼B1F弱电井（共 2 段）");
        Map<String, Object> label = figureRef(TextUtil.canonicalName("2号楼"), "", "2号楼", 24);

        service.applyFigureRefs(List.of(label), List.of(issue), Map.of());

        assertNull(issue.getFigureRef(), "短标注会命中所有段落，不能拿来定位");
    }

    @Test
    void 清单行的图元匹配不放宽到端点名() {
        BoqItem item = materialItem(6, "罗佑宿舍1#楼光交-1#楼3F弱电井", "", "米", "100");
        Issue issue = new Issue();
        issue.setBoqItemId(item.getId());
        issue.setRefType("BOQ_ROW");
        issue.setTitle("图纸数量比清单偏小 50.0%：罗佑宿舍1#楼光交-1#楼3F弱电井");
        Map<String, Object> label = figureRef(TextUtil.canonicalName("1#楼3F弱电井"), "",
                "1#楼3F弱电井", 12);

        service.applyFigureRefs(List.of(label), List.of(issue), Map.of(item.getId(), item));

        assertNull(issue.getFigureRef(), "材料名仍按整名匹配，放宽只针对重复计费的段落名");
    }

    private Map<String, Object> figureRef(String canonical, String spec, String text, int frame) {
        Map<String, Object> ref = new HashMap<>();
        ref.put("fileId", 7L);
        ref.put("fileName", "A.dwg");
        ref.put("entityId", "E" + frame);
        ref.put("entityType", "TEXT");
        ref.put("text", text);
        ref.put("canonical", canonical);
        ref.put("spec", spec);
        ref.put("materialKey", canonical + "|" + TextUtil.normalize(spec));
        ref.put("frame", frame);
        ref.put("x", "1.5");
        ref.put("y", "2.5");
        ref.put("bbox", Map.of("minX", 1, "minY", 2, "maxX", 3, "maxY", 4));
        return ref;
    }

    private BoqItem materialItem(int rowNo, String name, String spec, String unit, String qty) {
        BoqItem item = new BoqItem();
        item.setId((long) rowNo);
        item.setRowNo(rowNo);
        item.setItemType(Dict.BOQ_SUPPLY_MATERIAL);
        item.setItemName(name);
        item.setFeatureDesc(spec);
        item.setUnit(unit);
        item.setQuantity(new BigDecimal(qty));
        return item;
    }

    private DrawingMaterial material(String name, String spec, String unit, String qty) {
        return new DrawingMaterial(name, spec, unit, new BigDecimal(qty), new ArrayList<>(List.of("A.dwg")));
    }
}
