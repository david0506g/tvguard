# 护苗屏锁 · 整体技术架构与流程图

> 目的：先把“现在是怎么实现的”讲清楚，方便后续改功能、排查问题和做推广。
>
> 当前主线：**Windows / macOS 安装助手完成首次安装/ADB 授权 + 电视端本地锁 + 微信小程序远程管理 + 微信云托管/MySQL**。  
> 不再包含：TV 应用市场、网页安装、小程序直接安装 APK。

---

## 1. 系统全景

```text
                        ┌──────────────────────────┐
                        │        家长手机           │
                        │  微信小程序「护苗屏锁」   │
                        └────────────┬─────────────┘
                                     │ wx.cloud.callContainer
                                     │ HTTPS
                                     ▼
┌───────────────┐          ┌──────────────────────────┐
│ Windows 电脑   │          │   微信云托管 Node 服务    │
│ 护苗屏锁安装器 │          │  tv.example.com             │
│ 内置 ADB+APK   │          │  HTTP API + WSS /ws       │
└───────┬───────┘          └────────────┬─────────────┘
        │ ADB over Wi-Fi :5555            │ MySQL
        │ 一次性安装/授权                  ▼
        ▼                        ┌──────────────────┐
┌──────────────────────┐         │      MySQL        │
│  小米/Android TV      │◄────────│ devices/sessions  │
│  护苗屏锁 APK         │  HTTPS  │ grants/pauses     │
│  本地锁 + 守护服务    │  WSS    │ schedules/usage   │
└──────────────────────┘         └──────────────────┘
```

Windows 和 macOS 安装助手功能等价（内置 adb + APK，走同一套 ADB 流程），下面以 Windows 为例；macOS 版源码在 `macos/`。

对应 Mermaid：

```mermaid
flowchart LR
    Parent[家长] --> Mini[微信小程序]
    Parent --> Win[Windows / macOS 安装助手]
    Win -->|ADB 5555| TV[电视端护苗屏锁]
    TV <-->|HTTPS + WSS| Cloud[微信云托管 Node]
    Mini <-->|callContainer HTTPS| Cloud
    Cloud --> DB[(MySQL)]
```

### 组件职责

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| Windows / macOS 安装助手 | `windows/native/main.c`、`macos/TVGuardInstaller/` | 内置 ADB/APK，连接电视、安装、授权、启动 |
| TV App | `android/app/src/main/java/com/muyang/tvguard/` | 本地锁、允许时段、密码/人脸、守护、远程状态落地 |
| 小程序 | `miniprogram/` | 登录、绑定电视、查看状态、远程允许/禁止、编辑允许时段 |
| 云服务 | `cloud/server.js` | 设备注册/绑定、会话、签名下发、WSS、使用统计 |
| MySQL | `cloud/sql/schema.sql` | 设备、会话、授权、停用、时段、统计 |

---

## 2. 首次安装链路

这是目前唯一的首次安装路径，也是整个产品的最大门槛。Windows 和 macOS 安装助手走同一套流程，差异只在 exe/.app 的外壳。

```mermaid
sequenceDiagram
    participant U as 家长
    participant W as Windows / macOS 安装助手
    participant ADB as 电视 ADB :5555
    participant TV as 电视端 App

    U->>W: 双击 TVGuardInstaller.exe / .app
    W->>ADB: adb connect 电视IP:5555
    ADB-->>U: 电视弹出“允许 USB 调试”
    U->>ADB: 遥控器允许
    W->>ADB: adb devices 轮询
    ADB-->>W: device / unauthorized
    W->>ADB: adb install -r -g TVGuard.apk
    W->>ADB: appops/pm grant/通知监听/待机白名单
    W->>TV: am start MainActivity
    TV-->>U: 设置密码、启用无障碍、开始使用
```

### 安装器实际做的事

```text
1. 启动内置 adb.exe
2. adb connect <IP>:5555
3. 轮询 adb devices
   - unauthorized：提示电视上允许
   - device：继续
4. adb install -r -g TVGuard-2.1.3.apk
5. 授予/配置：
   - SYSTEM_ALERT_WINDOW
   - POST_NOTIFICATIONS
   - CAMERA
   - WRITE_SECURE_SETTINGS
   - ACCESS_RESTRICTED_SETTINGS
   - deviceidle whitelist
   - standby bucket active
   - START_FOREGROUND / RUN_IN_BACKGROUND
   - 通知监听
6. am start com.muyang.tvguard/.MainActivity
```

