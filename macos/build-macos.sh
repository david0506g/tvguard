#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APK="${1:-$ROOT/android/dist/TVGuard-2.1.3.apk}"
ADB_BIN="${ADB_BIN:-$ROOT/android/tools/sdk/platform-tools/adb}"
SRC="$HERE/TVGuardInstaller"
BUILD="$HERE/build"
APP="$BUILD/TVGuardInstaller.app"
ZIP="$HERE/TVGuard-Installer-macOS.zip"
ICON="$ROOT/android/design/icon/humiao-pinglock-1024.png"

if [[ ! -f "$APK" ]]; then
  echo "APK not found: $APK" >&2
  exit 1
fi
if [[ ! -x "$ADB_BIN" ]]; then
  echo "adb not found: $ADB_BIN" >&2
  exit 1
fi
if ! command -v swiftc >/dev/null 2>&1; then
  echo "swiftc missing; install Xcode Command Line Tools" >&2
  exit 1
fi

rm -rf "$BUILD"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/runtime/adb"

echo "[1/5] compile universal binary"
for arch in arm64 x86_64; do
  swiftc -O -swift-version 5 -target "${arch}-apple-macos12.0" \
    -framework SwiftUI -framework AppKit \
    "$SRC"/*.swift -o "$BUILD/TVGuardInstaller-$arch"
done
lipo -create "$BUILD/TVGuardInstaller-arm64" "$BUILD/TVGuardInstaller-x86_64" \
  -output "$APP/Contents/MacOS/TVGuardInstaller"
chmod +x "$APP/Contents/MacOS/TVGuardInstaller"

echo "[2/5] bundle Info.plist and icon"
cp "$SRC/Info.plist" "$APP/Contents/Info.plist"
if [[ -f "$ICON" ]]; then
  ICONSET="$BUILD/AppIcon.iconset"
  mkdir -p "$ICONSET"
  for size in 16 32 128 256 512; do
    sips -z "$size" "$size" "$ICON" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
    sips -z $((size * 2)) $((size * 2)) "$ICON" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
  done
  iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
fi

echo "[3/5] bundle adb and APK"
cp "$ADB_BIN" "$APP/Contents/Resources/runtime/adb/adb"
chmod +x "$APP/Contents/Resources/runtime/adb/adb"
cp "$APK" "$APP/Contents/Resources/runtime/TVGuard-2.1.3.apk"

echo "[4/5] ad-hoc sign and self-test"
codesign --force --sign - "$APP/Contents/Resources/runtime/adb/adb" >/dev/null 2>&1 || true
codesign --force --deep --sign - "$APP" >/dev/null
codesign --verify --deep --strict "$APP"
"$APP/Contents/MacOS/TVGuardInstaller" --self-test

echo "[5/5] package"
rm -f "$ZIP"
ditto -c -k --norsrc --noextattr --keepParent "$APP" "$ZIP"
ls -lh "$ZIP"
shasum -a 256 "$ZIP"
echo "APP: $APP"
echo "ZIP: $ZIP"
