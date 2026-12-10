# 云服务器部署（Caddy + Docker）

当前 `example.com` 使用这套结构：

```text
Internet
  ↓
宿主机 Caddy :80/:443（自动 HTTPS）
  ├── 127.0.0.1:3000 → tvguard 容器（SQLite volume）
  └── /srv/blog      → 静态博客
```

## 组件

- 入口：宿主机 Caddy，自动申请/续期证书；
- 应用：Docker Compose，Node 24 Alpine；
- 数据库：TVGuard 使用 SQLite，挂载 `/srv/app/data` 到容器 `/data`；
- 只发布 `127.0.0.1:3000`，公网只开 80/443。

## Caddy

配置文件：[deploy/Caddyfile](../deploy/Caddyfile)

```bash
apt-get install -y caddy
install -m 644 deploy/Caddyfile /etc/caddy/Caddyfile
install -d -o caddy -g caddy -m 755 /var/log/caddy
caddy validate --config /etc/caddy/Caddyfile
systemctl enable --now caddy
```

- 证书：`/var/lib/caddy`
- 日志：`/var/log/caddy`
- 管理 API：`localhost:2019`
- 不再使用 nginx / certbot；旧服务已 disabled，保留用于回滚。

## TVGuard 容器

```bash
cd /srv/app/tvguard
docker compose -f docker-compose.prod.yml up -d --build
```

生产文件：[cloud/docker-compose.prod.yml](../cloud/docker-compose.prod.yml)

- 容器 UID/GID：`999:989`（可用 `TVGUARD_UID`/`TVGUARD_GID` 覆盖）
- SQLite：`/srv/app/data` → `/data`，`SQLITE_URL=sqlite:/data/tvguard.db`
- 端口：`127.0.0.1:3000:3000`
- 资源限制：默认 256MB
- `restart: unless-stopped`

### 数据迁移

迁移前做 SQLite 在线备份：

```bash
sqlite3 /srv/app/data/tvguard.db \
  ".backup /srv/app/backup/tvguard-pre-docker.db"
systemctl stop tvguard.service
cp backup 到 /srv/app/data/tvguard.db
rm -f /srv/app/data/tvguard.db-shm /srv/app/data/tvguard.db-wal
docker compose -f docker-compose.prod.yml up -d
```

本次迁移已完成：`tvguard.service`、`nginx`、`certbot.timer` 已 disable；容器和 Caddy 正常。

## 常用检查

```bash
curl https://api.example.com/health
docker inspect --format '{{.State.Status}} {{.State.Health.Status}}' tvguard
systemctl status caddy --no-pager
docker logs --tail 50 tvguard
```

## 回滚

```bash
systemctl stop caddy
systemctl start nginx
systemctl enable nginx
# 容器还在 3000，nginx 原配置仍可反代
```

或者：

```bash
docker compose -f docker-compose.prod.yml down
systemctl enable --now tvguard
```

## 备份

- SQLite：`/srv/app/data/tvguard.db`
- Caddy 证书/状态：`/var/lib/caddy`
- Compose/环境文件：`/srv/app/tvguard/.env`、`docker-compose.prod.yml`
- 证书不再由 certbot 管理。
