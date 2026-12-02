# 锁定/解锁逻辑重构方案：统一 `lockAt`

> 目标：去掉“自动解锁/手动解锁”两套会话分支，改成**每次解锁只有一个截止时间 `lockAt`**。
> 保留“默认锁定 + 允许时段”的产品模型，不改小程序/云端协议。
>
> **实施状态（2026-12-01）**：核心代码已实现，`android/run-tests.sh` 通过，APK 编译/签名通过；
> 尚未在真实电视上验证。开发包仍是 `2.1.4 (17)`，真机确认后再 bump `2.1.4` 并重打 Windows/macOS/下载库。

## 1. 问题回顾

当前只有“允许时段自动解锁”的会话会在时段结束时上锁：

```text
自动解锁（unlocked_by_window=true） → 时段结束上锁
手动解锁（unlocked_by_window=false） → 无截止时间，时段结束不上锁
```

结果：人工解锁后，下一个允许时段结束不会锁回去，直到息屏/开机/远程停用/手动锁定。

## 2. 新模型：三个持久化字段

| 字段 | 含义 | 默认 |
| --- | --- | --- |
| `locked` | 当前是否锁定 | false |
| `lock_at` | 本次解锁最晚到什么时候（epoch ms，0 = 无自动截止） | 0 |
| `pause_until` | 远程停用期间禁止自动解锁到什么时候（0 = 未停用） | 0 |

规则：

- `locked=true`：锁屏生效；自动解锁仅当 `now >= pause_until`。
- `locked=false`：已解锁；`lock_at>0` 时到达 `lock_at` 重新锁定。
- `pause_until>now`：禁止自动解锁（允许时段/远程授权都不自动解锁），**手动密码/人脸仍可用**。
- 所有解锁入口只做一件事：设置 `lock_at`，然后解锁。
- 所有上锁入口只做一件事：`locked=true`、`lock_at=0`。

`unlocked_by_window` 删除，不再有两套会话。

## 3. 状态机

```mermaid
stateDiagram-v2
    [*] --> LOCKED
    LOCKED --> UNLOCKED: 允许时段自动解锁 / 手动密码或人脸 / 远程授权
    UNLOCKED --> LOCKED: now >= lock_at / 息屏 / 开机 / 远程停用 / 手动锁定
    LOCKED --> LOCKED_PAUSED: 远程停用
    LOCKED_PAUSED --> LOCKED: 停用到期或解除
    LOCKED_PAUSED --> UNLOCKED: 手动密码/人脸（自动解锁仍被禁止）
    UNLOCKED --> LOCKED_PAUSED: 远程停用
```

说明：

- `LOCKED_PAUSED` 是 `locked=true && pause_until>now`，不是新的持久化状态。
- 远程停用优先级最高：停用期间允许时段/远程授权都不能自动解锁。
- 手动解锁不受停用限制，但 `lock_at` 仍按“下一个允许时段结束”计算。

## 4. 时序图

### 4.1 允许时段自动解锁 → 时段结束上锁

```mermaid
sequenceDiagram
    participant T as LockActivity.ticker
    participant P as PolicyManager
    participant L as LockActivity
    participant A as AlarmManager
    participant G as GuardService

    T->>P: autoUnlockReason(now)
    P-->>T: 允许时段
    T->>T: 500ms 缓冲
    T->>L: finishUnlock("允许时段")
    L->>L: locked=false, lock_at=当前时段结束
    L->>A: schedule(lock_at)
    L->>G: ACTION_UNLOCKED
    Note over A: 到达 lock_at
    A->>G: 截止时间检查
    G->>P: isAllowedNow(now)?
    alt 仍在允许时段（重叠窗口）
        G->>A: 延长 lock_at 并重排
    else 已不允许
        G->>G: markLocked("允许时段结束")
        G->>L: 拉起锁屏
    end
```

### 4.2 人工解锁（时段外）→ 下一个允许时段结束上锁

```mermaid
sequenceDiagram
    participant U as 用户
    participant L as LockActivity
    participant P as PolicyManager
    participant A as AlarmManager
    participant G as GuardService

    U->>L: 输入密码/人脸
    L->>L: locked=false
    L->>P: nextWindowEnd(now)
    P-->>L: 下一个允许时段结束（可能是明天）
    L->>A: schedule(lock_at)
    L->>G: ACTION_UNLOCKED
    Note over A,G: 中间允许时段开始/结束都不动作
    A->>G: 到达 lock_at
    G->>G: 已不允许 → markLocked("允许时段结束")
    G->>L: 拉起锁屏
```

### 4.3 人工解锁（时段内）→ 当前时段结束上锁

```mermaid
sequenceDiagram
    participant U as 用户
    participant L as LockActivity
    participant P as PolicyManager
    participant A as AlarmManager

    U->>L: 输入密码/人脸
    L->>L: locked=false
    L->>P: nextWindowEnd(now)
    P-->>L: 当前时段结束
    L->>A: schedule(lock_at)
    Note over A: 到点锁屏
```

