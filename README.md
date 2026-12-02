# 通信工程造价结算 AI 预审分析工具

造价人员与 AI 协同的结算预审工具：**双轨并行** = 确定性核算内核（CAD 矢量解析、清单标准化、定额/取费核查、疑点分级）+ 大模型（语义对齐、疑点归因、报告成文；不改金额、不下结论）。

## 拿到代码后如何运行（先看这里）

本章节面向第一次拿到代码的人，覆盖 Windows / macOS 本地运行。无需 Docker、K8s、MySQL 或 Redis；默认用 H2 文件库，首次启动自动建表并初始化演示账号和首批规则。

### 1. 先确认你拿到的是哪种代码

| 来源 | `.env` 情况 | 演示样例文件 | 说明 |
| --- | --- | --- | --- |
| 交付压缩包 `SettlementAudit_delivery_*.zip` | **已包含** `ai-service/.env` | **已包含** | 内含 ODA 路径、LLM 地址/密钥/模型和主目录下的演示样例；解压后直接按下面步骤运行 |
| Git 仓库 clone / 下载源码 | **不包含** `ai-service/.env` | **已包含** | `.env` 被 Git 忽略，需向交付方索取或自行创建；两个演示样例随仓库提交 |

仓库和交付包中均包含两个演示样例文件，位于仓库主目录，可直接用于新建项目导入验证：

```text
13结算-2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072-初审.xls
2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072.dwg
```

其中清单样例是老版 `.xls` 格式，后端已支持直接上传解析；DWG 样例用于验证 ODA 转换链路。如果只测试 DXF，请在界面中另行上传 DXF 文件。演示视频脚本另外使用 `scripts/demo-video/work/assets/` 下的样例副本，手动验证请以仓库主目录的这两个文件为准。

如果是交付方准备压缩包，在项目根目录执行：

```bash
npm run package:delivery
```

压缩包输出到 `delivery/`，包含 `.env`，但不包含 `.git`、`node_modules`、`target`、本地数据库和视频中间产物。压缩包包含 API Key，请只通过安全渠道交付。

### 2. 安装前置环境

| 组件 | 版本 | 是否必须 | 说明 |
| --- | --- | --- | --- |
| Node.js | 18+，建议 20 LTS | 必须 | 前端与根目录启动脚本 |
| npm | 随 Node 安装 | 必须 | 安装前端/根依赖 |
| Python | 3.11，3.10+ 通常可用 | 必须 | AI/解析服务 |
| JDK | 17+ | 必须 | 后端编译运行 |
| Maven | 3.8+ | 必须 | 后端构建运行 |
| MySQL | 8.0 | 可选 | 本地默认 H2，不需要 MySQL |
| Redis | 6+ | 可选 | 一期未强依赖 |
| ODA File Converter | 官方免费软件 | DWG 必须，DXF 可跳过 | 由 `npm run setup:oda` 自动安装配置，仓库不提供二进制 |

检查命令：

```bash
node -v
npm -v
python --version      # Windows
python3 --version     # macOS / Linux
java -version
mvn -v
```

如果 macOS/Linux 没有 JDK 或 Maven，可执行：

```bash
bash scripts/install-toolchain.sh
```

Windows 需自行安装 JDK 17 和 Maven 3.8+，并确认 `mvn -v` 能在 PowerShell 中运行。

### 3. 一条命令安装依赖并启动

在仓库根目录执行（Windows 用 PowerShell，macOS/Linux 用终端，命令相同）：

```bash
npm start
```

`npm start` 会自动完成这些事，已装好的部分会跳过，重复执行也安全：

1. 检查并安装根依赖（`npm install`）
2. 检查并安装前端依赖（`frontend/node_modules` 缺 `vite` 时才装）
3. 检查并安装 Python 依赖（缺 `fastapi` / `uvicorn` / `python-multipart` 时才 `pip install`）
4. 解析 JDK / Maven，清理 IDE 注入的环境变量，同时启动三端

按需追加参数：

```bash
npm start -- --with-oda        # 先安装并配置 ODA（DWG 图纸解析需要），再启动
npm start -- --install-only    # 只装依赖，不启动
```

