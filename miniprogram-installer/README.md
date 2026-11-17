# TVGuard 局域网安装实验版

这是一个**独立实验小程序**，不修改现有的「护苗屏锁」正式小程序。

## 原理

```text
小程序 wx.createTCPSocket
  → 电视 IP:5555
  → ADB CNXN / AUTH / RSA
  → 电视允许调试
  → 选择手机里的 APK
  → ADB exec:pm install -r -g -S <size> 流式安装
```

## 使用

1. 用微信开发者工具导入本目录；
2. 把 `project.config.json` 的 `appid` 换成自己的小程序 AppID（当前为 `touristappid`，仅本地测试）；
3. 手机和电视连接同一个局域网；
4. 电视打开 ADB 调试；
5. 在微信「文件传输助手」里发送 `TVGuard-2.1.3.apk`；
6. 小程序输入电视 IP，先点「连接电视」；
7. 电视弹出调试授权时，用遥控器允许；
8. 点「选择 APK 并安装」，从聊天文件里选择 APK。

## 限制

- `wx.createTCPSocket` 需要较新的微信基础库，且不同平台支持情况不同；
- 目前主要按 Android 手机验证，iOS 局域网 TCP 能力需真机确认；
- 电视必须和手机同一 Wi-Fi，路由器不能开 AP 隔离；
- 未实现 `adb pair` 配对码流程，适用于电视直接开放 5555 的传统 ADB；
- ADB 私钥固定在 `lib/adbkey.js`，只适合实验，不适合正式发布；
- 只能安装，暂未做权限授予、启动和卸载；
- 小程序审核对“设备管理 / ADB / 安装 APK”类功能风险很高，不建议直接上架正式版。

## 当前验证状态

- 已在 Android 模拟器上用同一套 JS ADB 协议跑通 13.9MB APK 的 `exec:pm install -r -g -S` 流式安装；
- 安装后用 `pm path com.muyang.tvguard` 校验成功；
- 尚未在真实小米电视上验证 RSA 授权弹窗和 Wi-Fi 链路；
- 尚未在小程序真机上验证 `wx.createTCPSocket`（电脑 DevTools 不能测局域网 TCP）。
