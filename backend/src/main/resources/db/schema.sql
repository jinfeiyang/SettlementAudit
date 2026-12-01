-- ============================================================
-- 通信工程造价结算 AI 预审分析工具 —— 一期库表
-- 规则外置可配置：定额/取费规则落库（带版本与生效时间），支撑台账反哺闭环
-- 结论可追溯：疑点记录来源（规则ID/清单行号/图元ID/AI归因/复核状态）
-- 说明：MySQL 8.0 生产库；本地免装库的 H2 版本见 schema-h2.sql（内容保持一致）
-- ============================================================

CREATE DATABASE IF NOT EXISTS cost_preaudit DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE cost_preaudit;

-- 1. 用户与角色（RBAC：造价人员 / 项目经理，4A 统一认证接入预留）
CREATE TABLE IF NOT EXISTS sys_user (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(64) NOT NULL COMMENT '登录名/4A账号',
  password VARCHAR(200) COMMENT '密码摘要（SHA-256 加盐；接入 4A 后置空）',
  real_name VARCHAR(64) COMMENT '姓名',
  role_code VARCHAR(32) NOT NULL COMMENT 'AUDITOR 造价人员 / MANAGER 项目经理',
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1启用 0禁用',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_username (username)
) COMMENT '用户表';

-- 2. 项目与资料
CREATE TABLE IF NOT EXISTS proj_project (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_no VARCHAR(64) NOT NULL COMMENT '项目编号',
  project_name VARCHAR(255) NOT NULL COMMENT '项目名称',
  project_manager VARCHAR(64) COMMENT '项目经理',
  eng_type VARCHAR(32) COMMENT '工程类型：LINE 线路 / DEVICE 设备安装（页面暂不展示）',
  contract_no VARCHAR(64) COMMENT '合同编号',
  order_no VARCHAR(128) COMMENT '订单编号',
  builder_unit VARCHAR(255) COMMENT '施工单位',
  supervisor_unit VARCHAR(255) COMMENT '监理单位',
  construction_fee DECIMAL(18,2) COMMENT '施工费（元，不含税）',
  city VARCHAR(64) COMMENT '地市',
  owner_user_id BIGINT COMMENT '造价人员',
  settle_amount DECIMAL(18,2) COMMENT '结算送审金额',
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/IMPORTED/CHECKING/CHECKED/REPORTED/ARCHIVED',
  remark VARCHAR(512) COMMENT '备注',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_no (project_no)
) COMMENT '预审项目';

CREATE TABLE IF NOT EXISTS proj_file (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  file_type VARCHAR(32) NOT NULL COMMENT 'DWG/DXF/BOQ_EXCEL/RULE_EXCEL/SETTLE_DOC/OTHER',
  file_name VARCHAR(255) NOT NULL,
  storage_path VARCHAR(512) NOT NULL COMMENT '存储路径（容器云 PVC / MinIO）',
  file_size BIGINT,
  parse_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PARSING/SUCCESS/FAILED',
  parse_rate DECIMAL(6,2) COMMENT '清单可解析率（%）',
  parse_message VARCHAR(1024) COMMENT '解析提示/失败原因',
  parse_result LONGTEXT COMMENT '解析结果（JSON：图元量算/清单统计）',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project (project_id)
) COMMENT '项目资料文件';

-- 3. 工程量清单项（导入原文 + 标准化结果，行号用于回溯）
CREATE TABLE IF NOT EXISTS boq_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  source_file_id BIGINT COMMENT '来源文件',
  row_no INT COMMENT '清单行号（回溯定位用）',
  item_type VARCHAR(32) COMMENT 'QUOTA 工程量 / MATERIAL 乙供材料 / SUPPLY_MATERIAL 甲供材料 / SUPPLY_EQUIPMENT 甲供设备',
  source_sheet VARCHAR(64) COMMENT '来源工作表（表三甲/表四甲/表八）',
  item_code VARCHAR(64) COMMENT '原始编号',
  item_name VARCHAR(255) COMMENT '原始名称',
  feature_desc TEXT COMMENT '项目特征',
  unit VARCHAR(32),
  quantity DECIMAL(18,6),
  unit_price DECIMAL(18,4),
  total_price DECIMAL(18,2),
  std_item_code VARCHAR(64) COMMENT '标准化后编号（清单标准化产出）',
  std_item_name VARCHAR(255) COMMENT '标准化后名称',
  eng_type VARCHAR(32) COMMENT '标准化识别工程类型 LINE/DEVICE',
  match_quota_code VARCHAR(64) COMMENT '推荐定额子目编号（B1）',
  match_quota_name VARCHAR(255) COMMENT '推荐定额名称',
  match_score DECIMAL(6,4) COMMENT '匹配置信度 0~1',
  match_level TINYINT COMMENT '匹配级别 1精确 2语义召回 3未命中',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project (project_id),
  KEY idx_project_row (project_id, row_no)
) COMMENT '工程量清单项';

