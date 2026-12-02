#!/usr/bin/env python3
"""按完整讲稿口播驱动真实页面操作，录制 screencast 帧 + TTS 配音 + 字幕，合成演示视频。"""

import asyncio
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import imageio_ffmpeg
from playwright.async_api import async_playwright

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parent.parent
WORK = ROOT / "work"
FRAMES = ROOT / "frames" / "take"
ASSETS = WORK / "assets"
FFMPEG = imageio_ffmpeg.get_ffmpeg_exe()

VOICE = "Tingting"
RATE = "156"
GAP = 0.30
W, H = 1600, 900
OUT_W, OUT_H = 1920, 1080
FPS = 30
BASE = "http://localhost:5173"
PROJECT_ID = 36
PROJECT_NAME = "2025年中国联通浙江台州5G综合接入（第二期）工程"
# 新建项目演示用的小样：清单只有几行，图纸可直接上传解析，避免录制时等大文件
DEMO_PROJECT_NAME = "演示项目-清单与图纸自动解析"
SAMPLE_BOQ = REPO / "backend/data/uploads/3/f564df0f7783411f91336baf89783c9b.xlsx"
SAMPLE_DWG = REPO / "backend/data/uploads/35/b9112d6cb5584de0ab16f95e5f41503a.dwg"


def _default_out_path() -> Path:
    """输出位置：优先 DEMO_OUT_DIR，其次当前用户桌面，桌面不存在时回退到 work 目录。"""
    override = os.environ.get("DEMO_OUT_DIR")
    if override:
        return Path(override).expanduser().resolve() / "预审系统演示_完整版.mp4"
    desktop = Path.home() / "Desktop"
    return (desktop if desktop.is_dir() else WORK) / "预审系统演示_完整版.mp4"


OUT = _default_out_path()

# ---------------------------------------------------------------- 口播与动作

