# TVGuard Android 手机安装助手

Android 8.0+ 手机用的电视端安装助手，通过 Wi-Fi 直接连接电视的 ADB 端口，不依赖电脑、adb server 或 root。

## 功能

- 输入电视 IP / 端口，连接 `5555`
- 首次连接时在电视上允许 ADB 调试
- 在线检查 Gitee 最新 TVGuard 版本
- 下载 APK 显示百分比，并校验 SHA-256
- 安装时使用覆盖安装 `-r -g`
- 尝试授予相机、通知、悬浮窗、WRITE_SECURE_SETTINGS、通知监听、无障碍等权限
- 启动电视端护苗屏锁

当前 MVP 不做：本地 APK 选择、多电视管理、屏幕镜像、逐项权限勾选。

## 使用

1. 手机上安装 `TVGuard-Android-Installer-1.3.apk`
2. 手机和电视连接同一个 Wi-Fi
3. 电视开启开发者选项 → ADB 网络调试（端口 5555）
4. 打开安装助手，输入电视 IP，端口默认 5555
5. 点「连接并安装」
6. 电视弹窗出现时，用遥控器允许调试
7. 等待下载、安装和权限授予完成

端口留空时默认使用 5555。

## 构建

依赖 JDK/Android SDK 和 `libs/` 中的 dadb、okio、Kotlin stdlib。

```bash
./build-phone.sh
```

签名复用 TVGuard 发布证书，证书/密码文件路径和电视 APK 构建相同，可通过环境变量覆盖。

## 限制

- 电视必须允许第三方应用网络 ADB；部分电视固件不开放 5555
- `pm grant` / `settings put secure` 等命令是否有效取决于电视系统
- 未做真机测试前，不要直接作为唯一安装方式
- 目前只支持在线下载，失败时可先在手机浏览器下载 APK，后续再加入本地 APK 选择
