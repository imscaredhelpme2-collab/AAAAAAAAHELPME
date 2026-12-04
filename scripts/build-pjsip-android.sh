#!/usr/bin/env bash
set -euo pipefail

# Reproducible PJSIP 2.18 native + SWIG Java build. Run from repository root.
# Requires Android SDK/NDK, CMake >= 3.28, Ninja, SWIG, Git, and an Android-built OpenSSL.
PJSIP_TAG="2.18"
ROOT="$(pwd)"
THIRD_PARTY="$ROOT/.third_party"
SRC="$THIRD_PARTY/pjproject"
APP_MAIN="$ROOT/app/src/main"
ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/28.2.13676358}"
OPENSSL_DIR="${OPENSSL_DIR:?Set OPENSSL_DIR to an Android OpenSSL build for each ABI}"

command -v cmake >/dev/null || { echo "CMake 3.28+ is required" >&2; exit 2; }
command -v swig >/dev/null || { echo "SWIG is required" >&2; exit 2; }
[[ -f "$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" ]] || { echo "Android NDK not found: $ANDROID_NDK_ROOT" >&2; exit 2; }

mkdir -p "$THIRD_PARTY"
if [[ ! -d "$SRC/.git" ]]; then
  git clone --depth 1 --branch "$PJSIP_TAG" https://github.com/pjsip/pjproject.git "$SRC"
else
  git -C "$SRC" fetch --tags --depth 1 origin "$PJSIP_TAG"
  git -C "$SRC" checkout --detach "$PJSIP_TAG"
fi

echo "Building PJSIP $(git -C "$SRC" describe --tags --always)"
cat > "$SRC/pjlib/include/pj/config_site.h" <<'CFG'
/* Android configuration required by the upstream PJSIP Android build guide. */
#define PJ_CONFIG_ANDROID 1
#include <pj/config_site_sample.h>
CFG
for ABI in arm64-v8a x86_64; do
  ABI_OPENSSL="$OPENSSL_DIR/$ABI"
  [[ -d "$ABI_OPENSSL" ]] || { echo "Missing ABI-specific OpenSSL directory: $ABI_OPENSSL" >&2; exit 2; }
  BUILD="$SRC/build-android-$ABI"
  cmake -S "$SRC" -B "$BUILD" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" \
    -DCMAKE_BUILD_TYPE=Release \
    -DANDROID_ABI="$ABI" \
    -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_shared \
    -DPJ_BUILD_SWIG_JAVA=ON \
    -DPJLIB_WITH_SSL=openssl \
    -DOPENSSL_ROOT_DIR="$ABI_OPENSSL" \
    -DPJSUA2_ANDROID_DIR="$APP_MAIN"
  cmake --build "$BUILD" --parallel
  mkdir -p "$APP_MAIN/jniLibs/$ABI"
  cp -av "$ABI_OPENSSL"/lib/*.so "$APP_MAIN/jniLibs/$ABI/" 2>/dev/null || true
done

# PJSIP CMake emits libpjsua2.so and generated org.pjsip.pjsua2 Java bindings into app/src/main.
for ABI in arm64-v8a x86_64; do
  test -f "$APP_MAIN/jniLibs/$ABI/libpjsua2.so" || {
    echo "Expected libpjsua2.so was not generated for $ABI. Inspect the CMake output." >&2; exit 3;
  }
done

echo "PJSIP native libraries and Java bindings generated. Now run ./gradlew :app:assembleDebug."
