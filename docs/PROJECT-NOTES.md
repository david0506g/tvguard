# 项目决策与待办（会话摘要）

> 来源：2026-11-10 ～ 2026-11-30 的 84 轮开发会话（`dsh-session-...f35c6230.zip`）。
> 用途：记录代码和文档里不明显的决策、原始需求和尚未完成的事项。实现细节以 `README.md`、`docs/ARCHITECTURE.md` 为准。

## 1. 产品定位

- 对外名称：**护苗屏锁**；项目/仓库名：**tvguard**；包名：`com.muyang.tvguard`。
- 面向小米电视（HyperOS 3 / 4）的「时间管家」：到点自动锁、家长可临时允许/禁止、重启/断网/切信号源后仍能恢复。
- 卖点是「约定」而不是「监控」：不采集画面、应用名、观看内容。
- 目前免费；小程序暂不展示广告位，**APK 内不做支付**，`REQUIRE_ENTITLEMENT=0`。

## 2. 关键决策

| 日期 | 决策 |
| --- | --- |
| 11-13 | 本地版和远程版**合并成一个 APK**，只安装一次；远程未绑定时保持休眠。 |
| 11-13 | 小米没有可用的第三方远程接口，远程走**微信小程序 + 微信云托管 + MySQL + WSS**。 |
| 11-13 | 远程授权用每设备 secret 做 HMAC-SHA256 签名，电视验签 + 校验设备 ID + 时间窗。 |
| 11-14 | 小程序用 `wx.cloud.callContainer`，后端优先信任 `X-WX-OPENID`，不依赖容器访问 `api.weixin.qq.com`。 |
| 11-14 | 允许时段由电视和手机**双向编辑，最后保存者生效**；电视首次上线用 `/api/device/windows/init` 初始化云端。 |
| 11-14 | 小程序不接受支付文案。 |
| 11-17 | Windows 安装器从 Electron 改为**原生 Win32**（约 190KB exe + 内置 adb/APK），不再带 300MB 运行时。 |
| 11-17 | 放弃「小程序内直接 ADB 安装 APK」和「网页安装」两条路线，保留 Windows/macOS 桌面安装器 + 小程序远程管理。 |
| 11-30 | 工作区统一为 `android/`、`miniprogram/`、`windows/`、`cloud/`、`docs/` 五部分；工具链放 `android/tools/`。 |
| 11-30 | Gitee 仓库同步为新的 `android/` 结构（不再保留 `apk/` 旧布局）。 |
| 11-30 | 新增 macOS 安装助手（SwiftUI，内置 adb + APK，Universal），Developer ID 签名 + Apple 公证，与 Windows 版功能对齐。 |
| 12-01 | 小程序移除底部广告占位，增加转发分享；转发的是小程序，对方只看到自己绑定的电视。 |
| 12-01 | 不启用 lazyCodeLoading：本项目仅两个页面、无自定义组件，性能收益可忽略；实测开启后页面白屏，保持关闭。 |

### 工作规则

- **每次 commit 后立即 push**，方便其他电脑同步最新代码。
- 发布签名 `android/release/tvguard-release.jks` 和密码文件只留在本机，**绝不入库**；README 里的升级说明必须保持同一签名。
- 不提交 `android/tools/`、`android/dist/`、构建缓存和调试符号。

## 3. 版本脉络

| 版本 | 内容 |
| --- | --- |
| 1.0.0 | 开机锁、密码、允许时段、蒙版与遥控器按键拦截 |
| 1.1.0 | 本地人脸录入/识别（LiteRT MobileFaceNet，模板 Keystore 加密） |
| 1.2.0 | HyperOS 强杀后的通知监听复活 + 无障碍自动恢复 |
| 1.2.1–1.2.4 | 镜像预览、待机证据、摄像头在线检测、3 秒录入倒计时 |
| 1.3.0 | WSS 临时授权原型 |
| 1.4.0-local / 1.4.1-local | 纯本地版 + 允许时段结束 AlarmManager 兜底 |
| 2.0.0–2.0.2 | 统一 APK + 小程序绑定/授权；二维码绑定；修正 `tv.example.com` 域名 |
| 2.1.0 | 使用时长统计、临时停用 |
| 2.1.1–2.1.2 | 小程序布局/交互修复、允许时段双向编辑 |
| 2.1.3 | 当前版本：Telemetry、pause、双向时段、Windows 安装器 |
| 2.1.4 | 应用包名 `com.muyang.tvguard`、新 Android 证书 `CN=TVGuard`、MIT License；2.1.3 旧包下架。 |

