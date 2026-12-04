# JPEG XL decoder

Decoder-only libjxl0.12.0 (`a7a9c787341cf703dede03c2009fa460cae5e5df`), built from source for Android23+ with NDK28.2.13676358. No encoder or new platform service is included. The first frame becomes an sRGB premultiplied Bitmap in original oriented coordinates. Animated playback is not supported.

The JNI/CMake starting point is DropSauce's decoder by HuzaifaKhalid1311, source commit `9a5c4ebc8529` (shipped functionality in stable1.1.3). Kaisoku adds input/pixel/native allocation limits, cancellation, Android bitmap cleanup and a host acceptance path. These files remain under the app's GPL license. No donor binary is copied.

Rebuild with `python3 native/jxl/build.py --source /path/to/libjxl --ndk /path/to/ndk/28.2.13676358 --build-dir /path/to/build`. The source checkout must have the exact pinned commit/submodules. The script applies only the recorded two-line NEON target predicate correction. Builds run one ABI at a time. `--host` builds the shared decoder self-check executable.

All allocation and thread limits are enforced before decoding; large images return a useful budget error rather than falling back to an unbounded decoder. Reader regions use the existing coordinate-preserving bitmap path. The original image/archive is never rewritten. Codec notices are included under `licenses/` and in the APK asset `native-jxl-NOTICES.txt`.