SCRIPT = [
    {
        "text": "各位领导、同事好，下面演示通信工程造价结算 AI 预审分析工具。",
        "action": "intro",
    },
    {
        "text": "系统采用双轨并行的思路：清单标准化、图纸矢量解析、定额取费核查、疑点分级，由确定性内核完成，保证结果可追溯。",
        "action": "login_hover",
    },
    {
        "text": "大模型只参与语义对齐、疑点归因和报告成文，不修改金额，也不替人下结论。",
        "action": "ai_hover",
    },
    {
        "text": "登录后首先进入工作台。",
        "action": "login",
    },
    {
        "text": "这里可以看到预审项目数量、待复核疑点、平均清单可解析率、平均定额自动匹配率四项指标。",
        "action": "dash_cards",
    },
    {
        "text": "定额自动匹配率下面还拆了精确匹配、语义召回、未匹配三个比例，可以看出一行清单是靠编码精确套上的，还是靠语义召回推荐的。",
        "action": "dash_ratio",
    },
    {
        "text": "下面的疑点分级分布和疑点类型分布支持点击下钻。",
        "action": "dash_charts",
    },
    {
        "text": "比如点击高风险柱状图，会直接跳到疑点复核，并自动带上高风险筛选；点击图纸核对类型，也会按类型过滤。",
        "action": "dash_bar_drill",
    },
    {
        "text": "右侧最近预审项目可以直接进入作业，也可以点“查看全部”进入项目管理。",
        "action": "dash_recent",
    },
    {
        "text": "项目管理支持按项目名称、合同编号、订单编号、状态、项目经理、地市、施工单位、监理单位和创建时间组合筛选。",
        "action": "project_list",
    },
    {
        "text": "项目管理右上角可以新建预审项目。选择图纸后，系统自动识别图签里的项目名称、编号和参建单位，减少手工录入。",
        "action": "project_create_dialog",
    },
    {
        "text": "这里新建一个演示项目，确认项目名称后保存，项目进入待导入状态。",
        "action": "project_create_save",
    },
    {
        "text": "在资料与解析页上传清单 Excel 和竣工图。上传后自动解析：清单保留原始行号，图纸提取图框、图签和材料表，并量算光缆长度。",
        "action": "project_upload_files",
    },
    {
        "text": "解析成功后，清单可解析率、图纸页数和量算结果都直接可见，后续核查全部基于这份结构化数据。",
        "action": "project_imported_view",
    },
    {
        "text": "回到项目列表，继续看已经核查完成的演示项目。",
        "action": "project_return",
    },
    {
        "text": "这里用演示项目直接进入预审作业。",
        "action": "project_enter",
    },
    {
        "text": "页面顶部展示项目编号、合同编号、订单编号、施工和监理单位、结算送审金额、清单项数和清单合计。",
        "action": "project_header",
    },
    {
        "text": "右上角是主流程按钮：发起自动核查、生成报告初稿，报告完成后还可以归档项目。本次使用已经核查完成的演示数据，所以直接从核查概览开始看结果。",
        "action": "project_buttons",
    },
    {
        "text": "核查概览按高、中、低三级展示疑点分布。当前项目有 16 条待复核疑点，其中高风险 2 条、中风险 5 条、低风险 9 条。",
        "action": "overview_counts",
    },
    {
        "text": "疑点清单除了级别，还有“风险点”这一维，按业务性质区分：偏差、错套、漏套、重复计费、取费规则、图纸不符、数据异常。",
        "action": "risk_options",
    },
    {
        "text": "这个项目现在是偏差 3 条、图纸不符 4 条、取费规则 1 条、重复计费 8 条，和上面按类型看的分布不是一回事——类型说的是哪个核查环节出的问题，风险点说的是这问题的性质。",
        "action": "risk_options_close",
    },
    {
        "text": "点击高风险，会自动切到疑点复核页签，并按高风险过滤。",
        "action": "high_risk_filter",
    },
    {
        "text": "第一条是“图纸数量比清单偏小 50%：砌筑交接箱基座”，风险点标的是“偏差”。",
        "action": "first_issue",
    },
    {
        "text": "打开详情，可以看到确定性判定明细：清单第 6 行数量 0.56 立方米，图纸材料表数量 0.28 立方米，系统按图纸核对规则判定为高风险。",
        "action": "issue_detail",
    },
    {
        "text": "中间是 AI 归因建议，只解释原因，还会标明使用的模型；下面才是参考依据，包含清单行、定额子目和判定口径。大模型不可用时退回模板提示，确定性依据始终完整可查。",
        "action": "issue_detail_lower",
    },
    {
        "text": "复核人员可以点“定位”回到工程量清单对应行，核对原始数据；也可以在这里确认或驳回，并填写复核意见。列表上方支持批量确认、批量驳回和导出疑点清单。",
        "action": "issue_actions_hover",
    },
    {
        "text": "列表里的“定位图元”直接复用图纸预览：按全图、关联图纸和具体图页列出候选，标题带材料名，红框就是命中的图元。",
        "action": "issue_figure",
    },
    {
        "text": "录制时只打开详情和定位，不实际确认或驳回，避免改变待复核状态。",
        "action": "locate_boq",
    },
    {
        "text": "定位后，清单会自动滚动并高亮第 6 行。清单页支持按类别、匹配结果和数量对比筛选。",
        "action": "boq_highlight",
    },
    {
        "text": "每行可以查看详情、编辑、手动匹配或取消匹配。详情里展示图纸匹配情况、数量差异和逐张图纸的光缆长度核查。",
        "action": "boq_detail",
    },
    {
        "text": "现在打开图纸预览。系统会在图纸材料表中自动找到对应材料，并把文字标红，顶部也会显示“材料：砌筑交接箱基座”。",
        "action": "drawing_open",
    },
    {
        "text": "图纸预览支持全图和各图页切换，也可以隐藏无关图层。",
        "action": "drawing_pages",
    },
    {
        "text": "这里搜索“交接箱地线保护”，系统按图张分组返回命中结果，例如“第 17 张（图号 9）”。",
        "action": "drawing_search",
    },
    {
        "text": "这里要说明三个编号不是一回事：第 17 张是系统生成的图框序号，图号 9 是图签上印的图号，材料表里的第 7 行是表格行号，所以不能把图号和行号混在一起看。",
        "action": "drawing_result_hover",
    },
    {
        "text": "点击搜索结果即可定位到这一页，命中的图元会用红框标出来。",
        "action": "drawing_result",
    },
    {
        "text": "复制模式把图纸文字按图页整理成可框选复制的文本，图签和材料表可以直接摘取。",
        "action": "drawing_copy",
    },
    {
        "text": "再看数量公式。同一图号可能印在多张分幅图上，系统现在按真实图框拆分数量，不再把第 8、9、10 张合并成一个数字；每个分项都可以点击定位到对应图页，合计仍然和清单数量一致。",
        "action": "boq_formula",
    },
    {
        "text": "施工光缆页展示表七逐段数据，可以按段落名称、芯数、重复状态筛选。",
        "action": "cable_tab",
    },
    {
        "text": "系统会提示起止反转重复和名称近似重复，但只做提示，不会自动核减金额，最终仍需人工复核。",
        "action": "cable_duplicate",
    },
    {
        "text": "这些疑似重复的段落会以低风险疑点进入疑点清单，风险点归为“重复计费”，点开能看到涉及的表七行号、合计长度和施工费，说明里也写明了只提示不核减。",
        "action": "cable_duplicate_detail",
    },
    {
        "text": "操作列的“关联”或“调整”可以打开图纸预览，对当前页做人工关联；已有自动匹配时也可以点“恢复自动”。",
        "action": "cable_actions",
    },
    {
        "text": "手动调整关联页后，重复计费疑点的定位图元会同步刷新，两处看到的页码始终一致。",
        "action": "cable_sync_hover",
    },
    {
        "text": "所有人工判断都会进入人工结论台账，包括图纸材料编辑、材料合并、清单匹配和数量分项修正。",
        "action": "manual_tab",
    },
    {
        "text": "这里可以看到变更前后值、操作人和时间，也可以撤销，避免人工调整没有痕迹。",
        "action": "manual_table",
    },
    {
        "text": "只展示已有台账和撤销入口，不实际执行撤销。",
        "action": "manual_hover",
    },
    {
        "text": "疑点复核完成后，可以生成报告初稿。系统会按模板装配项目概况、核查结果汇总、疑点明细和处理建议。",
        "action": "report_tab",
    },
    {
        "text": "如果打开“报告 AI”，大模型可以参与成文，但只负责表达，不改变金额和核查结论；大模型不可用时自动退回模板文案。",
        "action": "report_ai_hover",
    },
    {
        "text": "草稿支持预览和编辑；项目经理确认后，才能导出 Word 和 PDF，已确认或已导出的报告不能删除。",
        "action": "report_management",
    },
    {
        "text": "当前演示账号具备项目经理权限，可以直接确认；实际项目中，造价人员负责编辑，项目经理负责确认。",
        "action": "report_preview",
    },
    {
        "text": "报告管理页可以跨项目查看报告、预览，并导出 Word 和 PDF。",
        "action": "report_mgmt_hover",
    },
    {
        "text": "确认后的报告进入归档流程，避免后续数据变化继续引用旧结论。",
        "action": "report_mgmt_preview",
    },
    {
        "text": "项目内的“预审报告”页签和报告管理页用的是同一份结构化内容，PDF 中文不乱码；已确认或已导出的报告不能删除。",
        "action": "report_done",
    },
    {
        "text": "规则库把定额子目和取费规则外置配置。比如敷设室外光缆架空，维护单位、基价、人工费、特征关键词和版本；取费规则可以维护取费基数公式和费率。",
        "action": "rules_tab",
    },
    {
        "text": "规则调整后不需要改代码。比如这里搜索 TXL1-001，可以看到对应的定额子目和特征关键词。",
        "action": "rules_search",
    },
    {
        "text": "用户管理仅项目经理可访问，支持新增用户、改角色、重置密码、启用停用，并校验至少保留一个启用的项目经理账号。",
        "action": "users_page",
    },
    {
        "text": "造价人员和项目经理的权限边界在报告确认等环节生效。",
        "action": "users_hover",
    },
    {
        "text": "最后是使用侧的反馈入口。使用过程中遇到功能异常、数据不对或者有改进建议，可以在这里提交。",
        "action": "feedback_form",
    },
    {
        "text": "问题类型、标题和具体描述必填，联系方式选填，截图可以直接拖进来，最多五张。",
        "action": "feedback_fields",
    },
    {
        "text": "提交后回到反馈列表，状态是待处理，自己能随时看到进度。",
        "action": "feedback_list",
    },
    {
        "text": "项目经理可以切到“查看全部”，看到所有人提交的反馈，逐条回复并流转成处理中或已解决，形成使用、反馈、处理的闭环。",
        "action": "feedback_all",
    },
    {
        "text": "以上是系统的主要演示。总结一下：清单和图纸自动解析，规则库提供可配置依据，核查引擎输出可追溯的疑点和分级，人工复核保留台账，最后形成可编辑、可确认、可导出的预审报告。",
        "action": "closing_overview",
    },
    {
        "text": "确定性内核保证结果可核对，大模型只做辅助，不改变金额和结论。演示到此结束，谢谢大家。",
        "action": "closing_end",
    },
]

CURSOR_JS = """
() => {
  if (document.getElementById('__cur')) return;
  const st = document.createElement('style');
  if (!document.getElementById('__rk_style')) {
    st.id = '__rk_style';
    st.textContent = '@keyframes __rk{from{transform:translate(-50%,-50%) scale(.35);opacity:.9}to{transform:translate(-50%,-50%) scale(2.4);opacity:0}}';
    document.head.appendChild(st);
  }
  const c = document.createElement('div');
  c.id = '__cur';
  c.style.cssText = 'position:fixed;left:1040px;top:560px;z-index:2147483647;pointer-events:none;' +
    'filter:drop-shadow(0 3px 5px rgba(0,0,0,.35));' +
    'transition:left .8s cubic-bezier(.25,.8,.3,1),top .8s cubic-bezier(.25,.8,.3,1)';
  c.innerHTML = '<svg width="26" height="26" viewBox="0 0 24 24">' +
    '<path d="M4.5 2.2 L4.5 20.2 L9.4 15.4 L12.6 22 L15.6 20.6 L12.4 14.2 L18.8 14.2 Z" ' +
    'fill="#ffffff" stroke="#1f2328" stroke-width="1.5" stroke-linejoin="round"/></svg>';
  document.body.appendChild(c);
}
"""

