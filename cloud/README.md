> **2026-12 生产部署说明**：`tvguard` 已迁移到 `api.example.com`，入口使用宿主机 Caddy，应用运行在 Docker + SQLite volume；见 [docs/DEPLOY.md](../docs/DEPLOY.md)。下面的微信云托管内容保留为历史参考。

# TV Guard 远程授权服务（微信云托管）

这是一套用于 TV Guard 的**微信小程序 + 微信云托管**远程授权实现，独立于电视本地 APK 的免费功能。

- 家长在小程序里用绑定码绑定电视；
- 小程序选择授权时长（30 分钟、1/2/4/8 小时或自定义分钟数），云托管生成签名临时授权；
- 电视通过 `wss://` 接收，自动解锁，到期自动重新上锁；
- 当前不收费；小程序暂不展示广告位，APK 不做支付；
- 最终 TV Guard 仍是一个 APK，远程模块和内建本地模式合并。

## 目录

```text
cloud/                     Node.js 云托管服务
├── Dockerfile
├── server.js
├── sql/schema.sql
└── docker-compose.yml     本地 MySQL 调试

miniprogram/               微信小程序
├── app.js
├── config.example.js     模板（提交）
├── config.local.js       本地真实配置（忽略）
└── pages/index/
```

## 一、云托管部署选择

微信云托管控制台选择：

**自定义部署 → Node.js / Dockerfile**，不要选官方模板作为最终服务。

模板只适合验证 WebSocket/HTTP；我们的服务需要微信登录、绑定码、MySQL 和 WSS，必须自定义部署。

## 二、云托管配置

建议：

```text
环境名称：tvguard-prod
服务名称：your-cloud-service
部署方式：自定义部署
容器端口：80
健康检查：/health
公网访问：开启
自定义域名：tv.example.com
```

### 环境变量

```text
MYSQL_URL=mysql://user:password@host:3306/tvguard?charset=utf8mb4
WX_APPID=wx...
WX_SECRET=...
PUBLIC_WSS_URL=wss://your-domain/ws
MOCK_WECHAT=0
REQUIRE_ENTITLEMENT=0
```

- `MYSQL_URL` 必须使用腾讯云 MySQL 或云托管可访问的 MySQL；
- `WX_SECRET` 只放云托管环境变量，绝不放进小程序；
- `PUBLIC_WSS_URL` 必须是外部可访问的 WSS 地址；
- 当前 `REQUIRE_ENTITLEMENT=0`；旧的权益字段保留，但本版本不收费、不启用；
- 生产环境 `MOCK_WECHAT=0`。

### 数据库

服务启动会自动建表；也可以手动执行：

```bash
mysql -h ... -u ... -p tvguard < cloud/sql/schema.sql
```

表：

- `devices`：设备、绑定码、设备令牌哈希、每设备签名密钥、openid、权益到期；
- `sessions`：小程序登录会话；
- `grants`：临时授权载荷和签名；
- `device_usage`：今日亮屏/可观看/本次开机时长，全部是聚合时长；
- `pauses`：临时停用载荷和签名；
- `schedules`：小程序管理的允许时段和签名。

### WebSocket 实例数

MVP 固定 **1 个实例**，因为 `online` 连接表在进程内。多实例时必须加 Redis Pub/Sub 或粘性路由。

### 自定义域名

- 微信云托管默认域名可用于联调；
- 正式小程序和电视 WSS 建议绑定自定义域名；
- 国内域名通常需要 ICP 备案，并配置 HTTPS 证书。

## 三、小程序

1. 用微信开发者工具打开 `miniprogram`；
2. 按需修改 `project.config.json` 的 `appid`（appid 是公开标识，不是密钥）；
3. 复制 `config.example.js` 为 `config.local.js`，填入云环境/服务/备用域名；
4. 运行 `./scripts/setup-miniprogram.sh` 生成被忽略的 `config.js`；
5. 在小程序后台把域名加入 request 合法域名；
6. 真机调试时可在开发工具里关闭“不校验合法域名”。

