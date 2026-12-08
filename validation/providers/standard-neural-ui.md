# Standard neural UI exposure — qualification record

Branch `feat/standard-neural-ui-local`, worktree `C:/git/pristinepage/.worktrees/standard-neural-ui`, input `73351482` (main 0.15.0). This record documents the 8 December 2026 standard-UI exposure. It does not claim provider acceptance, quality acceptance, release signing or publication.

## Outcome

DocQuad page detection, Paddle UVDoc curved correction and the GCDRNet GC illumination candidate now compile into the standard release variant. Availability is decided at runtime by the exact hash-verified private asset, the arm64/API device predicate and the image ledger. A missing or damaged asset shows an import/repair action; a device or runtime refusal shows a distinct honest state. The classical pipeline remains the default. The GCDRNet GC package remains a candidate, not an accepted provider.

## Debug-gate inventory and disposition

| Gate | Location | Disposition |
|---|---|---|
| ONNX Runtime 1.32.0 only in debug | `image-android/build.gradle.kts` | Moved to `implementation`; present in release. |
| Real DocQuad/UVDoc ORT bridge only in debug; release stub returned false | `image-android/src/{debug,release}/.../DocQuadCpuRuntime.kt` | Real bridge moved to `src/main`; release stub deleted. |
| GC illumination runtime only in debug | `image-android/src/debug/.../GcdrNetAppearanceCpu.kt` | Moved to `src/main`. |
| GC tensor adapter only in debug | `image-android/src/debug/.../GcdrNetAdapter.kt` | Moved to `src/main`. |
| Debug Application supplied the appearance factory | `app/src/debug/.../DebugPristinePageApplication.kt` | Deleted; `PristinePageApplication` supplies the private runtime in every variant. |
| ORT network/telemetry removal only in debug manifest | `image-android/src/debug/AndroidManifest.xml` | Removal moved to `image-android/src/main/AndroidManifest.xml`; debug manifest deleted. |
| GC qualification harness | `image-android/src/debug/.../GcdrNetQualificationCpu.kt` | Kept debug-only; not user-facing. |
| Synthetic fixture provider and interruption activity | `app/src/debug/kotlin/.../testing/*` | Kept debug-only; not user-facing. Release manifest assertions reject both. |
| Data portability/interruption witnesses | `data/src/debug/kotlin/.../*Witness.kt` | Kept debug-only; not user-facing. |
| Neural preset cards in the generic Look carousel | `EditorLookCarousel(showNeural = false)` | Kept hidden by presentation design: the dedicated `NeuralIlluminationPanel` is the single user-facing illumination entry. This is not a build-type gate. |
| `BuildPolicy.releaseProviderAllowlist` | `app/src/main/.../BuildPolicy.kt` | Unused bootstrap constant; no runtime or UI gate. Final selectability is `ProviderRegistry` plus asset/device/ledger state. |

## Code boundary

- `NeuralDeviceCapability` is the single API 26 / 64-bit / arm64 predicate used by the detector and appearance runtimes.
- `NeuralPageDetection` remains the single process store for DocQuad/UVDoc; `ModelAssetStore` remains the only private asset store with exact length/SHA-256 verification, staged write, atomic publication, lease-aware removal and interrupted-stage cleanup.
- `GcdrNetAppearanceCpu` opens the private GC graph only after the verified asset and device predicate pass. It calls `OrtEnvironment.setTelemetry(false)` and checks runtime `1.32.0` plus the CPU provider.
- The standard Application uses `noBackupFilesDir/appearance-models`; geometry providers use `noBackupFilesDir/geometry-models`. No model bytes are bundled.
- `neuralUiAction` is the single availability-to-UI mapping used by all three entries: missing model → import, damaged model → repair, ready → action, insufficient ledger → memory message, unsupported device → device message, unavailable runtime → runtime message, loading → no control yet.
- UVDoc remains an image-output profile with the recorded 712-pixel preview/export contract and zero-rotation requirement. It is not presented as a map provider.