MOVE_JS = """
([x, y]) => {
  const c = document.getElementById('__cur');
  if (c) { c.style.left = x + 'px'; c.style.top = y + 'px'; }
}
"""

RIPPLE_JS = """
([x, y]) => {
  const r = document.createElement('div');
  r.style.cssText = 'position:fixed;left:' + x + 'px;top:' + y + 'px;width:46px;height:46px;' +
    'border-radius:50%;background:rgba(64,158,255,.5);pointer-events:none;z-index:2147483646;' +
    'animation:__rk .6s ease-out forwards';
  document.body.appendChild(r);
  setTimeout(() => r.remove(), 700);
}
"""

FORBIDDEN_CLICKS = {
    "清空清单",
    "保存并重算",
    "重新解析 DWG",
    "重新解析",
    "归档项目",
    "发起自动核查",
    "生成报告初稿",
    "确认",
    "确认疑点",
    "驳回",
    "驳回疑点",
    "批量确认",
    "批量驳回",
    "删除",
    "撤销",
    "取消匹配",
    "恢复自动",
    "关联此页",
    "提交反馈",
    "保存处理结果",
    "停用",
    "启用",
    "重置密码",
    "新增用户",
    "新增定额",
    "导入 Excel",
}


def log(msg):
    print(f"[video] {msg}", flush=True)


def run(cmd, check=True, **kw):
    return subprocess.run(cmd, check=check, capture_output=True, text=True, **kw)


def media_dur(path):
    out = run([FFMPEG, "-i", str(path)], check=False).stderr
    for line in out.splitlines():
        if "Duration:" in line:
            t = line.split("Duration:")[1].split(",")[0].strip()
            h, m, s = t.split(":")
            return int(h) * 3600 + int(m) * 60 + float(s)
    raise RuntimeError(f"无法读取时长: {path}")


def synth(line, idx):
    raw = WORK / f"tts_{idx:02d}.aiff"
    wav = WORK / f"tts_{idx:02d}.wav"
    run(["say", "-v", VOICE, "-r", RATE, "-o", str(raw), line["text"]])
    run([FFMPEG, "-y", "-i", str(raw), "-ar", "48000", "-ac", "1", str(wav)])
    return media_dur(wav), wav


def build_audio(clips):
    silent = WORK / "gap.wav"
    run([FFMPEG, "-y", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=mono",
         "-t", str(GAP), str(silent)])
    tail = WORK / "tail.wav"
    run([FFMPEG, "-y", "-f", "lavfi", "-i", "anullsrc=r=48000:cl=mono", "-t", "1.6", str(tail)])

    lst = WORK / "audio_list.txt"
    with lst.open("w") as f:
        for _, wav in clips:
            f.write(f"file '{wav}'\n")
            f.write(f"file '{silent}'\n")
        f.write(f"file '{tail}'\n")

    full = WORK / "full_audio.wav"
    run([FFMPEG, "-y", "-f", "concat", "-safe", "0", "-i", str(lst),
         "-c:a", "pcm_s16le", str(full)])
    return full, media_dur(full)


