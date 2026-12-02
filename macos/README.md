# TVGuard macOS 安装助手

面向 Mac 的原生安装助手：内置 adb 和电视端 APK，输入电视 IP 即可连接、安装并完成基础授权。不需要安装 Android SDK、adb 或 Node。

- 支持 macOS 12 及以上，Universal（Apple Silicon / Intel）
- Developer ID Application 签名、Apple 公证并 staple，双击直接打开
- 与 Windows 安装助手功能对齐：ADB 连接、安装 APK、授予系统权限、开启通知监听/无障碍、启动电视端
- DMG 约 17MB

## 使用

1. 电视和 Mac 连同一个 Wi-Fi/局域网；
2. 电视：设置 → 关于 → 产品型号，连续点击 7 次进入开发者模式；
3. 电视：开发者选项 → ADB 网络调试，打开；
4. 双击 `TVGuard-Installer-macOS.dmg`，把 `TVGuardInstaller.app` 拖到 Applications；
5. 打开 App，输入电视 IP（端口默认 5555），点「连接并安装」；
6. 电视弹出调试授权时，用遥控器点「允许」；
7. 安装完成后在电视上设置密码、检查无障碍。

本地 ad-hoc 构建如果被 Gatekeeper 拦截，可在 Finder 里右键 App → 打开。

## 说明

- 通过 IP 网络 ADB，不需要 USB 线或驱动；
- 只接受 IP/端口，不执行任意 ADB 命令；
- 发行版已签名并公证；本地 ad-hoc 构建仍会触发 Gatekeeper 提示；
- 不支持 Android 无线调试配对码；小米电视通常直接开 5555 端口；
- 没有电视或未开 ADB 时会提示连接失败。

## 功能

- 每次安装自动请求 Gitee 最新 Release，发现新版本时下载并校验 SHA-256；
- 网络失败或已是最新时使用内置 APK；
- 可点“选择本地 APK”直接安装本地文件；
- 安装前可勾选通知、相机、电池/后台、悬浮窗、WRITE_SECURE_SETTINGS、通知监听、无障碍等额外权限；
- 不勾选则只安装 APK 并启动。

## 构建

需要 Xcode Command Line Tools（`swiftc`、`lipo`、`iconutil`、`codesign`）和 Developer ID Application 证书。

```bash
cd macos
./build-macos.sh ../android/dist/TVGuard-2.1.4.apk
```

输出：

```text
macos/build/TVGuardInstaller.app
macos/TVGuard-Installer-macOS.dmg
macos/TVGuard-Installer-macOS.zip
```

脚本会：

1. 分别编译 arm64 / x86_64 并 `lipo` 成 universal；
2. 生成 `AppIcon.icns`（取自 `android/design/icon`）；
3. 打入 `android/tools/sdk/platform-tools/adb` 和 APK；
4. 用 Developer ID Application 签名（hardened runtime + secure timestamp），找不到证书时退回 ad-hoc；
5. 运行 `--self-test`；
6. 生成 DMG（含 Applications 快捷方式）并签名；
7. 设置 `NOTARY_PROFILE` 时，提交 Apple 公证并 staple App 与 DMG。

### 公证

首次使用先在钥匙串保存凭据（Apple ID、app-specific password、team id）：

```bash
xcrun notarytool store-credentials "your-notary-profile" \
  --apple-id "<apple-id>" --team-id "<team-id>"
```

然后复制本地配置并填写：

```bash
cp local.env.example local.env
# 编辑 local.env，设置 SIGN_IDENTITY / NOTARY_PROFILE
./build-macos.sh
```

校验：

```bash
spctl --assess --type execute --verbose=4 build/TVGuardInstaller.app
spctl --assess --type open --context context:primary-signature --verbose=4 TVGuard-Installer-macOS.dmg
xcrun stapler validate TVGuard-Installer-macOS.dmg
```

> 如需 `.pkg` 安装器，还需要 Developer ID Installer 证书；当前发行方式为 DMG。

`--self-test` 可以在不打开界面的情况下检查内置 adb 和 APK：

```bash
macos/build/TVGuardInstaller.app/Contents/MacOS/TVGuardInstaller --self-test
```
