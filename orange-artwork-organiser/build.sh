#!/bin/bash
# Orange Artwork Organiser manual build: aapt2 -> javac -> d8 -> zipalign -> apksigner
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

# launcher icon: Cat's 1000x1000 artwork (app/icon-source.png) at all
# densities + adaptive foreground (inset so the mask does not crop it)
python3 - <<'PYEOF'
from PIL import Image
import os
src = Image.open('app/icon-source.png').convert('RGBA')
for name, size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
    d = f'app/res/mipmap-{name}'
    os.makedirs(d, exist_ok=True)
    src.resize((size,size), Image.LANCZOS).save(f'{d}/ic_launcher.png')
os.makedirs('app/res/drawable', exist_ok=True)
fg = Image.new('RGBA', (432,432), (0,0,0,0))
inner = src.resize((300,300), Image.LANCZOS)
fg.paste(inner, (66,66), inner)
fg.save('app/res/drawable/ic_launcher_foreground.png')
PYEOF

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
"$BT/apksigner" sign --ks toolchain/debug.keystore --ks-pass pass:android \
  --key-pass pass:android --out Orange-Artwork-Organiser-0.03.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs Orange-Artwork-Organiser-0.03.apk | head -2 || true
"$BT/aapt2" dump badging Orange-Artwork-Organiser-0.03.apk | head -3 || true
ls -la Orange-Artwork-Organiser-0.03.apk
sha256sum Orange-Artwork-Organiser-0.03.apk
