#!/bin/bash
# Orange Catbox manual build (no Gradle): aapt2 -> javac -> d8 -> zipalign -> apksigner
# toolchain/ is a local symlink to the shared Orange Cat toolchain (JDK 17 +
# Android SDK 34 + signing keystore); it is not part of the repo snapshot.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="$PWD/toolchain/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$PWD/toolchain/android-sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
OUT="$PWD/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" app/res/mipmap-xxxhdpi

# launcher icon: Cat's new icon 'Orange Catbox.png' (orange-cat-icons/extracted_reduced/),
# resized 1000x1000 -> 192x192 into app/res/mipmap-xxxhdpi/ic_launcher.png
mkdir -p app/res/mipmap-xxxhdpi

"$BT/aapt2" compile --no-crunch --dir app/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest app/AndroidManifest.xml "$OUT/res.zip" \
  --java "$OUT/gen" --min-sdk-version 29 --target-sdk-version 34

find app/src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 17 -target 17 -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

"$BT/d8" --lib "$ANDROID_JAR" --min-api 29 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex && cd ../..
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks toolchain/debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out Orange-Catbox-0.07Stable.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs Orange-Catbox-0.07Stable.apk | head -2 || true
"$BT/aapt2" dump badging Orange-Catbox-0.07Stable.apk | head -3 || true
ls -la Orange-Catbox-0.07Stable.apk
sha256sum Orange-Catbox-0.07Stable.apk