### 4.4 远程授权 / 停用

```mermaid
sequenceDiagram
    participant M as 小程序
    participant C as 云服务/WSS
    participant TV as 电视端
    participant L as LockActivity

    M->>C: grant(minutes)
    C-->>TV: 签名 grant
    TV->>TV: lock_at = grant.endAt
    alt 当前锁定且未停用
        TV->>L: 自动解锁
    end

    M->>C: pause(minutes)
    C-->>TV: 签名 pause
    TV->>TV: pause_until = pause.endAt
    TV->>TV: locked=true, lock_at=0
    TV->>L: 立即锁屏
    Note over TV: 停用期间只允许手动解锁
```

### 4.5 息屏 / 唤醒

```mermaid
sequenceDiagram
    participant S as 系统
    participant W as WakeReceiver/GuardService
    participant A as AlarmManager

    S->>W: SCREEN_OFF
    W->>W: locked=true, lock_at=0
    W->>A: cancel(lock_at)
    S->>W: SCREEN_ON
    W->>W: 仍锁定（或按 relock_on_screen_off 策略）
    W->>L: 拉起锁屏
```

### 4.6 进程被杀 / 重启

```mermaid
sequenceDiagram
    participant A as AlarmManager
    participant G as GuardService
    participant S as Store

    Note over G: 进程被杀，lock_at 已持久化
    A->>G: DeadlineReceiver 触发
    G->>S: 读取 locked / lock_at / pause_until
    alt now >= lock_at
        G->>G: 按策略上锁（或延长）
    else now < lock_at
        G->>A: 重排 lock_at
    end
```

## 5. 各入口写入规则

| 事件 | `locked` | `lock_at` | `pause_until` | 说明 |
| --- | --- | --- | --- | --- |
| 开机 / 包替换 | true | 0 | 保留 | `lock_on_boot` |
| 息屏 | true | 0 | 保留 | 受 `relock_on_screen_off` 控制 |
| 唤醒 | true | 0 | 保留 | 锁屏拉起 |
| 允许时段自动解锁 | false | 当前连续允许区间结束 | 不变 | 停用中不解锁 |
| 手动密码/人脸 | false | 下一个允许时段结束 | 不变 | 停用中也允许 |
| 远程授权 | false | 授权到期 | 不变 | 停用中不自动解锁 |
| 远程停用 | true | 0 | 停用到期 | 立即锁屏 |
| 解除停用 | 不变 | 不变 | 0 | 锁屏时按当前时段自动解锁 |
| 到达 lock_at | 按检查结果 | 可延长或清 0 | 不变 | 先检查停用/授权/重叠窗口 |
| 手动“立即锁定” | true | 0 | 不变 | 清闹钟 |
| 远程改允许时段 | 不变 | 重算 | 不变 | 见 §7 |
| 授权到期 | 按检查结果 | 若仍在允许时段则延长，否则清 0 | 不变 | 避免闪一下锁屏 |

## 6. `lock_at` 计算

### 6.1 解锁时

```text
if relock_after_window == false:
    lock_at = 0（窗口/手动会话不设截止；远程授权仍设授权到期）
else if 当前在允许时段内:
    lock_at = 当前所有包含 now 的窗口中最大的 end
else:
    lock_at = 下一个允许时段 occurrence 的 end
if 没有未来允许时段:
    lock_at = 0（手动会话无限期，直到息屏/开机）
```

### 6.2 到达 lock_at 时（统一检查）

```text
if locked: return
if now < lock_at: 重新排闹钟; return

if pause_until > now:
    if 允许时段 still active:
        lock_at = 当前连续允许区间结束; 重排; return
    markLocked("允许时段结束"); return

if 远程授权 active:
    lock_at = grant.endAt; 重排; return

if 允许时段 still active:
    lock_at = 当前连续允许区间结束; 重排; return

markLocked("允许时段结束")
拉起锁屏
```

这样多窗口重叠、跨午夜都只需要在到点时重新判断，不需要提前做复杂的区间合并。

## 7. 代码改动点