-- 3.1 清单行与图纸材料的人工匹配结论（MATCH 指定材料 / UNMATCH 取消匹配）
CREATE TABLE IF NOT EXISTS boq_drawing_match (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  boq_item_id BIGINT NOT NULL COMMENT '工程量清单行',
  drawing_key VARCHAR(600) COMMENT '图纸材料键：名称|规格|单位',
  manual_type VARCHAR(16) NOT NULL COMMENT 'MATCH 手动匹配 / UNMATCH 取消匹配',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_item (project_id, boq_item_id)
) COMMENT '清单与图纸材料的人工匹配';

-- 图纸材料的人工合并（同物异名合成一行）：一个成员一条记录，group_key 相同为同一组
CREATE TABLE IF NOT EXISTS drawing_material_merge (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  group_key VARCHAR(128) NOT NULL COMMENT '合并组标识',
  display_name VARCHAR(255) COMMENT '合并后展示的名称',
  member_key VARCHAR(600) NOT NULL COMMENT '成员材料键：名称|规格|单位',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_group (project_id, group_key)
) COMMENT '图纸材料的人工合并';

-- 图纸材料的人工编辑：材料键不变，仅覆盖名称/规格/单位/数量
CREATE TABLE IF NOT EXISTS drawing_material_edit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  material_key VARCHAR(600) NOT NULL COMMENT '材料键：名称|规格|单位',
  name VARCHAR(255),
  spec VARCHAR(255),
  unit VARCHAR(32),
  quantity DECIMAL(20,6),
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_material (project_id, material_key)
) COMMENT '图纸材料的人工编辑';

-- 3.2 表七光缆施工基准价逐段明细（B4 重复计费识别的数据源）
CREATE TABLE IF NOT EXISTS boq_fixed_segment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  source_file_id BIGINT COMMENT '来源清单文件',
  row_no INT COMMENT '表七原始行号',
  segment_name VARCHAR(500) COMMENT '段落名称原文（如「黄岩朱砂街红三路1-黄岩朱砂街红三路2」）',
  core_count INT COMMENT '送审光缆芯数',
  length DECIMAL(18,4) COMMENT '段长度（米）',
  fee_rate DECIMAL(18,4) COMMENT '敷设工费单价',
  discount DECIMAL(10,4) COMMENT '折扣系数',
  other_fee DECIMAL(18,4) COMMENT '其他费单价（元/米）',
  fuse_cores DECIMAL(18,4) COMMENT '熔接芯数',
  fuse_rate DECIMAL(18,4) COMMENT '熔接测试单价',
  amount DECIMAL(18,2) COMMENT '工费合计',
  dedup_key VARCHAR(500) COMMENT '去重键：段落名规范化 + 起止点排序（反转同键）',
  dup_group INT DEFAULT 0 COMMENT '重复组号：0 无重复，>0 同组为疑似重复段',
  dup_type VARCHAR(16) COMMENT 'REVERSED 起止点反转 / SIMILAR 名称高度相似',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project (project_id),
  KEY idx_dedup (project_id, dedup_key)
) COMMENT '表七光缆施工基准价逐段明细';

-- 施工光缆段与图纸页的人工关联：一段可关联多页，一页一条记录
CREATE TABLE IF NOT EXISTS cable_drawing_match (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  segment_id BIGINT NOT NULL COMMENT '施工光缆段 id（boq_fixed_segment.id）',
  file_id BIGINT NOT NULL COMMENT '图纸文件 id',
  frame INT COMMENT '图框序号，NULL 表示图框外',
  bbox VARCHAR(500) COMMENT '定位范围 JSON：minX/minY/maxX/maxY',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_segment (project_id, segment_id)
) COMMENT '施工光缆段与图纸页的人工关联';

-- 4. 规则库（外置可配置，带版本与生效时间）
CREATE TABLE IF NOT EXISTS rule_quota (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  quota_code VARCHAR(64) NOT NULL COMMENT '定额子目编号',
  quota_name VARCHAR(255) NOT NULL COMMENT '定额名称',
  unit VARCHAR(32),
  base_price DECIMAL(18,4) COMMENT '基价',
  labor_price DECIMAL(18,4) COMMENT '人工费（取费基数用）',
  feature_keys TEXT COMMENT '特征关键词（JSON 数组，语义召回用）',
  eng_type VARCHAR(32) COMMENT '适用工程类型',
  version VARCHAR(32) NOT NULL DEFAULT 'v1',
  effective_date DATE,
  status TINYINT NOT NULL DEFAULT 1 COMMENT '1生效 0停用',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_code_version (quota_code, version)
) COMMENT '定额子目规则';

