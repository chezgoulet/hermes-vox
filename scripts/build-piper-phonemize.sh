#!/usr/bin/env bash
# Build Piper's espeak-ng phonemizer for Android (side-by-side with sherpa-onnx 2.0.4).
#
# sherpa-onnx 2.x keeps the Piper VITS model path but dropped espeak-ng. Piper
# voices therefore need an external phonemizer that hands Unicode codepoints to
# GenerationConfig.phonemeCodepoints. The app is GPL-3.0, so it can carry the
# GPL-3.0 espeak-ng fork that Piper used; this script builds that fork statically
# plus the small JNI bridge in android/app/src/main/cpp/piper_phonemizer.cpp.
#
# Output (gitignored): android/piper-src/jniLibs/<abi>/libpiper_phonemize.so
# Both the development runtime (scripts/fetch-runtime.sh) and the release /
# F-Droid build (scripts/build-sherpa-from-source.sh) call this script.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

ESPEAK_URL="https://github.com/csukuangfj/espeak-ng/archive/ed530aa113046142eb5115cf2fc9157854d0ffe1.zip"
ESPEAK_SHA256="e4e262cbe34f7fe21f91f1ba3397f2728e1f30eafbae7853f2b753a9ed13f0dd"
PIPER_URL="https://github.com/csukuangfj/piper-phonemize/archive/f3ff95afc03640bc1399e113e83361192a2fafb4.zip"
PIPER_SHA256="d9cca4e2bdc7d6dd8dffb96a4668283dbd3f77a9c194a3e530c1e8eba9406a5d"
ABIS="${PIPER_ABIS:-arm64-v8a armeabi-v7a}"
API=24 # matches minSdkVersion in android/app/build.gradle

ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK_VERSION=28.2.13676358
export ANDROID_NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/$NDK_VERSION}}"
[ -d "$ANDROID_NDK" ] || { echo "build-piper: no NDK at $ANDROID_NDK — install ndk;$NDK_VERSION (r28c) or set ANDROID_NDK" >&2; exit 2; }
grep -q "^Pkg.Revision = $NDK_VERSION" "$ANDROID_NDK/source.properties" 2>/dev/null \
  || echo "build-piper: WARNING $ANDROID_NDK is not r28c ($NDK_VERSION)" >&2

OUT="$ROOT/android/piper-src"
WORK="$ROOT/android/.piper-build"
WRAPPER="$ROOT/android/app/src/main/cpp/piper_phonemizer.cpp"
STAMP="$OUT/.stamp"
want_stamp="$(cat "$0" "$WRAPPER" | sha256sum | awk '{print $1}')"

all_present=true
for abi in $ABIS; do
  [ -f "$OUT/jniLibs/$abi/libpiper_phonemize.so" ] || all_present=false
done
if [ "$all_present" = true ] && [ -f "$STAMP" ] && [ "$(cat "$STAMP")" = "$want_stamp" ]; then
  echo "have $OUT/jniLibs/*/libpiper_phonemize.so (built)"
  exit 0
fi

mkdir -p "$WORK/downloads"

fetch_zip() {
  local url="$1" sha="$2" dest="$3"
  if [ -f "$dest" ] && echo "$sha  $dest" | sha256sum -c --quiet - 2>/dev/null; then return 0; fi
  echo "build-piper: fetching $url"
  curl -fsSL -m 300 -o "$dest.partial" "$url" || { rm -f "$dest.partial"; echo "build-piper: download failed: $url" >&2; exit 1; }
  echo "$sha  $dest.partial" | sha256sum -c --quiet - || { rm -f "$dest.partial"; echo "build-piper: sha256 mismatch for $url" >&2; exit 1; }
  mv "$dest.partial" "$dest"
}

ESPEAK_ZIP="$WORK/downloads/espeak-ng.zip"
PIPER_ZIP="$WORK/downloads/piper-phonemize.zip"
fetch_zip "$ESPEAK_URL" "$ESPEAK_SHA256" "$ESPEAK_ZIP"
fetch_zip "$PIPER_URL" "$PIPER_SHA256" "$PIPER_ZIP"