Windows 上 ODA 安装需要联网和管理员权限（脚本会优先用 winget，失败时提示以管理员身份重开终端）；只处理 DXF 或暂不解析 DWG 时不用加这个参数。

启动后三个服务：

| 服务 | 地址 | 说明 |
| --- | --- | --- |
| 前端 | `http://localhost:5173` | 主界面 |
| 后端 | `http://localhost:8080/api/doc.html` | Knife4j 接口文档 |
| AI/解析服务 | `http://localhost:8000/health` | 图纸解析、清单解析、LLM 网关 |

停止服务：在运行 `npm start` 的终端按 `Ctrl+C`。

想手动分步执行也可以（效果与 `npm start` 一致）：

```bash
npm install
npm --prefix frontend install
python -m pip install -r ai-service/requirements.txt   # macOS 用 python3
npm run dev
```

### 4. `.env` 配置说明

`ai-service/.env` 有四类配置：

```text
AI_ODA_CONVERTER_PATH=...
AI_LLM_BASE_URL=...
AI_LLM_API_KEY=...
AI_LLM_MODEL=...
```

- `AI_ODA_CONVERTER_PATH`：`npm run setup:oda` 会自动写入，不需要手工填。
- `AI_LLM_*`：来自交付包时已配置；Git 下载时需要自行创建或索取。
- 交付包默认使用 DeepSeek 官方接口（`AI_LLM_BASE_URL=https://api.deepseek.com/v1`、`AI_LLM_MODEL=deepseek-chat`）；省公司内网网关的三行以 `#` 注释保留在 `.env` 中，内网环境放开注释、注释掉 DeepSeek 三行即可切回。
- 未配置 LLM：主链路仍可运行，但 AI 归因和报告成文会降级为模板文案。
- `.env` 含密钥，不要提交 Git，也不要上传到公开网盘。

### 5. DWG / DXF 图纸说明

- DXF：无需 ODA，安装 Python 依赖后即可解析。
- DWG：必须先安装 ODA File Converter。只需要在运行 AI 服务的电脑安装一次，不需要每个浏览器客户端安装。
- 一键安装：

```bash
npm run setup:oda
```

- 只检测并补写配置：

```bash
npm run setup:oda -- --check
```

- 网络受限时手动下载官方安装包后执行：

```bash
npm run setup:oda -- --installer /path/to/安装包.dmg
npm run setup:oda -- --installer C:\path\to\ODAFileConverter.msi
```

指定 `--installer` 时会强制从该安装包重装，不会复用已存在的 ODA 安装；适合“之前某个安装包可用、新安装不可用”的场景。

macOS 若同时存在多个 ODA 版本（例如 `ODAFileConverter.app` 和带时间后缀的 `ODAFileConverter xxx.app`），脚本会全部探测。若新下载版本不可用、旧版本可用，可直接指定可执行文件：

```bash
npm run setup:oda -- --executable "/Applications/ODAFileConverter 10-56-01-947.app/Contents/MacOS/ODAFileConverter"
```

安装后访问 `http://localhost:8000/health`，应看到：

```json
"oda_configured": true
```

如果 AI 服务是在安装 ODA 之前启动的，需重启 `npm run dev` 或 `npm run dev:ai`。

### 6. 登录账号与第一次验证

打开 `http://localhost:5173`：

| 账号 | 密码 | 角色 | 权限 |
| --- | --- | --- | --- |
| `admin` | `123456` | 项目经理（管理员账号） | 全部功能，含用户管理与报告确认 |
| `manager` | `123456` | 项目经理 | 全部功能，含报告确认 |

> 一期只实现 `MANAGER` 一个角色（造价人员与项目经理的权限区分留待二期接入 4A 统一权限），两个演示账号权限相同；`manager` 单独保留，用于演示「另一个人确认报告」的流程。

建议按下面顺序验证：

1. `admin` 登录，确认工作台和项目管理正常。
2. 新建预审项目，在「资料与解析」中上传主目录下的演示样例：
   `13结算-2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072-初审.xls`
   和 `2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072.dwg`，
   确认清单与图纸自动解析。
3. 发起自动核查，查看疑点分级、风险点分类和 AI 归因。
4. 打开疑点详情，确认 `AI_LLM_MODEL` 对应模型信息；未配置 LLM 时显示模板降级文案。
5. 用 `manager` 登录，确认报告管理和报告确认流程。

