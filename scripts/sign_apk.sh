#!/usr/bin/env bash
# Signs build-apk/aligned.apk with a release keystore.
#   KALIBOX_RELEASE=1 scripts/build_apk.sh
#   scripts/sign_apk.sh ~/kalibox-release.jks
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
[[ $# = 1 && -f "$1" ]] || { echo "usage: scripts/sign_apk.sh KEYSTORE" >&2; exit 2; }
IN="$ROOT/build-apk/aligned.apk"
OUT="$ROOT/build-apk/KaliBox-release.apk"
[[ -f "$IN" ]] || { echo "Run scripts/build_apk.sh first" >&2; exit 1; }
if "$BT/aapt2" dump badging "$IN" | grep -q application-debuggable; then
  echo "This is a debug build. Build it with KALIBOX_RELEASE=1." >&2
  exit 1
fi
"$BT/apksigner" sign --ks "$1" ${KALIBOX_KS_PASS:+--ks-pass env:KALIBOX_KS_PASS} --out "$OUT" "$IN"
"$BT/apksigner" verify --print-certs "$OUT" | grep -E "certificate (DN|SHA-256)"
echo "[apk] $OUT"
