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
- Unsigned `app/build/outputs/apk/release/app-release-unsigned.apk`: 241,076,581 bytes, SHA-256 `6392ecfc82e6d734000185a1b3c7662beb36e72df6fc71f71a8dfc432a6f461f`.
- Release DEX contains `NeuralFrameAction`, `NeuralUiAction`, `GcdrNetAppearanceCpu`, `DocQuadCpuRuntime`, `UvDocRenderer`, `NeuralPageDetection` and the neural entry strings.
- Release APK contains `lib/arm64-v8a/libonnxruntime.so` and `lib/onnxruntime4j_jni.so`; no `.onnx` or `.ort` entry.
- Merged release manifest and `ManifestPolicyTest` reject `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, broad storage permissions, `ai.onnxruntime.TelemetryInitializer`, the synthetic fixture provider and the interruption activity.
- Full host suites: image 336 tests / 0 failures / 1 skipped (`UvDocCpuParityTest`); app 415 tests / 0 failures. Lint: debug 0 errors / 30 warnings; release 0 errors / 31 warnings.
- Release redistribution of the ONNX Runtime native binary still awaits the unresolved native notice correspondence recorded in [the runtime qualification](ort-docquad-qualification.md) and [the notice delta](../../licenses/dependencies/t08-ort-delta.md).

## Remaining limits

- GCDRNet GC is a candidate with synthetic-page evidence only; representative-page, publisher-golden and Android GC-only quality acceptance remain open.
- DocQuad and UVDoc provider/quality acceptance is not established by a successful load or this journey.
- The standard build is a local development/release variant signed only for local testing; no production signing, APK publication, store upload or release-quality claim is made.
