#!/usr/bin/env python3
"""按讲稿口播驱动真实页面操作，录制 screencast 帧 + TTS 配音 + 字幕，合成演示视频。"""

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
WORK = ROOT / "work"
FRAMES = ROOT / "frames" / "take"
FFMPEG = imageio_ffmpeg.get_ffmpeg_exe()

VOICE = "Tingting"
RATE = "192"
GAP = 0.30
W, H = 1600, 900
OUT_W, OUT_H = 1920, 1080
FPS = 30
BASE = "http://localhost:5173"

# ---------------------------------------------------------------- 口播与动作

SCRIPT = [
    {
        "text": "各位领导、同事好，下面演示通信工程造价结算 AI 预审分析工具。",
        "action": "intro",
    },
    {
        "text": "系统采用双轨并行的思路：清单标准化、图纸矢量解析、定额取费核查、疑点分级，由确定性内核完成，保证结果可追溯。",
        "action": "login_to_dashboard",
    },
    {
        "text": "大模型只参与语义对齐、疑点归因和报告成文，不修改金额，也不替人下结论。",
        "action": "hover_ai",
    },
    {
        "text": "登录后首先进入工作台。",
        "action": "hover_menu",
    },
    {
        "text": "这里可以看到预审项目数量、待复核疑点、平均清单可解析率、平均定额前三命中率四项指标。",
        "action": "sweep_cards",
    },
]

CURSOR_JS = """
() => {
  if (document.getElementById('__cur')) return;
  const st = document.createElement('style');
  st.textContent = '@keyframes __rk{from{transform:translate(-50%,-50%) scale(.35);opacity:.9}to{transform:translate(-50%,-50%) scale(2.4);opacity:0}}';
  document.head.appendChild(st);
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
    run([FFMPEG, "-y", "-f", "lavfi", "-i", f"anullsrc=r=48000:cl=mono",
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

    async def click(self, x, y):
        await self.move(x, y, settle=0.45)
        try:
            await self.page.evaluate(RIPPLE_JS, [x, y])
        except Exception:
            pass
        await asyncio.sleep(0.12)
        await self.page.mouse.click(x, y)

    async def box_center(self, selector, nth=0):
        loc = self.page.locator(selector).nth(nth)
        b = await loc.bounding_box()
        if not b:
            raise RuntimeError(f"元素不可见: {selector}")
        return b["x"] + b["width"] / 2, b["y"] + b["height"] / 2


async def act_intro(d: Director):
    await d.wait_until(0.6)
    await d.move(1010, 610, settle=1.6)


async def act_login(d: Director, t_start):
    await d.wait_until(t_start - 0.45)
    x, y = await d.box_center("button:has-text('登录')")
    await d.click(x, y)
    await d.page.wait_for_url("**/dashboard", timeout=40000)
    await d.page.wait_for_timeout(2200)
    await d.move(760, 430, settle=1.2)


async def act_ai(d: Director, t_start):
    await d.wait_until(t_start - 0.7)
    x, y = await d.box_center("text=AI 归因")
    await d.move(x + 10, y + 8, settle=1.0)
    await asyncio.sleep(0.8)


async def act_menu(d: Director, t_start):
    await d.wait_until(t_start - 0.6)
    await d.move(110, 82, settle=0.9)


async def act_cards(d: Director, t_start, per):
    await d.wait_until(t_start - 0.3)
    centers = [(401, 141), (740, 141), (1079, 133), (1418, 133)]
    for i, (x, y) in enumerate(centers):
        await d.move(x, y, settle=0.45)
        await asyncio.sleep(max(0.4, per - 0.45))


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

        marks = {item["action"]: item["start"] for item in timeline}
        await asyncio.gather(
            act_intro(d),
            act_login(d, marks["login_to_dashboard"]),
            act_ai(d, marks["hover_ai"]),
            act_menu(d, marks["hover_menu"]),
            act_cards(d, marks["sweep_cards"], (timeline[-1]["end"] - marks["sweep_cards"]) / 4),
        )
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


def build_video(idx, total, audio, audio_dur):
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
    for d in (WORK, FRAMES.parent):
        if not d.exists():
            d.mkdir(parents=True)

    clips = []
    timeline = []
    cursor = 0.0
    for i, line in enumerate(SCRIPT):
        dur, wav = synth(line, i)
        clips.append((line, wav))
        timeline.append({
            "action": line["action"], "text": line["text"],
            "start": cursor, "end": cursor + dur, "duration": dur,
        })
        cursor += dur + GAP
        log(f"配音 {i}: {dur:5.2f}s  {line['text'][:22]}…")

    audio, audio_dur = build_audio(clips)
    log(f"总音轨 {audio_dur:.1f}s")

    idx, total = asyncio.run(record(clips, timeline))
    video = build_video(idx, total, audio, audio_dur)

    subs = caption_items(timeline, audio_dur)
    ass = build_ass(subs, WORK / "subs.ass")

    out = Path("/Users/chenao/Desktop/预审系统演示_30秒样片.mp4")
    mux(video, audio, ass, out, audio_dur)
    (WORK / "timeline.json").write_text(
        json.dumps(timeline, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    log("完成")


if __name__ == "__main__":
    main()
