#!/usr/bin/env bash
# Gradle-free build: aapt2 -> javac -> d8 -> zipalign -> apksigner
# Usage: ./build.sh [install]
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/c/Program Files/JetBrains/IntelliJ IDEA 2026.2.3/jbr}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/AndroidSdk}"
BT="$SDK/build-tools/37.0.0"
PLAT="$SDK/platforms/android-37.0/android.jar"
ADB="${ADB:-$HOME/Desktop/scrcpy-win64-v4.1/adb.exe}"
OUT=build

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "[1/5] resources"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -I "$PLAT" --manifest AndroidManifest.xml -o "$OUT/base.apk" "$OUT/res.zip" \
  --java "$OUT/gen" --debug-mode \
  --min-sdk-version 33 --target-sdk-version 37 --version-code 1 --version-name 1.0 --auto-add-overlay

echo "[2/5] javac"
javac --release 17 -encoding UTF-8 -nowarn -Xlint:-options -Xlint:-deprecation -classpath "$PLAT" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')

echo "[3/5] d8"
"$BT/d8.bat" --release --min-api 33 --lib "$PLAT" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "[4/5] package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
python -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED); z.write(sys.argv[2],'classes.dex'); z.close()" "$OUT/unsigned.apk" "$OUT/dex/classes.dex"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

echo "[5/5] sign"
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android -alias sensorium \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Sensorium Debug" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out sensorium.apk "$OUT/aligned.apk"
ls -la sensorium.apk

if [ "${1:-}" = "install" ]; then
  "$ADB" install -r sensorium.apk
  "$ADB" shell am start -n app.sensorium/.MainActivity
fi
