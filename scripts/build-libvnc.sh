#!/bin/bash
# 构建 LibVNCClient 与 JNI 桥接层（arm64-v8a）
#
# 依赖：
#   - NDK 27.1（.android-sdk/ndk/...）
#   - CMake 3.22.1（.android-sdk/cmake/...）
#   - zlib 由 NDK 提供
#
# 许可证提示：LibVNCClient 是 GPLv2-or-later，本项目整体因此采用 GPLv2-or-later。
# 见 THIRD-PARTY-NOTICES.md 与 docs/adr/0006-gpl-due-to-libvncclient.md。
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_NDK="${ANDROID_NDK:-$ROOT/.android-sdk/ndk/27.1.12297006}"
CMAKE="${CMAKE:-$ROOT/.android-sdk/cmake/3.22.1/bin/cmake}"
TOOLCHAIN="$ANDROID_NDK/build/cmake/android.toolchain.cmake"
API="${ANDROID_API:-26}"
ABI="${ANDROID_ABI:-arm64-v8a}"

VNC_SRC="$ROOT/third_party/libvncserver"
VNC_VER="LibVNCServer-0.9.15"
BUILD_DIR="${VNC_BUILD_DIR:-/tmp/vnc-build}"
JNI_DIR="$ROOT/app/jniLibs/$ABI"

if [ ! -d "$ANDROID_NDK" ]; then
  echo "ERROR: 找不到 NDK: $ANDROID_NDK"
  exit 1
fi

if [ ! -d "$VNC_SRC/.git" ]; then
  echo "==> 拉取 LibVNC $VNC_VER"
  mkdir -p "$ROOT/third_party"
  GIT_TERMINAL_PROMPT=0 git clone --depth 1 --branch "$VNC_VER" \
    https://github.com/LibVNC/libvncserver.git "$VNC_SRC"
fi

# 1. 配置并构建静态客户端库
if [ ! -f "$BUILD_DIR/libvncclient.a" ]; then
  echo "==> configure LibVNC"
  "$CMAKE" -S "$VNC_SRC" -B "$BUILD_DIR" \
    --toolchain "$TOOLCHAIN" \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM="android-$API" \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF \
    -DWITH_JPEG=OFF -DWITH_PNG=OFF -DWITH_ZLIB=ON \
    -DWITH_OPENSSL=OFF -DWITH_GNUTLS=OFF -DWITH_GCRYPT=OFF -DWITH_SASL=OFF \
    -DWITH_SDL=OFF -DWITH_GTK=OFF -DWITH_QT=OFF -DWITH_XCB=OFF \
    -DWITH_FFMPEG=OFF -DWITH_LZO=OFF -DWITH_WEBSOCKETS=OFF \
    -DWITH_SYSTEMD=OFF -DWITH_EXAMPLES=OFF -DWITH_TESTS=OFF \
    -DWITH_THREADS=OFF -DWITH_TIGHTVNC_FILETRANSFER=OFF \
    -DWITH_LIBSSHTUNNEL=OFF

  echo "==> build vncclient"
  "$CMAKE" --build "$BUILD_DIR" --target vncclient --parallel 8
fi

# 2. 编译 JNI 桥接并链接成共享库
echo "==> build libvnc-android.so"
CLANG="$ANDROID_NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
if [ ! -d "$CLANG" ]; then
  CLANG="$ANDROID_NDK/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64/bin"
fi

OUT_DIR="$ROOT/build/vnc-$ABI"
mkdir -p "$OUT_DIR" "$JNI_DIR"

"$CLANG/clang" \
  --target=aarch64-linux-android$API \
  -shared -fPIC -O2 \
  -I"$VNC_SRC/include" \
  -I"$BUILD_DIR/include" \
  "$ROOT/native/vnc_jni.c" \
  -o "$OUT_DIR/libvnc-android.so" \
  -Wl,--whole-archive "$BUILD_DIR/libvncclient.a" -Wl,--no-whole-archive \
  -lz -ljnigraphics -llog -lm -pthread

cp "$OUT_DIR/libvnc-android.so" "$JNI_DIR/"

echo "==> 完成："
ls -lh "$JNI_DIR/libvnc-android.so"
file "$JNI_DIR/libvnc-android.so"