rm -rf "$WORK/espeak" "$WORK/piper"
mkdir -p "$WORK/espeak" "$WORK/piper"
unzip -q "$ESPEAK_ZIP" -d "$WORK/espeak"
unzip -q "$PIPER_ZIP" -d "$WORK/piper"
ESPEAK_SRC="$(find "$WORK/espeak" -mindepth 1 -maxdepth 1 -type d | head -n1)"
PIPER_SRC="$(find "$WORK/piper" -mindepth 1 -maxdepth 1 -type d | head -n1)"
[ -n "$ESPEAK_SRC" ] && [ -f "$ESPEAK_SRC/CMakeLists.txt" ] || { echo "build-piper: espeak-ng source missing" >&2; exit 1; }
[ -n "$PIPER_SRC" ] && [ -f "$PIPER_SRC/src/phonemize.cpp" ] || { echo "build-piper: piper-phonemize source missing" >&2; exit 1; }

# We build just the static espeak-ng library (no executable, tests or docs);
# the model archive supplies espeak-ng-data at runtime.
sed -i '/add_subdirectory(tests)/d; /include(cmake\/docs.cmake)/d' "$ESPEAK_SRC/CMakeLists.txt"
# piper-phonemize's phonemize.cpp includes onnxruntime only for the optional
# Arabic tashkeel path, which we do not build.
sed -i '/onnxruntime_cxx_api.h/d' "$PIPER_SRC/src/phonemize.cpp"

TOOLCHAIN="$ANDROID_NDK/build/cmake/android.toolchain.cmake"
TCBIN="$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
rm -rf "$OUT"
mkdir -p "$OUT/jniLibs"

for abi in $ABIS; do
  case "$abi" in
    arm64-v8a) triple=aarch64-linux-android ;;
    armeabi-v7a) triple=armv7a-linux-androideabi ;;
    *) echo "build-piper: unsupported ABI $abi" >&2; exit 2 ;;
  esac
  B="$WORK/build-$abi"
  rm -rf "$B"
  echo "== piper phonemizer ($abi) =="
  MAP="-ffile-prefix-map=$WORK=/piper-build"
  cmake -S "$ESPEAK_SRC" -B "$B" -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" -DANDROID_ABI="$abi" -DANDROID_PLATFORM="android-$API" \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    -DUSE_ASYNC=OFF -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF -DUSE_MBROLA=OFF \
    -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF -DBUILD_ESPEAK_NG_EXE=OFF \
    -DCMAKE_C_FLAGS="-D_FILE_OFFSET_BITS=64 $MAP" \
    -DCMAKE_CXX_FLAGS="$MAP" > "$WORK/cmake-$abi.log" 2>&1 \
    || { tail -80 "$WORK/cmake-$abi.log" >&2; exit 1; }
  cmake --build "$B" --target espeak-ng -j"$(nproc 2>/dev/null || echo 4)" > "$WORK/espeak-$abi.log" 2>&1 \
    || { tail -80 "$WORK/espeak-$abi.log" >&2; exit 1; }
  mkdir -p "$OUT/jniLibs/$abi"
  "$TCBIN/$triple$API-clang++" -shared -fPIC -O2 -std=c++17 \
    -fvisibility=hidden -ffile-prefix-map="$WORK=/piper-build" -static-libstdc++ \
    -I"$ESPEAK_SRC/src/include" -I"$PIPER_SRC/src" \
    "$WRAPPER" "$PIPER_SRC/src/phonemize.cpp" "$PIPER_SRC/src/shared.cpp" \
    "$B/src/libespeak-ng/libespeak-ng.a" "$B/src/ucd-tools/libucd.a" \
    -Wl,--build-id=none -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 \
    -llog -ldl -lm \
    -o "$OUT/jniLibs/$abi/libpiper_phonemize.so"
  leaks=$(strings "$OUT/jniLibs/$abi/libpiper_phonemize.so" | grep -cF "$WORK" || true)
  if [ "$leaks" != "0" ]; then
    echo "build-piper: $abi library still embeds $WORK — the prefix map did not apply" >&2; exit 1
  fi
done
printf '%s\n' "$want_stamp" > "$STAMP"
echo "piper phonemizer built for: $ABIS (espeak-ng $ESPEAK_SHA256, piper-phonemize $PIPER_SHA256)"
ls -la "$OUT"/jniLibs/*/
