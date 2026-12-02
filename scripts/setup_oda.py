#!/usr/bin/env python3
"""跨平台安装/配置 ODA File Converter，使 DWG 图纸解析开箱可用。

不在仓库中分发第三方二进制；脚本只从 ODA 官方地址下载安装包，安装后写入
ai-service/.env 的 AI_ODA_CONVERTER_PATH。DXF 图纸不需要 ODA。
"""

import argparse
import glob
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path
from typing import List, Optional

ROOT = Path(__file__).resolve().parent.parent
ENV_FILE = ROOT / "ai-service" / ".env"
CACHE_DIR = Path.home() / ".cache" / "preaudit" / "oda"
ODA_PAGE = "https://www.opendesign.com/guestfiles/oda_file_converter"
ODA_GET = "https://www.opendesign.com/guestfiles/get?filename="
USER_AGENT = "Mozilla/5.0 (compatible; preaudit-setup-oda/1.0)"

MAC_URLS = {
    "arm64": ODA_GET + "ODAFileConverter_QT6_macOsX_arm64_15.0dll.dmg",
    "x64": ODA_GET + "ODAFileConverter_QT6_macOsX_x64_15.0dll.dmg",
}
WIN_URL = ODA_GET + "ODAFileConverter_QT6_vc16_amd64dll_27.10.msi"


def log(message: str) -> None:
    print(f"[setup-oda] {message}", flush=True)


def run(cmd: List[str], check: bool = True, capture: bool = False) -> subprocess.CompletedProcess:
    log("执行: " + " ".join(str(c) for c in cmd))
    return subprocess.run(
        [str(c) for c in cmd],
        check=check,
        text=True,
        capture_output=capture,
    )


def download(url: str, dest: Path) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    log(f"下载官方安装包: {url}")
    with urllib.request.urlopen(req, timeout=60) as resp, tmp.open("wb") as out:
        total = int(resp.headers.get("Content-Length") or 0)
        done = 0
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)
            done += len(chunk)
            if total:
                print(f"\r[setup-oda] 已下载 {done / total:.1%}", end="", flush=True)
    print(flush=True)
    tmp.replace(dest)
    log(f"安装包已保存到: {dest}")
    return dest


def latest_macos_url(arch: str) -> str:
    try:
        req = urllib.request.Request(ODA_PAGE, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=20) as resp:
            html = resp.read().decode("utf-8", "ignore")
        match = re.search(rf"ODAFileConverter_QT6_macOsX_{arch}_[0-9.]+dll\.dmg", html)
        if match:
            return ODA_GET + match.group(0)
    except Exception as exc:
        log(f"读取 ODA 下载页失败，使用内置链接: {exc}")
    return MAC_URLS[arch]


def env_configured_path() -> Optional[Path]:
    if not ENV_FILE.exists():
        return None
    for line in ENV_FILE.read_text(encoding="utf-8").splitlines():
        if line.startswith("AI_ODA_CONVERTER_PATH="):
            value = line.split("=", 1)[1].strip().strip('"').strip("'")
            return Path(value) if value else None
    return None


def candidate_paths() -> List[Path]:
    paths: List[Path] = []
    configured = os.environ.get("AI_ODA_CONVERTER_PATH")
    if configured:
        paths.append(Path(configured))
    env_path = env_configured_path()
    if env_path:
        paths.append(env_path)

    system = platform.system()
    if system == "Darwin":
        # ODA 的 DMG 常安装成 ODAFileConverter.app，也会保留 ODAFileConverter <时间>.app；
        # 两个名字都要探测，避免新下载的版本不可用却漏掉旧版本。
        for root in (Path("/Applications"), Path.home() / "Applications"):
            paths.extend(Path(p) for p in sorted(glob.glob(str(root / "ODAFileConverter*.app/Contents/MacOS/ODAFileConverter"))))
    elif system == "Windows":
        roots = [
            Path(os.environ.get("ProgramFiles", r"C:\Program Files")),
            Path(os.environ.get("ProgramFiles(x86)", r"C:\Program Files (x86)")),
            Path(os.environ.get("LOCALAPPDATA", str(Path.home() / "AppData" / "Local"))),
        ]
        for root in roots:
            patterns = [
                root / "ODA" / "ODAFileConverter*" / "ODAFileConverter.exe",
                root / "Programs" / "ODA" / "ODAFileConverter*" / "ODAFileConverter.exe",
                root / "ODA" / "ODAFileConverter.exe",
            ]
            for pattern in patterns:
                paths.extend(Path(str(p)) for p in glob.glob(str(pattern)))
    else:
        paths.extend(Path(p) for p in ("/usr/bin/ODAFileConverter", "/usr/local/bin/ODAFileConverter", "/opt/oda/ODAFileConverter"))

    return paths


