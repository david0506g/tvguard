# 护苗屏锁工作区转移包

## 包内容

```text
TVGuard-workspace-source.zip
  完整的项目源码/脚本/文档/云部署/小程序/Windows/最新发布物
  不包含 android/tools（平台专用工具链）

TVGuard-toolchain-macos-arm64.zip
  android/tools 下的 JDK、Android SDK、TFLite、platform-tools
  仅适用于 Apple Silicon macOS（arm64）
```

## 重要安全提示

`android/release/` 内含：

- `tvguard-release.jks`：发布签名
- `keystore-password.txt`：签名密码

这是发布签名材料，**不要上传公开网盘、Git 仓库或聊天群**。转移时使用私密存储/局域网直传，转移完成后删除中间包。

## M6 / Apple Silicon 注意

当前工具链包已验证：

- JDK：`arm64`
- Android build-tools / platform-tools：Universal（arm64 + x86_64）
- macOS：Apple Silicon 原生运行

所以 M6 Mac 不需要 Rosetta；如果解压后遇到 Gatekeeper 拦截，确认包来源可信后执行：

```bash
xattr -dr com.apple.quarantine android/tools
```

如果 `java` 报 `Bad CPU type`，说明用错了工具链包（例如把 Intel 包解到了 arm64 Mac）。

## 同一台 Apple Silicon Mac 上恢复

```bash
# 1. 解压源码包
unzip TVGuard-workspace-source.zip -d /path/to/TVlock
cd /path/to/TVlock

# 2. 解压工具链到 android/ 下
unzip /path/to/TVGuard-toolchain-macos-arm64.zip -d android/

# 3. 编译 APK
cd android
./build.sh
```

成功输出：

```text
android/dist/TVGuard-2.1.3.apk
```

签名必须保持 `android/release/tvguard-release.jks` 不变。注意应用包名已改为 `com.muyang.tvguard`，不能覆盖旧包 `com.muyang.tvguard`；需要先卸载旧版再安装。

## 换平台/换电脑

如果新电脑不是 Apple Silicon macOS：

1. 只解压 `TVGuard-workspace-source.zip`；
2. 安装 JDK 17、Android SDK：
   - build-tools 35.0.0
   - platforms/android-35
   - platform-tools
3. 准备 LiteRT/TFLite 依赖，目录结构与当前 `android/tools/tflite` 保持一致；
4. 设置：
   ```bash
   export TVGUARD_TOOLS=/path/to/TVlock/android
   export TVGUARD_KEYSTORE=/path/to/TVlock/android/release/tvguard-release.jks
   export TVGUARD_KEYSTORE_PASSWORD_FILE=/path/to/TVlock/android/release/keystore-password.txt
   ```
5. 执行：
   ```bash
   cd android
   ./build.sh
   ```

`TVGUARD_TOOLS` 目录下必须有 `tools/`。如果工具链放在别处，可以把 `TVGUARD_TOOLS` 指向包含 `tools/` 的上级目录。

## Git / 云托管发布

源码包**不包含 `.git` 历史**，云托管自动部署仍使用 Gitee 仓库：

```text
git@gitee.com:david0506/tvguard.git
```

新电脑如果要继续发布云端：

1. clone 仓库，或把 `cloud/` 目录同步到仓库的 `cloud/` 路径；
2. 确认微信云托管仍从该仓库的 `cloud/` 目录部署；
3. 不要提交真实的 `WX_SECRET`、MySQL 密码、keystore。

## 微信云托管

云服务文件：

```text
cloud/
├── Dockerfile
├── server.js
├── package.json
├── package-lock.json
├── docker-compose.yml
├── sql/schema.sql
└── .env.example
```

部署前在云托管配置：

```text
MYSQL_URL=mysql://用户:密码@主机:3306/tvguard?charset=utf8mb4
WX_APPID=...
WX_SECRET=...
PUBLIC_WSS_URL=wss://tv.example.com/ws
MOCK_WECHAT=0
REQUIRE_ENTITLEMENT=0
```

不要把 `WX_SECRET`、MySQL 密码写进源码或小程序。

服务启动会 `initDb` 建表；MySQL 数据库本身需要先创建。

当前服务依赖 MySQL；部署前确认新环境已有可访问的 MySQL。

## 微信小程序

用微信开发者工具打开：

```text
miniprogram/
```

修改：

- `project.config.json` 的 `appid`
- `config.js` 的 `env`、`service`、`apiBase`

云托管环境 ID/服务名以新环境控制台为准。

## 安装助手（Windows / macOS）

### Windows

源码和说明：

```text
windows/native/main.c
windows/README.md
windows/build-native.sh
```

现成发布包：

```text
windows/TVGuard-Installer-Windows-x64.zip
```

重新打包：

```bash
cd windows
./build-native.sh ../android/dist/TVGuard-2.1.3.apk
```

`build-native.sh` 会下载 Windows platform-tools 并生成 zip；需要 `curl`、`unzip`、`zip`。

### macOS

源码和说明：

```text
macos/TVGuardInstaller/
macos/build-macos.sh
macos/README.md
```

现成发布包：

```text
macos/TVGuard-Installer-macOS.dmg   Developer ID 签名 + Apple 公证并 staple
macos/TVGuard-Installer-macOS.zip
```

重新构建（需要 Xcode Command Line Tools；公证需要 NOTARY_PROFILE）：

```bash
cd macos
NOTARY_PROFILE=your-notary-profile ./build-macos.sh ../android/dist/TVGuard-2.1.3.apk
```

## DeepSeek Harness

在新电脑打开工作区目录即可，不需要额外工程配置。

建议先验证：

```bash
cd android
./build.sh
```

再验证云服务语法：

```bash
node --check cloud/server.js
```

## 不包含

- Gitee/Git 提交历史（仓库仍是 `git@gitee.com:david0506/tvguard.git`）
- 云托管环境变量真实值
- 电视 ADB 私钥
- 模拟器/AVD
- 旧版本 APK
- 用户设备/绑定数据

## 校验

解压后核对：

```bash
shasum -a 256 android/dist/TVGuard-2.1.3.apk
cat android/dist/SHA256SUMS
```

当前 APK：

```text
android/dist/TVGuard-2.1.3.apk
```

如果新电脑重新编译，APK 哈希会变化（构建时间戳导致），但签名证书必须仍是：

```text
6f1ec914ec1f34734453c052991403bc976789f63942d6aa9f2ffe8c61b2300c
```
