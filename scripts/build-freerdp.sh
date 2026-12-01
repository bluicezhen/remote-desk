#!/bin/bash
# 构建 FreeRDP 原生库（arm64-v8a）
#
# 前提：
#   - NDK 27.1 与 CMake 3.22.1 已安装在 .android-sdk/
#   - third_party/FreeRDP 已检出到 3.34.0
#   - 本机无 pkg-config，使用 .tools/pkg-config 兜底
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_NDK="${ANDROID_NDK:-$ROOT/.android-sdk/ndk/27.1.12297006}"
CMAKE="${CMAKE:-$ROOT/.android-sdk/cmake/3.22.1/bin/cmake}"
export PATH="$ROOT/.tools:$PATH"
export PKG_CONFIG="$ROOT/.tools/pkg-config"

BUILD_DIR="${BUILD_DIR:-/tmp/freerdp-build}"

if [ ! -d "$ANDROID_NDK" ]; then
  echo "ERROR: 找不到 NDK: $ANDROID_NDK"
  exit 1
fi

# 上游源码不入库，按固定 tag 拉取
if [ ! -d "$ROOT/third_party/FreeRDP/.git" ]; then
  echo "==> 拉取 FreeRDP 3.34.0"
  mkdir -p "$ROOT/third_party"
  git clone --depth 1 --branch 3.34.0 \
    https://github.com/FreeRDP/FreeRDP.git "$ROOT/third_party/FreeRDP"
fi

cd "$ROOT/third_party/FreeRDP"

if [ ! -f "$BUILD_DIR/CMakeCache.txt" ]; then
  echo "==> configure"
  "$CMAKE" -S client/Android/Studio/freeRDPCore/src/main/cpp \
    -B "$BUILD_DIR" \
    --toolchain "$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-26 \
    -DCMAKE_BUILD_TYPE=Release \
    -DPKG_CONFIG_EXECUTABLE="$PKG_CONFIG" \
    -DWITH_OPENSSL=ON \
    -DWITH_CJSON=OFF \
    -DWITH_OPENH264=OFF \
    -DWITH_OPUS=OFF \
    -DWITH_PNG=OFF \
    -DWITH_WEBP=OFF \
    -DWITH_JPEG=OFF \
    -DWITH_FFMPEG=OFF
fi

echo "==> build"
"$CMAKE" --build "$BUILD_DIR" --parallel 8

# JNI 模块不在 superbuild 的安装目录里，需要手动放进 jniLibs
JNI_DIR="$ROOT/third_party/FreeRDP/client/Android/Studio/freeRDPCore/src/main/jniLibs/arm64-v8a"
if [ -f "$BUILD_DIR/libfreerdp-android.so" ]; then
  cp "$BUILD_DIR/libfreerdp-android.so" "$JNI_DIR/"
  echo "==> copied libfreerdp-android.so -> jniLibs"
fi

echo "==> 完成，产物："
ls -lh "$JNI_DIR"/*.so
