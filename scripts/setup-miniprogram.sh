#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/miniprogram"
if [[ -f config.local.js ]]; then
  cp config.local.js config.js
  echo "config.js <- config.local.js"
elif [[ -f config.js ]]; then
  echo "config.js already exists; leaving it unchanged"
else
  cp config.example.js config.js
  echo "config.js <- config.example.js (fill in your cloud env/service/apiBase)"
fi
