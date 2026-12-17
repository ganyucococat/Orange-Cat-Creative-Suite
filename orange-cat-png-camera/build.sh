#!/bin/bash
# OrangeCatPng manual build (no Gradle): aapt2 -> javac -> d8 -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="$PWD/toolchain/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$PWD/toolchain/android-sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
OUT="$PWD/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

# launcher icon (generated orange square with cat-ear triangles via PNG from python)
mkdir -p app/res/mipmap-xxxhdpi
python3 - <<'PY'
import struct, zlib
W=H=192
def px(x,y):
    # orange background, darker ears, white muzzle-ish centre
    if (x<56 and y<56 and x+y>28) or (x>W-56 and y<56 and (W-x)+y>28):
        return (255,121,0,255)
    if 56<x<136 and 80<y<160:
        return (255,121,0,255)
    return (23,16,46,255)
raw=b''.join(b'\x00'+b''.join(struct.pack('4B',*px(x,y)) for x in range(W)) for y in range(H))
def chunk(t,d):
    c=struct.pack('>I',len(d))+t+d
    return c+struct.pack('>I',zlib.crc32(t+d)&0xffffffff)
png=b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',W,H,8,6,0,0,0))+chunk(b'IDAT',zlib.compress(raw))+chunk(b'IEND',b'')
open('app/res/mipmap-xxxhdpi/ic_launcher.png','wb').write(png)
PY
grep -q ic_launcher app/AndroidManifest.xml || \
  sed -i 's|android:label="OrangeCatPng"|android:label="OrangeCatPng" android:icon="@mipmap/ic_launcher"|' app/AndroidManifest.xml

"$BT/aapt2" compile --dir app/res -o "$OUT/res.zip"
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

if [ ! -f toolchain/debug.keystore ]; then
  keytool -genkeypair -keystore toolchain/debug.keystore -storepass android \
    -keypass android -alias orangecatpng -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=OrangeCatPng" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks toolchain/debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out Orange-Cat-PNG-Camera-0.40Stable.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs Orange-Cat-PNG-Camera-0.40Stable.apk | head -2
"$BT/aapt2" dump badging Orange-Cat-PNG-Camera-0.40Stable.apk | head -3
ls -la Orange-Cat-PNG-Camera-0.40Stable.apk