def srt_time(t):
    h = int(t // 3600)
    m = int((t % 3600) // 60)
    s = t % 60
    return f"{h}:{m:02d}:{s:05.2f}"


def split_caption(text, limit=26):
    parts = re.split(r"(?<=[，。：；、？！])", text)
    chunks, cur = [], ""
    for p in parts:
        if not p:
            continue
        if len(cur) + len(p) <= limit:
            cur += p
        else:
            if cur:
                chunks.append(cur)
            cur = p
            while len(cur) > limit:
                chunks.append(cur[:limit])
                cur = cur[limit:]
    if cur:
        chunks.append(cur)
    return chunks


def caption_items(timeline, audio_dur):
    out = []
    for it in timeline:
        chunks = split_caption(it["text"])
        span = it["end"] - it["start"]
        total = sum(len(c) for c in chunks) or 1
        cur = it["start"]
        for c in chunks:
            d = span * len(c) / total
            out.append((cur, min(cur + d + 0.15, audio_dur), c))
            cur += d
    return out


def build_ass(items, path):
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {OUT_W}
PlayResY: {OUT_H}
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Sub,PingFang SC,40,&H00FFFFFF,&H00FFFFFF,&H00101010,&H8C000000,0,0,0,0,100,100,0.6,0,3,16,0,2,170,170,56,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    lines = []
    for start, end, text in items:
        lines.append(
            f"Dialogue: 0,{srt_time(start)},{srt_time(end)},Sub,,0,0,0,,{{\\fad(180,180)}}{text}"
        )
    path.write_text(head + "\n".join(lines) + "\n", encoding="utf-8")
    return path


# ---------------------------------------------------------------- 页面动作


class Director:
    def __init__(self, page, t0, loop):
        self.page = page
        self.t0 = t0
        self.loop = loop
        self.cursor = (820, 470)

    async def wait_until(self, t):
        delay = t - (self.loop.time() - self.t0)
        if delay > 0:
            await asyncio.sleep(delay)

    async def ensure_cursor(self):
        try:
            await self.page.evaluate(CURSOR_JS)
        except Exception:
            pass

    async def move(self, x, y, settle=0.55):
        self.cursor = (x, y)
        await self.ensure_cursor()
        try:
            await self.page.evaluate(MOVE_JS, [x, y])
        except Exception:
            pass
        await asyncio.sleep(settle)

    async def ripple(self, x, y):
        try:
            await self.page.evaluate(RIPPLE_JS, [x, y])
        except Exception:
            pass

    async def click_xy(self, x, y, settle=0.35):
        await self.move(x, y, settle=settle)
        await self.ripple(x, y)
        await asyncio.sleep(0.10)
        await self.page.mouse.click(x, y)

    async def box_center(self, selector, nth=0):
        loc = self.page.locator(selector).nth(nth)
        b = await loc.bounding_box()
        if not b:
            raise RuntimeError(f"元素不可见: {selector}")
        return b["x"] + b["width"] / 2, b["y"] + b["height"] / 2

    async def move_to(self, locator, settle=0.45, dx=0, dy=0):
        try:
            await locator.scroll_into_view_if_needed(timeout=3000)
            b = await locator.bounding_box()
            if b:
                await self.move(b["x"] + b["width"] / 2 + dx, b["y"] + b["height"] / 2 + dy, settle)
        except Exception as exc:
            log(f"move_to 跳过: {exc}")

    async def click_locator(self, locator, settle=0.35):
        await locator.wait_for(state="visible", timeout=12000)
        try:
            label = (await locator.inner_text(timeout=1000)).strip()
        except Exception:
            label = ""
        if label in FORBIDDEN_CLICKS:
            raise RuntimeError(f"安全拦截：禁止点击“{label}”")
        await locator.scroll_into_view_if_needed(timeout=3000)
        b = await locator.bounding_box()
        if b:
            await self.move(b["x"] + b["width"] / 2, b["y"] + b["height"] / 2, settle)
            await self.ripple(b["x"] + b["width"] / 2, b["y"] + b["height"] / 2)
        await locator.click(timeout=12000)

    async def click_box(self, locator, fx, fy, settle=0.35):
        b = await locator.bounding_box()
        if not b:
            raise RuntimeError("元素不可见，无法坐标点击")
        x = b["x"] + b["width"] * fx
        y = b["y"] + b["height"] * fy
        await self.click_xy(x, y, settle=settle)

    async def nav(self, path, settle=0.6):
        await self.page.goto(BASE + path, wait_until="networkidle", timeout=60000)
        await self.page.wait_for_timeout(int(settle * 1000))
        await self.ensure_cursor()

    async def tab(self, name):
        await self.click_locator(self.page.locator(f"#tab-{name}"), settle=0.35)
        await self.page.wait_for_timeout(450)

    async def dialog(self):
        loc = self.page.locator(".el-dialog:visible").last
        await loc.wait_for(state="visible", timeout=12000)
        return loc

    async def close_dialog(self):
        if await self.page.locator(".el-dialog:visible").count():
            dlg = self.page.locator(".el-dialog:visible").last
            await self.click_locator(dlg.locator(".el-dialog__headerbtn"), settle=0.25)
            try:
                await dlg.wait_for(state="hidden", timeout=5000)
            except Exception:
                pass

    async def wait_drawing_ready(self, dlg):
        for _ in range(60):
            if await dlg.get_by_text("图纸转换与渲染中").count() == 0:
                return
            await self.page.wait_for_timeout(300)
        raise RuntimeError("图纸预览加载超时")

    async def scroll_body(self, locator, top):
        try:
            await locator.evaluate("(el, t) => { el.scrollTop = t; }", top)
        except Exception:
            pass
        await asyncio.sleep(0.45)


async def act_intro(d, item):
    await d.move(1010, 610, settle=1.2)
    await d.move_to(d.page.get_by_role("button", name="登录"), settle=0.8, dx=30, dy=35)


async def act_login_hover(d, item):
    await d.move_to(d.page.get_by_placeholder("请输入用户名"), settle=0.5, dx=80, dy=8)
    await d.move_to(d.page.get_by_placeholder("请输入密码"), settle=0.5, dx=80, dy=8)
    await d.move_to(d.page.get_by_role("button", name="登录"), settle=0.8, dx=35, dy=38)


async def act_ai_hover(d, item):
    await d.move_to(d.page.get_by_text("演示账号"), settle=1.0)
    await d.move_to(d.page.get_by_text("造价人员"), settle=0.7)


async def act_login(d, item):
    await d.click_locator(d.page.get_by_role("button", name="登录"), settle=0.45)
    await d.page.wait_for_url("**/dashboard", timeout=30000)
    await d.page.wait_for_timeout(1300)
    await d.ensure_cursor()
    await d.move(780, 420, settle=0.8)


async def act_dash_cards(d, item):
    cards = d.page.locator(".stat-card")
    for i in range(4):
        await d.move_to(cards.nth(i), settle=0.65, dx=0, dy=8)


async def act_dash_ratio(d, item):
    card = d.page.locator(".stat-card").nth(3)
    await d.move_to(card.locator(".sub"), settle=0.9)
    await d.move_to(card, settle=0.8, dx=0, dy=-30)


async def act_dash_charts(d, item):
    bar = d.page.locator(".charts .el-card").filter(has_text="疑点分级分布").locator("canvas")
    pie = d.page.locator(".charts .el-card").filter(has_text="疑点类型分布").locator("canvas")
    await d.move_to(bar, settle=0.8)
    await d.click_box(pie, 0.50, 0.46, settle=0.6)


async def act_dash_bar_drill(d, item):
    bar = d.page.locator(".charts .el-card").filter(has_text="疑点分级分布").locator("canvas")
    await d.click_box(bar, 0.23, 0.78, settle=0.5)
    await d.page.wait_for_url(re.compile(r"/issues\?level=3"), timeout=12000)
    await d.page.wait_for_timeout(900)
    await d.ensure_cursor()
    await d.move_to(d.page.locator(".el-form-item").filter(has_text="级别").first, settle=0.7)


async def act_dash_recent(d, item):
    await d.page.go_back(wait_until="domcontentloaded")
    await d.page.wait_for_url("**/dashboard", timeout=20000)
    await d.page.wait_for_timeout(900)
    await d.ensure_cursor()
    await d.move_to(d.page.get_by_text("最近预审项目"), settle=0.65)
    await d.move_to(d.page.get_by_role("button", name="查看全部"), settle=0.9)


async def act_project_list(d, item):
    await d.click_locator(d.page.get_by_role("button", name="查看全部"), settle=0.4)
    await d.page.wait_for_url("**/projects", timeout=20000)
    await d.page.wait_for_timeout(800)
    await d.ensure_cursor()
    for ph in ("项目名称模糊匹配", "模糊匹配"):
        locs = d.page.get_by_placeholder(ph)
        if await locs.count():
            await d.move_to(locs.nth(1 if ph == "模糊匹配" else 0), settle=0.45)
    await d.move_to(d.page.get_by_text("状态", exact=True).first, settle=0.6)


async def act_project_create_dialog(d, item):
    await d.click_locator(d.page.get_by_role("button", name="新建预审项目"), settle=0.45)
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("导入图纸"), settle=0.7)
    inp = dlg.locator('input[type="file"]').first
    if await inp.count():
        await inp.set_input_files(str(ASSETS / "竣工图纸样例.dwg"))
        await d.page.wait_for_timeout(1800)
    await d.move_to(dlg.locator(".guess-tip"), settle=0.7)
    await dlg.get_by_placeholder("如：XX 市 XX 段光缆线路工程").fill(DEMO_PROJECT_NAME)
    await d.move_to(dlg.get_by_role("button", name="保存"), settle=0.6)


async def act_project_create_save(d, item):
    dlg = await d.dialog()
    await d.click_locator(dlg.get_by_role("button", name="保存"), settle=0.4)
    await d.page.wait_for_url(re.compile(r"/projects/\d+"), timeout=20000)
    await d.page.wait_for_timeout(900)
    await d.ensure_cursor()
    await d.move_to(d.page.get_by_role("tab", name=re.compile("资料与解析")), settle=0.7)


async def act_project_upload_files(d, item):
    tab = d.page.get_by_role("tab", name=re.compile("资料与解析"))
    if await tab.count():
        await d.click_locator(tab, settle=0.35)
        await d.page.wait_for_timeout(400)
    await d.move_to(d.page.get_by_text("上传后自动解析"), settle=0.6)
    boq = d.page.locator('input[type="file"]').first
    await boq.set_input_files(str(ASSETS / "工程量清单样例.xlsx"))
    await d.page.wait_for_timeout(900)
    dwg = d.page.locator('input[type="file"]').first
    await dwg.set_input_files(str(ASSETS / "竣工图纸样例.dwg"))
    await d.page.wait_for_timeout(1200)
    await d.move_to(d.page.get_by_text("清单文件（Excel）"), settle=0.6)


async def act_project_imported_view(d, item):
    for _ in range(80):
        if await d.page.locator(".file-table .el-tag--success").count() >= 3:
            break
        await d.page.wait_for_timeout(500)
    tables = d.page.locator(".file-table")
    await d.move_to(tables.first.locator(".el-table__row").first, settle=0.8)
    await d.move_to(tables.first.locator(".el-table__row").first.locator("td").nth(4), settle=0.5)
    await d.move_to(d.page.get_by_text("图纸文件（DXF / DWG）"), settle=0.5)
    await d.move_to(tables.nth(1).locator(".el-table__row").first, settle=0.8)


async def act_project_return(d, item):
    await d.nav("/projects", settle=0.7)
    await d.move_to(d.page.get_by_role("button", name="新建预审项目"), settle=0.6)


async def act_project_enter(d, item):
    await d.page.get_by_placeholder("项目名称模糊匹配").fill("台州")
    await d.click_locator(d.page.get_by_role("button", name="查询").first, settle=0.35)
    await d.page.wait_for_timeout(700)
    row = (
        d.page.locator(".el-table__row")
        .filter(has_text=PROJECT_NAME)
        .filter(has_text="已核查")
        .first
    )
    await d.click_locator(row.get_by_role("button", name="进入作业"), settle=0.4)
    await d.page.wait_for_url(re.compile(rf"/projects/{PROJECT_ID}"), timeout=20000)
    await d.page.wait_for_timeout(1000)
    await d.ensure_cursor()


async def act_project_header(d, item):
    for label in ("项目编号", "合同编号", "施工单位", "结算送审金额（元）", "清单项数", "清单合计（元）"):
        loc = d.page.get_by_text(label, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.35, dx=75, dy=0)


async def act_project_buttons(d, item):
    for name in ("刷新", "发起自动核查", "生成报告初稿", "归档项目"):
        loc = d.page.get_by_role("button", name=name)
        if await loc.count():
            await d.move_to(loc, settle=0.55)


async def act_overview_counts(d, item):
    await d.tab("overview")
    for label in ("高风险疑点", "中风险疑点", "低风险疑点"):
        await d.move_to(d.page.locator(".metric").filter(has_text=label), settle=0.6)
    await d.move_to(d.page.get_by_text("疑点合计"), settle=0.6)


async def act_risk_options(d, item):
    await d.tab("issues")
    sel = d.page.locator("#pane-issues .el-select").filter(has_text="全部风险点").first
    await d.click_locator(sel, settle=0.4)
    await d.page.wait_for_timeout(500)
    for opt in ("偏差", "重复计费", "图纸不符"):
        loc = d.page.get_by_role("option", name=opt, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.45)


async def act_risk_options_close(d, item):
    for opt in ("取费规则", "图纸不符", "数据异常"):
        loc = d.page.get_by_role("option", name=opt, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.45)
    await d.page.keyboard.press("Escape")
    await d.page.wait_for_timeout(350)


async def act_high_risk_filter(d, item):
    await d.tab("overview")
    await d.click_locator(
        d.page.locator(".metric").filter(has_text="高风险疑点").get_by_role("button", name="查看疑点"),
        settle=0.4,
    )
    await d.page.wait_for_timeout(600)
    await d.move_to(d.page.locator("#pane-issues .el-table__row").first, settle=0.7)


async def act_first_issue(d, item):
    row = d.page.locator("#pane-issues .el-table__row").first
    await d.move_to(row, settle=0.8)
    await d.move_to(row.get_by_text("图纸数量比清单偏小"), settle=0.8)
    await d.move_to(row.get_by_text("偏差", exact=True), settle=0.6)


async def act_issue_detail(d, item):
    await d.click_locator(
        d.page.locator("#pane-issues .el-table__row").first.get_by_role("button", name="详情"),
        settle=0.4,
    )
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("确定性判定明细"), settle=0.8)
    await d.move_to(dlg.get_by_text("清单第 6 行"), settle=0.7)


