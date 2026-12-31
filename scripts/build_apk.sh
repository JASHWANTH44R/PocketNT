#!/usr/bin/env bash
# Builds KaliBox APK without Gradle: aapt2, javac, d8, zipalign, apksigner.
# Packages build/android-arm64/lib*.so into lib/arm64-v8a/.
# KALIBOX_APP_ID=io.github.jashwanth44r.kalibox.dev allows side-by-side installs.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
PLATFORM="$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)"
ANDROID_JAR="$PLATFORM/android.jar"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"

NATIVE_OUT="$ROOT/build/android-arm64"
if [[ ! -f "$NATIVE_OUT/libproot.so" || ! -f "$NATIVE_OUT/libproot-loader.so" || \
      ! -f "$NATIVE_OUT/libkaliextract.so" || ! -f "$NATIVE_OUT/libkalibox_pty.so" || \
      ! -f "$NATIVE_OUT/libkalibox_term.so" || ! -f "$NATIVE_OUT/libkalibox_vnc.so" ]]; then
  "$ROOT/scripts/build_native.sh"
fi

OUT="$ROOT/build-apk"
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/apk/lib/arm64-v8a"

ID="${KALIBOX_APP_ID:-io.github.jashwanth44r.kalibox}"
sed -E "s/io\.github\.jashwanth44r\.kalibox\.documents\"/$ID.documents\"/" \
  "$ROOT/app/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"

"$BT/aapt2" compile --dir "$ROOT/app/res" -o "$OUT/res/compiled.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  --rename-manifest-package "$ID" \
  --java "$OUT/gen" \
  $([[ -n "${KALIBOX_RELEASE:-}" ]] || echo --debug-mode) \
  "$OUT/res/compiled.zip"

"$JAVAC" --release 17 -Xlint:deprecation -classpath "$ANDROID_JAR" -d "$OUT/classes" \
  $(find "$ROOT/app/src" "$OUT/gen" -name '*.java')

"$BT/d8" --release --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

[[ ! -f "$PLATFORM/data/api-versions.xml" ]] ||
  "$ROOT/scripts/check_api.py" "$BT/dexdump" "$PLATFORM/data/api-versions.xml" "$OUT/dex/classes.dex"

cp "$NATIVE_OUT"/libproot.so \
   "$NATIVE_OUT"/libproot-loader.so \
   "$NATIVE_OUT"/libkaliextract.so \
   "$NATIVE_OUT"/libkalibox_pty.so \
   "$NATIVE_OUT"/libkalibox_term.so \
   "$NATIVE_OUT"/libkalibox_vnc.so \
   "$OUT/apk/lib/arm64-v8a/"

cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes.dex)
(cd "$OUT/apk" && zip -q -X -r "$OUT/unsigned.apk" lib)

"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="${KALIBOX_KEYSTORE:-$HOME/.android/debug.keystore}"
if [[ ! -f "$KS" && -z "${KALIBOX_KEYSTORE:-}" ]]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 365 -dname "CN=Android Debug"
fi

"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:${KALIBOX_KS_PASS:-android}" \
  --out "$OUT/KaliBox.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/KaliBox.apk"
echo "[apk] $OUT/KaliBox.apk ($(du -h "$OUT/KaliBox.apk" | cut -f1))"
