#!/bin/bash
# ボイスタップ 手動ビルドスクリプト
# このVMではJavaプロセスのTCP通信が制限されGradleデーモンが使えないため、
# aapt2 + kotlinc + d8 + apksigner で直接APKを組み立てる。
set -e
cd "$(dirname "$0")"

export JAVA_HOME=/home/hatch/workspace/tools/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
SDK=/home/hatch/workspace/tools/android-sdk
BT=$SDK/build-tools/34.0.0
ANDROID_JAR=$SDK/platforms/android-34/android.jar
KOTLINC_LIB=/home/hatch/workspace/tools/kotlinc/lib
OUT=manual-build
rm -rf $OUT
mkdir -p $OUT/gen $OUT/dex

echo "[1/7] aapt2 compile"
$BT/aapt2 compile --dir app/src/main/res -o $OUT/compiled-res.zip

echo "[2/7] aapt2 link (R.java生成 + リソースAPK)"
$BT/aapt2 link -o $OUT/app-nodesx.apk \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  --min-sdk-version 29 --target-sdk-version 34 \
  --version-code 1 --version-name 1.0 \
  --java $OUT/gen \
  $OUT/compiled-res.zip

echo "[3/7] kotlinc コンパイル"
java -Xmx1g -Dkotlin.daemon.enabled=false \
  -cp "$KOTLINC_LIB/kotlin-compiler.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -classpath "$ANDROID_JAR" \
  -jvm-target 17 \
  -d $OUT/classes.jar \
  $(find app/src/main/java -name '*.kt') \
  $(find $OUT/gen -name '*.java')

echo "[4/7] d8 デックス化"
$BT/d8 --release --min-api 29 --lib "$ANDROID_JAR" \
  --output $OUT/dex \
  $OUT/classes.jar "$KOTLINC_LIB/kotlin-stdlib.jar"

echo "[5/7] dexをAPKへ追加"
cp $OUT/app-nodesx.apk $OUT/app-unaligned.apk
(cd $OUT/dex && zip -q ../app-unaligned.apk classes.dex)

echo "[6/7] zipalign"
$BT/zipalign -f 4 $OUT/app-unaligned.apk $OUT/app-aligned.apk

echo "[7/7] 署名 (debug keystore)"
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,O=Android,C=US"
fi
$BT/apksigner sign --ks debug.keystore \
  --ks-pass pass:android --key-pass pass:android \
  --out voice-tap.apk $OUT/app-aligned.apk

$BT/apksigner verify voice-tap.apk
mkdir -p app/build/outputs/apk/debug
cp voice-tap.apk app/build/outputs/apk/debug/app-debug.apk
ls -lh voice-tap.apk
sha256sum voice-tap.apk
echo "BUILD OK"