def find_existing() -> Optional[Path]:
    for path in candidate_paths():
        if path.is_file():
            return path
    which = shutil.which("ODAFileConverter") or shutil.which("ODAFileConverter.exe")
    return Path(which) if which else None


def clear_macos_quarantine(executable: Path) -> None:
    """清除 Gatekeeper 隔离属性，并在签名异常时做 ad-hoc 重签名。"""
    if platform.system() != "Darwin" or not executable.is_file():
        return
    app = next((p for p in executable.parents if p.suffix == ".app"), None)
    if app is None:
        return

    frameworks = app / "Contents" / "Frameworks"
    if frameworks.is_dir():
        broken = [
            fw for fw in frameworks.glob("*.framework")
            if (fw / "Versions" / "Current").exists() and not (fw / "Versions" / "Current").is_symlink()
        ]
        if broken:
            raise RuntimeError(
                "ODA 安装结构异常：Qt framework 的 Versions/Current 符号链接已丢失，"
                "重签名无法修复。请用 npm run setup:oda -- --installer <DMG路径> 重新安装"
            )

    result = subprocess.run(
        ["xattr", "-dr", "com.apple.quarantine", str(app)],
        check=False,
        text=True,
        capture_output=True,
    )
    if result.returncode == 0:
        log(f"已清除 macOS 隔离属性: {app}")
    else:
        log(f"清除隔离属性失败（可能需要 sudo 或在普通终端执行）: {result.stderr.strip()[:200]}")

    verify = subprocess.run(
        ["codesign", "--verify", "--deep", "--strict", str(app)],
        check=False,
        text=True,
        capture_output=True,
    )
    detail = ((verify.stderr or "") + "\n" + (verify.stdout or "")).lower()
    signature_problems = (
        "not signed",
        "invalid signature",
        "signature invalid",
        "sealed resource is missing",
        "resource envelope is obsolete",
        "verification failed",
        "bundle format is ambiguous",
    )
    if verify.returncode == 0 or not any(key in detail for key in signature_problems):
        return

    log("检测到 ODA 签名异常，执行 ad-hoc 重签名（macOS“已损坏”提示的常见修复）")
    resign = subprocess.run(
        ["codesign", "--force", "--deep", "--sign", "-", str(app)],
        check=False,
        text=True,
        capture_output=True,
    )
    if resign.returncode != 0:
        raise RuntimeError(f"ODA 重签名失败: {(resign.stderr or resign.stdout).strip()[:300]}")
    subprocess.run(
        ["xattr", "-dr", "com.apple.quarantine", str(app)],
        check=False,
        text=True,
        capture_output=True,
    )
    log(f"已完成 ad-hoc 重签名: {app}")


def mac_arch() -> str:
    machine = platform.machine().lower()
    if machine in {"arm64", "aarch64"}:
        return "arm64"
    if platform.system() == "Darwin":
        # Rosetta 下 Python 可能报告 x86_64，用 sysctl 再确认是否 Apple 芯片。
        probe = subprocess.run(
            ["sysctl", "-n", "hw.optional.arm64"],
            check=False,
            text=True,
            capture_output=True,
        )
        if probe.stdout.strip() == "1":
            return "arm64"
    return "x64"