## 4. 当前状态（2026-11-30）

- 云端：`https://tv.example.com` 在线（冷启动约 24 秒）；Gitee `master` 自动部署 `cloud/`。
- 小程序：功能完整，但**尚未发布**；个人主体缺少「设备管理」类目，需要个体工商户/企业主体。
- 安装路径：Windows / macOS 安装助手 → ADB 安装/授权 → 小程序扫码绑定。
- 已验证：本地密码/人脸/时段/快速复活、真实云端绑定/WSS/授权/到期锁、暂停期间禁止自动解锁、用量上报、信号源上锁屏、Windows 安装包重打包、macOS 安装助手构建/Developer ID 签名/公证/自检。
- 仍需真机复测：真实小米电视 + 公网 WSS 全流程、HyperOS 待机强杀、真实 USB 摄像头光照、小程序转发分享。

## 5. 待办 / 下一步

1. **下载落地页**：`tv.example.com` 根路径目前只返回健康 JSON，需要一页式下载/安装说明、SHA-256、FAQ。
2. **安装器降低门槛**：Windows / macOS 安装助手局域网自动发现电视 IP（目前手输）。
3. ✅ **macOS 安装助手**：已完成（`macos/`，Universal，内置 adb + APK，Developer ID 签名 + Apple 公证并 staple；待真实电视实测）。
4. **品牌统一**：APK 内标签仍是「电视守护」，小程序已是「护苗屏锁」，逐步统一。
5. **安装视频**：60 秒「电视开 ADB → 电脑安装 → 小程序绑定」。
6. **小程序上线**：主体/类目、域名、转发分享。
7. **域名**：候选 `youngtvguard.com/.cn` 等，尚未注册；换域名需改 `android/local.properties` 并重新构建 APK。

## 6. 构建速查

### APK

```bash
cd android
./build.sh            # TVGUARD_TOOLS 可省略，自动查找 android/tools 或上级 tools
```

签名证书 SHA-256：`6f1ec914ec1f34734453c052991403bc976789f63942d6aa9f2ffe8c61b2300c`

### Windows 安装器

exe 用 Zig 0.14.1 交叉编译：

```bash
ZIG=/path/to/zig-0.14.1/zig
ZIG_GLOBAL_CACHE_DIR=/tmp/zig-cache ZIG_LOCAL_CACHE_DIR=/tmp/zig-cache-local \
  "$ZIG" cc -target x86_64-windows-gnu -O2 -Wl,--subsystem,windows \
  -o windows/native/TVGuardInstaller.exe windows/native/main.c \
  -luser32 -lgdi32 -lcomctl32

cd windows && ./build-native.sh
```

### macOS 安装助手

```bash
cd macos
NOTARY_PROFILE=your-notary-profile ./build-macos.sh ../android/dist/TVGuard-2.1.4.apk
```

输出 `TVGuard-Installer-macOS.dmg`、`TVGuard-Installer-macOS.zip` 和 `build/TVGuardInstaller.app`；脚本会做 universal 编译、Developer ID 签名、Apple 公证、staple 和 `--self-test`。

### 云端 / 小程序

```bash
node --check cloud/server.js
```

小程序用微信开发者工具打开 `miniprogram/`。

## 7. 安全边界

- 不采集画面/应用名/通知内容；人脸只在本机比对，模板用 Android Keystore AES-GCM 加密。
- 云端只存设备 ID、绑定关系、授权记录、聚合时长。
- `WX_SECRET`、MySQL 密码、设备 secret 只放云托管环境变量。
- 设备 token 只存哈希；绑定码 6 位、10 分钟有效、一次性；授权最长 720 分钟。
- 普通 App 无法对抗 force-stop、恢复出厂和输入源硬件切换。
