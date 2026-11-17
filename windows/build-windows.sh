#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${1:-$ROOT/dist/TVGuard-2.1.3.apk}"
WORK="$HERE/.build"
OUT="$HERE/TVGuard-Installer-Windows-x64"
ZIP="$HERE/TVGuard-Installer-Windows-x64.zip"
ELECTRON_ZIP="$HERE/.cache/electron-v34.0.0-win32-x64.zip"
ADB_ZIP="$HERE/.cache/platform-tools-latest-windows.zip"

if [[ ! -f "$APK" ]]; then
  echo "APK not found: $APK" >&2
  exit 1
fi
mkdir -p "$HERE/.cache"
if [[ ! -f "$ELECTRON_ZIP" ]]; then
  curl -fL --max-time 300 -o "$ELECTRON_ZIP" \
    https://github.com/electron/electron/releases/download/v34.0.0/electron-v34.0.0-win32-x64.zip
fi
if [[ ! -f "$ADB_ZIP" ]]; then
  curl -fL --max-time 120 -o "$ADB_ZIP" \
    https://dl.google.com/android/repository/platform-tools-latest-windows.zip
fi

rm -rf "$WORK" "$OUT"
mkdir -p "$WORK/electron" "$WORK/adb"
unzip -q "$ELECTRON_ZIP" -d "$WORK/electron"
unzip -q "$ADB_ZIP" -d "$WORK/adb"

cp -R "$HERE/app" "$WORK/electron/resources/app"
mkdir -p "$WORK/electron/resources/adb"
cp "$WORK/adb/platform-tools/adb.exe" \
   "$WORK/adb/platform-tools/AdbWinApi.dll" \
   "$WORK/adb/platform-tools/AdbWinUsbApi.dll" \
   "$WORK/adb/platform-tools/libwinpthread-1.dll" \
   "$WORK/adb/platform-tools/NOTICE.txt" \
   "$WORK/electron/resources/adb/"
cp "$APK" "$WORK/electron/resources/TVGuard-2.1.3.apk"
rm -rf "$WORK/electron/resources/default_app.asar"
if [[ ! -f "$WORK/electron/electron.exe" ]]; then
  echo "electron.exe missing" >&2
  exit 1
fi
mv "$WORK/electron" "$OUT"
mv "$OUT/electron.exe" "$OUT/TVGuardInstaller.exe"
chmod +x "$OUT/TVGuardInstaller.exe" || true
cp "$HERE/README.md" "$OUT/README.txt"
rm -f "$ZIP"
(cd "$HERE" && zip -q -9 -r "$ZIP" "$(basename "$OUT")")

echo "Packaged: $OUT"
echo "Zip:      $ZIP"
echo "Output:  $OUT/TVGuardInstaller.exe"