### 7. 常见问题

| 现象 | 处理 |
| --- | --- |
| `spawn mvn ENOENT` | Maven 不在 PATH；Windows 安装 Maven 后重开终端，macOS/Linux 可执行 `bash scripts/install-toolchain.sh` |
| 8080 / 8000 / 5173 端口占用 | 关闭旧服务；macOS/Linux 用 `lsof -nP -iTCP:8080 -sTCP:LISTEN`，Windows 用 `netstat -ano | findstr :8080` |
| H2 文件被锁 | 关闭其他后端实例或 IDE 中运行的 Application |
| AI 服务启动失败 | 确认已安装 `python-multipart`；重新执行 pip 安装命令 |
| `/health` 中 `oda_configured=false` | 执行 `npm run setup:oda`，然后重启 AI 服务 |
| DWG 上传失败但 DXF 正常 | ODA 未安装或路径错误；执行 `npm run setup:oda -- --check` |
| 报 `DWG 无法直接解析，需先装 ODA File Converter` | AI 服务没有读到 ODA 配置：执行 `npm run setup:oda`，重启 `npm run dev` 或 `npm run dev:ai`，再确认 `/health` 的 `oda_configured=true` |
| `ODA 转换未产出 DXF（exit -9）` | macOS 多为 Gatekeeper 隔离属性：执行 `npm run setup:oda -- --check` 自动清除；仍失败时手动执行 `xattr -dr com.apple.quarantine /Applications/ODAFileConverter.app` 并重启 AI 服务。Linux 检查 Xvfb/xauth 和内存 |
| 新下载的 ODA 不可用，旧版本可用 | 用 `--executable` 直接指定旧版本，例如 `npm run setup:oda -- --executable "/Applications/ODAFileConverter <后缀>.app/Contents/MacOS/ODAFileConverter"`，然后重启 AI 服务 |
| macOS 提示“ODAFileConverter 已损坏，无法打开” | 常见原因是安装时 Qt framework 的 `Versions/Current` 等符号链接被复制成普通文件。请用 `npm run setup:oda -- --installer <DMG路径>` 重装；新版脚本会保留符号链接，并在结构异常时提示重装 |
| LLM 归因显示模板文案 | `.env` 中 `AI_LLM_*` 未配置或密钥无效；检查后重启 AI 服务 |
| 换到别的电脑/网络后 AI 归因卡住或报 502/503 | 交付包默认指向 DeepSeek 官方接口（`api.deepseek.com`），需要该网络能访问外网且 Key 有余额；`/health` 的 `llm_configured:true` 只代表参数已配，不代表网络可达。省公司内网环境把 `.env` 里已注释的网关三行放开、注释掉 DeepSeek 三行即可；不配置或不可用时主链路与模板文案照常可用 |
| 启动前端报 `Failed to write to output file ... Access is denied` 或 `Cannot read directory "../../../../.."` | 解压/安装是在带完整性隔离的终端（IDE 内置终端、沙箱）里做的，`node_modules` 里的可执行文件被标成了低完整性，跑起来写不了目录。在普通 PowerShell（管理员）里对该目录重置一次：`icacls "解压目录" /setintegritylevel "(OI)(CI)M" /T /C`；或换普通终端重新 `npm install` |

## 仓库结构

```
.
├── backend/        Java 17 + Spring Boot 3.x 业务服务（模块化单体，二期拆服务）
├── ai-service/     Python + FastAPI 独立 AI/解析服务（CAD 解析、清单解析、LLM 网关）
├── frontend/       Vue 3 + TypeScript + Element Plus + ECharts PC 端
└── docs/           需求、技术选型、功能点、开发计划、容器云部署方案
```

## 一期已实现（M1 主链路）

