# Release identity and artifact record

This record describes the exact unsigned release artifacts built for T-12. It is a local build/inspection record, not a production release or a Play Console upload.

## Candidate and build

| Item | Value |
| --- | --- |
| Candidate commit | `f1a8943ab3888982e58f52dfa3e69c2d54a9e648` |
| Branch / worktree | `feat/t12-publication-package` / `.worktrees/t12-publication-package` |
| Version name / code | `0.18.0` / `37` |
| Application ID | `app.pristinepage` |
| Namespace | `app.pristinepage` |
| Compile SDK | 37 |
| Target SDK | 36 |
| Minimum SDK | 26 |
| Build Tools | 36.0.0 |
| AGP / Gradle / Kotlin / KSP | 9.1.1 / 9.3.1 / 2.3.21 / 2.3.14 |
| JDK | Android Studio JBR 21.0.8 |
| Build tasks | `:app:bundleRelease`, `:app:assembleRelease` |
| Build result | Both `exit=0`; strict offline dependency verification; 4 workers; 4 GiB Gradle heap |

Exact command shape, with process-local homes and `ANDROID_SDK_HOME` unset:

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=4 --dependency-verification=strict :app:bundleRelease
gradlew.bat --offline --no-daemon --console=plain --max-workers=4 --dependency-verification=strict :app:assembleRelease
```

The approved local OCR stage `validation/raw/providers/ocr-app-standard-r28c` was copied unchanged from the main clone into this worktree and re-verified by `verifyBundledOcr` (`Verified exact local OCR input or APK inventory`). No dependency or model was acquired.

## Signed-release state

The release build type has `signingConfig = null` in [`app/build.gradle.kts`](../../../app/build.gradle.kts). The AAB has no `META-INF` signature entries. The unsigned release APK fails `apksigner verify` with `Missing META-INF/MANIFEST.MF`, which is the expected unsigned result, not a broken signature. No production key exists in the worktree and none was created.

## Artifact hashes and sizes

| Artifact | Path in build output | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Release AAB | `app/build/outputs/bundle/release/app-release.aab` | 226,964,260 | `2541858ad858226c02c9805e4814563b35880fd130036c8709f3c016921d3391` |
| Release APK, unsigned | `app/build/outputs/apk/release/app-release-unsigned.apk` | 241,117,009 | `1eaf80af263c66039bacaf883ed6081e0b3e2238436ed8499132b128912b149c` |

AAB inventory: 633 entries; 226,826,598 compressed bytes; 468,486,940 uncompressed bytes; base module 213,030,198 compressed bytes and 432,030,819 uncompressed bytes. APK inventory: 625 entries; 240,962,949 compressed bytes; 432,177,604 uncompressed bytes. Full entry lists and per-entry SHA-256 values are in [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv) and [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv).

The APK's `META-INF/version-control-info.textproto` contains `generate_error_reason: NO_VALID_GIT_FOUND`; the AAB/APK do not carry a valid VCS commit stamp. Release identity is established by the recorded candidate, the build record and the exact artifact hashes, not by an artifact self-report.

The Play Console size limits inspected on 9 December 2026 are 500 MB for a base module, 500 MB per feature module, 1.5 GB per asset pack and 4 GB cumulative for modules plus install-time asset packs. The base module is under the limit. Because the app is above 200 MB, Play may show a non-blocking large-app dialog to users on mobile data; the 200 MB figure is the advisory dialog threshold, not the base-module limit. The exact Play-calculated download size is available only after upload. [Play size-limit help, inspected 2026-12-09](https://support.google.com/googleplay/android-developer/answer/9859372?hl=en).

## Merged manifest and permissions

The exact merged release manifest is preserved at [`receipts/merged-release-manifest.xml`](receipts/merged-release-manifest.xml); the committed LF-normalized receipt blob is 7,443 bytes, SHA-256 `7271df50197c97bff4f112050add6efd02e0161e92db091759854deabeb98e33` (the Windows working copy before Git normalization had the same XML content). `aapt2` badging and permission dumps are in [`receipts/apk-badging.txt`](receipts/apk-badging.txt) and [`receipts/apk-permissions.txt`](receipts/apk-permissions.txt). The AAB's own `base/manifest/AndroidManifest.xml` entry is 13,043 bytes, SHA-256 `0cbcef9eb4143c22dd802dc050a0021ddb9bcf4f44dc6eaf118c852c0cce5332`; its protobuf string table contains `app.pristinepage`, `0.18.0` and `37`. `BundleConfig.pb` is 628 bytes. The text merged manifest and the APK badging are used for the detailed declarations because the AAB manifest is protobuf-encoded.

Declared permissions:

| Permission | Type | Purpose |
| --- | --- | --- |
| `android.permission.CAMERA` | Dangerous/runtime | Take a photo; requested only for the camera route. Import remains usable on refusal. |
| `android.permission.WAKE_LOCK` | Normal | WorkManager/AndroidX runtime support; no app-specific wake-lock use is claimed. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Normal | Library-inherited from WorkManager; the boot rescheduling receiver is disabled in this build. |
| `android.permission.FOREGROUND_SERVICE` | Normal | WorkManager foreground-service support; no app-defined service or foreground-service type is declared. |
| `app.pristinepage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature, app-defined | AndroidX local-broadcast protection generated by the merged libraries. |

