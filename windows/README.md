# TVGuard Windows 安装助手 v2.0（原生 Win32）

Windows x64 原生程序，不再使用 Electron，因此不需要 300MB 运行时。

## 目录

```text
TVGuardInstaller.exe      根目录唯一 exe，原生 Win32 程序
runtime\adb\              adb.exe + Windows DLL
runtime\adb\               adb.exe + Windows DLL（不内置 APK）
docs\README.txt           本说明
```

解压后直接双击 `TVGuardInstaller.exe`。窗口按 880×680 紧凑布局并带 TVGuard 图标。安装时在线下载 Gitee 最新 APK，不内置 APK，状态栏和日志显示下载百分比；下载主路径直接使用 WinINet 系统代理。

## 使用

1. 电视和电脑连接同一个 Wi-Fi/局域网；
2. 电视：设置 → 关于 → 产品型号，连续点击 7 次；
3. 电视：开发者选项 → ADB 调试/网络调试，打开；
4. 双击 `TVGuardInstaller.exe`；
5. 输入电视 IP，端口默认 5555；
6. 点「连接并安装」；
7. 电视弹出调试授权时，用遥控器允许；
8. 程序安装 APK，执行所选权限（通知、相机、电池、悬浮窗、WRITE_SECURE_SETTINGS、通知监听、无障碍），并启动电视端；
   - 默认每次安装会请求 Gitee 最新 Release，按版本号选择最新版，下载时显示百分比，完成后校验 SHA-256；
   - 不内置 APK，网络不可用时无法在线安装；也可以点“选择本地 APK”直接安装本地文件；
9. 最后在电视上设置密码、启用无障碍。

## 图标资源

`native/app.ico` 和 `native/app.rc` 是窗口图标/标题 logo 资源。

## 重新编译 exe

`build-native.sh` 只负责打包，exe 需要单独用 Zig 0.14.1 交叉编译：

```bash
ZIG=/path/to/zig-0.14.1/zig
ZIG_GLOBAL_CACHE_DIR=/tmp/zig-cache ZIG_LOCAL_CACHE_DIR=/tmp/zig-cache-local \
  "$ZIG" cc -target x86_64-windows-gnu -O2 -Wl,--subsystem,windows \
  -o native/TVGuardInstaller.exe native/main.c \
  -luser32 -lgdi32 -lcomctl32
```

然后回到 `windows/` 执行 `./build-native.sh`。

## 说明

- 原生 Win32，不需要 Electron、Node、Android SDK 或额外 ADB。
- 安装时设置 `ADB_MDNS=0`，避免部分 Windows adb 的 mDNS 异常。
- 用 IP 网络 ADB；不需要 USB 驱动。
- 只接受 IP/端口，不接受任意 ADB 命令。
- 未做代码签名，Windows SmartScreen 可能提示。
- 不支持 Android 无线调试配对码；小米电视通常直接开 5555 端口。
- 如果电视没有打开 ADB 调试，程序会显示连接失败。
- 源码：`native/main.c`；构建：`build-native.sh`。
