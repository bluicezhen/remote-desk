#!/bin/bash
# 手工构建探针 APK（不依赖 Gradle）
set -e

SDK="${SDK:-/Users/Shared/Project/android-src/.android-sdk}"
JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
PLATFORM="$(ls -d "$SDK"/platforms/* 2>/dev/null | sort -V | tail -1)"
ANDROID_JAR="$PLATFORM/android.jar"

if [ -z "$BUILD_TOOLS" ] || [ ! -f "$ANDROID_JAR" ]; then
  echo "ERROR: Android SDK 不完整"
  echo "  build-tools: $BUILD_TOOLS"
  echo "  android.jar: $ANDROID_JAR"
  exit 1
fi

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "==> SDK: $SDK"
echo "==> build-tools: $(basename "$BUILD_TOOLS")"
echo "==> platform: $(basename "$PLATFORM")"

# 1. 链接资源与清单
echo "==> aapt2 link"
"$AAPT2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --auto-add-overlay

# 2. 编译 Java
echo "==> javac"
javac -source 17 -target 17 -nowarn \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" \
  $(find "$ROOT/src" -name '*.java')

# 3. 转 dex
echo "==> d8"
find "$OUT/classes" -name '*.class' > "$OUT/classlist.txt"
"$D8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" $(cat "$OUT/classlist.txt")

# 4. 打包 dex 进 apk
echo "==> package dex"
cd "$OUT/dex"
zip -q -X "$OUT/base.apk" classes.dex
cd "$ROOT"

# 5. 对齐
echo "==> zipalign"
"$ZIPALIGN" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

# 6. 签名（首次自动生成 debug keystore）
KEYSTORE="$ROOT/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  echo "==> 生成 debug keystore"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" > /dev/null 2>&1
fi

echo "==> apksigner"
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$OUT/probe.apk" \
  "$OUT/aligned.apk"

echo
echo "==> 构建完成: $OUT/probe.apk"
"$APKSIGNER" verify --print-certs "$OUT/probe.apk" | head -5
ls -lh "$OUT/probe.apk"
