#!/usr/bin/env node
/**
 * 一条命令完成「装依赖 + 启动」：npm start
 *
 * 为什么需要它：交付包不带 node_modules / 虚拟环境，第一次拿到代码的人要按顺序敲
 * npm install、npm --prefix frontend install、pip install -r ... 三条命令，漏一条就报错。
 * 这里把三条合成一条，并跳过已经装好的部分，重复执行也安全。
 *
 * 启动前会复用 scripts/dev-start.js，因此同样带 JDK/Maven 解析与 IDE 环境变量清理。
 *
 * 用法：
 *   npm start                 安装缺失依赖后启动三端
 *   npm start -- --with-oda   先安装并配置 ODA（DWG 图纸解析需要），再启动
 *   npm start -- --install-only   只装依赖，不启动
 */

const { spawnSync } = require('child_process');
const fs = require('fs');
const path = require('path');
const os = require('os');

const ROOT = path.join(__dirname, '..');
const isWindows = os.platform() === 'win32';
const python = isWindows ? 'python' : 'python3';
const args = process.argv.slice(2);
const withOda = args.includes('--with-oda');
const installOnly = args.includes('--install-only');

function log(msg) {
  console.log(`\n[bootstrap] ${msg}`);
}

function step(title, cmd, cmdArgs, cwd, useShell) {
  log(`${title}：${cmd} ${cmdArgs.join(' ')}`);
  const result = spawnSync(cmd, cmdArgs, {
    cwd: cwd || ROOT,
    stdio: 'inherit',
    // Windows 上 npm 是 npm.cmd，必须经 shell 才能找到；python / node 不需要
    shell: useShell === true,
  });
  if (result.error) {
    throw new Error(`${title} 无法执行：${result.error.message}`);
  }
  if (result.status !== 0) {
    throw new Error(`${title} 失败（退出码 ${result.status}）`);
  }
}

function has(file) {
  try {
    fs.accessSync(file);
    return true;
  } catch (e) {
    return false;
  }
}

function pythonReady() {
  const probe = spawnSync(python, ['-c', 'import fastapi, uvicorn, multipart'], {
    cwd: ROOT,
    stdio: 'ignore',
  });
  return probe.status === 0;
}

function ensureNodeDeps() {
  // 根依赖只被脚本用到；frontend 用 vite 是否在来判断，比检查目录更准
  if (has(path.join(ROOT, 'node_modules'))) {
    log('根依赖已存在，跳过 npm install');
  } else {
    step('安装根依赖', 'npm', ['install'], ROOT, true);
  }

  if (has(path.join(ROOT, 'frontend', 'node_modules', 'vite'))) {
    log('前端依赖已存在，跳过 frontend npm install');
  } else {
    step('安装前端依赖', 'npm', ['install'], path.join(ROOT, 'frontend'), true);
  }
}

function ensurePythonDeps() {
  if (pythonReady()) {
    log('Python 依赖已就绪，跳过 pip install');
    return;
  }
  const probe = spawnSync(python, ['--version'], { stdio: 'ignore' });
  if (probe.error || probe.status !== 0) {
    throw new Error(`未找到命令 ${python}。请先安装 Python 3.10+ 并确认 ${python} --version 可用`);
  }
  step('安装 Python 依赖', python, ['-m', 'pip', 'install', '-r', 'ai-service/requirements.txt']);
}

/**
 * Windows 上，如果依赖是在带完整性隔离的终端里装的（IDE 内置终端、沙箱），
 * node_modules 里的 esbuild.exe 会被标成「低完整性」，启动时写不了项目目录，
 * Vite 会报 `Cannot read directory "../../../../..": Access is denied` 或
 * `Failed to write to output file ... Access is denied`。
 *
 * 这里先探测标签，发现是低完整性就改回 Medium（只动这一个文件，不需要管理员）。
 */
function ensureEsbuildWritable() {
  if (!isWindows) return;
  const base = path.join(ROOT, 'frontend', 'node_modules', '@esbuild');
  if (!has(base)) return;

  let exe = null;
  for (const dir of fs.readdirSync(base)) {
    const candidate = path.join(base, dir, 'esbuild.exe');
    if (has(candidate)) {
      exe = candidate;
      break;
    }
  }
  if (!exe) return;

  const probe = spawnSync('icacls', [exe], { encoding: 'utf8' });
  const text = `${probe.stdout || ''}${probe.stderr || ''}`;
  const isLow = /Low Mandatory Level|低强制级别|低完整性/.test(text);
  if (!isLow) return;

  log('检测到 esbuild 被标记为低完整性（在沙箱/IDE 终端里装的依赖），自动修正');
  const fix = spawnSync('icacls', [exe, '/setintegritylevel', 'M'], { encoding: 'utf8' });
  if (fix.status === 0) {
    log('已修正 esbuild 完整性级别');
  } else {
    console.error('[bootstrap] 自动修正失败，请在管理员 PowerShell 中执行：');
    console.error(`  icacls "${exe}" /setintegritylevel M`);
  }
}

function main() {
  console.log('=== 预审系统启动器 ===');
  console.log(`目录：${ROOT}`);
  console.log(`Node ${process.version} / ${os.platform()} ${os.arch()}`);

  try {
    ensureNodeDeps();
    ensureEsbuildWritable();
    ensurePythonDeps();

    if (withOda) {
      step('安装并配置 ODA File Converter', node(), ['scripts/run-python.js', 'scripts/setup_oda.py'], ROOT);
    } else {
      console.log('\n[bootstrap] 提示：DWG 图纸解析需要 ODA，未安装可执行 npm start -- --with-oda');
    }

    if (installOnly) {
      log('依赖安装完成（--install-only，未启动服务）');
      return;
    }

    log('依赖就绪，启动前端 / 后端 / AI 服务');
    step('启动', node(), ['scripts/dev-start.js'], ROOT);
  } catch (err) {
    console.error(`\n[bootstrap] 失败：${err.message}`);
    process.exit(1);
  }
}

function node() {
  return process.execPath;
}

main();
