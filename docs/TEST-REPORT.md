# TV Guard 2.1.3 测试报告

> 2.1.4 仅应用包名、签名证书和版本号变更，功能测试沿用本报告。

版本：`2.1.3 (17)`  
测试日期：2026-11-14  
APK：`android/dist/TVGuard-2.1.3.apk`  
SHA-256：`4d579a40c5c39392ad99551b32f738bb285bf73ee6f44d290133c75eecd9ccda`  
签名证书 SHA-256：`6f1ec914ec1f34734453c052991403bc976789f63942d6aa9f2ffe8c61b2300c`

## 一、本地功能

| 项目 | 结果 | 说明 |
| --- | --- | --- |
| 密码设置/解锁/错误延迟 | 通过 | 6 位 PBKDF2，本地哈希 |
| 本地人脸录入/识别 | 通过 | 3 秒倒计时、镜像预览、Keystore 模板 |
| 允许时段自动解锁 | 通过 | 到点自动进入 |
| 允许时段结束重新上锁 | 通过 | Handler 和 AlarmManager 双路径 |
| 手动解锁不被时段结束打断 | 通过 | 只处理 unlocked_by_window |
| 信号源状态下锁屏 | 通过（用户真机反馈） | HDMI1 上可拉起锁屏，解锁后回到信号源 |
| 快速复活 | 通过 | 息屏强杀后通知监听/无障碍恢复 |
| 悬浮窗/无障碍/电池/通知 | 通过 | 模拟器电视权限页 |

## 二、远程授权

使用本地 mock 云服务（同一套 HTTP/WSS/签名协议）验证：

| 项目 | 结果 | 说明 |
| --- | --- | --- |
| 生成绑定码 | 通过 | 电视请求注册接口，显示二维码和 6 位码 |
| 小程序扫码解析 | 通过（代码检查） | 二维码内容 `TVGUARD-BIND:<code>`，小程序扫码解析后绑定 |
| 小程序绑定接口 | 通过 | mock `/api/bind` 绑定成功 |
| 电视轮询到已绑定 | 通过 | UI 显示“已绑定微信小程序” |
| WSS 认证 | 通过 | `ws auth` 成功 |
| 授权下发 | 通过 | 签名 grant 下发，电视验签成功 |
| 授权自动解锁 | 通过 | 锁屏自动退出，返回设置/原画面 |
| 远程到期重锁 | 通过 | 真实云托管 1 分钟授权到期后 `locked=true`，原因是家长临时授权到期 |
| 使用时长上报 | 通过 | 真实云端 `/api/devices` 已收到 `tv-4a9e...` 的 `usage`：今日亮屏、今日可观看、开机时长；电视端每 5 分钟上报 |
| 临时停用 | 通过 | 真实云端下发 1 分钟 pause 后电视锁屏；允许时段内实测仍锁屏；解除后收到 `resume`；停用期间禁止自动解锁，软停用允许本地密码覆盖 |
| 停用时钟容差/WSS 兜底 | 通过 | pause 允许 5 分钟时钟偏差；GuardService 每 60 秒 HTTP 拉取 pause/grant 状态，WSS 断开也能落地 |
| 小程序云调用超时 | 机制已修正/待真机 | 不再使用 `wx.login`；token 按服务端 expiresAt 缓存；401 才重新认证一次；超时只提示并等待手动重试，不自动轮询 |
| 小程序展示 | 代码检查通过 | 今日亮屏/可观看/开机时长、临时停用/解除按钮已接入，需小程序重新编译验证 |
| 小程序管理允许时段 | 通过 | 云端 PUT windows 后电视 WSS 应用，`allow_windows` 更新；电视本地修改通过 `/api/device/windows` 回写，最后保存的一方生效 |
| 首次时段上报 | 通过 | 新设备 `/api/device/windows/init` 写入本地时段，随后 GET windows 返回 `managed:true` |
| 电视回写时段 | 通过 | `POST /api/device/windows` 覆盖云端；小程序 GET 立即读到电视写入的时段 |
| 云端真实环境 | 通过 | `https://tv.example.com`；电视注册、绑定、WSS、1 分钟授权、自动解锁；到期标记 `locked=true`（当时设置页在前台，未强行盖住设置页） |

## 三、未完成/风险

- 真实小米电视 + 真实公网 WSS 的完整绑定/授权需真机复测；
- 远程域名来自 `android/local.properties`（git-ignored），构建时生成 `remote_config.properties`；该域名必须在电视网络可解析；
- 远程服务公网接口目前依赖 `X-WX-OPENID`，正式收费前需要收紧来源校验或拆分内网小程序服务；
- 微信支付/权益校验尚未实现，`REQUIRE_ENTITLEMENT=0`；
- 人脸不是强活体检测；
- 普通 App 无法对抗 force-stop/恢复出厂。

## 四、签名

- keystore：`android/release/tvguard-release.jks`
- alias：`tvguard`
- 证书 SHA-256：`6f1ec914ec1f34734453c052991403bc976789f63942d6aa9f2ffe8c61b2300c`

升级必须继续使用同一签名。

## 五、2026-11-30 重构建与 macOS 安装助手

- APK 重新构建：`android/dist/TVGuard-2.1.3.apk`，SHA-256 `9202392fb2a9a830c8f1244d13233e976f7bccfc026e76d07b277ec80fbbb18d`。与上一版 `4d579a40…` 逐条目（除 `META-INF`）CRC 一致，代码和资源没有变化；签名证书仍是 `6f1ec914…`。
- Windows 安装包重新打包：exe 用 Zig 0.14.1 重编，代码段与旧版一致（仅 build id / PDB GUID 不同），包内 APK 更新为新构建。
- 新增 macOS 安装助手（Universal，macOS 12+）：构建、Developer ID 签名、Apple 公证并 staple、`--self-test`（内置 adb 与 APK 校验）通过；尚未在真实 Mac + 电视上跑完整安装流程。

## 六、2026-12-01 锁定逻辑重构（开发验证）

- 统一为 `lock_at` / `pause_until` 模型：手动解锁也会在下一个允许时段结束上锁；远程停用只允许手动覆盖。
- 纯 Java 测试（不依赖 Android）：`cd android && ./run-tests.sh`
  - `WindowMathTest`：当前/未来/重叠/跨午夜/星期掩码/空时段；
  - `DeadlinePolicyTest`：等待、取消、停用优先、授权延长、窗口延长、无窗口锁定。
- APK 编译、zipalign、apksigner 签名通过。
- 尚未在真实电视上验证；当前开发包仍为 `2.1.3 (17)`，确认后 bump `2.1.4` 并重打 Windows/macOS/下载库。
