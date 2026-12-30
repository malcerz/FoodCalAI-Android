# FoodCalAI Android — Hexagon NPU benchmark

Offline food-image GGUF benchmark for Qualcomm Snapdragon Android 14+ (ARM64). No paid API. The only selectable inference path is Hexagon HTP. No CPU-only or Vulkan benchmark, no automatic retry on CPU. The CPU host code remains required by llama.cpp for scheduling, tokenization, image preparation and unsupported operations; this version does not claim that every tensor operation is executed by NPU.

## Model files
- https://huggingface.co/AKMESSI/Food-R1-GGUF : Food-R1 Q6_K (existing test model) or Q5_K_M, and matching mmproj-Food-R1-F16.gguf.
- https://huggingface.co/Doses-AI/boba-0.8b-food-GGUF : Boba F16 or Q4_K_M and matching projector. Actual architecture/quantization support needs hardware verification.
- Download separately and import in the app. Models are copied into private storage.

## NPU test
The existing pinned llama.cpp revision 571cefad8a0a65ffe1301f55d919b841d0da36bb already contains native Hexagon FastRPC support. The build uses its documented Snapdragon Android toolchain image v0.8, real GGML_HEXAGON (not stub), an ARM64 CLI and DSP libraries v73/v75/v79/v81/v85 as assets. Both the text model and vision projector explicitly request HTP. Device firmware must permit FastRPC and loading the DSP libraries from the ordinary Android app. No root or privilege escalation is attempted.
- Start with one HTP session for Boba, two virtual sessions for Food-R1. Sessions are not separate physical NPUs. Sustained high performance/W8A8 default; balanced power and HMX FP16 precision are selectable.
- A local instrumentation marker is emitted only for a successful DSP response containing operations. The report records a lower bound of successful HTP batches; a zero exit without proof or with a detected DSP failure is marked NPU NOT VERIFIED. This verifies some NPU work, not exclusive NPU execution or the proportion of offloaded operators.
- Reports include elapsed time, memory, battery and thermal readings. No external inference or model upload. The app still has Internet permission for its existing GitHub update check.
- NPU runtime compatibility, model accuracy and latency must be tested on a physical device; a successful CI build is not sufficient.

## Build and update
GitHub Actions uses Android SDK 35, the upstream Snapdragon toolchain Docker image and persistent release-signing secrets when configured; otherwise debug signing is used. It verifies the APK includes the HTP executable and DSP assets and excludes the legacy CPU/Vulkan executables. Version and versionCode follow the run number. Existing GitHub Release autoupdate preserved. Model weights not bundled. Project code and llama.cpp MIT; model and SDK dependencies have their own licenses.