| 文件 | 改动 |
| --- | --- |
| `Store.java` | 删除 `unlocked_by_window`；新增 `lock_at`、`pause_until`；`markLocked` 清 `lock_at`，保留 `pause_until` |
| `PolicyManager.java` | 新增 `nextAllowedEnd(Calendar now)`（当前区间结束 / 下一个时段结束 / 0） |
| `LockActivity.java` | `finishUnlock` 改为写 `lock_at`；删除 `byWindow` 分支；ticker 保持为唯一进入检测 |
| `WindowEndReceiver.java` | 改为检查 `lock_at`；新增 `scheduleAt(lockAt)`；到点统一调用 `DeadlineManager` |
| `GuardService.java` | 5 秒/60 秒检查 `lock_at`；`handleUnlocked` 改为按 `lock_at` 保持前台服务；暂停/授权写统一字段 |
| `RemoteScheduleManager.java` | 时段更新后重算 `lock_at`；无未来时段时按策略处理 |
| `RemoteGrantManager.java` | 保留签名/到期；对外暴露 `endAt`，由 GuardService 映射到 `lock_at` |
| `RemotePauseManager.java` | 保留签名/到期；映射到 `pause_until` 和 `locked=true` |
| `SettingsActivity.java` | 状态页显示“本次放行截止”；修改开关说明；`nextWindowEnd` 文案 |
| `BootReceiver.java` / `WakeReceiver.java` | 上锁时清 `lock_at`；开机保留 `pause_until` |
| `RevivalController.java` | 复活时读取 `lock_at`：已过期则锁，未过期保持 |
| `docs/README/TEST-REPORT` | 更新行为说明和测试矩阵 |

建议新增一个小工具类 `DeadlineManager`，集中处理：

- `applyUnlock(context, method, lockAt)`
- `enforceIfDue(context)`
- `schedule(context, lockAt)`
- `recomputeForScheduleChange(context)`

避免 `LockActivity`、`WindowEndReceiver`、`GuardService` 各写一份判断。

## 8. 迁移

- 升级安装会触发 `MY_PACKAGE_REPLACED`，`BootReceiver` 会重新锁定，旧的 `unlocked_by_window` 直接忽略/清除。
- `lock_at`、`pause_until` 默认 0；首次升级按锁定处理，不保留旧会话。
- 小程序/云端的 `grant`、`pause`、`windows` 协议不变。

## 9. 测试计划

### 纯逻辑

- 当前在时段内：`nextAllowedEnd` = 当前结束；
- 时段外、今天还有时段：= 下一个时段结束；
- 时段外、明天才有：= 明天时段结束；
- 跨午夜时段；
- 多窗口重叠：到点仍允许 → 延长；
- 多窗口有间隔：到点锁；
- 没有未来时段：`lock_at=0`；
- `relock_after_window=false`：窗口会话不设截止，授权仍设。

### 真机/模拟器

1. 自动解锁 → 时段结束锁；
2. 时段内手动解锁 → 时段结束锁；
3. 时段外手动解锁 → 下一个时段结束锁；
4. 手动解锁后息屏/唤醒 → 锁；
5. 手动解锁后重启 → 锁；
6. 手动解锁后进程被杀 → 到点仍锁（闹钟/守卫兜底）；
7. 远程授权 → 到期锁；
8. 远程停用 → 立即锁，停用期间不自动解锁，手动可解；
9. 远程改时段 → 当前放行截止重算；
10. 设置页打开时到点 → 延迟到离开设置页再锁；
11. 多窗口重叠/跨午夜；
12. `relock_after_window=false/true`。

## 10. 边界决策（已确认）

1. **时段外手动解锁、没有未来允许时段**：保持解锁直到息屏/开机（`lock_at=0`），不设最长放行时间。
2. **远程删除所有允许时段时，电视正解锁**：立即锁（有远程授权时保留到授权到期）。
3. **授权到期时仍在允许时段**：延长到时段结束，不闪一下锁屏。
4. **停用与授权同时存在**：停用优先；停用到期后，若授权仍有效则自动解锁。
5. **`relock_after_window` 开关保留**：只控制窗口会话的截止；远程授权始终有截止。

确认这些默认值后，按 §7 的顺序改代码；先做 `Store` + `PolicyManager.nextAllowedEnd`，再做 `DeadlineManager`，最后接远程和 UI。


## 11. 实施记录

已实现：

- `Store`：`lock_at`、`pause_until`，删除 `unlocked_by_window`；上锁清 `lock_at`。
- `WindowMath`：纯 Java 的“下一个窗口结束点”计算。
- `DeadlinePolicy`：纯 Java 的到点决策（等待/取消/授权延长/窗口延长/锁定）。
- `DeadlineManager`：解锁写截止时间、到点统一检查、进程重启补排。
- `LockActivity`：`finishUnlock` 不再区分 `byWindow`，统一用 `DeadlineManager`。
- `WindowEndReceiver`：改为只负责 `lock_at` 的 AlarmManager 备份。
- `GuardService`：5 秒/60 秒检查改为 `DeadlineManager.enforceDue`；grant/pause 写统一字段。
- `RemoteScheduleManager`、`RemotePauseManager`、`LockActivity`、`SettingsActivity`、`BootReceiver` 已接入。

测试：

```bash
cd android
./run-tests.sh     # WindowMathTest + DeadlinePolicyTest
./build.sh         # 编译、签名
```

仍需真机验证：手动解锁后下一个时段结束、跨午夜、重叠窗口、远程删除时段、停用/授权、息屏/进程被杀。
