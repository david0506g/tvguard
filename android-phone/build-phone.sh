#!/usr/bin/env bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
TOOLS="${TVGUARD_TOOLS:-$ROOT/android/tools}"
JAVA_HOME="$TOOLS/amazon-corretto-17.jdk/Contents/Home"
SDK="$TOOLS/sdk"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
LIBS="$HERE/libs"
BUILD="$HERE/build"
DIST="$HERE/dist"
KEYSTORE="${TVGUARD_KEYSTORE:-$ROOT/android/release/tvguard-release.jks}"
KS_PASS_FILE="${TVGUARD_KEYSTORE_PASSWORD_FILE:-$ROOT/android/release/keystore-password.txt}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$HERE/AndroidManifest.xml" | head -n 1)"
OUT="$DIST/TVGuard-Android-Installer-$VERSION.apk"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$DIST"
echo "[1/5] resources"
"$BT/aapt2" compile --dir "$HERE/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$AJAR" \
  --manifest "$HERE/AndroidManifest.xml" --java "$BUILD/gen" \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code 2 --version-name "$VERSION" "$BUILD/res.zip"
echo "[2/5] java"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 \
  -classpath "$AJAR:$LIBS/*" -d "$BUILD/classes" \
  $(find "$HERE/src" -name '*.java') \
  $(find "$BUILD/gen" -name 'R.java')
"$JAVA_HOME/bin/jar" cf "$BUILD/classes.jar" -C "$BUILD/classes" .
echo "[3/5] dex"
"$BT/d8" --min-api 26 --lib "$AJAR" --output "$BUILD/dex" \
  "$BUILD/classes.jar" "$LIBS"/*.jar
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
( cd "$BUILD/dex" && zip -q -j "$BUILD/unsigned.apk" classes*.dex )
"$BT/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
echo "[4/5] sign"
if [[ -n "${TVGUARD_KEYSTORE_PASSWORD:-}" ]]; then
  KS_PASS="$TVGUARD_KEYSTORE_PASSWORD"
elif [[ -f "$KS_PASS_FILE" ]]; then
  KS_PASS="$(cat "$KS_PASS_FILE")"
else
  echo "Missing keystore password" >&2; exit 1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias tvguard \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT" "$BUILD/aligned.apk"
echo "[5/5] verify"
"$BT/apksigner" verify --verbose --print-certs "$OUT" | head -12
ls -lh "$OUT"
echo "APK: $OUT"