CREATE TABLE IF NOT EXISTS rule_fee (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  fee_code VARCHAR(64) NOT NULL COMMENT '费用项编码（人工费/材料费/规费/税金…）',
  fee_name VARCHAR(128) NOT NULL,
  base_formula VARCHAR(512) COMMENT '取费基数公式（DSL，如 人工费*1.0）',
  rate DECIMAL(10,6) COMMENT '费率',
  eng_category VARCHAR(64) COMMENT '适用工程类别',
  eng_type VARCHAR(32) COMMENT '适用工程类型',
  version VARCHAR(32) NOT NULL DEFAULT 'v1',
  effective_date DATE,
  status TINYINT NOT NULL DEFAULT 1,
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_code_version (fee_code, eng_category, version)
) COMMENT '取费规则';

-- 5. 疑点（三级分级 + 来源追溯 + AI 归因 + 人工复核）
CREATE TABLE IF NOT EXISTS issue (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  boq_item_id BIGINT COMMENT '关联清单项',
  issue_type VARCHAR(64) NOT NULL COMMENT 'QUOTA_MISMATCH/FEE_ERROR/QTY_ERROR/DUP_CHARGE/DRAWING_MISMATCH/OTHER',
  level TINYINT NOT NULL COMMENT '3高=确定偏差 2中=疑似需复核 1低=提示性',
  rule_id BIGINT COMMENT '命中规则ID（审计链）',
  rule_code VARCHAR(64) COMMENT '命中规则标识（如 B1-EXACT / B2-FEE-RATE）',
  ref_type VARCHAR(32) COMMENT 'BOQ_ROW 清单行号 / ENTITY_ID 图元ID',
  ref_value VARCHAR(255) COMMENT '行号或图元ID（回溯定位）',
  title VARCHAR(255) NOT NULL,
  detail TEXT COMMENT '确定性内核判定明细',
  ai_note TEXT COMMENT 'LLM 归因解释（仅建议，不写入金额/结论）',
  ai_model VARCHAR(64) COMMENT '生成 ai_note 的模型标识',
  ai_error VARCHAR(255) COMMENT 'AI 归因失败原因码+说明（成功为空，供运维定位）',
  ai_references TEXT COMMENT '归因依据 JSON（清单行/定额/取费规则/判定口径）',
  figure_ref TEXT COMMENT '图纸图元引用 JSON（文件/图元ID/图框/坐标框）',
  review_status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/CONFIRMED/REJECTED',
  reviewer_id BIGINT,
  review_time DATETIME,
  review_comment VARCHAR(512),
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project_level (project_id, level),
  KEY idx_boq_item (boq_item_id)
) COMMENT '疑点清单';

-- 6. 预审报告（模板装配 + AI 成文，版本管理）
CREATE TABLE IF NOT EXISTS report (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  title VARCHAR(255) NOT NULL,
  content LONGTEXT COMMENT '结构化内容（JSON：章节/表格/文字，Word 导出源）',
  ai_model VARCHAR(64) COMMENT '成文所用模型（空=模板成文）',
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/CONFIRMED/EXPORTED',
  version INT NOT NULL DEFAULT 1,
  confirm_user_id BIGINT COMMENT '项目经理确认人',
  confirm_time DATETIME,
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project (project_id)
) COMMENT '预审报告';

-- 7. 异步任务（核查/解析进度，G2）
CREATE TABLE IF NOT EXISTS async_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT COMMENT '所属项目',
  task_type VARCHAR(32) NOT NULL COMMENT 'CHECK 核查 / PARSE 解析',
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCESS/FAILED',
  progress INT NOT NULL DEFAULT 0 COMMENT '0-100',
  total INT NOT NULL DEFAULT 0,
  message VARCHAR(1024),
  result_json LONGTEXT COMMENT '任务结果摘要（命中率/疑点数等）',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_project (project_id)
) COMMENT '异步任务';

-- 8. 审计日志（G3 安全基线）
CREATE TABLE IF NOT EXISTS audit_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT,
  username VARCHAR(64),
  action VARCHAR(32) COMMENT 'HTTP 方法',
  target VARCHAR(512) COMMENT '请求路径',
  detail VARCHAR(1024) COMMENT '参数摘要',
  ip VARCHAR(64),
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_user (username),
  KEY idx_time (create_time)
) COMMENT '操作审计日志';