def install_macos(dmg: Path) -> Path:
    attach = run(["hdiutil", "attach", "-nobrowse", "-noautoopen", str(dmg)], capture=True)
    volume: Optional[Path] = None
    for line in attach.stdout.splitlines():
        parts = re.split(r"\t+", line.strip())
        if len(parts) >= 3 and parts[-1].startswith("/Volumes/"):
            volume = Path(parts[-1])
            break
    if volume is None:
        raise RuntimeError("无法挂载 ODA DMG 镜像")

    try:
        apps = sorted(
            volume.rglob("*.app"),
            key=lambda p: (0 if "ODAFileConverter" in p.name else 1, len(p.parts)),
        )
        if not apps:
            raise RuntimeError(f"DMG 中未找到 ODAFileConverter.app: {volume}")
        app = apps[0]

        target_root = Path("/Applications")
        if not os.access(target_root, os.W_OK):
            target_root = Path.home() / "Applications"
        target_root.mkdir(parents=True, exist_ok=True)
        target = target_root / app.name
        if target.exists():
            shutil.rmtree(target)
        # 必须保留符号链接：Qt framework 用 Versions/Current 等 symlink 描述结构，
        # 默认 copytree 会把它们复制成普通文件，导致 Gatekeeper 判定“已损坏”。
        shutil.copytree(app, target, symlinks=True)
        subprocess.run(["xattr", "-dr", "com.apple.quarantine", str(target)], check=False, capture_output=True)

        binary = target / "Contents" / "MacOS" / "ODAFileConverter"
        if not binary.exists():
            binaries = [p for p in target.rglob("*") if p.is_file() and p.name.lower().startswith("odafileconverter")]
            if not binaries:
                raise RuntimeError(f"ODA 应用内未找到可执行文件: {target}")
            binary = binaries[0]
        binary.chmod(binary.stat().st_mode | 0o111)
        return binary
    finally:
        if volume is not None:
            run(["hdiutil", "detach", str(volume)], check=False, capture=True)


def is_windows_admin() -> bool:
    try:
        import ctypes

        return ctypes.windll.shell32.IsUserAnAdmin() != 0
    except Exception:
        return False


def install_windows(msi: Path) -> Path:
    winget = shutil.which("winget")
    if winget:
        log("检测到 winget，优先通过 winget 安装 ODA File Converter")
        result = subprocess.run(
            [
                winget,
                "install",
                "--id",
                "ODA.ODAFileConverter",
                "--exact",
                "--source",
                "winget",
                "--accept-source-agreements",
                "--accept-package-agreements",
                "--disable-interactivity",
            ],
            check=False,
        )
        if result.returncode == 0:
            found = find_existing()
            if found:
                return found

    if not is_windows_admin():
        raise RuntimeError(
            "Windows MSI 安装需要管理员权限。请右键终端选择“以管理员身份运行”，然后重新执行 npm run setup:oda"
        )

    run(["msiexec", "/i", str(msi), "/passive", "/norestart"])
    found = find_existing()
    if not found:
        raise RuntimeError("MSI 安装完成但未找到 ODAFileConverter.exe，请重新打开终端后重试")
    return found


def install_linux(installer: Path) -> Path:
    suffix = installer.suffix.lower()
    if suffix == ".appimage":
        target = Path.home() / ".local" / "bin" / "ODAFileConverter"
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(installer, target)
        target.chmod(target.stat().st_mode | 0o111)
        return target
    if suffix == ".deb":
        run(["sudo", "dpkg", "-i", str(installer)])
    elif suffix == ".rpm":
        run(["sudo", "rpm", "-i", "--replacefiles", "--nodeps", str(installer)])
    else:
        raise RuntimeError(f"Linux 暂不支持自动安装 {installer.suffix}；请使用 AppImage/deb/rpm")
    found = find_existing()
    if not found:
        raise RuntimeError("安装完成但未找到 ODAFileConverter，请检查 PATH")
    return found


