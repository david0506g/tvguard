#!/usr/bin/env bash
# Runs the pure-Java tests that do not need Android or a device.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-$ROOT/tools/amazon-corretto-17.jdk/Contents/Home}"
if [[ ! -x "$JAVA_HOME/bin/javac" ]]; then
  echo "javac not found; set JAVA_HOME" >&2
  exit 1
fi
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$OUT" \
  "$ROOT/app/src/main/java/com/muyang/tvguard/WindowMath.java" \
  "$ROOT/app/src/main/java/com/muyang/tvguard/DeadlinePolicy.java" \
  "$ROOT/tests/com/muyang/tvguard/WindowMathTest.java" \
  "$ROOT/tests/com/muyang/tvguard/DeadlinePolicyTest.java"
"$JAVA_HOME/bin/java" -cp "$OUT" com.muyang.tvguard.WindowMathTest
"$JAVA_HOME/bin/java" -cp "$OUT" com.muyang.tvguard.DeadlinePolicyTest