### 关键点

- 安装助手只负责“装进去 + 给权限”，不参与日常锁屏。
- 没有 ADB 授权时，`WRITE_SECURE_SETTINGS`、部分 appops、待机白名单无法自动授予。
- 这是为什么 TV 应用市场/纯网页方案不能完全替代 Windows / macOS 安装助手。

---

## 3. 电视端本地锁流程

电视端不依赖云端也能工作。核心是 `GuardService` + `LockActivity` + `PolicyManager` + `WindowEndReceiver`。

### 3.1 启动与状态

```mermaid
flowchart TD
    A[开机 / 启动 App] --> B[BootReceiver / MainActivity]
    B --> C[GuardService 前台服务]
    C --> D{Store.isLocked?}
    D -- 是 --> E[启动 LockActivity]
    D -- 否 --> F[保持守护/监听]
    E --> G[等待密码/人脸/允许时段/远程授权]
    G --> H[解锁]
    H --> I[记录 unlocked_by_window / 启动 WindowEnd 定时]
    I --> F
```

本地状态主要存在 `SharedPreferences`（`Store`）：

```text
provisioned          是否已完成初始化
locked               当前是否锁定
unlocked_by_window   本次解锁是否由允许时段触发
relock_after_window  允许时段结束后是否重新锁
relock_on_screen_off 息屏后是否重新锁
local_windows        本地允许时段
remote_schedule_managed 云端时段是否托管
```

### 3.2 LockActivity 判断顺序

```mermaid
flowchart TD
    A[LockActivity ticker] --> B{RemotePause 激活?}
    B -- 是 --> C[禁止自动解锁，等待手动密码/人脸]
    B -- 否 --> D{RemoteGrant 激活?}
    D -- 是 --> E[自动解锁：家长临时授权]
    D -- 否 --> F{当前在允许时段?}
    F -- 是 --> G[自动解锁：允许时段]
    F -- 否 --> H[保持锁屏]
    C --> H
```

规则：

- **临时停用（pause）优先级最高**：停用期间允许时段和远程授权都不能自动解锁。
- **手动密码/人脸始终可用**：软停用，不是硬锁死。
- 远程授权生效时，锁屏界面会自动退出。
- 允许时段自动解锁有 500ms 缓冲，避免边界抖动。

### 3.3 允许时段结束

有两条独立路径，防止服务被杀后不锁：

```mermaid
sequenceDiagram
    participant GS as GuardService
    participant P as PolicyManager
    participant A as AlarmManager
    participant LA as LockActivity

    GS->>P: 每 5 秒检查是否仍在允许时段
    P-->>GS: 已结束
    GS->>GS: markLocked("允许时段结束")
    GS->>LA: 启动锁屏

    Note over A: 备用路径
    A->>A: WindowEndReceiver 到点
    A->>A: 检查条件/屏幕状态
    A->>LA: 启动锁屏
```

- `WindowEndReceiver` 是 AlarmManager 备份，不依赖前台服务。
- 屏幕熄灭时只标记锁定，等 `WakeReceiver` 亮屏再显示锁屏，避免黑屏唤醒。
- 如果当前在设置/初始化页，`App.isInternalScreenVisible()` 会阻止误锁。

---

## 4. 远程绑定流程

电视端只有完成绑定后，才会启用远程 WebSocket 和云端状态同步。

```mermaid
sequenceDiagram
    participant TV as 电视端
    participant API as 云服务
    participant MP as 小程序
    participant DB as MySQL

    TV->>API: POST /api/device/register
    API->>DB: 写 devices（token_hash/secret/bind_code）
    API-->>TV: deviceId/token/secret/bindCode/wsUrl
    TV->>MP: 显示绑定二维码/绑定码
    MP->>API: POST /api/auth/login（callContainer + X-WX-OPENID）
    API->>DB: 写 sessions
    API-->>MP: 7 天 session token
    MP->>API: POST /api/bind {code}
    API->>DB: 绑定 devices.openid
    TV->>API: GET /api/device/status
    API-->>TV: bound=true + grant/pause/usage
    TV->>API: WSS /ws auth {deviceId,token}
    API->>DB: 校验 token_hash/bound
    API-->>TV: hello + 当前 grant/pause/schedule
```