Confirmed absent: `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `com.google.android.gms.permission.AD_ID`. The ONNX Runtime AAR's `INTERNET`, `ACCESS_NETWORK_STATE` and telemetry-initializer declarations are removed in [`image-android/src/main/AndroidManifest.xml`](../../../image-android/src/main/AndroidManifest.xml); the runtime calls `setTelemetry(false)` before session creation in the main provider paths.

The manifest declares `<uses-feature android:name="android.hardware.camera.any" android:required="false" />`, but `aapt2` also reports an **implied required feature** `android.hardware.camera` because the app requests `CAMERA`. Play device filtering will therefore treat a camera as required, even though import-only use is supported. This is a distribution-scope finding, not a runtime failure. A future manifest change to add `android.hardware.camera` as `required="false"` would widen reach; it was not made here because it is a build/manifest change outside the AAB-only scope.

## Components

The merged manifest contains 13 components. App-defined components:

| Component | Exported | Protection | Notes |
| --- | --- | --- | --- |
| `app.pristinepage.MainActivity` | `true` | Launcher `MAIN`/`LAUNCHER` filter | Required exported launcher. |
| `app.pristinepage.capture.CaptureStageProvider` | `false` | No URI grants | Private capture staging. |
| `app.pristinepage.export.FinishedExportProvider` | `false` | `grantUriPermissions="true"`, paths only `files/shared-exports/` | Explicit share/export boundary. |

Library components: `com.anggrayudi.storage.EmptyActivity` (non-exported), CameraX `MetadataHolderService` (disabled, non-exported), AndroidX Startup `InitializationProvider` (non-exported), WorkManager `SystemJobService` (exported with `BIND_JOB_SERVICE`), `SystemForegroundService` (non-exported), `ForceStopRunnable$BroadcastReceiver` (non-exported), `RescheduleReceiver` (disabled, non-exported), `DiagnosticsReceiver` (exported with `DUMP`), Room `MultiInstanceInvalidationService` (non-exported) and AndroidX Profile Installer `ProfileInstallReceiver` (exported with `DUMP`). The exported library components are standard AndroidX surfaces protected by signature/system permissions; no app-defined service or receiver is exported.

The full component table is [`receipts/components.tsv`](receipts/components.tsv).

## Native libraries

Only `arm64-v8a` is packaged; `ndk.abiFilters += "arm64-v8a"` in [`app/build.gradle.kts`](../../../app/build.gradle.kts). Nine native libraries total 44,282,048 uncompressed bytes.

| Library | Bytes | SHA-256 | Origin |
| --- | ---: | --- | --- |
| `libonnxruntime.so` | 36,307,776 | `580c8a2e25cde963e753dac1d0d3f52467016b7f4a52ce11a5d2800a0a1a3150` | ONNX Runtime Android 1.32.0 |
| `libonnxruntime4j_jni.so` | 91,808 | `8b3d9427a9013a265987668b36332fa69967a761e90295c7bdca9a41c97c56bd` | ONNX Runtime Android 1.32.0 |
| `libtesseract.so` | 4,264,888 | `b2c7c35fb0e0ad91c9357ee3131b7dcf933ef7c146c513e02d8910c3e6d018d8` | Tesseract4Android 4.9.0 r28c |
| `libleptonica.so` | 3,030,976 | `6d6d1d6063df2f71ab1c97106c17ea403615911f548b66d972f8a43f51dcbde3` | Tesseract4Android 4.9.0 r28c |
| `libjpeg.so` | 305,216 | `f8e9fbc6e6d3e26750e951611685fce67e654d26b9945b48c87ea65257aca97e` | Tesseract4Android 4.9.0 r28c |
| `libpngx.so` | 233,864 | `157e23fde3e7d836d0486aad218148faae83526b1fa1cc2f6530ce96192072fb` | Tesseract4Android 4.9.0 r28c |
| `libimage_processing_util_jni.so` | 32,528 | `0292b063fafccf734472cbb59588e756c2dbca907c72021ba6fbf126385508a2` | CameraX |
| `libsurface_util_jni.so` | 4,896 | `a5c9d1928ea92ec7a94dff8cf666e7739cd734198b9f0ae1d4e28ea3c86516ba` | CameraX |
| `libandroidx.graphics.path.so` | 10,096 | `41e9a793c43a0f4fddb19e33f346bace464f30f888ba7b9eaf96294ea115bfb6` | AndroidX Graphics Path |

The APK stores these libraries uncompressed (`extractNativeLibs="false"`), and `zipalign -c -P 16 -v 4` reports `Verification successful`. This is the 16 KiB page-size alignment check required for current 64-bit targets. The receipt is [`receipts/apk-zipalign-16k.txt`](receipts/apk-zipalign-16k.txt).

## Bundled assets and model bytes

| Asset group | Files | Bytes | Notes |
| --- | ---: | ---: | --- |
| OCR traineddata | 124 | 344,846,851 | `tessdata_fast` 4.1.0; no `osd.traineddata`, no combined-script packs |
| OCR notices | 8 | 989,721 | Tesseract, Tesseract4Android, tessdata_fast, Leptonica, IJG JPEG, libpng, clang, NDK toolchain |
| Launcher/icon resources | — | — | Project-authored adaptive icon and monochrome/legacy resources |
| Editor look samples | 5 | 22,577 | 37,253 bytes in source before AAPT optimization; generated from the repo-authored synthetic `F03-smooth` fixture |
| Model bytes | 0 | 0 | No `.onnx`, DocQuad, UVDoc or GCDRNet model file is packaged |

The model check searched every AAB/APK entry for `.onnx`, `.ort`, `docquad`, `uvdoc` and `gcdrnet`; only AndroidX version metadata matched the word `model`, not a model file. The AAB summary records `model_bytes_present: false` in [`receipts/aab-summary.json`](receipts/aab-summary.json).

The app's neural provider registry requires a verified model asset plus a non-null inference reservation and runtime availability; the shipped candidates have `peakInferenceBytes = null` and no assets, so the release cannot select a neural method without a user-supplied model. This is the release-side U-01 gap described below.

## Release defects and limits

Recorded, not hidden:

1. **No distributable neural model bytes under U-01.** The AAB contains provider runtimes and local model-import paths but no model bytes. A fresh release install cannot provide the accepted DocQuad, UVDoc or GCDRNet methods until a model is imported, and no rights-cleared model distribution has been approved. This is a release blocker for a store build that must satisfy U-01; it is not a build failure.
2. **API 26/27 export readback is refused.** T-11 records that PDF readback is refused on API 26/27 while `minSdk` is 26. The app therefore installs on API 26/27 but the export journey is not supported there. See [`validation/ui/t11-pdf-share-receipt.md`](../../ui/t11-pdf-share-receipt.md). Operator decision: narrow distribution or add support.
3. **PNG export is absent.** The UI offers JPEG, image ZIP and PDF; T-11 acceptance covers those formats. PRD FR-12 names JPEG and PNG. Do not advertise PNG. Operator decision: accept the reduced set or authorize a PNG slice.
4. **The camera feature is implicitly required for Play filtering** because of the `CAMERA` permission, despite `camera.any` being optional. This narrows reach to camera devices.
5. **No current-version notice bundle.** The repository's notice index references a `0.10.0-debug` release bundle that is not present in the current tree, and there is no 0.18.0 bundle. See [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).
6. **Physical performance, thermal, OEM, representative-page fidelity and release-quality claims are unperformed.** U-07 makes emulator evidence sufficient for feature validation, not for these release-quality results. The AAB build itself is not a quality or fidelity acceptance.
7. **`largeHeap="true"`** is declared for image processing. It is intentional and visible here; it is not a memory-safety proof or a performance measurement.

## Receipts

- [`receipts/aab-summary.json`](receipts/aab-summary.json) and [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv)
- [`receipts/apk-summary.json`](receipts/apk-summary.json) and [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv)
- [`receipts/aab-native-libs.tsv`](receipts/aab-native-libs.tsv), [`receipts/aab-ocr-assets.tsv`](receipts/aab-ocr-assets.tsv), [`receipts/aab-notices.tsv`](receipts/aab-notices.tsv)
- [`receipts/manifest-facts.tsv`](receipts/manifest-facts.tsv), [`receipts/permissions.txt`](receipts/permissions.txt), [`receipts/components.tsv`](receipts/components.tsv), [`receipts/features.txt`](receipts/features.txt)
- [`receipts/apk-badging.txt`](receipts/apk-badging.txt), [`receipts/apk-permissions.txt`](receipts/apk-permissions.txt), [`receipts/apk-signature.txt`](receipts/apk-signature.txt), [`receipts/apk-zipalign-16k.txt`](receipts/apk-zipalign-16k.txt), [`receipts/aab-signature.txt`](receipts/aab-signature.txt)