小程序流程：

```text
wx.login
  ↓
POST /api/auth/login {code}
  ↓
返回 API session token
  ↓
输入电视绑定码 → POST /api/bind
  ↓
GET /api/devices
  ↓
POST /api/devices/{deviceId}/grant {minutes:120}
```

## 四、接口

### 电视注册/绑定

`POST /api/device/register`

```json
{"deviceId":"tv-xxxxxxxxxxxxxxxx","name":"客厅电视","appVersion":"2.0.0"}
```

返回：

```json
{
  "deviceId": "tv-...",
  "token": "...",
  "secret": "...",
  "bindCode": "A7K9Q2",
  "bindExpiresAt": 176...,
  "wsUrl": "wss://tv.example.com/ws"
}
```

电视保存 `token`、`secret`，显示 `bindCode`。

如果该 `deviceId` 已有绑定（例如电视卸载重装后 deviceId 不变），生成新绑定码会先删除旧设备记录、授权/停用/时段/统计数据，并向旧连接推送 `unbound`，然后返回新的 `bindCode`。因此电视端不需要保留旧 token 才能重新绑定。

### 电视查询状态

`GET /api/device/status`

请求头：

```http
Authorization: Bearer <deviceToken>
X-Device-Id: tv-...
```

返回 `bound`、`grant`、`wsUrl`。

### 小程序登录

`POST /api/auth/login`

```json
{"code":"wx.login 返回的 code"}
```

生产环境由服务端调用微信 `jscode2session`；本地可用 `MOCK_WECHAT=1`。

### 绑定

`POST /api/bind`

```json
{"code":"A7K9Q2"}
```

请求头 `Authorization: Bearer <sessionToken>`。

### 设备列表

`GET /api/devices`，请求头同上。

### 解除绑定

`POST /api/devices/{deviceId}/unbind`，请求头同上。

删除该设备及其授权/停用/时段/统计记录；在线电视会收到 `unbound` 消息并清空本地远程凭据。

### 绑定记录与统计

每次扫码/输入绑定码成功时，写入 `device_bind_events` 表：

```text
event_id, device_id, openid, ip, source, bound_at
```

`source` 为 `bind` 或 `backfill`；升级时会把当前已绑定设备回填一条 `backfill` 记录（该项没有历史 IP，IP 为空）。统计视图为 `device_bind_stats`，按北京时间 `Asia/Shanghai` 聚合每天的人数、IP 数、设备数和绑定数。

查询接口需要管理员令牌：

```http
GET /api/admin/bind-stats?from=2026-12-01&to=2026-12-31&groupBy=day
Authorization: Bearer <ADMIN_TOKEN>
```

- `ADMIN_TOKEN` 在 `.env` 中配置；未配置时接口返回 503。
- `from` / `to` 支持 `YYYY-MM-DD`（按北京时间处理）或毫秒时间戳；不传则统计全部。
- `groupBy` 支持 `day`、`month`、`none`，默认 `day`。
- `summary` 中：`bindings` 是绑定成功次数，`users` 是去重人数，`devices` 是去重设备数，`ips` 是去重 IP 数；`currentBoundUsers` / `currentBoundDevices` 是当前仍绑定的人数和设备数。
- 统计接口只返回聚合数字，不返回 openid 和 IP 原文。

示例：

```bash
curl -H "Authorization: Bearer $ADMIN_TOKEN" \
  "http://127.0.0.1:3000/api/admin/bind-stats?from=2026-12-01&to=2026-12-31&groupBy=day"
```

### 公开统计

个人网站首页等公开页面可调用只读接口，无需管理员令牌：

```http
GET /api/public/stats
```

返回当前和累计的匿名聚合数字：

```json
{
  "ok": true,
  "currentUsers": 1,
  "currentDevices": 1,
  "totalUsers": 1,
  "totalDevices": 1,
  "totalBindings": 1,
  "updatedAt": 1797301197100
}
```