async def act_issue_detail_lower(d, item):
    dlg = await d.dialog()
    body = dlg.locator(".el-dialog__body")
    await d.scroll_body(body, 340)
    await d.move_to(dlg.get_by_text("AI 归因建议（仅建议，不作为结论）"), settle=0.8)
    model = dlg.get_by_text(re.compile("模型：")).first
    if await model.count():
        await d.move_to(model, settle=0.8)
    await d.scroll_body(body, 620)
    await d.move_to(dlg.get_by_text("参考依据（确定性核算出处）"), settle=0.7)
    await d.scroll_body(body, 0)


async def act_issue_actions_hover(d, item):
    await d.close_dialog()
    panel = d.page.locator("#pane-issues")
    for name in ("导出疑点清单", "详情", "确认", "驳回"):
        loc = panel.get_by_role("button", name=name, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.45)


async def act_issue_figure(d, item):
    row = d.page.locator("#pane-issues .el-table__row").first
    await d.click_locator(row.get_by_role("button", name="定位图元", exact=True), settle=0.4)
    dlg = await d.dialog()
    await d.wait_drawing_ready(dlg)
    await d.move_to(dlg.get_by_text("材料：砌筑交接箱基座"), settle=0.8)
    related = dlg.get_by_role("button", name=re.compile("关联图纸"))
    if await related.count():
        await d.move_to(related.first, settle=0.6)
    await d.move_to(dlg.get_by_role("button", name="第 17 张", exact=True), settle=0.6)
    await d.close_dialog()


async def act_locate_boq(d, item):
    await d.tab("issues")
    await d.click_locator(
        d.page.locator("#pane-issues .el-table__row").first.get_by_role("button", name="定位", exact=True),
        settle=0.4,
    )
    await d.page.wait_for_timeout(750)
    await d.page.locator("#pane-boq .highlight-row").first.wait_for(state="visible", timeout=12000)


async def act_boq_highlight(d, item):
    panel = d.page.locator("#pane-boq")
    for ph in ("全部类别", "全部匹配结果", "全部数量对比"):
        loc = panel.get_by_text(ph, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.4)
    await d.move_to(panel.locator(".highlight-row").first, settle=0.9)


async def act_boq_detail(d, item):
    await d.click_locator(
        d.page.locator("#pane-boq .highlight-row").first.get_by_role("button", name="详情"),
        settle=0.4,
    )
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("图纸匹配"), settle=0.6)
    await d.scroll_body(dlg.locator(".el-dialog__body"), 280)
    await d.move_to(dlg.get_by_text("光缆长度核查（逐张图纸 vs 清单）"), settle=0.7)
    await d.close_dialog()


