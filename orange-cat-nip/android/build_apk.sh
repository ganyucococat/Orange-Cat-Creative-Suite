#!/usr/bin/env bash
# Build Orange Cat Nip V0.14Stable Android APK without Gradle/AndroidX.
# Toolchain (JDK 17 + Android platform 34 + build-tools 34.0.0) is kept inside
# ./toolchain and downloaded on first run if missing. Fully offline app;
# the build itself needs network only for that first toolchain download.
set -euo pipefail
cd "$(dirname "$0")"
TC="$PWD/toolchain"
SDK="$TC/sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
export JAVA_OPTS="-Xmx512m"

if [ ! -x "$TC/jdk/bin/java" ]; then
  echo "Downloading Temurin JDK 17..."
  mkdir -p "$TC/jdk"
  curl -sL -o "$TC/jdk17.tar.gz" \
    "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
  tar xzf "$TC/jdk17.tar.gz" -C "$TC/jdk" --strip-components=1
fi
export JAVA_HOME="$TC/jdk"
JAVA="$JAVA_HOME/bin/java"
"$JAVA" -version

if [ ! -f "$ANDROID_JAR" ]; then
  echo "Downloading Android platform 34..."
  curl -sL -o "$TC/platform.zip" https://dl.google.com/android/repository/platform-34-ext7_r03.zip
  mkdir -p "$SDK/platforms"
  python3 -c "import zipfile;zipfile.ZipFile('$TC/platform.zip').extractall('$SDK/platforms')"
fi
if [ ! -x "$BT/aapt2" ]; then
  echo "Downloading build-tools 34.0.0..."
  curl -sL -o "$TC/build-tools.zip" https://dl.google.com/android/repository/build-tools_r34-linux.zip
  mkdir -p "$SDK/build-tools" /tmp/bt-extract
  python3 -c "import zipfile;zipfile.ZipFile('$TC/build-tools.zip').extractall('/tmp/bt-extract')"
  mv /tmp/bt-extract/android-14 "$BT"
  chmod -R +x "$BT"
fi

rm -rf build && mkdir -p build/compiled build/classes build/dex build/gen

echo "== aapt2 compile/link =="
"$BT/aapt2" compile --dir res -o build/compiled/res.zip
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  -A assets \
  --java build/gen \
  --min-sdk-version 29 --target-sdk-version 34 \
  build/compiled/res.zip

echo "== javac =="
find src build/gen -name '*.java' > build/sources.txt
"$JAVA_HOME/bin/javac" -source 8 -target 8 -Xlint:-options -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d build/classes @build/sources.txt

echo "== d8 =="
"$JAVA" -Xmx512m -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --release --min-api 29 --lib "$ANDROID_JAR" \
  --output build/dex $(find build/classes -name '*.class')

echo "== package =="
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes.dex)
"$BT/zipalign" -f -p 4 build/with-dex.apk build/aligned.apk

# UPDATEABLE FOREVER (Cat, V0.13Stable): every release MUST be signed
# with this exact keystore + package com.cat.videotrimmer and a higher
# versionCode, or Android will refuse to install it as an update.
# Never regenerate/delete this key. See SIGNING.md.
KS="signing/video-trimmer.keystore"
if [ ! -f "$KS" ]; then
  echo "ERROR: $KS missing - refusing to generate a new signing key," >&2
  echo "a new key would break update installs. Restore it (SIGNING.md)." >&2
  exit 1
fi
"$JAVA" -Xmx512m -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out Nip-V0.14Stable.apk build/aligned.apk

echo "== verify =="
"$JAVA" -Xmx512m -cp "$BT/lib/apksigner.jar" com.android.apksigner.ApkSignerTool \
  verify --verbose --print-certs Nip-V0.14Stable.apk
"$BT/aapt2" dump badging Nip-V0.14Stable.apk | head -8
ls -lh Nip-V0.14Stable.apk
sha256sum Nip-V0.14Stable.apk