### 关键参数

- 绑定码：6 位，10 分钟有效。
- 小程序会话：7 天，token 哈希存 MySQL。
- 设备 token：TV 保存，HTTP 用 `Authorization: Bearer` + `X-Device-Id`。
- 设备 secret：用于云端给 grant/pause/schedule 做 HMAC 签名。
- WSS：`wss://tv.example.com/ws`。

### 绑定后电视端做什么

```text
RemoteGrantClient.start()
  → WSS 认证
  → 收到 hello
  → 收到当前 grant / pause / schedule
  → 没有 schedule 时发送 schedule_query
  → TV 把本地 windows 上传 /api/device/windows/init
  → 保存 wsUrl/token/secret
```

---

## 5. 远程控制流程

小程序下发三类东西：

```text
grant     临时允许（自动解锁）
pause     临时禁止（阻止自动解锁）
schedule  允许时段（写回电视本地 windows）
```

另外，家长可以在小程序里「解除绑定」：云端删除设备及授权/停用/时段/统计记录，并向在线电视推送 `unbound`；电视收到后清空本地远程凭据，重新显示生成绑定码入口。

电视端「生成绑定码」也会先解除旧绑定：电视卸载重装后 deviceId 不变，云端如果发现旧记录仍处于已绑定状态，会清理旧记录并向旧连接推送 `unbound`，然后签发新的绑定码，因此不需要先去小程序手动解绑。

### 5.1 临时允许/禁止

```mermaid
sequenceDiagram
    participant MP as 小程序
    participant API as 云服务
    participant DB as MySQL
    participant WS as WSS
    participant TV as 电视端

    MP->>API: POST /api/devices/:id/grant 或 /pause
    API->>DB: 校验设备归属/session
    API->>DB: 写 grants/pauses
    API->>API: 用 device_secret 做 HMAC
    API->>WS: 推送签名 envelope
    WS-->>TV: grant/pause
    TV->>TV: 校验 HMAC/deviceId/时间
    TV->>TV: 应用本地状态
    TV-->>MP: 状态通过 /api/devices 查询
```

电视端校验：

- `v=1`
- `kind` 正确
- `deviceId` 匹配
- HMAC-SHA256 签名匹配
- 时间窗口有效（pause 允许 5 分钟时钟偏差）

### 5.2 允许时段同步

```mermaid
flowchart LR
    A[小程序编辑时段] -->|PUT /api/devices/:id/windows| B[云服务]
    B --> C[写 schedules + HMAC]
    C --> D[WSS schedule]
    D --> E[TV RemoteScheduleManager]
    E --> F[写本地 local_windows]
    F --> G[重新计算 WindowEnd]
    H[TV 本地编辑时段] -->|POST /api/device/windows| B
```

规则：

- TV 和小程序都能改，**最后写入者生效**。
- TV 端 `RemoteScheduleManager` 校验签名后，直接覆盖本地 `local_windows`。
- 如果当前靠允许时段解锁，更新后会重新计算“是否仍允许”；不允许则立刻锁。

### 5.3 WSS 断线兜底

```mermaid
flowchart TD
    A[GuardService 每 60 秒] --> B{已绑定?}
    B -- 是 --> C[GET /api/device/status]
    C --> D[应用当前 pause/grant]
    B -- 否 --> E[跳过]
    F[WSS onClose] --> G[指数退避重连 3s→60s]
    G --> H[重新认证]
```

- WSS 用于实时下发；
- HTTP 状态轮询用于兜底；
- 这样即使 WSS 漏消息，临时停用也会在 60 秒内补上。

---

## 6. 使用统计

