#!/usr/bin/env bash
# Build Orange Cat Remix V0.15Lite Android APK without Gradle/AndroidX.
# Reuses the Video Trimmer Android toolchain (JDK 17 + platform 34 +
# build-tools 34.0.0) at ../../video-trimmer/android/toolchain.
set -euo pipefail
cd "$(dirname "$0")"
TC="$(cd ../../video-trimmer/android/toolchain && pwd)"
SDK="$TC/sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
export JAVA_HOME="$TC/jdk"
JAVA="$JAVA_HOME/bin/java"
"$JAVA" -version
[ -f "$ANDROID_JAR" ] && [ -x "$BT/aapt2" ] || { echo "ERROR: trimmer toolchain missing at $TC" >&2; exit 1; }

rm -rf build && mkdir -p build/compiled build/classes build/dex build/gen
echo "== aapt2 compile/link =="
"$BT/aapt2" compile --dir res -o build/compiled/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml -A assets --java build/gen \
  --min-sdk-version 29 --target-sdk-version 34 build/compiled/res.zip
echo "== javac =="
find src build/gen -name '*.java' > build/sources.txt
"$JAVA_HOME/bin/javac" -source 8 -target 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$ANDROID_JAR" -d build/classes @build/sources.txt
echo "== d8 =="
"$JAVA" -Xmx512m -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --release --min-api 29 --lib "$ANDROID_JAR" \
  --output build/dex $(find build/classes -name '*.class')
echo "== package =="
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes.dex)
"$BT/zipalign" -f -p 4 build/with-dex.apk build/aligned.apk

# UPDATEABLE FOREVER: every release MUST use this exact keystore +
# package com.cat.episodetomontage and a higher versionCode.
# Never regenerate/delete this key. See SIGNING.md.
KS="signing/episode-to-montage.keystore"
if [ ! -f "$KS" ]; then
  echo "ERROR: $KS missing - refusing to generate a new signing key," >&2
  echo "a new key would break update installs. Restore it (SIGNING.md)." >&2
  exit 1
fi
"$JAVA" -Xmx512m -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out Remix-V0.15Lite.apk build/aligned.apk
echo "== verify =="
"$JAVA" -Xmx512m -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool \
  verify --verbose --print-certs Remix-V0.15Lite.apk
"$BT/aapt2" dump badging Remix-V0.15Lite.apk | head -8
"$BT/aapt2" dump permissions Remix-V0.15Lite.apk || true
ls -lh Remix-V0.15Lite.apk
sha256sum Remix-V0.15Lite.apk
