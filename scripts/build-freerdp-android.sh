#!/usr/bin/env bash
# Build pinned FreeRDP 3.x (Apache-2.0) + OpenSSL 3.x for EasySSH Android (arm64-v8a, armeabi-v7a, x86_64)
# Prerequisites (run once inside WSL2 Ubuntu terminal):
#   sudo apt update && sudo apt install -y build-essential cmake ninja-build nasm pkg-config unzip curl openjdk-17-jdk
set -euo pipefail

FREERDP_TAG="${FREERDP_TAG:-3.10.3}"
ANDROID_API="${ANDROID_API:-23}"
BUILD_ROOT="${BUILD_ROOT:-$HOME/freerdp-build}"
REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT_JNILIBS="$REPO_ROOT/android-app/app/src/main/jniLibs"
OUT_NOTICES="$REPO_ROOT/docs/legal/third-party"
ABIS=(arm64-v8a armeabi-v7a x86_64)

if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  if [ -d "$HOME/Android/Sdk/ndk" ]; then
    ANDROID_NDK_HOME="$(find "$HOME/Android/Sdk/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n1)"
  fi
fi

if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "$ANDROID_NDK_HOME" ]; then
  echo "ERROR: Set ANDROID_NDK_HOME to an installed Android NDK r26+ directory." >&2
  exit 1
fi

for tool in git cmake ninja nasm perl; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Missing required tool '$tool'. Install via apt first." >&2
    exit 1
  fi
done

mkdir -p "$BUILD_ROOT" "$OUT_JNILIBS" "$OUT_NOTICES"
if [ ! -d "$BUILD_ROOT/FreeRDP/.git" ]; then
  git clone --depth 1 --branch "$FREERDP_TAG" https://github.com/FreeRDP/FreeRDP.git "$BUILD_ROOT/FreeRDP"
fi

echo "==> Building FreeRDP $FREERDP_TAG for ABIs: ${ABIS[*]}"
echo "==> Using NDK: $ANDROID_NDK_HOME"

for ABI in "${ABIS[@]}"; do
  STAGE="$BUILD_ROOT/out-$ABI"
  mkdir -p "$STAGE" "$OUT_JNILIBS/$ABI"
  echo "--- [$ABI] Configuring & compiling FreeRDP (client + channels + OpenSL ES/AAudio + clipboard + rdpdr) ---"
  bash "$BUILD_ROOT/FreeRDP/scripts/android-build-freerdp.sh" \
    --ndk "$ANDROID_NDK_HOME" \
    --sdk "${ANDROID_HOME:-$HOME/Android/Sdk}" \
    --arch "$ABI" \
    --api "$ANDROID_API" \
    --build-dir "$BUILD_ROOT/work-$ABI" \
    --out "$STAGE" \
    --with-openssl \
    --with-openh264 \
    --release

  find "$STAGE" -name "*.so" -exec cp -f {} "$OUT_JNILIBS/$ABI/" \;
  echo "--- [$ABI] Copied shared libraries to $OUT_JNILIBS/$ABI ---"
done

cp -f "$BUILD_ROOT/FreeRDP/LICENSE" "$OUT_NOTICES/FREERDP-APACHE-2.0.txt"
echo "==> Done! FreeRDP $FREERDP_TAG libraries & license notice placed in:"
echo "    $OUT_JNILIBS/{arm64-v8a,armeabi-v7a,x86_64}"
echo "    $OUT_NOTICES/FREERDP-APACHE-2.0.txt"