| 需求点 | 实现内容 | 代码位置 |
| --- | --- | --- |
| A2 清单导入标准化 | Excel 表头自适应解析、行号保留、单位/工程类型归一、可解析率统计、模板下载 | `backend/.../module/boq`、`ai-service/app/services/boq_parser.py` |
| A1 图纸解析 | DXF 直解（ezdxf）→ 图层/块/标注提取 + 线缆长度、设备数量量算；DWG 经 ODA 转换 | `ai-service/app/services/dxf_parser.py` |
| A3 规则库 | 定额子目 / 取费规则 CRUD、Excel 导入与模板下载、版本与生效时间 | `backend/.../module/rule`、前端「规则库」 |
| A4/A5 项目资料 | 项目 CRUD、资料上传、异步解析与状态跟踪、原件下载 | `backend/.../module/project`、前端「项目管理」「资料与解析」 |
| B1 定额三级核查 | 一级精确匹配 → 二级特征语义召回（关键词 + 名称相似度，取前三）→ 三级换算系数校验 | `backend/.../module/check/QuotaMatchService` |
| B2 取费核查 | 取费基数（人工费/直接费）、费率与工程类别匹配、应计金额与送审核算偏差 | `backend/.../module/check/FeeCheckService` |
| D1 疑点清单 | 三级分级（高/中/低）、类型分类（定额/取费/工程量合价/重复计费/图纸核对）、风险点分类（偏差/错套/漏套/重复计费/取费规则/图纸不符/数据异常）、Excel 导出 | `backend/.../module/issue` |
| D2 回溯定位 | 疑点 → 清单行号，前端跨页定位并高亮 | `IssueService.locate`、`BoqPanel` |
| D3 疑点复核 | 分级/风险点/类型/状态筛选、逐条与批量确认/驳回、复核意见 | `backend/.../module/issue`、前端「疑点复核」 |
| C3/D4/D5 报告 | 模板装配 + AI 成文（不可用降级模板文案）、内容编辑、版本管理、项目经理确认、Word 导出 | `backend/.../module/report` |
| F1 流程引擎 | DRAFT→IMPORTED→CHECKING→CHECKED→REPORTED→ARCHIVED 状态校验 | `Dict` + `ProjectService.transit` |
| G2 异步调度 | 核查/解析任务独立线程池 + `async_task` 进度与结果摘要 | `common/config/AsyncConfig`、`CheckRunner` |
| G3 安全基线 | 登录令牌（HMAC）、RBAC（造价人员/项目经理）、写操作审计日志 | `common/security`、`module/system` |
| G4 意见反馈 | 问题上报（类型/标题/描述/联系方式）、截图上传（≤5MB，png/jpg/gif/webp）、我的/全部反馈列表、项目经理回复与状态流转 | `backend/.../module/feedback`、前端「意见反馈」 |

**本期不做（顺延二期）**：C2 归因全量、D2 图元坐标回溯、E 模块。

## 环境要求（本地开发）

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17+ | 后端编译运行 |
| Maven | 3.8+ | 后端构建 |
| Node.js | 18+（建议 20 LTS） | 前端 |
| Python | 3.11 | AI/解析服务（`pip install -r ai-service/requirements.txt`） |
| MySQL | 8.0 | **可选**：local profile 默认使用 H2 文件库，免安装即可跑通 |
| Redis | 6+ | 一期未强依赖 |

> 部署环境为联通容器云平台（K8s，基础镜像 `library/uos-server-20-1070u1a`），详见 [docs/04-容器云部署方案.md](docs/04-容器云部署方案.md)。

## 启动方式

```bash
# 一条命令：装好缺失依赖并启动 后端(8080, H2) + AI服务(8000) + 前端(5173)
npm start

# 顺带安装并配置 ODA（DWG 图纸解析需要）
npm start -- --with-oda

# 机器上没有 JDK / Maven（brew 也不可用）时，装便携工具链到 ~/tools，无需 sudo
bash scripts/install-toolchain.sh
```

> 后端由 `scripts/run-backend.js` 启动，JDK / Maven 由 `scripts/toolchain.js` 统一解析：
> 环境变量（`JAVA_HOME` / `MAVEN_HOME`）→ PATH → `~/tools` 便携工具链 → macOS 系统 JDK。
> 报 `spawn mvn ENOENT` 说明这台机器没装 Maven，执行上面的安装脚本即可（Windows 装完
> Maven 并确认 `mvn` 在 PATH 里即可，无需该脚本）。

单独启动：

```bash
npm run dev:backend        # 后端，local profile（H2 文件库，自动建表与演示数据）
npm run dev:backend:mysql  # 后端，连接本地 MySQL（需先执行 db/schema.sql）
npm run dev:ai             # AI/解析服务（8000）
npm run dev:web            # 前端（5173，代理 /api -> 8080、/ai -> 8000）
```

