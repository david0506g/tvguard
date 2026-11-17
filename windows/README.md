# TVGuard Windows 安装助手

Windows x64 便携版，内置：

- `adb.exe` / ADB Windows DLL；
- `TVGuard-2.1.3.apk`；
- Electron 运行时。

用户无需安装 Node、Android SDK 或 ADB。

## 目录

```text
TVGuardInstaller.exe      根目录唯一 exe，原生启动器
runtime\                  Electron 运行时、ADB、APK
docs\                     说明和调试脚本
```

启动器会自动带 `--no-sandbox`，并设置 Runtime 工作目录。

## 使用

1. 解压 `TVGuard-Installer-Windows-x64.zip`；
2. 电视和电脑连接同一局域网；
3. 电视进入开发者模式，打开 ADB 调试；
4. 双击根目录的 `TVGuardInstaller.exe`；
5. 输入电视 IP，默认端口 5555；
6. 点「连接并安装」；
7. 电视弹出调试授权时用遥控器允许；
8. 程序安装 APK，并执行基础权限、通知监听、前台服务等授权；
9. 最后在电视上设置密码、启用无障碍。

## 注意

- 这是未签名的个人工具，Windows SmartScreen 可能提示。选择「更多信息 → 仍要运行」。
- 首次 `adb connect` 后，电视必须确认 RSA 调试授权；否则会停在“等待电视允许调试”。
- 电视的 ADB 调试端口默认 5555；小米电视如果关闭了网络调试，需要先打开。
- 程序只接受 IP/端口，不接受任意 ADB 命令。
- 根目录只有 `TVGuardInstaller.exe`；Electron 运行时在 `runtime\`，说明和诊断脚本在 `docs\`。
- 启动器会自动带 `--no-sandbox`，这是该 Windows 11 环境能启动 Electron 的必要参数。
- 不需要管理员权限，但 Windows 防火墙需要允许 ADB 的本地连接。
- Electron 34 需要 Windows 10 或更高版本。

## 构建

需要 macOS/Linux 上的 `curl`、`unzip`、`zip` 和 Node（仅用于语法检查，不参与最终运行）。

```bash
cd windows
./build-windows.sh /path/to/TVGuard-2.1.3.apk
```

产物：

```text
windows/TVGuard-Installer-Windows-x64/
  TVGuardInstaller.exe
  runtime/
  docs/
windows/TVGuard-Installer-Windows-x64.zip
```

## 第三方

- Android SDK Platform-Tools（ADB）：Apache License 2.0；
- Electron：MIT License；
- TVGuard APK：本仓库构建产物。

## 闪退排查

1. 确认是解压后从文件夹里运行 `TVGuardInstaller.exe`，不要只把 exe 单独复制出来；`resources` 目录必须在同一层。
2. 右键 zip → 属性 → 勾选「解除锁定」后再解压；
3. 运行同目录的 `TVGuardInstaller-debug.bat`；
4. 把以下文件发回：
   - `%APPDATA%\TVGuardInstaller\installer.log`
   - `%APPDATA%\TVGuardInstaller\chrome.log`
5. 如果 debug 窗口也一闪而过，检查 Windows 事件查看器 → Windows 日志 → 应用程序，找 `TVGuardInstaller.exe` 的错误模块。

调试启动器会额外加 `--no-sandbox --enable-logging`，只用于定位；正式启动器同样会带 `--no-sandbox`。
