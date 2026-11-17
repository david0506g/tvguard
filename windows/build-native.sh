#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${1:-$ROOT/dist/TVGuard-2.1.3.apk}"
ADB_ZIP="$HERE/.cache/platform-tools-latest-windows.zip"
WORK="$HERE/.native-build"
OUT="$HERE/TVGuard-Installer-Windows-x64"
ZIP="$HERE/TVGuard-Installer-Windows-x64.zip"

if [[ ! -f "$APK" ]]; then echo "APK not found: $APK" >&2; exit 1; fi
if [[ ! -f "$HERE/native/TVGuardInstaller.exe" ]]; then echo "native/TVGuardInstaller.exe missing" >&2; exit 1; fi
mkdir -p "$HERE/.cache"
if [[ ! -f "$ADB_ZIP" ]]; then
  curl -fL --max-time 120 -o "$ADB_ZIP" https://dl.google.com/android/repository/platform-tools-latest-windows.zip
fi
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK" "$OUT/runtime/adb" "$OUT/docs"
unzip -q "$ADB_ZIP" -d "$WORK"
cp "$WORK/platform-tools/adb.exe" \
   "$WORK/platform-tools/AdbWinApi.dll" \
   "$WORK/platform-tools/AdbWinUsbApi.dll" \
   "$WORK/platform-tools/libwinpthread-1.dll" \
   "$WORK/platform-tools/NOTICE.txt" \
   "$OUT/runtime/adb/"
cp "$APK" "$OUT/runtime/TVGuard-2.1.3.apk"
cp "$HERE/native/TVGuardInstaller.exe" "$OUT/TVGuardInstaller.exe"
cp "$HERE/README.md" "$OUT/docs/README.txt"
rm -f "$ZIP"
(cd "$HERE" && zip -q -9 -r "$ZIP" "$(basename "$OUT")")
echo "Packaged: $OUT"
echo "Zip:      $ZIP"