### ODA File Converter 一键安装（DWG 必需）

```bash
npm run setup:oda
```

脚本会自动检测系统：macOS 从 ODA 官方下载对应 Apple 芯片/Intel 的 DMG 并安装；
Windows 优先用 `winget` 安装，失败时下载官方 MSI（需要管理员权限）。安装后自动写入
`ai-service/.env` 的 `AI_ODA_CONVERTER_PATH`，无需手工改配置。仓库不分发 ODA 二进制。

只检测/补写配置、不下载安装：

```bash
npm run setup:oda -- --check
```

如果网络环境无法访问 ODA 官网，可先从 <https://www.opendesign.com/guestfiles/oda_file_converter>
手动下载安装包，再执行：

```bash
npm run setup:oda -- --installer /path/to/安装包.dmg
```

安装后访问 `http://localhost:8000/health`，`oda_configured` 应为 `true`。如果 AI 服务是在安装 ODA 之前启动的，需重启 `npm run dev` 或 `npm run dev:ai` 后再复核。

### 交付压缩包（含 `.env`）

```bash
npm run package:delivery
```

输出到 `delivery/SettlementAudit_delivery_时间戳.zip`。该压缩包会**明确包含** `ai-service/.env`
（ODA 路径与 LLM 配置），并排除 `.git`、`node_modules`、`target`、缓存、本地数据库和视频中间产物。
压缩包内含 API Key，请仅通过安全渠道交付，不要上传到公开网盘或代码仓库。

访问 `http://localhost:5173`，演示账号（一期只有 `MANAGER` 一个角色，两账号权限相同）：

| 账号 | 密码 | 角色 | 权限 |
| --- | --- | --- | --- |
| `admin` | `123456` | 项目经理（管理员账号） | 全部功能，含用户管理与报告确认 |
| `manager` | `123456` | 项目经理 | 全部功能，含报告确认 |

### MySQL 方式（生产/测试）

```bash
mysql -uroot -p < backend/src/main/resources/db/schema.sql
mysql -uroot -p < backend/src/main/resources/db/data.sql   # 可选演示数据
DB_URL='jdbc:mysql://localhost:3306/cost_preaudit?...' DB_USERNAME=root DB_PASSWORD=xxx npm run dev:backend:mysql
```

## 一期主链路演示（≤10 分钟）

1. `admin` 登录 → 项目管理 → 新建预审项目（工程类型选「通信线路」，填写结算送审金额）。
2. 进入「预审作业」→ 资料与解析 → 下载清单模板，按模板准备清单后上传（自动解析，显示可解析率）。
3. 点「发起自动核查」→ 轮询进度 → 完成后自动跳转疑点复核。
4. 疑点复核：按级别筛选，查看确定性判定明细与 AI 归因建议，逐条确认/驳回；「定位」跳转清单行并高亮。
5. 「预审报告」→ 生成报告初稿（含项目概况、核查结果汇总、疑点明细、处理建议）→ 编辑 → 导出 Word。
6. 退出后用 `manager` 登录 → 报告管理 → 确认报告。

### 指标口径（一期验收对齐）

- **清单可解析率** = 成功解析行 / 清单候选数据行，展示在资料列表与解析提示中（目标 ≥ 95%）。
- **定额自动匹配率** = （精确匹配行 + 语义召回达阈值行）/ 应套定额行，展示在项目概览与工作台（目标 ≥ 85%）。分母只含应套定额的行，取费行、其他费行、甲供材料/设备行不参与；工作台按行加权汇总，同一项目只取最新一次核查。清单自带定额编号的行按已套用计入精确匹配，其套用是否恰当需人工复核。
- **疑点分级**：高=确定性偏差（定额未匹配、工程量/合价异常、取费偏差>15%）；中=疑似需复核（语义召回、单位换算、取费偏差>5%）；低=提示性。
- **疑点风险点**（与级别、类型并列的第三维，按 `ruleCode` 归档）：偏差=数量/单价/合价/取费金额/图纸数量偏差；错套=语义召回待确认、计量单位换算；漏套=有价行未匹配定额；重复计费=表七同段重复（起止反转/名称高度相似，只提示不核减）；取费规则=无规则/无价格/混合计价/无结算价；图纸不符=图纸无对应材料；数据异常=工程量为空或非正。疑点清单与导出按该维度筛选。

