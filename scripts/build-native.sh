#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
PIN=571cefad8a0a65ffe1301f55d919b841d0da36bb
IMAGE=ghcr.io/snapdragon-toolchain/arm64-android:v0.8
SRC="$ROOT/native-build/llama"
BUILD="$ROOT/native-build/hexagon"
JNI="$ROOT/app/src/main/jniLibs/arm64-v8a"
ASSETS="$ROOT/app/src/main/assets"
mkdir -p "$SRC" "$BUILD" "$JNI" "$ASSETS/htp"
rm -f "$JNI"/libfoodcal_*.so "$ASSETS"/htp/libggml-htp-*.so
if [[ ! -d "$SRC/.git" ]]; then
  git init "$SRC"
  git -C "$SRC" remote add origin https://github.com/ggml-org/llama.cpp.git
fi
git -C "$SRC" fetch --depth 1 origin "$PIN"
git -C "$SRC" checkout --force --detach FETCH_HEAD
cp "$SRC/LICENSE" "$ASSETS/llama-LICENSE.txt"
# Emit sparse evidence only after a successful hardware DSP response with nonzero operations.
# This is intentionally not an assertion that every operation ran on HTP.
python3 - <<'PYEOF'
from pathlib import Path
p=Path("native-build/llama/ggml/src/ggml-hexagon/ggml-hexagon.cpp")
s=p.read_text()
anchor="        op_queue->pop(rsp, dbuf);"
assert s.count(anchor)==1, "HTP response anchor changed"
patch='''        if (rsp.status == HTP_STATUS_OK && rsp.n_ops > 0) {
            static std::atomic<unsigned long long> foodcal_batches {0};
            const auto count = ++foodcal_batches;
            if ((count & (count - 1)) == 0) {
                GGML_LOG_INFO("FOODCAL_HTP_EXEC batches=%llu ops=%u\\n", count, rsp.n_ops);
            }
        }
'''
p.write_text(s.replace(anchor,patch+anchor))
PYEOF
cp "$SRC/docs/backend/snapdragon/CMakeUserPresets.json" "$SRC/CMakeUserPresets.json"
docker pull "$IMAGE"
docker run --rm --platform linux/amd64 --user "$(id -u):$(id -g)" \
  -e HOME=/tmp -v "$ROOT:/workspace" -w /workspace/native-build/llama \
  --entrypoint /bin/bash "$IMAGE" -c '
    set -euo pipefail
    cmake --preset arm64-android-snapdragon-release -B /workspace/native-build/hexagon \
      -DBUILD_SHARED_LIBS=OFF -DANDROID_STL=c++_static -DGGML_NATIVE=OFF \
      -DGGML_HEXAGON=ON -DGGML_HEXAGON_STUB=OFF -DGGML_BACKEND_DL=OFF \
      -DGGML_OPENCL=OFF -DGGML_VULKAN=OFF -DGGML_OPENMP=OFF \
      -DLLAMA_OPENSSL=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF \
      -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_TOOLS=ON
    cmake --build /workspace/native-build/hexagon --target llama-mtmd-cli htp-v73 htp-v75 htp-v79 htp-v81 htp-v85 --parallel 2
  '
EXE="$BUILD/bin/llama-mtmd-cli"
test -f "$EXE"
cp "$EXE" "$JNI/libfoodcal_hexagon.so"
READELF="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
"$READELF" -h "$EXE"
"$READELF" -d "$EXE"
"$READELF" -h "$EXE" | grep -i AArch64
# DSP ELF files are not arm64 Android libraries and must be packaged as assets.
for arch in v73 v75 v79 v81 v85; do
  file="$BUILD/ggml/src/ggml-hexagon/libggml-htp-$arch.so"
  test -s "$file"
  "$READELF" -h "$file" | grep -i Hexagon
  cp "$file" "$ASSETS/htp/"
done
# Ensure the proof marker was compiled into the executable.
grep -a -F -q FOODCAL_HTP_EXEC "$EXE"
echo "Hexagon-only executable and five DSP libraries packaged."