## Build evidence

- Input main `73351482`; release build `:app:assembleRelease` succeeded with the pinned offline toolchain (JBR 21.0.8, Gradle 9.3.1, AGP 9.1.1, Kotlin 2.3.21).
- Unsigned `app/build/outputs/apk/release/app-release-unsigned.apk`: 241,076,581 bytes, SHA-256 `acea19b9e26430933fefce4a8286e10e005fe904558e86326b7510fdaba3f981`. The retained `standard-release-aligned.apk` has the same bytes; the earlier `6392ecfc82e6d734000185a1b3c7662beb36e72df6fc71f71a8dfc432a6f461f` digest belonged to a superseded build and is not the final artifact.
- Signed local-test `standard-release-signed.apk`: 241,152,052 bytes, SHA-256 `36f7b6e0fdd9d99f9f5be7c9f624616c5504e50d15569c354b52f2d2a6503235`, certificate SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`.
- Release DEX contains `NeuralFrameAction`, `NeuralUiAction`, `GcdrNetAppearanceCpu`, `DocQuadCpuRuntime`, `UvDocRenderer`, `NeuralPageDetection` and the neural entry strings; the signed artifact reports package `app.pristinepage`, version `0.15.0`, minSdk 26, targetSdk 36 and no `INTERNET` or network-state permission.
- Release APK contains `lib/arm64-v8a/libonnxruntime.so` and `lib/onnxruntime4j_jni.so`; no `.onnx` or `.ort` entry.
- Merged release manifest and `ManifestPolicyTest` reject `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, broad storage permissions, `ai.onnxruntime.TelemetryInitializer`, the synthetic fixture provider and the interruption activity.
- Full host suites: image 336 tests / 0 failures / 1 skipped (`UvDocCpuParityTest`); app 415 tests / 0 failures. Lint: debug 0 errors / 30 warnings; release 0 errors / 31 warnings.
- Release redistribution of the ONNX Runtime native binary still awaits the unresolved native notice correspondence recorded in [the runtime qualification](ort-docquad-qualification.md) and [the notice delta](../../licenses/dependencies/t08-ort-delta.md).

## Device journey

The runtime journey ran on the claimed LDPlayer 9 guest index 8, serial `emulator-5570`: Android 9 / API 28, `arm64-v8a`, 1280x720 at density 240. The installed debug package `app.pristinepage.debug` is version `0.15.0-debug`, 255,073,070 bytes, SHA-256 `0aa244ae00dce14f6836ea6558a26268b53154084fb856dd098c978ab3f992f4`, last updated 8 December 2026 11:47:07. The installed `base.apk` was re-hashed on the guest and matches that artifact. The debug package carries the same `src/main` provider code and ONNX Runtime 1.32.0 as the release candidate; the release APK itself was not used for the runtime journey because of the pre-existing library limitation recorded below.

All three models were imported through the system file picker and the private store was read back with its exact hashes:

- DocQuad: `docquad-v1-f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a.asset`, 13,404,960 bytes, SHA-256 `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a`.
- UVDoc: `paddle-uvdoc-v1-54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6.asset`, 31,684,150 bytes, SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`.
- GCDRNet GC: `gcdrnet-gcnet-v1-403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3.asset`, 5,958,076 bytes, SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3`.

The absent states were exercised before import: the illumination panel showed `The private neural illumination model is not installed. Import it from this device.` with `Install neural illumination model`; the crop panel showed `Import neural page detector`; the curve section showed `Import UVDoc correction model`. After import the same entries changed to their ready actions without reinstalling or changing build type.

