#!/usr/bin/env bash
# Build pinned FreeRDP 3.10.3 (Apache-2.0) + OpenSSL 3.3.1 for EasySSH Android
# ABIs: arm64-v8a, armeabi-v7a, x86_64 (API 23+, Release, MediaCodec + OpenSSL + clipboard + rdpdr)
# Prerequisites (run once inside WSL2 Ubuntu terminal):
#   sudo apt update && sudo apt install -y build-essential cmake ninja-build nasm pkg-config unzip curl wget openjdk-17-jdk
set -euo pipefail

FREERDP_TAG="${FREERDP_TAG:-3.10.3}"
ANDROID_API="${ANDROID_API:-23}"
BUILD_ROOT="${BUILD_ROOT:-$HOME/freerdp-build}"
REPO_ROOT="${REPO_ROOT:-$(cd "$(dirname "$0")/.." && pwd)}"
OUT_JNILIBS="$REPO_ROOT/android-app/app/src/main/jniLibs"
OUT_NOTICES="$REPO_ROOT/docs/legal/third-party"
ABIS=(arm64-v8a armeabi-v7a x86_64)

ANDROID_SDK="${ANDROID_SDK:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
if [ -z "${ANDROID_NDK:-}" ]; then
  if [ -n "${ANDROID_NDK_HOME:-}" ]; then
    ANDROID_NDK="$ANDROID_NDK_HOME"
  elif [ -d "$ANDROID_SDK/ndk" ]; then
    ANDROID_NDK="$(find "$ANDROID_SDK/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n1)"
  fi
fi

if [ -z "${ANDROID_NDK:-}" ] || [ ! -d "$ANDROID_NDK" ]; then
  echo "ERROR: Set ANDROID_NDK to an installed Android NDK r26+ directory." >&2
  exit 1
fi

# Sanitize PATH so spaces in inherited WSL/Windows /mnt/c entries cannot break
# FreeRDP's unquoted `export PATH=...` inside android-build-openssl.sh.
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
for tool in git cmake make nasm perl curl; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Missing required tool '$tool'." >&2
    exit 1
  fi
done

mkdir -p "$BUILD_ROOT" "$OUT_JNILIBS" "$OUT_NOTICES"
if [ ! -d "$BUILD_ROOT/FreeRDP/.git" ]; then
  git clone --depth 1 --branch "$FREERDP_TAG" https://github.com/FreeRDP/FreeRDP.git "$BUILD_ROOT/FreeRDP"
fi

# Note: FreeRDP's android-build-common.sh calls `wget`; provide a curl shim if wget is absent.
if ! command -v wget >/dev/null 2>&1; then
  SHIM_DIR="$BUILD_ROOT/bin-shims"
  mkdir -p "$SHIM_DIR"
  cat > "$SHIM_DIR/wget" <<'SHIM'
#!/usr/bin/env bash
OUT=""
URL=""
while [ $# -gt 0 ]; do
  case "$1" in
    -O) OUT="$2"; shift 2 ;;
    -q|--no-check-certificate) shift ;;
    *) URL="$1"; shift ;;
  esac
done
if [ -n "$OUT" ]; then
  exec curl -fsSL "$URL" -o "$OUT"
else
  exec curl -fsSL -O "$URL"
fi
SHIM
  chmod +x "$SHIM_DIR/wget"
  export PATH="$SHIM_DIR:$PATH"
fi

echo "==> Building FreeRDP $FREERDP_TAG (OpenSSL 3.3.1 + cJSON + MediaCodec) for: ${ABIS[*]}"
echo "==> SDK: $ANDROID_SDK | NDK: $ANDROID_NDK"

WORK_SRC="$BUILD_ROOT/work"
WORK_DST="$BUILD_ROOT/out"
mkdir -p "$WORK_SRC" "$WORK_DST"

CONF_FILE="$BUILD_ROOT/easyssh-freerdp.conf"
cat > "$CONF_FILE" <<EOF
WITH_OPENH264=0
WITH_OPENSSL=1
WITH_FFMPEG=0
WITH_AAD=1
BUILD_DEPS=1
DEPS_ONLY=0
NDK_TARGET=$ANDROID_API
WITH_MEDIACODEC=1
OPENSSL_TAG=openssl-3.3.1
OPENSSL_HASH=777cd596284c883375a2a7a11bf5d2786fc5413255efab20c50d6ffe6d020b7e
CJSON_TAG=v1.7.18
CJSON_HASH=3aa806844a03442c00769b83e99970be70fbef03735ff898f4811dd03b9f5ee5
CMAKE_BUILD_TYPE=Release
BUILD_ARCH="${ABIS[*]}"
EOF

cd "$BUILD_ROOT"
bash "$BUILD_ROOT/FreeRDP/scripts/android-build-freerdp.sh" \
  --freerdp-src "$BUILD_ROOT/FreeRDP" \
  --conf "$CONF_FILE" \
  --sdk "$ANDROID_SDK" \
  --ndk "$ANDROID_NDK" \
  --target "$ANDROID_API" \
  --src "$WORK_SRC" \
  --dst "$WORK_DST" \
  --openssl \
  --cjson \
  --build-deps \
  --release

CMAKE_BIN="$(find "$ANDROID_SDK/cmake" -maxdepth 3 -name cmake -type f | sort -V | tail -n1)"
JNI_SRC="$REPO_ROOT/android-app/app/src/main/cpp"

for ABI in "${ABIS[@]}"; do
  mkdir -p "$OUT_JNILIBS/$ABI"
  find "$WORK_DST/$ABI" -maxdepth 2 -name "*.so" -exec cp -f {} "$OUT_JNILIBS/$ABI/" \;

  if [ -f "$JNI_SRC/CMakeLists.txt" ] && [ -x "$CMAKE_BIN" ]; then
    echo "==> Building libeasyssh-freerdp.so JNI bridge for $ABI"
    JNI_BUILD="$WORK_SRC/easyssh-jni-build/$ABI"
    mkdir -p "$JNI_BUILD"
    "$CMAKE_BIN" -S "$JNI_SRC" -B "$JNI_BUILD" \
      -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" \
      -DANDROID_ABI="$ABI" \
      -DANDROID_PLATFORM="android-$ANDROID_API" \
      -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_PREFIX_PATH="$WORK_DST/$ABI" \
      -DFREERDP_DIST_DIR="$WORK_DST/$ABI" \
      -DCMAKE_MAKE_PROGRAM=make
    "$CMAKE_BIN" --build "$JNI_BUILD" --config Release -j"$(nproc)"
    cp -f "$JNI_BUILD/libeasyssh-freerdp.so" "$OUT_JNILIBS/$ABI/"
  fi

  echo "--- [$ABI] Shared libs copied:"
  ls -lh "$OUT_JNILIBS/$ABI/"
done

cp -f "$BUILD_ROOT/FreeRDP/LICENSE" "$OUT_NOTICES/FREERDP-APACHE-2.0.txt"
if [ -f "$WORK_SRC/openssl/LICENSE.txt" ]; then
  cp -f "$WORK_SRC/openssl/LICENSE.txt" "$OUT_NOTICES/OPENSSL-APACHE-2.0.txt"
fi
echo "==> FreeRDP $FREERDP_TAG Android build complete!"
