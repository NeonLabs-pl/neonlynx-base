# Third-party components

Keep this list in sync with the build. Every entry needs a license that is compatible with Apache-2.0 distribution (see `docs/architecture.md`, section 12). Check each license again when adding the dependency; this table starts from the plan, not from a build.

| Component | Use | License (to confirm at integration) |
|---|---|---|
| AndroidX (Activity, AppCompat, Navigation, Room, DataStore, WorkManager, Hilt extensions, ProfileInstaller), Jetpack Compose with Material 3, Media3 | UI, the app's own language (AppCompat, #337), navigation, storage, background work, media engine | Apache-2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | Language, async, JSON | Apache-2.0 |
| Hilt / Dagger | Dependency injection | Apache-2.0 |
| whisper.cpp v1.9.5 (ggml-org/whisper.cpp, release tarball checked with SHA-256 at build time) | Speech to text runtime (`ml:whisper`) | MIT |
| OpenAI Whisper models (ggml conversions) | Speech to text models | MIT |
| ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android` 1.31.0) | Runs DeepFilterNet 3. Its 1DS telemetry provider is removed from the manifest and telemetry is turned off (`ml:voice`) | MIT |
| DeepFilterNet 3 | AI voice cleanup model, downloaded; Clipra's Kotlin port of its libDF processing (`ml:voice`) | MIT or Apache-2.0 (dual) |
| RNNoise v0.2 | Lite voice cleanup, vendored with its weights in `ml/voice/src/main/cpp/rnnoise` (origin in `SOURCE.md`) | BSD-3-Clause |
| libebur128 (if used) | Loudness measurement | MIT |
| LiteRT (`com.google.ai.edge.litert:litert` 2.3.0, with `litert-api`, which brings Play's `ai-delivery` and `asset-delivery`, unused) | Runs the MediaPipe vision models (`ml:vision`); no telemetry | Apache-2.0 |
| MediaPipe selfie segmenter (`image_segmenter/selfie_segmenter/float16/1`, built into the APK, SHA-256 checked at build time) | Person cutout | Apache-2.0 |
| MediaPipe face detector (`face_detector/blaze_face_short_range/float16/1`, built into the APK, SHA-256 checked at build time) | Face follow (#52) | Apache-2.0 |
| MediaPipe full-range face detector (`face_detection_full_range_sparse.tflite`, the file and generation MediaPipe's own build pins in `mediapipe-assets`, built into the APK, SHA-256 checked at build time) | Reframe's Face mode (#182): faces up to five metres away | Apache-2.0 |
| MediaPipe object detector model | Subject follow (planned) | Apache-2.0 |
| Marian NMT, browsermt fork (`browsermt/marian-dev` at 2781d735, built from source in `ml:translate`, each archive checked with SHA-256), with SentencePiece (Apache-2.0), ruy (Apache-2.0), cpuinfo (BSD-2-Clause), simd_utils (BSD-2-Clause), intgemm (MIT) and the code Marian builds in (CLI11 BSD-3, cnpy, faiss, mio, phf, spdlog, yaml-cpp, zstr MIT, pathie-cpp BSD-2, zlib, half_float BSD, sse_mathfun zlib); notices in `feature/settings/src/main/assets/licenses/Marian.txt` | Offline caption translation (#47) | MIT and the licenses listed |
| Mozilla Firefox Translations models (downloaded at run time from Mozilla's model registry, unmodified) | Translation models | MPL-2.0 (model data, ADR 0007) |
| Google Mobile Ads Next-Gen SDK (`com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk` 1.5.0, with Play services, Cronet, Gson, Guava, OkHttp and Tink, all Apache-2.0 or BSD) | Export interstitials (`monetization`) | Google Mobile Ads SDK terms |
| Google User Messaging Platform SDK (`com.google.android.ump:user-messaging-platform` 4.0.0, with Play services basement) | Ad consent (`monetization`) | Android Software Development Kit License |
| Play Billing Library (`com.android.billingclient:billing-ktx` 9.1.0, with Google's data transport for its diagnostics) | Clipra Pro purchase (`monetization`) | Android Software Development Kit License |
| Bricolage Grotesque, Geist, Geist Mono | Fonts | SIL Open Font License 1.1 |

The fonts are the variable TTFs from the google/fonts repository, bundled in `core/fonts/src/main/res/font` (shared by the interface and the text renderer) with their licenses in `core/designsystem/src/main/assets/licenses`:

| File | Source (google/fonts) | SHA-256 |
|---|---|---|
| `geist.ttf` | `ofl/geist/Geist[wght].ttf` at 718e1db | `73894e0448cae90a92b6c2f8732b7bb9acb7b94c418bff559dad4a18e1de9659` |
| `geist_mono.ttf` | `ofl/geistmono/GeistMono[wght].ttf` at 9e25e2b | `d00e590b8eb3a59acc329b2d044fd143ae935090b7da33199ebee27cc7de8196` |
| `bricolage_grotesque.ttf` | `ofl/bricolagegrotesque/BricolageGrotesque[opsz,wdth,wght].ttf` at 6ce172f | `413e7357809ddd12fd80a96a8a396de0e401638d4acd3cb3e37532f0472ac682` |

Settings > Open-source licenses lists these components and shows their license texts, kept in `feature/settings/src/main/assets/licenses` (Apache-2.0 from apache.org; the MIT and BSD texts from whisper.cpp v1.9.5, ONNX Runtime v1.31.0, DeepFilterNet at the pinned model commit and the vendored RNNoise) and, for the fonts, `core/designsystem/src/main/assets/licenses`.

The icons are drawn from the design's own SVGs (`design/static/`), so they carry no third-party license. The About screen's coffee cup, globe, heart and envelope (#284), the editor's cut left and cut right (#293), and its cut (scissors) and paste (a clipboard) (#340) have no board; they are drawn for Clipra in the same style, so they carry none either.

The IDCT logo on the About screen (`feature/settings/src/main/res/drawable/settings_idct_logo.xml`, made from IDCT's own SVG) is IDCT's mark. It is not covered by the Apache License, which grants no rights to trademarks (section 6); IDCT Bartosz Pachołek keeps all rights to it. The support buttons beside it link to Buy Me a Coffee and GitHub Sponsors and use their colours; no code or graphics of theirs ship in the app.

Models come from their official sources only, pinned to a revision and checked with SHA-256; the sources are listed in `docs/architecture.md`, section 6.

## Build and test tools

Used to build and test the app; none of them ship in it.

| Component | Use | License |
|---|---|---|
| Gradle, Android Gradle Plugin, Kotlin Gradle plugins, KSP | Build | Apache-2.0 |
| JUnit 4 | Unit tests | EPL-1.0 (tests only, not distributed) |
| AndroidX Test, Compose UI test, WorkManager testing (`work-testing`), kotlinx-coroutines-test | Tests | Apache-2.0 |
| AndroidX Benchmark (Macrobenchmark, baseline profiles), UiAutomator | Startup and editor benchmarks and the baseline profile (`benchmark`, #77) | Apache-2.0 |
| Spotless Gradle plugin | Runs ktlint over the Kotlin sources | Apache-2.0 |
| ktlint | Kotlin style check | MIT |
| Robolectric | Runs Android code in JVM tests | MIT |
| Roborazzi | Screenshot tests | Apache-2.0 |
| Compose UI test accessibility, Accessibility Test Framework for Android | The accessibility checks of the main flows on the device (#75), the same checks Accessibility Scanner runs | Apache-2.0 |
| FFmpeg (command line, on the developer's machine) | Generated the synthetic test clips in `core/engine/src/androidTest/assets/spike/` and encoded the voice test set | LGPL/GPL tool; not part of the build, and the generated clips carry no license |
| LibriVox "Faraon", volume 2, chapter 1 (archive.org `faraon2_1605_librivox`) | 42 s of Polish speech for the whisper spike (`ml/whisper/src/androidTest/assets/`) | Public domain |
| LibriVox "Grim: The Story of a Pike", chapter 1 (archive.org `storyofapike_1304_librivox`) | 10 s of speech in the voice cleanup test set (`core/engine/src/androidTest/assets/golden/voice/`), with synthetic wind and traffic noise added, and 42 s of English for the whisper spike | Public domain (CC0) |
| Pillow (Python, on the developer's machine) | Draws the Play store icon and composes the store screenshots (`scripts/store/graphics.py`, #78; `scripts/store/screenshots.py`, #282) | MIT-CMU (HPND); not part of the build |
| Mixkit stock video (clips 42323, 2213, 51689, 51502, 34388, 34487) and the track "Just Keep Walking" | The footage and music in the demo projects of the Play store screenshots (`app/src/main/play/listings/*/graphics/`, #282); the voiceover over clip 42323 is generated (ElevenLabs text to speech) | Mixkit License; only in the store graphics, not in the app |
| GitHub Actions: `actions/checkout`, `actions/setup-java`, `actions/upload-artifact`, `gradle/actions/wrapper-validation`, `actions/cache`, `r0adkll/upload-google-play` | CI and the release to Google Play (`.github/workflows/ci.yml`, `release.yml`) | MIT |

CI doesn't use `gradle/actions/setup-gradle`: since v6 its caching is a proprietary component under Gradle's terms of use. `actions/setup-java` caches Gradle instead, but only under the exact hash of the build files and only from a green job. A second `actions/cache` use holds just Gradle's downloaded dependencies (`~/.gradle/caches/modules-2`), keyed by their file list, so a build-file change or a red run still restores the newest dependency set instead of downloading everything, and saves after red runs too. A third `actions/cache` use caches the Android jars Robolectric downloads from Maven Central at test time, which neither Gradle cache covers.