```mermaid
sequenceDiagram
    participant GS as GuardService
    participant U as UsageTracker
    participant API as 云服务
    participant DB as MySQL
    participant MP as 小程序

    GS->>U: tick() 约每分钟
    U->>U: 累计屏幕/解锁/uptime
    GS->>API: 每 5 分钟 POST /api/device/telemetry
    API->>DB: upsert device_usage
    MP->>API: GET /api/devices
    API-->>MP: usage 聚合数据
```

只统计：

- 今日屏幕使用时长；
- 今日解锁可用时长；
- 开机时间/uptime；
- 不采集内容、应用名、截图。

---

## 7. 数据模型

```mermaid
erDiagram
    DEVICES ||--o{ GRANTS : has
    DEVICES ||--o{ PAUSES : has
    DEVICES ||--|| SCHEDULES : has
    DEVICES ||--|| DEVICE_USAGE : has
    SESSIONS }o--|| DEVICES : openid

    DEVICES {
        string device_id PK
        string name
        string app_version
        string token_hash
        string device_secret
        string bind_code
        string openid
        bigint bound_at
        bigint last_seen
    }
    SESSIONS {
        string token_hash PK
        string openid
        bigint expires_at
    }
    GRANTS {
        string grant_id PK
        string device_id
        text payload_b64
        string signature
        bigint start_at
        bigint end_at
    }
    PAUSES {
        string pause_id PK
        string device_id
        text payload_b64
        string signature
        bigint start_at
        bigint end_at
    }
    SCHEDULES {
        string device_id PK
        text windows_json
        text payload_b64
        string signature
        bigint updated_at
    }
    DEVICE_USAGE {
        string device_id PK
        bigint today_screen_ms
        bigint today_unlocked_ms
        bigint uptime_ms
    }
```

注意：`sessions.openid` 与 `devices.openid` 是同一个微信用户；设备归属靠这个关联。

---

## 8. 云端接口

| 方法 | 路径 | 调用方 | 作用 |
| --- | --- | --- | --- |
| GET | `/health` | 运维 | 健康检查 |
| POST | `/api/device/register` | TV | 注册设备，拿绑定码/token/secret/wsUrl |
| GET | `/api/device/status` | TV | 查询绑定、grant、pause、usage |
| POST | `/api/device/telemetry` | TV | 上报聚合使用时长 |
| POST | `/api/device/windows` | TV | TV 本地时段覆盖云端 |
| POST | `/api/device/windows/init` | TV | 首次连接用本地时段初始化云端 |
| POST | `/api/auth/login` | 小程序 | callContainer 登录，7 天会话 |
| POST | `/api/bind` | 小程序 | 用绑定码绑定电视 |
| GET | `/api/devices` | 小程序 | 我的电视列表/状态/usage |
| POST | `/api/devices/:id/grant` | 小程序 | 临时允许 |
| POST | `/api/devices/:id/pause` | 小程序 | 临时禁止 |
| POST | `/api/devices/:id/pause/cancel` | 小程序 | 解除停用 |
| POST | `/api/devices/:id/unbind` | 小程序 | 解除绑定并删除设备记录 |
| GET/PUT | `/api/devices/:id/windows` | 小程序 | 读取/修改允许时段 |
| WSS | `/ws` | TV | 实时下发 grant/pause/schedule |

---

## 9. 安全设计

### 设备侧

- 设备 token 只存哈希（`token_hash`）；
- 设备 secret 用于服务端 HMAC 签名；
- 远程 envelope 都带 `deviceId + 签名 + 时间窗口`；
- TV 端校验 HMAC、deviceId、协议版本、时间。

### 小程序侧

- `callContainer` 自动注入 `X-WX-OPENID`；
- 登录换 7 天 session；
- 每个设备接口都校验 `openid` 归属；
- session 与当前微信 openid 绑定，换账号会 401。

### 传输

- HTTPS/WSS；
- 云端不存人脸照片/特征；
- 使用统计只存聚合时长。

### 运维

- `MYSQL_URL`、`WX_SECRET`、设备 secret 只放环境变量；
- 不提交 keystore、数据库密码、微信 secret；
- 管理后台/数据库权限最小化。

---

## 10. 守护与复活

这是“防逃逸”的核心，不只是一层锁屏。

