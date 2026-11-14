#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
APK="$ROOT/dist/TVGuard-2.0.1.apk"
PKG="com.muyang.tvguard"
COMPONENT="$PKG/$PKG.LockAccessibilityService"
SERIAL="${ADB_SERIAL:-}"
ENABLE_A11Y=1

for arg in "$@"; do
  case "$arg" in
    --no-a11y) ENABLE_A11Y=0 ;;
    -s) ;;
    *) if [[ -z "$SERIAL" && "$arg" != -* ]]; then SERIAL="$arg"; fi ;;
  esac
done

if [[ -n "$SERIAL" ]]; then
  ADB=(adb -s "$SERIAL")
else
  ADB=(adb)
fi

if ! command -v adb >/dev/null 2>&1; then
  if [[ -x "$ROOT/tools/sdk/platform-tools/adb" ]]; then
    ADB=("$ROOT/tools/sdk/platform-tools/adb")
    if [[ -n "$SERIAL" ]]; then ADB+=(-s "$SERIAL"); fi
  else
    echo "未找到 adb，请安装 Android platform-tools 或设置 PATH。" >&2
    exit 1
  fi
fi

if [[ ! -f "$APK" ]]; then
  echo "未找到 $APK，请先运行 ./build.sh" >&2
  exit 1
fi

echo "== 已连接的设备 =="
"${ADB[@]}" devices -l

echo "== 安装 APK =="
"${ADB[@]}" install -r "$APK"

echo "== 基础授权 =="
"${ADB[@]}" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
"${ADB[@]}" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
"${ADB[@]}" shell pm grant "$PKG" android.permission.CAMERA 2>/dev/null || true
"${ADB[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true
"${ADB[@]}" shell appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true
"${ADB[@]}" shell dumpsys deviceidle whitelist "+$PKG" || true
"${ADB[@]}" shell am set-standby-bucket "$PKG" active 2>/dev/null || true
"${ADB[@]}" shell cmd appops set "$PKG" START_FOREGROUND allow 2>/dev/null || true
"${ADB[@]}" shell cmd appops set "$PKG" RUN_IN_BACKGROUND allow 2>/dev/null || true
for op in APP_AUTO_START APP_ASSOC_START AUTO_START ASSOC_START; do
  "${ADB[@]}" shell appops set "$PKG" "$op" allow >/dev/null 2>&1 || true
done

echo "== 快速复活：通知监听 + 无障碍自动恢复 =="
LISTENER="$PKG/$PKG.revival.RevivalListener"
"${ADB[@]}" shell cmd notification allow_listener "$LISTENER" 2>/dev/null || true
listeners="$("${ADB[@]}" shell settings get secure enabled_notification_listeners 2>/dev/null | tr -d '\r' || true)"
if [[ "$listeners" == "null" ]]; then listeners=""; fi
if [[ ":$listeners:" != *":$LISTENER:"* ]]; then
  if [[ -z "$listeners" ]]; then
    "${ADB[@]}" shell settings put secure enabled_notification_listeners "$LISTENER" >/dev/null 2>&1 || true
  else
    "${ADB[@]}" shell settings put secure enabled_notification_listeners "${listeners}:${LISTENER}" >/dev/null 2>&1 || true
  fi
fi
listeners="$("${ADB[@]}" shell settings get secure enabled_notification_listeners 2>/dev/null | tr -d '\r' || true)"
if [[ ":$listeners:" == *":$LISTENER:"* ]]; then
  echo "  通知监听：已授权"
else
  echo "  !! 通知监听未授权：快速复活不会生效，请在设置页检查或手动执行上述命令"
fi
if "${ADB[@]}" shell dumpsys package "$PKG" 2>/dev/null | grep -q 'WRITE_SECURE_SETTINGS: granted=true'; then
  echo "  WRITE_SECURE_SETTINGS：已授予"
else
  echo "  !! WRITE_SECURE_SETTINGS 未授予：无法自动恢复无障碍"
fi

if [[ "$ENABLE_A11Y" == "1" ]]; then
  echo "== 开启防逃逸看护（保留已有无障碍服务）=="
  current="$("${ADB[@]}" shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r' || true)"
  if [[ "$current" == "null" || -z "$current" ]]; then current=""; fi
  if [[ ":$current:" != *":$COMPONENT:"* ]]; then
    if [[ -z "$current" ]]; then
      current="$COMPONENT"
    else
      current="$current:$COMPONENT"
    fi
    "${ADB[@]}" shell settings put secure enabled_accessibility_services "$current" || true
  fi
  "${ADB[@]}" shell settings put secure accessibility_enabled 1 || true
fi

echo "== 启动初始化 =="
"${ADB[@]}" shell am start -n "$PKG/.MainActivity" || true

cat <<'EOF'

安装与授权已完成。

接下来请在电视上：
  1. 打开「电视守护」，设置 6 位密码。
  2. 点「立即锁定电视」。
  3. 锁屏按「菜单」进入设置，可添加允许时段 / 云端策略。
  4. 要使用人脸：连接支持 UVC 的 USB 摄像头，在「设置 → 本地人脸解锁」
     录入，然后开启「人脸解锁」。全部识别在电视本地完成，不上传照片/特征。
  5. 在系统的应用管理里允许「电视守护」自启动、后台运行、相机权限。
  6. 快速复活已由本脚本授权：通知监听 + WRITE_SECURE_SETTINGS。
     HyperOS 3 的待机强杀后，系统会重新绑定通知监听，电视守护借此复活并恢复无障碍。

不要尝试把电视守护设为默认桌面：HyperOS 3 有第三方桌面白名单，
set-home-activity 可能返回成功但不生效；停用 PatchWall 还可能导致黑屏。

若未自动开启无障碍，可在电视「设置 → 无障碍」中手动开启
「电视守护 · 防逃逸看护」，或在设置页里点对应按钮。

人脸数据清除：设置 → 本地人脸解锁 → 删除本地人脸数据
最终恢复：adb shell pm clear com.muyang.tvguard
EOF
