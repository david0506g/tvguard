#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
# Default to a checkout that contains tools/ next to this project. In the Git
# repository set TVGUARD_TOOLS to the local TVlock checkout that has tools/.
# Some checkouts keep the toolchain one level up at the workspace root
# (../tools), so fall back to that when android/tools is absent.
if [[ -n "${TVGUARD_TOOLS:-}" ]]; then
  TOOLS_BASE="$TVGUARD_TOOLS"
elif [[ -d "$ROOT/tools" ]]; then
  TOOLS_BASE="$ROOT"
elif [[ -d "$ROOT/../tools" ]]; then
  TOOLS_BASE="$(cd "$ROOT/.." && pwd)"
else
  TOOLS_BASE="$ROOT"
fi
JAVA_HOME="$TOOLS_BASE/tools/amazon-corretto-17.jdk/Contents/Home"
SDK="$TOOLS_BASE/tools/sdk"
BT="$SDK/build-tools/35.0.0"
TF_API="$TOOLS_BASE/tools/tflite/litertapi232/classes.jar"
TF_RUNTIME="$TOOLS_BASE/tools/tflite/litert232/classes.jar"
ASSETS="$ROOT/app/src/main/assets"
TF_JNI="$TOOLS_BASE/tools/tflite/jni232/jni"
AJAR="$SDK/platforms/android-35/android.jar"
LIBS="$ROOT/libs"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
BUILD="$ROOT/build"
DIST="$ROOT/dist"
KEYSTORE="${TVGUARD_KEYSTORE:-$ROOT/release/tvguard-release.jks}"
KS_PASS_FILE="${TVGUARD_KEYSTORE_PASSWORD_FILE:-$ROOT/release/keystore-password.txt}"
mkdir -p "$BUILD" "$DIST"
rm -rf "$BUILD/res.zip" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/native" "$BUILD/base.apk" "$BUILD/aligned.apk"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/res.zip"

echo "[2/6] aapt2 link"
"$BT/aapt2" link -o "$BUILD/base.apk" \
  -I "$AJAR" \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --auto-add-overlay \
  -A "$ASSETS" \
  -R "$BUILD/res.zip"

echo "[3/6] javac"
find "$ROOT/app/src/main/java" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -bootclasspath "$AJAR:$BT/core-lambda-stubs.jar" \
  -classpath "$TF_API:$TF_RUNTIME:$LIBS/*" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "[4/6] d8"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8" --lib "$AJAR" --min-api 23 --output "$BUILD/dex" @"$BUILD/classes.txt" "$TF_API" "$TF_RUNTIME" "$LIBS"/*.jar
(cd "$BUILD/dex" && zip -qj "$BUILD/base.apk" classes.dex)
mkdir -p "$BUILD/native/lib/arm64-v8a" "$BUILD/native/lib/armeabi-v7a"
cp "$TF_JNI/arm64-v8a/libLiteRt.so" "$BUILD/native/lib/arm64-v8a/"
cp "$TF_JNI/armeabi-v7a/libLiteRt.so" "$BUILD/native/lib/armeabi-v7a/"
(cd "$BUILD/native" && zip -q -0 -r "$BUILD/base.apk" lib)

echo "[5/6] zipalign"
"$BT/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

if [[ ! -f "$KEYSTORE" ]]; then
  echo "Missing release keystore: $KEYSTORE" >&2
  echo "Set TVGUARD_KEYSTORE to the existing tvguard-release.jks; do not create a new key for updates." >&2
  exit 1
fi
if [[ -n "${TVGUARD_KEYSTORE_PASSWORD:-}" ]]; then
  KS_PASS="$TVGUARD_KEYSTORE_PASSWORD"
elif [[ -f "$KS_PASS_FILE" ]]; then
  KS_PASS="$(cat "$KS_PASS_FILE")"
else
  echo "Missing keystore password file: $KS_PASS_FILE" >&2
  echo "Set TVGUARD_KEYSTORE_PASSWORD or TVGUARD_KEYSTORE_PASSWORD_FILE." >&2
  exit 1
fi
echo "[6/6] apksigner"
OUT="$DIST/TVGuard-2.1.3.apk"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-key-alias tvguard \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$OUT" "$BUILD/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$OUT" | head -20
ls -lh "$OUT"
echo "APK: $OUT"