async def act_drawing_open(d, item):
    await d.click_locator(
        d.page.locator("#pane-boq .highlight-row").first.get_by_role("button", name=re.compile("第 \\d+ 张")),
        settle=0.45,
    )
    dlg = await d.dialog()
    await d.wait_drawing_ready(dlg)
    await d.move_to(dlg.get_by_text("材料：砌筑交接箱基座"), settle=0.9)


async def act_drawing_pages(d, item):
    dlg = await d.dialog()
    await d.click_locator(dlg.get_by_role("button", name="全图", exact=True), settle=0.35)
    await d.click_locator(dlg.get_by_role("button", name="第 6 张", exact=True), settle=0.35)
    await d.move_to(dlg.locator(".el-select").filter(has_text="隐藏图层").first, settle=0.7)


async def act_drawing_search(d, item):
    dlg = await d.dialog()
    inp = dlg.get_by_placeholder("搜索图纸文字并定位")
    await inp.fill("交接箱地线保护")
    await inp.press("Enter")
    await d.page.wait_for_timeout(900)
    await d.move_to(dlg.get_by_text("找到 2 处，按图张分组"), settle=0.8)


async def act_drawing_result_hover(d, item):
    dlg = await d.dialog()
    group = dlg.locator(".search-group-head").filter(has_text="第 17 张（图号 9）").first
    if await group.count():
        await d.move_to(group, settle=0.85)
    else:
        await d.move_to(dlg.get_by_text("第 17 张（图号 9）"), settle=0.85)


async def act_drawing_result(d, item):
    dlg = await d.dialog()
    group = dlg.locator(".search-group-head").filter(has_text="第 17 张（图号 9）").first
    if await group.count():
        await d.click_locator(group, settle=0.45)
    item = dlg.locator(".search-item").first
    if await item.count():
        await d.click_locator(item, settle=0.6)
    else:
        await d.move_to(dlg.get_by_text("第 17 张（图号 9）"), settle=0.8)


async def act_drawing_copy(d, item):
    dlg = await d.dialog()
    await d.click_locator(dlg.get_by_role("button", name="复制模式"), settle=0.5)
    await d.move_to(dlg.get_by_text("图页筛选"), settle=0.8)
    await d.click_locator(dlg.get_by_role("button", name="退出复制模式"), settle=0.35)


async def act_boq_formula(d, item):
    await d.close_dialog()
    panel = d.page.locator("#pane-boq")
    cancel = panel.get_by_role("button", name="取消高亮")
    if await cancel.count():
        await d.click_locator(cancel, settle=0.35)
    await panel.get_by_placeholder("搜索清单名称 / 编号 / 特征").fill("24芯")
    await panel.get_by_role("button", name="查询").first.click()
    await d.page.wait_for_timeout(700)
    row = panel.locator(".el-table__row").first
    await d.click_locator(row.get_by_role("button", name=re.compile("第 \\d+ 张")), settle=0.45)
    dlg = await d.dialog()
    await d.wait_drawing_ready(dlg)
    await d.move_to(dlg.get_by_text("材料：通信光缆24芯"), settle=0.7)
    await d.click_locator(dlg.get_by_role("button", name="第 8 张", exact=True), settle=0.55)
    await d.close_dialog()


async def act_cable_tab(d, item):
    await d.tab("construction-cable")
    panel = d.page.locator("#pane-construction-cable")
    await d.move_to(panel.get_by_text("共 61 段"), settle=0.7)
    for ph in ("全部芯数", "全部重复状态"):
        loc = panel.get_by_text(ph, exact=True).first
        if await loc.count():
            await d.move_to(loc, settle=0.45)


async def act_cable_duplicate(d, item):
    panel = d.page.locator("#pane-construction-cable")
    link = panel.get_by_text(re.compile("重复 · 查看")).first
    await d.click_locator(link, settle=0.45)
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("重复仅作提示，不会自动核减金额"), settle=0.8)


async def act_cable_duplicate_detail(d, item):
    dlg = await d.dialog()
    body = dlg.locator(".el-dialog__body")
    await d.scroll_body(body, 220)
    await d.move_to(dlg.locator(".el-table__row").first, settle=0.7)
    await d.scroll_body(body, 0)
    await d.close_dialog()


async def act_cable_actions(d, item):
    panel = d.page.locator("#pane-construction-cable")
    row = panel.locator(".el-table__row").nth(9)
    if await row.count():
        loc = row.get_by_role("button", name=re.compile("关联|调整")).first
        if await loc.count():
            await d.move_to(loc, settle=0.8)
    await d.move_to(panel.get_by_role("button", name="恢复自动").first, settle=0.5)


async def act_cable_sync_hover(d, item):
    panel = d.page.locator("#pane-construction-cable")
    row = panel.locator(".el-table__row").filter(has_text="罗佑宿舍1#楼光交-1#楼3F弱电井").first
    if await row.count():
        await d.move_to(row, settle=0.7)
        for name in ("调整", "恢复自动"):
            loc = row.get_by_role("button", name=name, exact=True)
            if await loc.count():
                await d.move_to(loc, settle=0.5)
    else:
        await d.move_to(panel.get_by_role("button", name="恢复自动").first, settle=0.7)


async def act_manual_tab(d, item):
    await d.tab("manual-conclusions")
    panel = d.page.locator("#pane-manual-conclusions")
    await d.move_to(panel.get_by_text("统一查看该项目的人工编辑"), settle=0.8)


async def act_manual_table(d, item):
    panel = d.page.locator("#pane-manual-conclusions")
    rows = panel.locator(".el-table__row")
    n = await rows.count()
    if n:
        for i in range(min(3, n)):
            await d.move_to(rows.nth(i), settle=0.6)
        await d.move_to(rows.first.locator("td").nth(3), settle=0.5)
    else:
        await d.move_to(panel.get_by_text("暂无人工结论"), settle=0.8)


async def act_manual_hover(d, item):
    panel = d.page.locator("#pane-manual-conclusions")
    undo = panel.get_by_role("button", name="撤销").first
    if await undo.count():
        await d.move_to(undo, settle=0.9)
    else:
        await d.move_to(panel.get_by_text("状态"), settle=0.7)


async def act_report_tab(d, item):
    await d.tab("report")
    panel = d.page.locator("#pane-report")
    await d.move_to(panel.get_by_text("报告由确定性核查结果装配"), settle=0.8)
    await d.move_to(panel.get_by_text("报告标题"), settle=0.6)


async def act_report_ai_hover(d, item):
    panel = d.page.locator("#pane-report")
    await d.move_to(panel.locator(".ai-switch"), settle=0.9)
    await d.move_to(panel.get_by_text("AI 仅成文建议"), settle=0.6)


async def act_report_management(d, item):
    await d.nav("/reports", settle=0.8)
    await d.move_to(d.page.get_by_text("预审报告管理"), settle=0.8)
    await d.move_to(d.page.locator(".el-table__row").first, settle=0.7)


async def act_report_preview(d, item):
    await d.click_locator(d.page.get_by_role("button", name="预览").first, settle=0.4)
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("项目概况"), settle=0.7)
    await d.scroll_body(dlg.locator(".el-dialog__body"), 320)
    await d.move_to(dlg.get_by_text("核查结果汇总"), settle=0.7)
    await d.close_dialog()