`currentUsers` / `currentDevices` 是当前仍绑定的去重人数和设备数；`totalUsers` / `totalDevices` / `totalBindings` 是历史绑定记录的去重人数、去重设备数和绑定成功次数。接口不返回 IP、openid、时间明细或管理员统计。

### 电视局域网地址

电视端启动后通过设备鉴权接口上报内网地址，供小程序局域网直连截图使用：

```http
POST /api/device/network
Authorization: Bearer <deviceToken>
X-Device-Id: tv-...
```

```json
{"lanIps":["192.168.2.117"],"lanPort":8765}
```

`GET /api/devices` 会向绑定账号返回 `lanIps`、`lanPort`、`lanUpdatedAt`。截图图片不经过云端；电视端本地 WebSocket 会用小程序的现有 session token 调用 `GET /api/devices` 校验设备归属。

### 授权

`POST /api/devices/{deviceId}/grant`

```json
{"minutes":120,"message":"家长已授权 2 小时"}
```

云端用该设备的 `device_secret` 对授权 JSON 做 HMAC-SHA256，通过 WSS 下发：

```json
{"type":"grant","payload":"base64...","signature":"hex..."}
```

电视验签、校验设备 ID、时间窗，然后解锁；到期重锁。

## 四之一、小程序调用方式

`miniprogram/app.js` 使用微信云托管原生调用：

```js
wx.cloud.init({ env: config.env, traceUser: true });
wx.cloud.callContainer({
  config: { env: config.env },
  path: '/api/auth/login',
  method: 'POST',
  header: {
    'X-WX-SERVICE': config.service,
    'content-type': 'application/json'
  },
  data: { code: res.code }
});
```

`config.local.js`：

```js
module.exports = {
  env: 'your-cloud-env-id',
  service: 'your-cloud-service',
  apiBase: 'https://tv.example.com'
};
```

服务端 `/api/auth/login` 优先使用：

```text
X-WX-OPENID
X-WX-UNIONID
```

只有没有这些请求头时才回退到 `jscode2session`。所以云托管没有公网出口时，小程序登录仍可工作。

## 五、本地调试

没有微信 AppID 时：

```bash
cd cloud
npm install
MYSQL_URL='mysql://...' \
WX_APPID=x WX_SECRET=x \
PUBLIC_WSS_URL='ws://127.0.0.1:8080/ws' \
MOCK_WECHAT=1 \
PORT=8080 node server.js
```

或使用 `docker compose up`（包含 MySQL）后：

```bash
curl -X POST http://127.0.0.1:8080/api/device/register \
  -H 'Content-Type: application/json' \
  -d '{"deviceId":"tv-demo-12345678","name":"客厅电视"}'
```

用返回的 `bindCode` 走 `/api/auth/login`（MOCK）→ `/api/bind` → `/api/devices/{id}/grant`。

## 六、安全与上线检查

- `WX_SECRET`、MySQL 密码只放云托管环境变量；
- 设备令牌和每设备签名密钥使用随机值，电视端应存 Android Keystore；
- 绑定码 10 分钟有效，一次性；
- 授权最长 720 分钟，设备端还有 24 小时上限；
- 服务端按 openid 校验设备归属；
- 生产必须 HTTPS/WSS；
- 当前不启用收费，也不展示广告位；
- 建议加 IP/设备限流、审计日志和数据库备份；
- 本服务不是小米官方接口，不依赖米家账号。

## 七、后续 APK 接入

最终 APK 会读取构建时生成的 `remote_config.properties`（来自 `android/local.properties`）中的云托管域名，启动绑定码流程，保存设备 token/secret，连接 `wss://`。不再要求用户手动输入设备 ID 或 Token；本地模式不联网。

当前仓库的 `TVGuard-1.4.1-local.apk` 是本地回归包；合并远程模块后的统一 APK 将沿用同一包名和签名，只安装一次。

## 广告位（暂不接入）

小程序当前不展示广告位，也没有底部占位。后续需要时再按微信「流量主」流程接入官方 `<ad>` 组件，并在本地配置中增加广告位。