```text
BootReceiver          开机拉起
GuardReceiver         锁屏/解锁广播
WakeReceiver          亮屏重新锁
WatchdogReceiver      AlarmManager 定时自检
GuardService          前台服务 + 5 秒窗口检查 + 60 秒云同步
LockAccessibilityService 防逃逸/回到锁屏
RevivalListener       通知监听触发复活
GuardRepair           用 WRITE_SECURE_SETTINGS 恢复无障碍
```

### 关键依赖

- **无障碍服务**：防逃逸；
- **通知监听**：HyperOS 强杀后重新拉起；
- **WRITE_SECURE_SETTINGS**：自动恢复无障碍；
- **电池/待机白名单**：降低被系统冻结概率。

这些权限中，部分只能 ADB 授予；这也是安装助手仍然重要的原因。

---

## 11. 部署结构

```text
项目工作区
  ├── android/             TV App 源码、构建、签名、APK
  ├── miniprogram/         小程序
  ├── cloud/               Node 云服务 + SQL
  ├── windows/             原生 Windows 安装器
  ├── macos/               原生 macOS 安装器
  └── docs/                文档

Git push
  → 微信云托管自动构建/部署
  → Node 服务 + WSS
  → 连接 MySQL
  → tv.example.com
```

小程序：

```text
env: your-cloud-env-id
service: your-cloud-service
apiBase: https://tv.example.com
```

Windows 安装器：

```text
TVGuardInstaller.exe
runtime/adb/adb.exe
runtime/TVGuard-2.1.3.apk
docs/README.txt
```

macOS 安装助手：

```text
TVGuard-Installer-macOS.dmg      Developer ID 签名、Apple 公证并 staple
TVGuardInstaller.app
Contents/Resources/runtime/adb/adb
Contents/Resources/runtime/TVGuard-2.1.3.apk
```

---

## 12. 当前边界

1. **首次安装需要 Windows / macOS 电脑 + ADB**：没有 TV 应用市场/网页安装。
2. **小程序不能安装 APK**：只能做安装后的远程管理。
3. **当前代码依赖 MySQL**：云服务启动时会 `initDb`，数据库不可用会退出。
4. **远程是可选增强**：本地锁、允许时段、密码/人脸不依赖云服务。
5. **临时停用是软停用**：阻止自动解锁，但本地密码/人脸仍可覆盖。
6. **使用统计是聚合值**：不采集内容；最多约 5 分钟延迟。
7. **权限不足会影响完整体验**：没有 `WRITE_SECURE_SETTINGS` 时，无障碍被系统杀掉后需要人工恢复。

---

## 13. 代码索引

| 功能 | 代码 |
| --- | --- |
| TV 入口/初始化 | `android/app/src/main/java/com/muyang/tvguard/MainActivity.java` |
| 本地策略/允许时段 | `PolicyManager.java`、`TimeWindow.java` |
| 锁屏 UI | `LockActivity.java`、`LockView.java` |
| 守护服务 | `GuardService.java` |
| 时段结束闹钟 | `WindowEndReceiver.java` |
| 远程绑定 | `RemoteBindingClient.java` |
| 远程 WSS | `android/app/src/main/java/com/muyang/tvguard/remote/RemoteGrantClient.java` |
| 远程授权/停用/时段 | `android/app/src/main/java/com/muyang/tvguard/remote/RemoteGrantManager.java`、`RemotePauseManager.java`、`RemoteScheduleManager.java` |
| 复活 | `revival/RevivalListener.java`、`revival/GuardRepair.java` |
| 云服务 | `cloud/server.js` |
| 数据库 | `cloud/sql/schema.sql` |
| 小程序 | `miniprogram/` |
| Windows 安装器 | `windows/native/main.c` |
| macOS 安装助手 | `macos/TVGuardInstaller/`、`macos/build-macos.sh` |

---

## 14. 一句话总结

**Windows / macOS 安装助手负责“装进去并拿到系统权限”，电视端负责“本地锁得住”，小程序和云服务负责“家长远程管得到”。**

当前最关键的工程约束不是功能，而是：

```text
首次安装门槛高 + 部分权限必须 ADB
```

后续任何推广、上架、网页安装方案，都要围绕这两个约束设计。