async def act_report_mgmt_hover(d, item):
    row = d.page.locator(".el-table__row").first
    for name in ("预览", "导出 Word", "导出 PDF", "确认", "删除"):
        loc = row.get_by_role("button", name=name, exact=True)
        if await loc.count():
            await d.move_to(loc, settle=0.45)


async def act_report_mgmt_preview(d, item):
    await d.click_locator(d.page.get_by_role("button", name="预览").first, settle=0.4)
    dlg = await d.dialog()
    await d.scroll_body(dlg.locator(".el-dialog__body"), 650)
    await d.move_to(dlg.get_by_text("处理建议"), settle=0.8)
    await d.close_dialog()


async def act_report_done(d, item):
    await d.move_to(d.page.get_by_text("预审报告管理"), settle=0.7)
    await d.move_to(d.page.get_by_role("button", name="导出 Word").first, settle=0.6)
    await d.move_to(d.page.get_by_role("button", name="导出 PDF").first, settle=0.7)
    await d.move_to(d.page.get_by_role("button", name="刷新").first, settle=0.5)


async def act_rules_tab(d, item):
    await d.nav("/rules?tab=quota&keyword=TXL1-001", settle=0.8)
    await d.move_to(d.page.get_by_role("tab", name="定额子目"), settle=0.6)
    await d.move_to(d.page.get_by_role("tab", name="取费规则"), settle=0.7)


async def act_rules_search(d, item):
    inp = d.page.get_by_placeholder("定额编号 / 名称 / 特征关键词")
    await inp.fill("TXL1-001")
    await d.click_locator(d.page.get_by_role("button", name="查询").first, settle=0.4)
    await d.page.wait_for_timeout(600)
    row = d.page.locator(".el-table__row").filter(has_text="TXL1-001").first
    await d.move_to(row, settle=0.9)
    await d.move_to(row.locator("td").nth(5), settle=0.5)


async def act_users_page(d, item):
    await d.nav("/users", settle=0.8)
    await d.move_to(d.page.get_by_text("用户管理", exact=True).first, settle=0.8)
    await d.move_to(d.page.locator(".el-table__row").first, settle=0.7)


async def act_users_hover(d, item):
    row = d.page.locator(".el-table__row").first
    for name in ("编辑", "重置密码", "停用"):
        loc = row.get_by_role("button", name=name, exact=True)
        if await loc.count():
            await d.move_to(loc, settle=0.5)
    await d.move_to(d.page.get_by_role("button", name="新增用户"), settle=0.7)


async def act_feedback_form(d, item):
    await d.nav("/feedback", settle=0.8)
    await d.click_locator(d.page.get_by_role("button", name="新增反馈"), settle=0.4)
    dlg = await d.dialog()
    await d.move_to(dlg.get_by_text("问题类型"), settle=0.8)


async def act_feedback_fields(d, item):
    dlg = await d.dialog()
    await dlg.get_by_placeholder("一句话描述问题").fill("演示录制：疑点清单希望按风险点分组")
    await dlg.get_by_placeholder(
        "请描述操作步骤、期望结果和实际结果；涉及具体项目时请写项目名称"
    ).fill("在疑点复核列表中按风险点分组展示，便于判断重复计费和图纸不符的分布。")
    await d.move_to(dlg.get_by_placeholder("手机/工号/钉钉（选填）"), settle=0.5)
    await d.move_to(dlg.get_by_text("上传截图"), settle=0.7)
    await d.click_locator(dlg.get_by_role("button", name="取消"), settle=0.35)
    await d.page.wait_for_timeout(350)


async def act_feedback_list(d, item):
    await d.move_to(d.page.get_by_text("待处理", exact=True).first, settle=0.8)
    await d.move_to(d.page.locator(".el-table__row").first, settle=0.7)
    await d.move_to(d.page.get_by_text("共 4 条"), settle=0.5)


async def act_feedback_all(d, item):
    sw = d.page.locator(".el-switch").filter(has_text="查看全部")
    if await sw.count():
        await d.click_locator(sw, settle=0.45)
        await d.page.wait_for_timeout(500)
    await d.move_to(d.page.get_by_text("提交人"), settle=0.7)
    await d.move_to(d.page.locator(".el-table__row").first, settle=0.8)
    await d.move_to(d.page.get_by_role("button", name="处理").first, settle=0.5)


async def act_closing_overview(d, item):
    await d.nav(f"/projects/{PROJECT_ID}", settle=0.9)
    await d.move_to(d.page.get_by_text(PROJECT_NAME, exact=True).first, settle=0.8)
    await d.move_to(d.page.locator(".metric").filter(has_text="高风险疑点"), settle=0.6)
    await d.move_to(d.page.locator(".metric").filter(has_text="低风险疑点"), settle=0.6)


async def act_closing_end(d, item):
    await d.move_to(d.page.get_by_text(PROJECT_NAME, exact=True).first, settle=1.2)
    await d.move(1010, 610, settle=1.0)


ACTIONS = {
    "intro": act_intro,
    "login_hover": act_login_hover,
    "ai_hover": act_ai_hover,
    "login": act_login,
    "dash_cards": act_dash_cards,
    "dash_ratio": act_dash_ratio,
    "dash_charts": act_dash_charts,
    "dash_bar_drill": act_dash_bar_drill,
    "dash_recent": act_dash_recent,
    "project_list": act_project_list,
    "project_create_dialog": act_project_create_dialog,
    "project_create_save": act_project_create_save,
    "project_upload_files": act_project_upload_files,
    "project_imported_view": act_project_imported_view,
    "project_return": act_project_return,
    "project_enter": act_project_enter,
    "project_header": act_project_header,
    "project_buttons": act_project_buttons,
    "overview_counts": act_overview_counts,
    "risk_options": act_risk_options,
    "risk_options_close": act_risk_options_close,
    "high_risk_filter": act_high_risk_filter,
    "first_issue": act_first_issue,
    "issue_detail": act_issue_detail,
    "issue_detail_lower": act_issue_detail_lower,
    "issue_actions_hover": act_issue_actions_hover,
    "issue_figure": act_issue_figure,
    "locate_boq": act_locate_boq,
    "boq_highlight": act_boq_highlight,
    "boq_detail": act_boq_detail,
    "drawing_open": act_drawing_open,
    "drawing_pages": act_drawing_pages,
    "drawing_search": act_drawing_search,
    "drawing_result_hover": act_drawing_result_hover,
    "drawing_result": act_drawing_result,
    "drawing_copy": act_drawing_copy,
    "boq_formula": act_boq_formula,
    "cable_tab": act_cable_tab,
    "cable_duplicate": act_cable_duplicate,
    "cable_duplicate_detail": act_cable_duplicate_detail,
    "cable_actions": act_cable_actions,
    "cable_sync_hover": act_cable_sync_hover,
    "manual_tab": act_manual_tab,
    "manual_table": act_manual_table,
    "manual_hover": act_manual_hover,
    "report_tab": act_report_tab,
    "report_ai_hover": act_report_ai_hover,
    "report_management": act_report_management,
    "report_preview": act_report_preview,
    "report_mgmt_hover": act_report_mgmt_hover,
    "report_mgmt_preview": act_report_mgmt_preview,
    "report_done": act_report_done,
    "rules_tab": act_rules_tab,
    "rules_search": act_rules_search,
    "users_page": act_users_page,
    "users_hover": act_users_hover,
    "feedback_form": act_feedback_form,
    "feedback_fields": act_feedback_fields,
    "feedback_list": act_feedback_list,
    "feedback_all": act_feedback_all,
    "closing_overview": act_closing_overview,
    "closing_end": act_closing_end,
}