## AI/解析服务说明

- 未配置 LLM（`AI_LLM_BASE_URL` / `AI_LLM_API_KEY`）时：`/llm/chat` 返回 503，后端自动降级为模板文案，主链路不受影响。
- 未安装 `ezdxf` 或图纸异常（加密/Xref）时：图纸解析返回明确失败原因，清单核查不受影响。
- DWG 需先由 ODA File Converter 转 DXF：推荐先执行 `npm run setup:oda` 一键安装并配置；也可手工安装后设 `AI_ODA_CONVERTER_PATH`（macOS 一般 `/Applications/ODAFileConverter.app/Contents/MacOS/ODAFileConverter`，Linux `/usr/bin/ODAFileConverter`）。留空时自动探测这些路径与 PATH，`/health` 的 `oda_converter` 返回实际命中路径；一期图元坐标回溯延后至二期，仅做清单行号回溯。

## 接口

后端启动后访问 `http://localhost:8080/api/doc.html`（Knife4j）查看全部接口：

- `/auth/login`、`/auth/me`
- `/projects`、`/projects/{id}/overview`、`/projects/{id}/files`、`/files/{id}/parse`
- `/files/{id}/drawing?format=dxf|svg`（图纸预览：dxf 供前端交互渲染，svg 为服务端快照降级）
- `/projects/{id}/boq`、`/projects/{id}/boq/row/{rowNo}`
- `/rules/quota`、`/rules/fee`（含 `/import` 与 `/template`）
- `/projects/{id}/check`、`/tasks/{id}`
- `/issues`、`/issues/{id}/review`、`/issues/{id}/locate`、`/issues/export`
- `/projects/{id}/report`、`/reports/{id}`、`/reports/{id}/confirm`、`/reports/{id}/export`
- `/dashboard/stats`
- `/feedback`、`/feedback/{id}/reply`、`/feedback/attachment`（上传与读取截图）

## 开发日报（钉钉表单）

```bash
npm run daily        # 打印提示词，粘贴给 AI：读当天 git 改动 → 写 scripts/daily_notes.txt
npm run daily:build  # 只排版：scripts/daily_notes.txt → scripts/daily_report.txt（纯文本，可直接粘钉钉）
```

- `scripts/daily_notes.txt` 按 `[代码]` / `[其他]` 分段，每条以 `- ` 开头；`#`、`//` 开头为注释。
- `daily:build` 只做排版，不读 git、不总结；默认拒绝生成「notes 非当天修改」的日报，防止把昨天的内容当今天发。
- 补写历史日报：`DAY=2026-11-10 npm run daily:build`；确认要用现有 notes 重排：`npm run daily:build -- --force`。

## 部署（容器云）

一期部署到联通容器云「智创工坊-揭榜」租户，网络与平台约束（74 网段、全局负载均衡、HTTP 强制域名等）已在方案中固化：

- 部署手册（平台参数对照 / 验收自测 / 故障排查）：[deploy/README.md](deploy/README.md)
- 镜像定义：[deploy/docker/](deploy/docker)　构建脚本：`REGISTRY_PROJECT=<项目> TAG=v0.1.0 ./deploy/build.sh`
- K8s 清单参考：[deploy/k8s/](deploy/k8s)（存储声明 / ConfigMap+Secret / 三个 Deployment+Service）
- 生产 profile：`backend/src/main/resources/application-prod.yml`（日志 stdout、文档开关、PVC 路径、优雅停机）

本地开发用 `local` profile（H2 免装库），容器环境用 `prod` profile（MySQL + PVC + `preaudit-ai:8000`）。

## 文档

- [需求说明书](需求说明书-通信工程造价结算AI预审分析工具建设.md)
- [技术选型与架构分析](docs/01-技术选型与架构分析.md)
- [功能点拆分与工作量评估](docs/02-功能点拆分与工作量评估.md)
- [开发计划（三期里程碑）](docs/03-开发计划-三期里程碑.md)
- [容器云部署方案](docs/04-容器云部署方案.md)
