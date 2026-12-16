#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
PIN=69e62fc77c911da169cc8726b490028d53bb90fe
mkdir -p native-build app/src/main/jniLibs/arm64-v8a app/src/main/assets
if [[ ! -d native-build/llama/.git ]]; then
  git init native-build/llama
  git -C native-build/llama remote add origin https://github.com/ggml-org/llama.cpp.git
fi
git -C native-build/llama fetch --depth 1 origin "$PIN"
git -C native-build/llama checkout --detach FETCH_HEAD
cp native-build/llama/LICENSE app/src/main/assets/llama-LICENSE.txt
build_backend() {
  local name="$1" vulkan="$2"
  local dir="$ROOT/native-build/$name"
  cmake -S native-build/llama -B "$dir" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_VULKAN="$vulkan" \
    -DGGML_CPU_KLEIDIAI=OFF -DGGML_BACKEND_DL=OFF -DLLAMA_CURL=OFF \
    -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=ON || return 1
  cmake --build "$dir" --target llama-mtmd-cli -j 2 || return 1
  local exe
  exe="$(find "$dir" -type f -name llama-mtmd-cli -print -quit)"
  test -n "$exe" || return 1
  cp "$exe" "app/src/main/jniLibs/arm64-v8a/libfoodcal_${name}.so" || return 1
  "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf" -d "$exe"
}
mkdir -p app/src/main/assets
build_backend cpu OFF
if [[ "${BUILD_VULKAN:-1}" == 1 ]]; then
  if build_backend vulkan ON; then echo "Vulkan built"; else
    rm -f app/src/main/jniLibs/arm64-v8a/libfoodcal_vulkan.so
    echo "::warning::Vulkan build failed; APK contains CPU only"
  fi
fi
