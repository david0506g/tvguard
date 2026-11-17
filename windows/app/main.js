const { app, BrowserWindow, ipcMain, nativeImage, dialog } = require('electron');
const { spawn } = require('child_process');
const path = require('path');
const fs = require('fs');

let mainWindow = null;
let running = false;

const LOG_DIR = path.join(process.env.APPDATA || process.env.LOCALAPPDATA || process.cwd(),
  'TVGuardInstaller');
const LOG_FILE = path.join(LOG_DIR, 'installer.log');
try { fs.mkdirSync(LOG_DIR, { recursive: true }); } catch (_) {}
function fileLog(message) {
  try {
    fs.appendFileSync(LOG_FILE,
      `[${new Date().toISOString()}] ${String(message || '')}\n`, 'utf8');
  } catch (_) {}
}
function fatal(label, error) {
  const detail = error && error.stack ? error.stack : String(error || '');
  fileLog(`${label}: ${detail}`);
  try { dialog.showErrorBox('TVGuard 安装助手启动失败', `${label}\n\n${detail}\n\n日志：${LOG_FILE}`); } catch (_) {}
}
process.on('uncaughtException', (error) => { fatal('uncaughtException', error); });
process.on('unhandledRejection', (error) => { fatal('unhandledRejection', error); });
app.disableHardwareAcceleration();
app.commandLine.appendSwitch('enable-logging');
app.commandLine.appendSwitch('log-file', path.join(LOG_DIR, 'chrome.log'));
try {
  fileLog(`startup electron=${process.versions.electron} packaged=${app.isPackaged} resources=${process.resourcesPath}`);
  fileLog(`exec=${process.execPath}`);
} catch (error) {
  fileLog(`startup log error: ${error && error.stack ? error.stack : error}`);
}

function resourcesPath(...parts) {
  const base = app.isPackaged ? process.resourcesPath : __dirname;
  return path.join(base, ...parts);
}

function adbPath() {
  return path.join(resourcesPath('adb'), 'adb.exe');
}

function apkPath() {
  return resourcesPath('TVGuard-2.1.3.apk');
}

function log(line) {
  const text = String(line || '');
  fileLog(text);
  if (mainWindow && !mainWindow.isDestroyed()) {
    mainWindow.webContents.send('installer:log', text);
  }
}

function runAdb(args, timeoutMs = 60000) {
  return new Promise((resolve, reject) => {
    const adb = adbPath();
    if (!fs.existsSync(adb)) {
      reject(new Error('内置 adb.exe 不存在，安装包可能不完整'));
      return;
    }
    const child = spawn(adb, args, { windowsHide: true });
    let stdout = '';
    let stderr = '';
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error(`adb 命令超时：${args.join(' ')}`));
    }, timeoutMs);
    child.stdout.on('data', (data) => {
      const text = data.toString('utf8');
      stdout += text;
      text.split(/\r?\n/).filter(Boolean).forEach((line) => log(line));
    });
    child.stderr.on('data', (data) => {
      const text = data.toString('utf8');
      stderr += text;
      text.split(/\r?\n/).filter(Boolean).forEach((line) => log(line));
    });
    child.on('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      resolve({ code, stdout, stderr });
    });
  });
}

function validateTarget(ip, port) {
  const raw = String(ip || '').trim();
  if (!raw || /[\s;|&<>]/.test(raw)) {
    throw new Error('请输入正确的电视 IP 地址');
  }
  let host = raw;
  let portValue = Number(port) || 5555;
  const match = raw.match(/^([^:]+):(\d+)$/);
  if (match) {
    host = match[1];
    portValue = Number(match[2]);
  }
  if (!/^[A-Za-z0-9.-]+$/.test(host)) {
    throw new Error('IP 地址格式不正确');
  }
  if (!Number.isInteger(portValue) || portValue < 1 || portValue > 65535) {
    throw new Error('端口必须在 1–65535 之间');
  }
  return `${host}:${portValue}`;
}

async function waitForDevice(target, timeoutMs = 45000) {
  const deadline = Date.now() + timeoutMs;
  let unauthorizedLogged = false;
  while (Date.now() < deadline) {
    const result = await runAdb(['devices'], 15000);
    const lines = result.stdout.split(/\r?\n/);
    const deviceLine = lines.find((line) => line.startsWith(target + '\t'));
    if (deviceLine) {
      if (deviceLine.includes('\tdevice')) return true;
      if (deviceLine.includes('\tunauthorized') && !unauthorizedLogged) {
        unauthorizedLogged = true;
        log('');
        log('电视尚未授权调试。请看电视屏幕，用遥控器点击“允许/确定”。');
      }
    }
    await new Promise((resolve) => setTimeout(resolve, 1500));
  }
  throw new Error('等待电视授权超时。请确认电视已打开 ADB 调试，并允许调试授权。');
}