1. Illumination: the GCDRNet model was imported from `/sdcard/Download/pristinepage-standard-gcdr.onnx`. The panel exposed Light and Medium chips, Medium was selected, and it reported `Neural illumination selected at Medium strength.` Retrying the preview produced a `Rendered page preview, resized for display` without an unavailable state.
2. DocQuad: the detector was imported from `/sdcard/Download/pristinepage-standard-docquad.ort`. `Detect page (neural)` became enabled. The draft was reset to the whole image and switched to Perspective, so the prior quad could not be mistaken for the seed. `Detect page (neural)` opened the review dialog with `Keep current frame` and `Use these corners`; accepting the proposal saved recipe revision 5 as `perspective_v1` with corners top-left (0.274287, 0.126897), top-right (0.759546, 0.131434), bottom-left (0.275560, 0.889872) and bottom-right (0.756765, 0.893487). The whole-image quad would have been (0,0)-(1,1), so the action produced a real page frame.
3. UVDoc: the model was imported from `/sdcard/Download/pristinepage-standard-uvdoc.onnx`. `Neural curved correction` became available and reported `Selected: Neural curved correction (UVDoc)`. The preview rendered, and applying saved recipe revision 6 as `rough_crop_dewarp_v1` with provider `paddle_uvdoc_image_source_v1`, asset SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`, profile SHA-256 `b336c1eaa471a4ae1d49cac90d97870f630e61e1eece037e18852767bd23ff96` and variant `bgr_chw_crop_fit712_rgb8_output_v2`. The same revision retained `provider_appearance_v1` with `gcdr_gc` at strength 0.5.
4. Reopen: leaving to the album and reopening page 1 rendered the stored recipe again with `Requested page preview: Neural medium` and no unavailable message, so the corrected geometry and appearance are durable rather than draft-only.
5. Export: the album exported with the default JPEG, Standard size and Maximum quality settings. The artifact `b0be7cea-c4a7-43a9-bdcd-535add13f2e4` is 10,903 bytes with SHA-256 `6faa51cbd1b3ba3dba8c35b2d4b46e85294af6d18088afb75f07b4bfeb1c6833`, verification `NAMED_ALBUM_READBACK_V1` and state `READY`. The saved `/sdcard/Download/DocQuad appearance 6b2703c8-29e0-41f8-a628-1b46060ded60_1.jpg` was pulled back, hashed identically, and decoded as a 256x256 JPEG. Its `ExportPage` row names both providers with runtime `onnxruntime-android-1.32.0-cpu`, so the export exercised UVDoc geometry and GC appearance together.

The source was not modified: page 1 reads source blob `aa9fd787-2e23-4f43-abcb-d2b39be93453` from `sources/aa9fd787-2e23-4f43-abcb-d2b39be93453/original.bin`, 968 bytes, SHA-256 `2e950092157d9d621a5b1cb3bb330da32e5b28651d3a53b7d8729265b5f3e558`, with a modification time of 7 December 2026 20:45, before every edit in this journey. The guest-side file hash still matches that value.

Raw screenshots and database copies remain in the ignored local evidence folder `.local-evidence/standard-neural-ui/`; they are not part of this commit.

## Remaining limits

- The standard release package could not open its private library on this API 28 guest: `PristinePage: library-failed STORAGE_FAILED private_store_open_failed retryable=true`, caused by `java.io.IOException: Library folder descriptor ancestry is unavailable` from `AndroidLibraryDescriptorAncestry.observe` through `AndroidDefaultSourceScope.<init>` and `PrivateImportStore.openStore`. The failure reproduced with and without the appearance runtime and with a debuggable release build, while the debug package opens its library normally. This is a pre-existing standard-build library defect, not a provider compile failure, and it leaves the release-package runtime journey unperformed. The release build, DEX and manifest assertions above still stand.
- The device journey used one synthetic 256x256 page. It establishes that each provider loads and executes, not representative-page quality, publisher-golden correspondence, API 29+ behaviour, physical-device performance or production acceptance.
- GCDRNet GC is a candidate with synthetic-page evidence only; representative-page, publisher-golden and Android GC-only quality acceptance remain open.
- DocQuad and UVDoc provider/quality acceptance is not established by a successful load or this journey.
- The standard build is a local development/release variant signed only for local testing; no production signing, APK publication, store upload or release-quality claim is made.
