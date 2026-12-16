#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
PIN=571cefad8a0a65ffe1301f55d919b841d0da36bb
mkdir -p native-build app/src/main/jniLibs/arm64-v8a app/src/main/assets
if [[ ! -d native-build/llama/.git ]]; then
  git init native-build/llama
  git -C native-build/llama remote add origin https://github.com/ggml-org/llama.cpp.git
fi
git -C native-build/llama fetch --depth 1 origin "$PIN"
git -C native-build/llama checkout --detach FETCH_HEAD
cp native-build/llama/LICENSE app/src/main/assets/llama-LICENSE.txt
# Header-only dependencies are separate from the Android Vulkan loader.
# Use isolated include directories, never host /usr/include for ARM64.
prepare_vulkan_headers() {
  local dep="$ROOT/native-build/deps"
  mkdir -p "$dep" || return 1
  if [[ ! -f "$dep/vulkan/include/vulkan/vulkan.hpp" ]]; then
    git clone --depth 1 --branch v1.4.328 https://github.com/KhronosGroup/Vulkan-Headers.git "$dep/vulkan" || return 1
  fi
  if [[ ! -f "$dep/spirv/include/spirv/unified1/spirv.hpp" ]]; then
    git clone --depth 1 --branch vulkan-sdk-1.4.328.1 https://github.com/KhronosGroup/SPIRV-Headers.git "$dep/spirv" || return 1
  fi
  cmake -S "$dep/spirv" -B "$dep/spirv-build" -G Ninja \
    -DSPIRV_HEADERS_ENABLE_TESTS=OFF -DSPIRV_HEADERS_ENABLE_INSTALL=ON \
    -DCMAKE_INSTALL_PREFIX="$dep/spirv-install" || return 1
  cmake --install "$dep/spirv-build" || return 1
  test -f "$dep/spirv-install/share/cmake/SPIRV-Headers/SPIRV-HeadersConfig.cmake" || return 1
  # Preserve upstream license notices in the APK when available.
  for d in vulkan spirv; do
    for f in LICENSE LICENSE.md LICENSE.txt; do
      if [[ -f "$dep/$d/$f" ]]; then
        cp "$dep/$d/$f" "$ROOT/app/src/main/assets/$d-$f" || return 1
      fi
    done
  done
  if [[ -d "$dep/vulkan/LICENSES" ]]; then
    cp -R "$dep/vulkan/LICENSES" "$ROOT/app/src/main/assets/vulkan-LICENSES" || return 1
  fi
}
build_backend() {
  local name="$1" vulkan="$2"
    local dir="$ROOT/native-build/$name"
    # ggml-vulkan calls Vulkan 1.1 entry points (e.g. vkGetPhysicalDeviceFeatures2)
    # that the android-26 libvulkan.so stub does not export; link Vulkan against
    # android-28 and gate it in the app. CPU stays at the minSdk baseline.
    local platform="android-26"
  local -a extra=()
  if [[ "$vulkan" == ON ]]; then
    platform="android-28"
    local dep="$ROOT/native-build/deps"
    extra+=("-DSPIRV-Headers_DIR=$dep/spirv-install/share/cmake/SPIRV-Headers"
            "-DVulkan_INCLUDE_DIR=$dep/vulkan/include"
            "-DVulkan_GLSLC_EXECUTABLE=$(command -v glslc)"
            "-DCMAKE_CXX_FLAGS=-I$dep/vulkan/include -I$dep/spirv-install/include")
  fi
  cmake -S native-build/llama -B "$dir" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM="$platform" -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF \
    -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_VULKAN="$vulkan" \
    -DGGML_CPU_KLEIDIAI=OFF -DGGML_BACKEND_DL=OFF -DLLAMA_CURL=OFF \
    -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=ON "${extra[@]}" || return 1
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
  if prepare_vulkan_headers && build_backend vulkan ON; then echo "Vulkan built"; else
    rm -f app/src/main/jniLibs/arm64-v8a/libfoodcal_vulkan.so
    echo "::warning::Vulkan build failed; APK contains CPU only"
  fi
fi
