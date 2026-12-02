#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"

# Local signing/notarization settings (git-ignored). Copy local.env.example to
# local.env and fill in your identity/profile; do not put Apple passwords in it.
if [[ -f "$HERE/local.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$HERE/local.env"
  set +a
fi
APK="${1:-$ROOT/android/dist/TVGuard-2.1.4.apk}"
ADB_BIN="${ADB_BIN:-$ROOT/android/tools/sdk/platform-tools/adb}"
SIGN_IDENTITY="${SIGN_IDENTITY:-}"
NOTARY_PROFILE="${NOTARY_PROFILE:-}"
SRC="$HERE/TVGuardInstaller"
BUILD="$HERE/build"
APP="$BUILD/TVGuardInstaller.app"
DMG="$HERE/TVGuard-Installer-macOS.dmg"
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

if [[ -z "$SIGN_IDENTITY" ]]; then
  SIGN_IDENTITY="$(security find-identity -v -p codesigning 2>/dev/null \
    | sed -n 's/.*"\(Developer ID Application:.*\)"/\1/p' | head -1)"
fi

rm -rf "$BUILD"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/runtime/adb"

echo "[1/7] compile universal binary"
for arch in arm64 x86_64; do
  swiftc -O -swift-version 5 -target "${arch}-apple-macos12.0" \
    -framework SwiftUI -framework AppKit \
    "$SRC"/*.swift -o "$BUILD/TVGuardInstaller-$arch"
done
lipo -create "$BUILD/TVGuardInstaller-arm64" "$BUILD/TVGuardInstaller-x86_64" \
  -output "$APP/Contents/MacOS/TVGuardInstaller"
chmod +x "$APP/Contents/MacOS/TVGuardInstaller"

echo "[2/7] bundle Info.plist and icon"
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

echo "[3/7] bundle adb and APK"
cp "$ADB_BIN" "$APP/Contents/Resources/runtime/adb/adb"
chmod +x "$APP/Contents/Resources/runtime/adb/adb"
cp "$APK" "$APP/Contents/Resources/runtime/TVGuard-2.1.4.apk"

echo "[4/7] sign"
if [[ -n "$SIGN_IDENTITY" ]]; then
  echo "  identity: $SIGN_IDENTITY"
  codesign --force --options runtime --timestamp \
    --sign "$SIGN_IDENTITY" "$APP/Contents/Resources/runtime/adb/adb"
  codesign --force --options runtime --timestamp \
    --sign "$SIGN_IDENTITY" "$APP"
else
  echo "  no Developer ID Application identity; using ad-hoc signature"
  codesign --force --deep --sign - "$APP"
fi
codesign --verify --deep --strict --verbose=2 "$APP"
"$APP/Contents/MacOS/TVGuardInstaller" --self-test

if [[ -n "$NOTARY_PROFILE" ]]; then
  echo "[5/7] notarize app"
  SUBMIT_ZIP="$BUILD/TVGuardInstaller-notarize.zip"
  ditto -c -k --norsrc --noextattr --keepParent "$APP" "$SUBMIT_ZIP"
  xcrun notarytool submit "$SUBMIT_ZIP" --keychain-profile "$NOTARY_PROFILE" --wait
  xcrun stapler staple "$APP"
  xcrun stapler validate "$APP"
else
  echo "[5/7] skip notarization (set NOTARY_PROFILE to enable)"
fi

echo "[6/7] build dmg (drag to Applications)"
DMGROOT="$BUILD/dmgroot"
mkdir -p "$DMGROOT"
ditto "$APP" "$DMGROOT/TVGuardInstaller.app"
ln -s /Applications "$DMGROOT/Applications"
rm -f "$DMG"
hdiutil create -quiet -volname "TVGuard 安装助手" -srcfolder "$DMGROOT" \
  -ov -format UDZO "$DMG"
if [[ -n "$SIGN_IDENTITY" ]]; then
  codesign --force --timestamp --sign "$SIGN_IDENTITY" "$DMG"
fi

if [[ -n "$NOTARY_PROFILE" ]]; then
  echo "[7/7] notarize dmg"
  xcrun notarytool submit "$DMG" --keychain-profile "$NOTARY_PROFILE" --wait
  xcrun stapler staple "$DMG"
  xcrun stapler validate "$DMG"
  echo "Gatekeeper assessment:"
  spctl --assess --type execute --verbose=4 "$APP" || true
  spctl --assess --type open --context context:primary-signature --verbose=4 "$DMG" || true
else
  echo "[7/7] skip dmg notarization"
fi

# Rebuild the portable zip from the (possibly stapled) app.
ditto -c -k --norsrc --noextattr --keepParent "$APP" "$ZIP"

echo
ls -lh "$DMG" "$ZIP"
shasum -a 256 "$DMG" "$ZIP"
echo "APP: $APP"
echo "DMG: $DMG"
echo "ZIP: $ZIP"