async function install(ip, port) {
  if (running) throw new Error('安装正在进行，请稍候');
  running = true;
  try {
    const target = validateTarget(ip, port);
    const apk = apkPath();
    if (!fs.existsSync(apk)) throw new Error('安装包内的 APK 不存在');
    log('');
    log(`目标电视：${target}`);
    log('正在启动内置 ADB…');
    await runAdb(['start-server'], 30000);

    log(`正在连接 ${target}…`);
    const connect = await runAdb(['connect', target], 30000);
    const connectText = `${connect.stdout}\n${connect.stderr}`;
    if (connect.code !== 0 || /failed to connect|cannot connect|拒绝|无法连接/i.test(connectText)) {
      throw new Error('连接失败。请确认电视已开启 ADB 调试，且电脑和电视在同一局域网。');
    }

    log('等待电视允许调试…');
    await waitForDevice(target);

    log('');
    log('电视已连接，开始安装 TVGuard…');
    const args = ['-s', target, 'install', '-r', '-g', apk];
    const installed = await runAdb(args, 180000);
    const installText = `${installed.stdout}\n${installed.stderr}`;
    if (installed.code !== 0 || /Failure|failed/i.test(installText)) {
      throw new Error('APK 安装失败，请查看上方日志');
    }

    log('');
    log('安装成功，正在授予基础权限…');
    const pkg = 'com.muyang.tvguard';
    const commands = [
      ['shell', 'appops', 'set', pkg, 'SYSTEM_ALERT_WINDOW', 'allow'],
      ['shell', 'pm', 'grant', pkg, 'android.permission.POST_NOTIFICATIONS'],
      ['shell', 'pm', 'grant', pkg, 'android.permission.CAMERA'],
      ['shell', 'pm', 'grant', pkg, 'android.permission.WRITE_SECURE_SETTINGS'],
      ['shell', 'appops', 'set', pkg, 'ACCESS_RESTRICTED_SETTINGS', 'allow'],
      ['shell', 'dumpsys', 'deviceidle', 'whitelist', `+${pkg}`],
      ['shell', 'am', 'set-standby-bucket', pkg, 'active'],
      ['shell', 'cmd', 'appops', 'set', pkg, 'START_FOREGROUND', 'allow'],
      ['shell', 'cmd', 'appops', 'set', pkg, 'RUN_IN_BACKGROUND', 'allow'],
      ['shell', 'cmd', 'notification', 'allow_listener', `${pkg}/${pkg}.revival.RevivalListener`],
      ['shell', 'am', 'start', '-n', `${pkg}/.MainActivity`]
    ];
    for (const command of commands) {
      const result = await runAdb(['-s', target].concat(command), 30000);
      if (result.code !== 0) {
        log(`  (可忽略) ${command.slice(1).join(' ')} 未成功`);
      }
    }

    log('');
    log('完成。请在电视上打开「护苗屏锁 / 电视守护」，设置密码并启用无障碍。');
    return { ok: true, target };
  } finally {
    running = false;
  }
}

function createWindow() {
  try {
  fileLog(`createWindow dirname=${__dirname}`);
  fileLog(`adb=${adbPath()} exists=${fs.existsSync(adbPath())}`);
  fileLog(`apk=${apkPath()} exists=${fs.existsSync(apkPath())}`);
  const icon = nativeImage.createFromPath(path.join(__dirname, 'assets', 'icon.png'));
  mainWindow = new BrowserWindow({
    width: 980,
    height: 820,
    minWidth: 860,
    minHeight: 700,
    backgroundColor: '#07111f',
    icon: icon.isEmpty() ? undefined : icon,
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false
    }
  });
  mainWindow.webContents.on('did-fail-load', (_event, code, description, url) => {
    fatal('did-fail-load', `${code} ${description} ${url}`);
  });
  mainWindow.webContents.on('preload-error', (_event, preloadPath, error) => {
    fatal('preload-error', `${preloadPath} ${error && error.stack ? error.stack : error}`);
  });
  mainWindow.webContents.on('render-process-gone', (_event, details) => {
    fatal('render-process-gone', JSON.stringify(details));
  });
  mainWindow.loadFile(path.join(__dirname, 'index.html'))
    .catch((error) => fatal('loadFile', error));
  mainWindow.on('closed', () => { mainWindow = null; });
  } catch (error) {
    fatal('createWindow', error);
  }
}

app.whenReady().then(() => {
  fileLog(`ready version=${app.getVersion()} resources=${process.resourcesPath}`);
  ipcMain.handle('installer:start', async (_event, payload) => {
    try {
      return await install(payload && payload.ip, payload && payload.port);
    } catch (error) {
      log('');
      log(`错误：${error.message || error}`);
      return { ok: false, error: error.message || String(error) };
    }
  });
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  app.quit();
});