async def play_actions(d, timeline):
    for item in timeline:
        action = item["action"]
        fn = ACTIONS.get(action)
        if not fn:
            raise RuntimeError(f"未定义的页面动作: {action}")
        await d.wait_until(item["start"])
        t = d.loop.time()
        try:
            await fn(d, item)
        except Exception as exc:
            raise RuntimeError(f"动作 {action} 执行失败: {exc}") from exc
        log(f"动作 {item['idx']:02d} {action}: {d.loop.time() - t:.1f}s")


# ---------------------------------------------------------------- 主流程


async def record(clips, timeline):
    if FRAMES.exists():
        shutil.rmtree(FRAMES)
    FRAMES.mkdir(parents=True)

    frames = []
    async with async_playwright() as p:
        browser = await p.chromium.launch(
            channel="chrome", headless=True, args=["--hide-scrollbars", "--force-color-profile=srgb"]
        )
        ctx = await browser.new_context(
            viewport={"width": W, "height": H}, device_scale_factor=1, locale="zh-CN"
        )
        page = await ctx.new_page()
        cdp = await ctx.new_cdp_session(page)
        loop = asyncio.get_running_loop()

        def on_frame(ev):
            frames.append((loop.time(), ev["data"]))
            loop.create_task(cdp.send("Page.screencastFrameAck", {"sessionId": ev["sessionId"]}))

        cdp.on("Page.screencastFrame", on_frame)

        await page.goto(f"{BASE}/login", wait_until="networkidle", timeout=60000)
        await page.wait_for_timeout(1000)
        await page.evaluate(CURSOR_JS)
        await page.wait_for_timeout(300)

        await cdp.send("Page.startScreencast", {
            "format": "jpeg", "quality": 92, "maxWidth": W, "maxHeight": H, "everyNthFrame": 1
        })

        t0 = loop.time()
        d = Director(page, t0, loop)
        await play_actions(d, timeline)
        await asyncio.sleep(0.9)
        total = loop.time() - t0
        await cdp.send("Page.stopScreencast")
        await browser.close()

    log(f"抓帧 {len(frames)} 张，录制 {total:.1f}s")
    base_t = frames[0][0]
    idx = []
    for i, (ts, data) in enumerate(frames):
        p = FRAMES / f"{i:05d}.jpg"
        p.write_bytes(base64.b64decode(data))
        idx.append((p, ts - base_t))
    return idx, total


def build_video(idx, total, audio_dur):
    seq = WORK / "seq"
    if seq.exists():
        shutil.rmtree(seq)
    seq.mkdir(parents=True)

    n = int(round(audio_dur * FPS))
    cur = 0
    for i in range(n):
        t = i / FPS
        while cur + 1 < len(idx) and idx[cur + 1][1] <= t:
            cur += 1
        dst = seq / f"{i:05d}.jpg"
        try:
            os.link(idx[cur][0], dst)
        except OSError:
            shutil.copyfile(idx[cur][0], dst)

    concat = WORK / "frames.txt"
    with concat.open("w") as f:
        for i in range(n):
            f.write(f"file '{seq / f'{i:05d}.jpg'}'\n")
            f.write(f"duration {1 / FPS:.5f}\n")
        f.write(f"file '{seq / f'{n - 1:05d}.jpg'}'\n")

    silent = WORK / "silent.mp4"
    run([FFMPEG, "-y", "-f", "concat", "-safe", "0", "-i", str(concat),
         "-vf", f"scale={OUT_W}:{OUT_H}:flags=lanczos",
         "-r", str(FPS), "-c:v", "libx264", "-preset", "medium", "-crf", "19",
         "-pix_fmt", "yuv420p", str(silent)])
    got = media_dur(silent)
    log(f"无声视频 {got:.2f}s（目标 {audio_dur:.2f}s，{n} 帧）")
    if abs(got - audio_dur) > 0.25:
        raise RuntimeError(f"视频与音轨时长偏差过大: {got:.2f} vs {audio_dur:.2f}")
    return silent


def mux(video, audio, ass, out, dur):
    ass_esc = str(ass).replace("\\", "/").replace(":", "\\:").replace("'", "\\'")
    run([FFMPEG, "-y", "-i", str(video), "-i", str(audio),
         "-filter_complex", f"[0:v]ass='{ass_esc}'[v]",
         "-map", "[v]", "-map", "1:a",
         "-c:v", "libx264", "-preset", "medium", "-crf", "19", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-b:a", "160k", "-t", f"{dur:.2f}", "-movflags", "+faststart",
         str(out)])
    log(f"输出 {out}  时长 {media_dur(out):.1f}s")


def main():
    missing = [a for a in {s["action"] for s in SCRIPT} if a not in ACTIONS]
    if missing:
        raise RuntimeError(f"脚本动作缺少实现: {missing}")

    for d in (WORK, FRAMES.parent):
        if not d.exists():
            d.mkdir(parents=True)
    # 新建项目演示用文件：沿用演示库里的小样，换成可读文件名便于画面里展示
    ASSETS.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(SAMPLE_BOQ, ASSETS / "工程量清单样例.xlsx")
    shutil.copyfile(SAMPLE_DWG, ASSETS / "竣工图纸样例.dwg")

    clips = []
    timeline = []
    cursor = 0.0
    for i, line in enumerate(SCRIPT):
        dur, wav = synth(line, i)
        clips.append((line, wav))
        timeline.append({
            "idx": i + 1,
            "action": line["action"], "text": line["text"],
            "start": cursor, "end": cursor + dur, "duration": dur,
        })
        cursor += dur + GAP
        log(f"配音 {i + 1:02d}/{len(SCRIPT)}: {dur:5.2f}s  {line['text'][:22]}…")

    audio, audio_dur = build_audio(clips)
    log(f"总音轨 {audio_dur:.1f}s")

    idx, total = asyncio.run(record(clips, timeline))
    video = build_video(idx, total, audio_dur)

    subs = caption_items(timeline, audio_dur)
    ass = build_ass(subs, WORK / "subs.ass")

    OUT.parent.mkdir(parents=True, exist_ok=True)
    mux(video, audio, ass, OUT, audio_dur)
    (WORK / "timeline.json").write_text(
        json.dumps(timeline, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    log("完成")


if __name__ == "__main__":
    main()
