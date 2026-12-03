#!/bin/bash
# 构建 RDP 客户端 APK（手工链路，不依赖 Gradle）
# 原生库由 third_party/FreeRDP 的 CMake 构建产出，这里只负责打包。
set -e

SDK="${SDK:-/Users/Shared/Project/android-src/.android-sdk}"
JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

BUILD_TOOLS="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
PLATFORM="$(ls -d "$SDK"/platforms/* 2>/dev/null | sort -V | tail -1)"
ANDROID_JAR="$PLATFORM/android.jar"

ROOT="$(cd "$(dirname "$0")" && pwd)"
JNI_LIBS="$ROOT/../third_party/FreeRDP/client/Android/Studio/freeRDPCore/src/main/jniLibs/arm64-v8a"
OUT="$ROOT/build"

if [ ! -d "$JNI_LIBS" ]; then
  echo "ERROR: 找不到原生库目录 $JNI_LIBS"
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"

echo "==> aapt2 link"
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --min-sdk-version 26 \
  --target-sdk-version 36 \
  --auto-add-overlay

echo "==> javac"
javac -source 17 -target 17 -nowarn \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" \
  $(find "$ROOT/src" -name '*.java')

echo "==> d8"
find "$OUT/classes" -name '*.class' > "$OUT/classlist.txt"
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" $(cat "$OUT/classlist.txt")

echo "==> 打包 dex"
cd "$OUT/dex"
zip -q -X "$OUT/base.apk" classes.dex
cd "$ROOT"

echo "==> 打包原生库"
mkdir -p "$OUT/stage/lib/arm64-v8a"
cp "$JNI_LIBS"/*.so "$OUT/stage/lib/arm64-v8a/"
# VNC（LibVNCClient）由 scripts/build-libvnc.sh 产出
VNC_LIB="$ROOT/jniLibs/arm64-v8a/libvnc-android.so"
if [ -f "$VNC_LIB" ]; then
  cp "$VNC_LIB" "$OUT/stage/lib/arm64-v8a/"
else
  echo "WARN: 缺少 $VNC_LIB（先运行 scripts/build-libvnc.sh）"
fi
cd "$OUT/stage"
zip -q -X -r "$OUT/base.apk" lib
cd "$ROOT"

echo "==> zipalign"
"$BUILD_TOOLS/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

KEYSTORE="$ROOT/../probe/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  echo "ERROR: 缺少 debug.keystore（先跑 probe/build.sh 生成）"
  exit 1
fi

echo "==> apksigner"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --out "$OUT/rdp.apk" \
  "$OUT/aligned.apk"

echo
echo "==> 构建完成: $OUT/rdp.apk"
ls -lh "$OUT/rdp.apk"
