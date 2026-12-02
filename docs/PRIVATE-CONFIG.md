# 项目敏感配置导入导出

工具：[scripts/private_config.py](../scripts/private_config.py)

适用于 TVGuard，也适用于其他项目。归档内保存每个文件的**项目相对路径**、SHA-256 和大小，导入时按相对路径恢复；归档使用 OpenSSL AES-256-CBC + PBKDF2 加密。

## 使用

macOS 系统自带的 `/usr/bin/python3` 带 tkinter：

```bash
/usr/bin/python3 scripts/private_config.py
```

也可以命令行：

```bash
# 导出
/usr/bin/python3 scripts/private_config.py export \
  --project /path/to/project \
  --out /secure/TVGuard-private.private-backup

# 导入
/usr/bin/python3 scripts/private_config.py import \
  --project /path/to/project \
  --archive /secure/TVGuard-private.private-backup
```

需要 OpenSSL。归档密码不要放在命令参数里；脚本会交互输入，或 `--password-stdin` 读取一行。

## 文件如何选择

优先读项目根目录的 `.private-config.json`：

```json
{
  "include": ["local.properties", "config.local.js", "private/**/*"],
  "exclude": ["private/**/*.md"]
}
```

没有该文件时自动发现常见敏感文件：

- `.env*`、`local.properties`、`local.env`
- `config.local.*`、`project.private.config.json`
- `secrets.*`、`credentials.*`、`*.secret`
- `*.pem`、`*.key`、`*.jks`、`*.keystore`、`*.p12`、`*.pfx`
- `private/`、`.secrets/`、`secrets/`、`certs/`

自动跳过 `node_modules`、`build`、`dist`、`.git`、`android/tools` 等目录，以及 `*.example`、`*.sample`、`*.md`。

TVGuard 已经带有 [.private-config.json](../.private-config.json)，包含 Android 签名、远程地址、小程序配置、macOS 本地配置和 `private/` 下的证书。

## 证书

把需要安装的 PKCS#12 放到：

```text
private/certs/DeveloperID.p12
```

导出时会连同项目相对路径一起进归档。导入到 macOS 时会：

1. `security find-identity -v -p codesigning` 检查对应证书是否存在；
2. 文件名含 `developer` 的按 Developer ID Application 检查；
3. 不存在时提示输入 `.p12` 密码，并执行 `security import` 到登录钥匙串。

Android keystore（`.jks`）只复制到项目对应位置，不需要“安装”到系统钥匙串。

Apple 公证 profile 不是证书文件；新机器如没有 `tvguard-notary`，需要单独重建：

```bash
xcrun notarytool store-credentials "tvguard-notary" \
  --apple-id "<apple-id>" --team-id "XYKW2GEVH6"
```

## 导入行为

- 导入前备份项目里已存在的同名文件到 `~/.private-config-backups/<项目名>-<时间>/`；
- 导入文件权限设为 `600`；
- 路径必须是项目内相对路径，拒绝绝对路径、`..` 和符号链接；
- 每个文件先校验 SHA-256，再覆盖；
- 证书安装失败会记录日志，但不会撤销已经导入的配置文件。

## 给其他项目用

两种方式：

1. 把 `scripts/private_config.py` 复制到其他项目；
2. 直接在本仓库运行，把 `--project` 指向其他项目。

其他项目建议增加自己的 `.private-config.json`；没有也可以依赖自动发现。不要把归档、`private/` 或导出的 `.private-backup` 提交到 git。
