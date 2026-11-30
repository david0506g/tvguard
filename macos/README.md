# TVGuard macOS 安装助手

面向 Mac 的原生安装助手：内置 adb 和电视端 APK，输入电视 IP 即可连接、安装并完成基础授权。不需要安装 Android SDK、adb 或 Node。

- 支持 macOS 12 及以上，Universal（Apple Silicon / Intel）
- 与 Windows 安装助手功能对齐：ADB 连接、安装 APK、授予系统权限、开启通知监听/无障碍、启动电视端
- 约 20MB，未做 Apple 公证（首次打开需右键 → 打开）

## 使用

1. 电视和 Mac 连同一个 Wi-Fi/局域网；
2. 电视：设置 → 关于 → 产品型号，连续点击 7 次进入开发者模式；
3. 电视：开发者选项 → ADB 网络调试，打开；
4. 解压 zip，双击 `TVGuardInstaller.app`；
5. 输入电视 IP（端口默认 5555），点「连接并安装」；
6. 电视弹出调试授权时，用遥控器点「允许」；
7. 安装完成后在电视上设置密码、检查无障碍。

如果 macOS 提示「无法打开，因为无法验证开发者」，在 Finder 里右键 App → 打开；或执行：

```bash
xattr -dr com.apple.quarantine /Applications/TVGuardInstaller.app
```

## 说明

- 通过 IP 网络 ADB，不需要 USB 线或驱动；
- 只接受 IP/端口，不执行任意 ADB 命令；
- 未签名/未公证，Gatekeeper 可能提示；
- 不支持 Android 无线调试配对码；小米电视通常直接开 5555 端口；
- 没有电视或未开 ADB 时会提示连接失败。

## 构建

需要 Xcode Command Line Tools（`swiftc`、`lipo`、`iconutil`、`codesign`）。

```bash
cd macos
./build-macos.sh ../android/dist/TVGuard-2.1.3.apk
```

输出：

```text
macos/build/TVGuardInstaller.app
macos/TVGuard-Installer-macOS.zip
```

脚本会：
1. 分别编译 arm64 / x86_64 并 `lipo` 成 universal；
2. 生成 `AppIcon.icns`（取自 `android/design/icon`）；
3. 打入 `android/tools/sdk/platform-tools/adb` 和 APK；
4. ad-hoc 签名 + `--self-test` 自检；
5. 用 `ditto` 打成 zip。

`--self-test` 可以在不打开界面的情况下检查内置 adb 和 APK：

```bash
macos/build/TVGuardInstaller.app/Contents/MacOS/TVGuardInstaller --self-test
```
