#!/usr/bin/env python3
"""生成可交付压缩包：包含 ai-service/.env，但排除依赖、构建产物和本地运行数据。

压缩包用于离线交付；ai-service/.env 内含 LLM API Key，不要提交 Git 或公开传播。
"""

import argparse
import datetime as dt
import fnmatch
import os
import zipfile
from pathlib import Path
from typing import List

ROOT = Path(__file__).resolve().parent.parent
DELIVERY_DIR = ROOT / "delivery"
ARC_ROOT = "SettlementAudit"

EXCLUDE_DIR_NAMES = {
    ".git",
    ".codebuddy",
    "node_modules",
    "target",
    "dist",
    "__pycache__",
    ".pytest_cache",
    ".venv",
    ".devtools",
    ".playwright-cli",
    ".idea",
    ".vscode",
    "delivery",
}
EXCLUDE_PREFIXES = (
    "backend/data/",
    "data/uploads/",
    "scripts/demo-video/frames/",
    "scripts/demo-video/check/",
)
EXCLUDE_FILE_PATTERNS = ("*.pyc", "*.log", "*.zip", ".DS_Store")
INCLUDE_WORK_PREFIX = "scripts/demo-video/work/assets/"


def should_exclude(rel: str, is_dir: bool) -> bool:
    if rel == ".":
        return False
    if rel.startswith(INCLUDE_WORK_PREFIX):
        return False
    if rel == "scripts/demo-video/work/assets":
        return False

    parts = Path(rel).parts
    # 隐藏目录（.git/.idea/.vscode/本地临时目录等）一律不进交付包；仓库里没有必须随包的隐藏目录
    if is_dir and parts[-1].startswith("."):
        return True
    if any(part in EXCLUDE_DIR_NAMES for part in parts[:-1] if not is_dir) or (
        is_dir and parts[-1] in EXCLUDE_DIR_NAMES
    ):
        return True
    if any(rel.startswith(prefix) for prefix in EXCLUDE_PREFIXES):
        return True
    if is_dir and any((rel + "/").startswith(prefix) for prefix in EXCLUDE_PREFIXES):
        return True
    if rel.startswith("scripts/demo-video/work/"):
        return True
    if any(fnmatch.fnmatch(Path(rel).name, pattern) for pattern in EXCLUDE_FILE_PATTERNS):
        return True
    return False


def collect_files() -> List[Path]:
    """遍历仓库收集待打包文件。

    遇到排除目录直接剪枝（而不是遍历完再过滤）：node_modules 这类目录动辄几万文件，
    先 rglob 再过滤会让打包慢到几分钟，剪枝后只走需要打包的部分。
    """
    files: List[Path] = []
    for dirpath, dirnames, filenames in os.walk(ROOT):
        base = Path(dirpath)
        rel_dir = base.relative_to(ROOT).as_posix()
        keep = []
        for name in sorted(dirnames):
            rel = name if rel_dir == "." else f"{rel_dir}/{name}"
            if not should_exclude(rel, is_dir=True):
                keep.append(name)
        dirnames[:] = keep
        for name in sorted(filenames):
            rel = name if rel_dir == "." else f"{rel_dir}/{name}"
            if rel_dir == "." and name == "DELIVERY_MANIFEST.txt":
                # 清单由脚本自己生成；根目录若残留旧的清单文件，不要重复打入
                continue
            if should_exclude(rel, is_dir=False):
                continue
            files.append(base / name)
    return sorted(files)


def build_manifest(files: List[Path]) -> str:
    now = dt.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    lines = [
        "SettlementAudit 交付包",
        f"生成时间: {now}",
        f"文件数: {len(files)}",
        "",
        "包含在压缩包中: ai-service/.env（含 ODA 路径与 LLM API Key）",
        "安全提示: 该压缩包包含密钥，请仅通过安全渠道发送给接收人，不要上传到公开网盘或代码仓库。",
        "",
        "文件清单:",
    ]
    lines.extend(f"  {path.relative_to(ROOT).as_posix()}" for path in files)
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description="生成包含 ai-service/.env 的交付压缩包")
    parser.add_argument("--output", help="输出 zip 路径，默认 delivery/SettlementAudit_delivery_时间戳.zip")
    args = parser.parse_args()

    files = collect_files()
    env_file = ROOT / "ai-service" / ".env"
    if env_file not in files:
        raise RuntimeError("ai-service/.env 未进入打包清单，已中止")

    DELIVERY_DIR.mkdir(parents=True, exist_ok=True)
    if args.output:
        output = Path(args.output).expanduser().resolve()
        output.parent.mkdir(parents=True, exist_ok=True)
    else:
        stamp = dt.datetime.now().strftime("%Y%m%d_%H%M")
        output = DELIVERY_DIR / f"SettlementAudit_delivery_{stamp}.zip"

    written = set()
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for path in files:
            arcname = f"{ARC_ROOT}/{path.relative_to(ROOT).as_posix()}"
            if arcname in written:
                # 重名条目会让 Windows 资源管理器把包判成“已损坏”，直接拦掉
                print(f"[package] 跳过重复条目: {arcname}")
                continue
            written.add(arcname)
            archive.write(path, arcname)
        archive.writestr(f"{ARC_ROOT}/DELIVERY_MANIFEST.txt", build_manifest(files))

    with zipfile.ZipFile(output) as archive:
        name_list = archive.namelist()
        names = set(name_list)
        dupes = sorted({n for n in name_list if name_list.count(n) > 1})
        if dupes:
            raise RuntimeError("压缩包存在重复条目（Windows 会提示“已损坏”）: " + ", ".join(dupes))
        bad = archive.testzip()
        if bad:
            raise RuntimeError(f"压缩包 CRC 校验失败: {bad}")
        required = {
            f"{ARC_ROOT}/ai-service/.env",
            f"{ARC_ROOT}/scripts/setup_oda.py",
            f"{ARC_ROOT}/scripts/package_delivery.py",
            f"{ARC_ROOT}/scripts/run-python.js",
            f"{ARC_ROOT}/package.json",
            f"{ARC_ROOT}/README.md",
            f"{ARC_ROOT}/frontend/package.json",
            f"{ARC_ROOT}/frontend/package-lock.json",
            f"{ARC_ROOT}/backend/pom.xml",
            f"{ARC_ROOT}/frontend/public/fonts/NotoSansSC-Regular.ttf",
            f"{ARC_ROOT}/13结算-2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072-初审.xls",
            f"{ARC_ROOT}/2025年中国联通浙江台州5G综合接入（第二期）工程PO-zj-zjszysc-202608180003072.dwg",
        }
        # 演示录像素材（work/assets/）是本地录制中间产物，不入库也不要求存在：
        # 只在确实存在时顺带打包，避免在没有录制素材的机器上打包直接失败。
        optional_asset = f"{ARC_ROOT}/scripts/demo-video/work/assets/竣工图纸样例.dwg"
        missing = sorted(required - names)
        if missing:
            raise RuntimeError("压缩包缺少关键文件: " + ", ".join(missing))
        if optional_asset in names:
            print("[package] 已附带演示录像素材")

    print(f"[package] 已生成: {output}")
    print(f"[package] 文件数: {len(files)}")
    print(f"[package] 压缩包大小: {output.stat().st_size / 1024 / 1024:.1f} MB")
    print("[package] 已确认包含 ai-service/.env、ODA 安装脚本、演示样例和前端/后端依赖清单")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
