# 护苗屏锁 TVGuard 2.1.17

面向小米电视（HyperOS 3 / 4）的开机锁与家庭策略。**只有一个 APK**：本地功能离线可用；远程授权是可选模块，绑定微信小程序后才启用。

- 包名：`com.muyang.tvguard`
- 版本：`2.1.17 (31)`
- 最低系统：Android 7.0（API 24）
- 目标系统：Android 15（API 35）
- APK：`android/dist/TVGuard-2.1.17.apk`
- APK SHA-256：`c1eae50a60077edb3d9e39f90b61b86618259bf7287d4fde2bdd3a95b616b505`
- 下载：[GitHub Releases](https://github.com/david0506g/tvguard/releases/tag/v2.1.17) · [Gitee Releases](https://gitee.com/david0506/tvguard/releases/tag/v2.1.17)
- 签名：`android/release/tvguard-release.jks`，本地自签名证书 `CN=TVGuard`；证书 SHA-256 `6f1ec914ec1f34734453c052991403bc976789f63942d6aa9f2ffe8c61b2300c`。

> **本仓库只提交占位符，不包含可用的远程域名、密钥或签名材料。** 直接 clone 后必须先完成下面的「首次配置（必须）」；未配置时不会向作者的服务发请求。

## 运行截图

### 电视端

![电视端管理员验证](docs/screenshots/tv-admin-verification.png)

![电视端设置页](docs/screenshots/tv-settings.png)

运行环境：小米电视 MiTV-MFTR0（Android 14 / HyperOS），1920×1080。截图通过 ADB 直接获取。

### 小程序端

![小程序首页](docs/screenshots/miniprogram-home.jpg)

## 首次配置（必须）

1. **Android 远程地址**
   ```bash
   cp android/local.properties.example android/local.properties
   # 填 remote.api_base / remote.ws_url；留空则只构建本地版，远程功能关闭
   ```
2. **小程序 API 地址**
   ```bash
   cp miniprogram/config.example.js miniprogram/config.js
   # 编辑 config.js，填 apiBase，例如 https://api.example.com
   ```
   `config.js` 已被 git 忽略，不会上传；小程序使用 wx.request 直连 API。
   需要在微信后台把该域名加入 request 合法域名。
3. **云服务器**
   ```bash
   cp cloud/.env.example cloud/.env
   # 填 SQLITE_URL / WX_APPID / WX_SECRET / PUBLIC_WSS_URL
   ```
   生产部署使用宿主机 Caddy + Docker + SQLite volume，见 [docs/DEPLOY.md](docs/DEPLOY.md)。
4. **macOS 签名/公证**
   ```bash
   cp macos/local.env.example macos/local.env
   # 填 SIGN_IDENTITY / NOTARY_PROFILE；app-specific password 只放钥匙串
   ```
5. **签名**
   官方发布签名不在仓库中。Fork 请生成自己的 keystore，不能用来覆盖升级官方 APK。

**官方 Release 里的 APK/Windows/macOS 助手内置官方服务地址，只适合官方服务；自建请用上面的本地配置重新构建。**

## 目录结构

```text
android/      Android 源码、构建工具、签名、APK 发布物
miniprogram/  微信小程序
windows/      Windows 原生安装器
macos/        macOS 原生安装器
cloud/        Node 服务、Docker、SQLite/MySQL 兼容层
docs/         架构、测试、推广文档
```

## 功能

### 本地（默认，断网可用）

- 6 位本地密码、PBKDF2 加盐哈希、输错递增延迟；
- 本地人脸录入/识别，Keystore AES-GCM 加密模板；
- 3 秒录入倒计时、镜像预览、摄像头在线默认人脸焦点；
- 多组允许时段、跨午夜；
- 允许时段结束自动拉起锁屏：
  - 前台服务 5 秒轮询；
  - AlarmManager 时段结束闹钟兜底，切 HDMI/信号源后仍可触发；
  - 手动密码/人脸解锁也会按统一截止时间重新上锁：时段内到当前时段结束，时段外到下一个允许时段结束；没有未来时段则保持解锁到息屏/开机；
- 开机/唤醒/息屏重锁，通知监听快速复活，无障碍自动恢复；
- 防逃逸看护、悬浮窗、电池白名单。

### 远程授权（可选，绑定后启用）

- 电视生成一次性 6 位绑定码，并显示二维码；
- 家长打开微信小程序，点「扫码绑定」扫描电视二维码，或手动输入 6 位码；
- 小程序下发临时授权，电视通过 WSS 接收；
- 电视验签、校验设备 ID、自动解锁；
- 到期后自动重新上锁；
- 家长可临时停用电视，停用期间禁止允许时段/远程授权自动解锁；
- 家长可在小程序里解除电视绑定；电视卸载重装后直接点「生成绑定码」会自动解除旧绑定，也可以先在小程序解除；
- 小程序可以转发给其他家长；对方打开后登录自己的微信，只会看到自己绑定的电视；
- 局域网静默截屏：小程序电视卡片点「电视截屏」，通过电视端本地 WebSocket（8765）直连取图，图片不经过云端；按钮会先检查手机是否在 Wi-Fi、电视局域网地址是否上报、8765 是否 TCP 可达，不满足时置灰并显示原因；截图后可通过微信图片分享菜单发送给朋友或分享到朋友圈；要求手机和电视同一局域网、电视 Android 11+ 且无障碍服务已启用；DRM/受保护视频会黑屏；杜比 Vision/HDR 画面由电视系统做 SDR 转换，颜色可能与实际电视画面不同；
- 电视上报今日亮屏、可观看和本次开机时长；
- 家长可在小程序读取、添加、修改、删除允许时段，签名同步到电视；电视首次连接时会把现有本地时段上报一次；之后手机和电视都能修改，最后一次保存生效；
- 当前不收费；小程序暂不展示广告位，APK 内不做支付；
- 未绑定时不发起任何远程业务请求，不影响本地功能。

## 安装

```bash
adb connect 电视IP:5555
adb install -r android/dist/TVGuard-2.1.16.apk
```

或使用图形安装助手（内置 adb，在线下载最新 APK，输入电视 IP 即可）：

- Windows：`windows/TVGuard-Installer-Windows-x64.zip`
- macOS：`macos/TVGuard-Installer-macOS.dmg`（已公证）

或使用 `install.sh`。HyperOS 真机需要：

- 自启动/后台运行/悬浮窗；
- 无障碍；
- 通知使用权；
- 电池不限制；
- `WRITE_SECURE_SETTINGS`（快速复活用，ADB 授予）。

## 远程授权配置

### APK 端

远程地址不写在源码里。复制模板并在本机填写：

```bash
cp android/local.properties.example android/local.properties
```

```properties
remote.api_base=https://api.example.com
remote.ws_url=wss://api.example.com/ws
```

`android/local.properties` 已被 git 忽略。`android/build.sh` 会据此生成
`android/app/src/main/assets/remote_config.properties`（同样忽略），再打进 APK。
**示例里的地址是空值；不配置时 APK 只启用本地功能，不会连接任何默认域名。**
优先级：

1. `android/local.properties`
2. 已存在的 `android/app/src/main/assets/remote_config.properties`
3. `remote_config.properties.example`（空占位，远程功能关闭）

**电视网络必须能解析并访问这个 HTTPS/WSS 域名。** 换域名后重新执行 `./build.sh`。

### 绑定流程

1. 电视「设置 → 远程授权 → 生成绑定码」，会显示二维码和 6 位码；
2. 小程序「护苗屏锁」点「扫码绑定」扫描电视二维码，或输入 6 位码；
3. 电视自动轮询到已绑定，建立 WSS；
4. 小程序选择电视，点「下发授权」，选择 30 分钟、1/2/4/8 小时或自定义分钟数；
5. 电视解锁；到期自动重新上锁。

不需要手动输入设备 ID、Token 或 HMAC 密钥。

### 云端

代码在：

```text
cloud/                 Node.js 服务（Docker + SQLite）
miniprogram/           微信小程序
```

云端 API：

- `POST /api/device/register`
- `GET /api/device/status`
- `POST /api/auth/login`
- `POST /api/bind`
- `GET /api/devices`
- `POST /api/devices/{id}/grant`
- `WSS /ws`

小程序使用 `wx.login` + `wx.request` 直连 `https://api.example.com`；服务端用 `WX_APPID`/`WX_SECRET` 换取 openid。需要在微信后台把该域名加入 request 合法域名。

赞赏使用微信官方 `<reward />` 组件，仅个人小程序可开通；需要先在「开发者助手」开通并绑定贴图号/公众号，不要放个人收款码。

### 远程安全边界

- 设备令牌和每设备签名密钥存 Android Keystore；
- 授权用 HMAC-SHA256 签名，电视验证设备 ID 和时间窗；
- 绑定码一次性、10 分钟有效；
- 远程服务是公网 HTTPS/WSS，`/api/auth/login` 支持 `wx.login` code 换取 openid；请保持 WX_SECRET 仅存服务端，并配置 request 合法域名；
- 远程断线、云服务不可用不影响本地锁屏；
- 平台不收费；小程序当前不展示广告位；
- `REQUIRE_ENTITLEMENT=0`，旧权益字段保留但当前不启用；
- 临时停用采用“软停用”：禁止自动解锁，但本地密码/人脸仍可作为家长手动覆盖；
- 使用统计只上报时长，不采集画面、应用名或观看内容；
- 统计依赖守护服务存活，系统强杀期间可能少量漏计，云端数据最多滞后约 5 分钟。

## 权限与隐私

- 本地版不把密码、人脸、模板上传；
- 远程绑定后仅上传设备 ID、设备名称、绑定关系、授权记录；
- 不采集观看内容、不读取通知内容；
- `allowBackup=false`；
- 清除本地数据：

```bash
adb shell pm clear com.muyang.tvguard
```

会清除密码、时段、人脸和远程绑定状态；云端设备记录需在小程序/云端另行解绑。

## 本地配置（密钥不进入 git）

公开配置直接提交占位符；真实密钥只放本地：

| 文件 | 用途 | 模板 |
| --- | --- | --- |
| `android/local.properties` | APK 远程服务地址 | `android/local.properties.example` |
| `miniprogram/config.js` | 小程序 API 地址 | `miniprogram/config.example.js` |
| `cloud/.env` | 本地云端环境变量 | `cloud/.env.example` |
| `macos/local.env` | macOS 签名/公证 | `macos/local.env.example` |
| `android/release/` | 发布签名 keystore 与密码 | 自行保管，整个目录忽略 |

```bash
cp android/local.properties.example android/local.properties
cp miniprogram/config.example.js miniprogram/config.js
cp macos/local.env.example macos/local.env
```

真实 `WX_SECRET`、keystore 密码不要写进仓库；服务端使用环境变量，生产数据在 SQLite volume。

敏感配置可用独立的 macOS 原生工具管理：

[private-config-tool](https://gitee.com/david0506/private-config-tool)

支持导出未加密 ZIP 配置包、导入前预览/勾选/编辑、证书按需安装。

## 云服务器部署

见 [docs/DEPLOY.md](docs/DEPLOY.md)。

## 从源码构建

源码、构建脚本、签名和构建工具在工作区 `android/`。构建时指向本机已有的工具目录和签名文件：

```bash
cd android
cp local.properties.example local.properties   # fill remote endpoints
TVGUARD_TOOLS=/path/to/TVlock/android \
TVGUARD_KEYSTORE=/path/to/TVlock/android/release/tvguard-release.jks \
TVGUARD_KEYSTORE_PASSWORD_FILE=/path/to/TVlock/android/release/keystore-password.txt \
./build.sh
```

`TVGUARD_TOOLS` 目录下必须包含 `tools/`；`TVGUARD_KEYSTORE` 必须沿用已有发布签名，否则无法覆盖升级。

手动构建：AAPT2 + javac + d8 + zipalign + apksigner。依赖：

- LiteRT 2.3.2（本地人脸）；
- Java-WebSocket 1.5.7、SLF4J 1.7.36（仅远程 WSS）。

输出：

```text
android/dist/TVGuard-2.1.16.apk
```

## 已验证

- 本地密码、时段、人脸、快速复活；
- 允许时段结束自动锁屏（Handler + AlarmManager）；
- 真实服务 `https://api.example.com`：电视生成绑定码 → 云端绑定 → WSS → 1 分钟授权 → 自动解锁；
- 授权到期：`last_lock_reason=家长临时授权到期`、`locked=true`；设置页在前台时按设计不强行覆盖；
- 模拟云服务也完整跑通过一次；
- macOS 安装助手：Universal 构建、Developer ID 签名、Apple 公证并 staple，内置 adb 自检通过（`--self-test`）。

**仍需真机验证**：

- 真实小米电视 + `api.example.com` HTTPS/WSS；
- HyperOS 信号源切换、待机强杀；
- 真实 USB 摄像头和活体光照；
- macOS 安装助手 + 真实电视的完整安装流程；
- 小程序转发分享后的新用户路径，以及分享卡片展示。

详细测试见 [docs/TEST-REPORT.md](docs/TEST-REPORT.md)。

## 重要限制

- 普通 App 无法阻止恢复出厂、系统 force-stop、电视输入源硬件切换；
- HDMI 信号源上的锁屏依赖 Android Activity 抢占；如果固件不允许，可能需要系统级权限；
- 人脸不是强活体检测，密码始终是兜底；
- 云端域名必须自行保证 HTTPS/WSS、备案和可用性；
- 远程授权是可选功能，不购买/不绑定不影响本地使用。

## 安装助手（Windows / macOS）

两套原生安装助手（v1.1），内置 adb，在线下载最新 APK，输入电视 IP 即可连接、安装和授权；不需要安装 Android SDK 或命令行。

- 安装时自动检查 Gitee 最新 Release，下载最新 APK 并校验 SHA-256；网络失败时会提示需要联网，不再内置 APK；
- 也可以“选择本地 APK”直接安装；
- 安装前可勾选额外权限：通知、相机、电池/后台、悬浮窗、WRITE_SECURE_SETTINGS、通知监听、无障碍。

### Windows

原生 Win32 安装工具，不再使用 300MB Electron 运行时：

- 源码：`windows/native/main.c`
- 便携包：`windows/TVGuard-Installer-Windows-x64.zip`
- 解压后根目录只有 `TVGuardInstaller.exe`，其余在 `runtime\`、`docs\`
- 约 23MB；输入电视 IP 自动连接、安装和授权
- 需要 Windows 10 x64 或更高；未签名，SmartScreen 可能提示

### macOS

- 源码：`macos/TVGuardInstaller/`
- 安装包：`macos/TVGuard-Installer-macOS.dmg`（Developer ID 签名、Apple 公证并 staple）
- 便携包：`macos/TVGuard-Installer-macOS.zip`
- Universal 二进制（Apple Silicon / Intel），支持 macOS 12 及以上
- 内置 adb，在线下载最新 APK，输入电视 IP 自动连接、安装和授权
- 重新构建：`cd macos && ./build-macos.sh`
- 公证构建：`NOTARY_PROFILE=your-notary-profile ./build-macos.sh`


## 许可证

本项目使用 [MIT License](LICENSE)。第三方组件、模型和运行时的许可见
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
