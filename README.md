# FoodCalAI Android

Experimental offline food-image benchmark for arm64 Android. No INTERNET permission, no paid API. Native llama.cpp mtmd CLI pinned to the revision tested by the Food-R1 GGUF converter. No weights bundled.

## Model files
- https://huggingface.co/AKMESSI/Food-R1-GGUF : Food-R1-Q6_K.gguf (first candidate), Food-R1-Q5_K_M.gguf (lower memory), mmproj-Food-R1-F16.gguf (required matching projector).
- Other GGUF models only if supported by this llama.cpp revision and paired with their own projector. Boba is not bundled or claimed supported; it requires separate conversion/runtime verification.
- Download in a browser and select files in the app. Imported files are copied into private storage (extra space needed); clearing app data removes copies.

## Run
Select model, projector, image. Set threads, context, GPU layers, output limit and prompt. CPU is baseline; Vulkan is experimental and only selectable if the APK contains its binary. On Adreno devices the mmproj projector defaults to CPU and flash attention defaults to off (both toggleable), image tokens (min and max) default to 1024 for Qwen-VL grounding, MMVQ can be forced for quantized models on Adreno drivers that fail to compile the dequant mul_mat_vec_q pipelines (the build also patches ggml-vulkan to skip pipelines whose creation fails instead of aborting), serialize-submissions and disable-fusion diagnostic toggles are available for Adreno device-lost issues, and the app warns before a run whose model+projector size exceeds available RAM. Each run starts a fresh process, so elapsed time includes loading and inference. Native logs include timing when available. Peak child RSS sampled from /proc (may be denied); battery readings refer to the whole device and may be unsupported. Run same photo/prompt/settings for comparisons. Export via Share report. Optional reference calories are for manual comparison only.

## Build
GitHub Actions builds an APK and publishes it as a versioned GitHub Release (version 0.1.<run number>, versionCode = run number). When the `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` repository secrets are set, the APK is signed with that persistent dev key; otherwise it falls back to a CI debug key, which is not stable across clean runners and may require uninstall/reinstall for upgrades. The Vulkan backend is linked against Android API 28 (Vulkan 1.1 entry points) and is only offered on Android 9+; the CPU backend remains the API 26 baseline. The app checks the latest GitHub Release at startup (INTERNET permission; inference itself stays offline) and offers to download and install a newer APK when its SHA-256 differs from the installed one. The "Uruchom zestaw testów (auto)" button runs a fixed matrix (CPU baseline, Vulkan plain, serialize only, no-fusion only, both; 99 GPU layers, 256 max tokens) for the imported model/projector/image and produces one shareable summary plus full per-config reports. No nutrition database or meal diary yet. No OpenCL/NPU backend yet. Results are estimates, not measured nutritional facts.

## License
Project code MIT; llama.cpp MIT (license included in APK assets). Model licenses are separate; obtain from the linked model repositories.
