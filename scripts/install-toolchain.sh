#!/usr/bin/env bash
# 安装后端便携工具链（JDK 17 + Maven 3.9）到 ~/tools，不写系统目录、不需要 sudo。
#
# 适用场景：机器上没有 JDK / Maven，且 brew 不可用（或被权限挡住）。
# 已存在则跳过下载。装完 npm run dev / npm run dev:backend 会自动找到它们（见 scripts/toolchain.js）。
#
#   bash scripts/install-toolchain.sh
set -euo pipefail

TOOLS="$HOME/tools"
MVN_VER="3.9.9"
MVN_URL="https://archive.apache.org/dist/maven/maven-3/${MVN_VER}/binaries/apache-maven-${MVN_VER}-bin.tar.gz"

# Apple Silicon 用 aarch64 构建，Intel 用 x64；给 ARM 机器装 x64 会依赖 Rosetta，能免则免
case "$(uname -m)" in
  arm64|aarch64) JDK_ARCH="aarch64" ;;
  *) JDK_ARCH="x64" ;;
esac
JDK_BASE="https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/${JDK_ARCH}/mac"
# 镜像上只有 latest 一个 17 的补丁版本；列目录失败时用这个已知可用文件名兜底
JDK_FALLBACK_FILE="OpenJDK17U-jdk_${JDK_ARCH}_mac_hotspot_17.0.21.1_2.tar.gz"
JDK_HOME="$TOOLS/jdk17/Contents/Home"

# 版本号会随补丁升级变化，所以从镜像目录里取最新文件名，避免写死版本后 404
resolve_jdk_file() {
  local listed
  listed="$(curl -fsSL --max-time 60 "$JDK_BASE/" 2>/dev/null \
    | grep -oE "OpenJDK17U-jdk_${JDK_ARCH}_mac_hotspot_[A-Za-z0-9._-]+\.tar\.gz" \
    | sort -u | tail -1 || true)"
  if [ -n "$listed" ]; then
    echo "$listed"
  else
    echo "$JDK_FALLBACK_FILE"
  fi
}

mkdir -p "$TOOLS"

if [ -x "$JDK_HOME/bin/java" ]; then
  echo "✓ JDK 已存在：$JDK_HOME"
else
  JDK_FILE="$(resolve_jdk_file)"
  echo "↓ 下载 JDK（$JDK_ARCH，$JDK_FILE，约 180MB）..."
  curl -L --fail --max-time 1800 -o "$TOOLS/jdk.tar.gz" "$JDK_BASE/$JDK_FILE"
  rm -rf "$TOOLS/jdk17"
  mkdir -p "$TOOLS/jdk17"
  # 压缩包顶层是 jdk-<版本>/Contents/Home，剥掉一层固定成 ~/tools/jdk17/Contents/Home
  tar xzf "$TOOLS/jdk.tar.gz" -C "$TOOLS/jdk17" --strip-components=1
  rm -f "$TOOLS/jdk.tar.gz"
  echo "✓ JDK 已解压：$JDK_HOME"
fi

if [ -x "$TOOLS/apache-maven-${MVN_VER}/bin/mvn" ]; then
  echo "✓ Maven ${MVN_VER} 已存在：$TOOLS/apache-maven-${MVN_VER}"
else
  echo "↓ 下载 Maven ${MVN_VER}（Apache 归档，约 9MB）..."
  curl -L --fail --max-time 600 -o "$TOOLS/maven.tar.gz" "$MVN_URL"
  tar xzf "$TOOLS/maven.tar.gz" -C "$TOOLS"
  rm -f "$TOOLS/maven.tar.gz"
  echo "✓ Maven 已解压：$TOOLS/apache-maven-${MVN_VER}"
fi

echo
echo "验证："
"$JDK_HOME/bin/java" -version 2>&1 | head -2
"$TOOLS/apache-maven-${MVN_VER}/bin/mvn" -v 2>&1 | head -1
echo
echo "下一步：npm run dev:backend"