-- 9. 人工结论统一台账：把编辑/合并/匹配/数量分项修正集中登记，支持查看、撤销与来源追溯
CREATE TABLE IF NOT EXISTS manual_conclusion (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  project_id BIGINT NOT NULL,
  type VARCHAR(32) NOT NULL COMMENT 'DRAWING_EDIT/MERGE/MATCH/QUANTITY_FIX',
  biz_key VARCHAR(600) NOT NULL COMMENT '业务唯一键：材料键/合并组/清单行/数量修正三元组',
  ref1 VARCHAR(600) COMMENT '撤销用参数1：materialKey/groupKey/boqItemId/fileId',
  ref2 VARCHAR(600) COMMENT '撤销用参数2：quantity fix 的 materialKey',
  ref3 VARCHAR(600) COMMENT '撤销用参数3：quantity fix 的 partKey',
  source_desc VARCHAR(512) COMMENT '来源描述：图纸文件/材料键/清单行',
  summary VARCHAR(1024) COMMENT '结论摘要：改成了什么',
  before_value TEXT COMMENT '变更前值，无法取得时为原始解析值说明',
  after_value TEXT COMMENT '变更后值',
  user_id BIGINT,
  username VARCHAR(64),
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/REVOKED',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  revoke_by VARCHAR(64),
  revoke_time DATETIME,
  KEY idx_project_status (project_id, status),
  KEY idx_project_type (project_id, type)
) COMMENT '人工结论统一台账';

-- ------------------------------------------------------------
-- 已存在的库升级用（新建库无需执行，建表语句已包含这些列）：
-- ALTER TABLE proj_project ADD COLUMN contract_no VARCHAR(64) COMMENT '合同编号' AFTER eng_type;
-- ALTER TABLE proj_project ADD COLUMN order_no VARCHAR(128) COMMENT '订单编号' AFTER contract_no;
-- ALTER TABLE proj_project ADD COLUMN builder_unit VARCHAR(255) COMMENT '施工单位' AFTER order_no;
-- ALTER TABLE proj_project ADD COLUMN supervisor_unit VARCHAR(255) COMMENT '监理单位' AFTER builder_unit;
-- ALTER TABLE proj_project ADD COLUMN construction_fee DECIMAL(18,2) COMMENT '施工费（元，不含税）' AFTER supervisor_unit;
-- 项目编号不唯一（同一项目编号下可有多张订单）：
-- ALTER TABLE proj_project DROP INDEX uk_project_no, ADD INDEX idx_project_no (project_no);
-- ALTER TABLE boq_item ADD COLUMN item_type VARCHAR(32) AFTER row_no, ADD COLUMN source_sheet VARCHAR(64) AFTER item_type;
-- 疑点图元级回溯：已有库补列
-- ALTER TABLE issue ADD COLUMN figure_ref TEXT COMMENT '图纸图元引用 JSON（文件/图元ID/图框/坐标框）' AFTER ai_references;

-- ------------------------------------------------------------
-- 意见反馈：用户上报问题并附截图，项目经理可回复处理
CREATE TABLE IF NOT EXISTS sys_feedback (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT COMMENT '提交人ID',
  username VARCHAR(64) COMMENT '提交人账号',
  real_name VARCHAR(64) COMMENT '提交人姓名',
  feedback_type VARCHAR(32) NOT NULL COMMENT 'BUG 功能异常 / DATA 数据错误 / SUGGESTION 体验建议 / OTHER 其他',
  title VARCHAR(200) NOT NULL COMMENT '问题标题',
  content VARCHAR(2000) NOT NULL COMMENT '问题描述',
  contact VARCHAR(100) COMMENT '联系方式（可选）',
  page_url VARCHAR(255) COMMENT '提交时所在页面',
  attachments VARCHAR(1000) COMMENT '截图相对路径，逗号分隔',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待处理 / PROCESSING 处理中 / DONE 已解决',
  reply VARCHAR(1000) COMMENT '处理回复',
  reply_by VARCHAR(64) COMMENT '回复人',
  reply_time DATETIME COMMENT '回复时间',
  deleted TINYINT NOT NULL DEFAULT 0,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_feedback_user (user_id),
  KEY idx_feedback_status (status)
) COMMENT '意见反馈';

-- ============ 增量迁移（已上线环境手工执行；新建库无需执行） ============
-- v0.2 疑点 AI 归因失败原因（用于定位「为什么没有 AI 归因」）
-- ALTER TABLE issue ADD COLUMN ai_error VARCHAR(255) COMMENT 'AI 归因失败原因码+说明（成功为空，供运维定位）' AFTER ai_model;