def configure_env(executable: Path) -> None:
    value = executable.as_posix()
    lines = ENV_FILE.read_text(encoding="utf-8").splitlines() if ENV_FILE.exists() else []
    lines = [line for line in lines if not line.startswith("AI_ODA_CONVERTER_PATH=")]
    lines.append(f"AI_ODA_CONVERTER_PATH={value}")
    ENV_FILE.parent.mkdir(parents=True, exist_ok=True)
    ENV_FILE.write_text("\n".join(lines).rstrip() + "\n", encoding="utf-8")
    log(f"已写入 {ENV_FILE.relative_to(ROOT)}: AI_ODA_CONVERTER_PATH={value}")


def verify(executable: Path) -> None:
    if not executable.is_file():
        raise RuntimeError(f"ODA 可执行文件不存在: {executable}")
    log(f"ODA File Converter 已就绪: {executable}")
    try:
        req = urllib.request.Request("http://127.0.0.1:8000/health", headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=2) as resp:
            health = json.load(resp)
        log(
            "AI 服务 /health: oda_configured="
            + str(health.get("oda_configured"))
            + ", oda_converter="
            + str(health.get("oda_converter"))
        )
        if not health.get("oda_configured"):
            log("AI 服务是在安装 ODA 之前启动的；请重启 npm run dev 或 npm run dev:ai 后复核")
    except Exception:
        log("AI 服务当前未启动；启动后可通过 http://localhost:8000/health 复核")


def main() -> int:
    parser = argparse.ArgumentParser(description="安装并配置 ODA File Converter（Windows/macOS）")
    parser.add_argument("--installer", help="本地安装包路径：dmg/msi/AppImage/deb/rpm")
    parser.add_argument("--executable", help="直接指定已安装的 ODAFileConverter 可执行文件路径")
    parser.add_argument("--check", action="store_true", help="只检测并配置已有 ODA，不下载")
    parser.add_argument("--force-download", action="store_true", help="即使已安装也重新下载")
    args = parser.parse_args()

    if args.executable:
        executable = Path(args.executable).expanduser().resolve()
        if not executable.is_file():
            raise RuntimeError(f"指定的 ODA 可执行文件不存在: {executable}")
        log(f"使用指定版本: {executable}")
        clear_macos_quarantine(executable)
        configure_env(executable)
        verify(executable)
        return 0

    log("检测 ODA File Converter…")
    # 指定本地安装包时强制走安装流程，避免“已检测到旧安装”而跳过 --installer。
    existing = None if (args.force_download or args.installer) else find_existing()
    if existing:
        log(f"检测到已安装版本: {existing}")
        clear_macos_quarantine(existing)
        configure_env(existing)
        verify(existing)
        return 0

    if args.check:
        log("未检测到 ODA File Converter。DXF 可直接使用；DWG 需要先安装 ODA。")
        return 1

    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    system = platform.system()
    installer = Path(args.installer).expanduser().resolve() if args.installer else None
    if installer is not None and not installer.exists():
        raise RuntimeError(f"安装包不存在: {installer}")

    if system == "Darwin":
        installer = installer or download(latest_macos_url(mac_arch()), CACHE_DIR / f"ODAFileConverter-mac-{mac_arch()}.dmg")
        executable = install_macos(installer)
    elif system == "Windows":
        installer = installer or download(WIN_URL, CACHE_DIR / "ODAFileConverter-win64.msi")
        executable = install_windows(installer)
    elif system == "Linux":
        if installer is None:
            raise RuntimeError(
                "Linux 自动下载因发行版差异较大，请使用 --installer 指定官方 AppImage/deb/rpm，"
                f"或访问 {ODA_PAGE} 手动安装"
            )
        executable = install_linux(installer)
    else:
        raise RuntimeError(f"不支持的操作系统: {system}")

    clear_macos_quarantine(executable)
    configure_env(executable)
    verify(executable)
    log("完成。DWG 图纸现在可以上传解析。")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:
        log(f"失败: {exc}")
        sys.exit(1)
