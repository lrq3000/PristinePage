# Neural curves and DocQuad synchronization handoff

**Functional witness on the synchronized tip; not acceptance, not release evidence.** The branch merges current `main` without changing its tree, and the four requested journeys passed on one exclusively claimed LDPlayer guest. Independent numerical and provider reviews remain outstanding.

## Exact tip and merge

| Item | Value |
|---|---|
| Source/test tip | `f93313d2` (`integration/neural-curves-sync-local`) |
| First parent | `c945804a` (certified curve admission plus DocQuad neural geometry integration) |
| Second parent | `580470ee` (`main`, version 0.14.0, debug-only GCDRNet illumination provider and export/persistence changes) |
| Merge tree | Byte-identical to `580470ee`; no file exists only on the integration branch |
| Version | `0.14.0-debug`, Android version code 32 |
| Docs/evidence tip | This commit; it adds only this handoff |

The ten conflicts were all in DocQuad, editor, provider, strings, operational-plan, or evidence files. Main's evolved superset was taken for `NeuralFrameAction.kt`, `PageEditorScreen.kt`, `neural_geometry.xml`, `NeuralPageDetection.kt`, `ProviderRegistry.kt`, the debug/release `DocQuadCpuRuntime.kt`, `OPERATIONAL_PLAN.md`, `atelier-curve-admission.md`, and `docquad-android-debug.md`. The certified curve-admission source and tests are byte-identical in `main`, so the merge preserves them without duplicating an older DocQuad implementation. No history was rewritten. The classical automatic seed, Find edges, Suggest a curve, manual frame, and ordinary appearance remain the defaults; Detect page (neural) remains an additional opt-in action.

## Host matrix

Command, from the assigned worktree, with the project-owned JUnit scratch and the pinned offline toolchain:

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=2 --dependency-verification=strict -Pandroid.builder.sdkDownload=false -I .local-evidence/sync/junit-temp.init.gradle :core:test :test-fixtures:test :data:testDebugUnitTest :image-android:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug
```

The fresh worktree had no local signing directory and no private OCR stage. The verified `validation/raw/providers/ocr-app-standard-r28c` stage was copied unchanged from the main clone (136 files, 337.4 MiB; the build task re-verified its hashes) and the standard debug variant was pointed at the existing S-01/I-01 development keystore through a local-only init script. No new key, dependency acquisition, model acquisition, production signing, or release artifact was created.

| Suite | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| `:core:test` | 370 | 0 | 0 | 0 |
| `:test-fixtures:test` | 15 | 0 | 0 | 0 |
| `:data:testDebugUnitTest` | 1,490 | 0 | 0 | 0 |
| `:image-android:testDebugUnitTest` | 333 | 0 | 0 | 1 |
| `:app:testDebugUnitTest` | 408 | 0 | 0 | 0 |
| **Total** | **2,616** | **0** | **0** | **1** |

Lint: **0 errors, 30 warnings, 1 hint**. The focused numerical curve cases passed (`AtelierCurveAdmissionTest` 5, `AtelierProjectiveContourTest` 14, `BezierGeometryEngineTest` 7); the focused DocQuad cases passed (`DocQuadGeometryTest` 6, `DocQuadDetectorTest` 5, `ProviderRegistryTest` 4, `ManifestPolicyTest` 5). The one skipped image case, `UvDocCpuParityTest`, is not counted as a pass.

## Exact application pair

| Package | Bytes | SHA-256 | Signer certificate SHA-256 |
|---|---:|---|---|
| `app.pristinepage.debug` | 255,069,210 | `289f1d9d786f009fb4702f9341a8efda19a847ab6f223ebcd5becd44303dce58` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| `app.pristinepage.debug.test` | 5,284,422 | `a7aef4d52695e5b66eb163ae096de0894d6d624e98c5f9eab3772fd8e71911f0` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |

Both `apksigner verify --print-certs`, `aapt2 dump badging`, `aapt2 dump xmltree`, `zipalign -c`, and zip-content inspection passed. The app manifest declares `largeHeap=true` and contains no `INTERNET`, `ACCESS_NETWORK_STATE`, or `CHANGE_NETWORK_STATE` permission and no `ai.onnxruntime.TelemetryInitializer`. Neither APK contains an `.onnx` or `.ort` entry or a model-path entry. The runtime still calls `setTelemetry(false)`, checks ONNX Runtime 1.32.0 and the CPU provider, and uses one thread per ORT pool. ORT remains debug-only; release redistribution rights and the native notice correspondence remain open.

## Device matrix

One released LDPlayer 9 guest was reclaimed through the shared allocator: `agent-pristinepage-uvdoc-5864224bedf6`, index 8, serial `emulator-5570`, Android 9 / API 28, ABIs `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`, 4,096 MiB guest memory, allocator generation `966305ff-c095-42b5-ba84-63e432df9d98`. Admission observed 35,898,408,960 free bytes and 38,028,068 KiB available physical RAM. Both `app.pristinepage.debug` and `app.pristinepage.debug.test` were positively absent before installation; the exact pair was installed fresh and both installed `base.apk` hashes matched the artifacts. The app model store was empty at entry.

The DocQuad input was the pinned 13,404,960-byte ORT asset with SHA-256 `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a`. Fixture UUID was `c707935f-c1af-45e4-a4f8-cbd63bbfeb99`; the three 256×256 synthetic PNGs and their three 64×64 reference heads were staged with these exact SHA-256 values before the run and removed afterwards: `blank.png` `a3684197d1fba631f63afa791d1505e6e412fc1c505d3136bf264b8a25fe7118`, `blank.heads.f32le` `daeaa05516ee9b2f2bc05d7bcaf5952351ab483934b827a95bcded0b7be15154`, `flat.png` `2e950092157d9d621a5b1cb3bb330da32e5b28651d3a53b7d8729265b5f3e558`, `flat.heads.f32le` `22c8685f398f4e5c50a5a2fd3a29a4bfce7ba451d6c7651ab1341b2e9f9f256a`, `bowed.png` `c6c308c9526f32d4b2e04ac1c032114e8b02fb9ebf96e904a13a57fcaeff19fb`, `bowed.heads.f32le` `634538fc3dd465cbaceb7da9e89e33648a99b344f8bbd213399ba58a86a92f71`.

| Journey | Exact case | Result | Wall time |
|---|---|---|---|
| Manual bow save/reopen/export | `EditorShapeScreenTest#visibleManualSideBowRendersSavesReopensAndExports` | `OK (1 test)` | 9.073 s |
| Bézier tangent bow save/reopen/export | `EditorShapeScreenTest#visibleBezierTangentBowRendersSavesReopensAndExports` | `OK (1 test)` | 27.081 s |
| DocQuad first import, review, discard, accept, adjust, save, reopen, export | `DocQuadEditorJourneyTest#compareHeadsReviewAdjustSaveReopenAndExport` | `OK (1 test)` | 21.752 s |
| Ordinary classical library/editor path | `LibraryEditorJourneyTest#nonfirstPageAppliesAndRecreatesThroughDefaultNavigationThenReturnsToThatSamePage` | `OK (1 test)` | 15.743 s |

Each curve case produced preview, reopened, and export screenshots (three per case) with the expected 40% Manual bow and 90% Bézier tangent checks inside the test. The DocQuad witness logged first import through system Files, an unchanged draft before acceptance, a saved revision, unchanged original bytes, and a decoded private JPEG 124×196 at 5,059 bytes. Android raw-head parity on 1.32.0 CPU stayed within the test's 0.001 bound: blank mask/corners max absolute error 4.5776e-5 / 6.2943e-5, flat 1.9073e-5 / 2.2888e-5, bowed 2.0981e-5 / 2.2888e-5; warm `loadAndRunMs` was 165–220 ms. Process-wide `VmHWM` was 294,600 KiB before the first editor inference, 333,860 KiB after the first JPEG verification, and 361,320 KiB after the three parity runs. These are whole-process figures, not an isolated native peak; the 80 MiB debug reservation remains unqualified.

## Shutdown and storage reconciliation

The allocator shut down index 8 after the journeys and verified both original processes exited with code 0: player PID 7548 (start `134411422390847604`) and VM PID 46416 (start `134411422403962410`). `ldconsole isrunning --index 8` returned `stop`; the record is `stopped-released`, owner null, `shutdown_verified=true`; the allocation slot is released; both VMDKs are retained. The final pre-release manifest SHA-256 is `287a3c91f6af531ccabe6f66e2330879ace307a69a2b214a678aa352381b5d57`.

The device-batch audit found index 0 (default/user), index 1 (`agent-pristinepage-batch-94ebea5ddec3`, active under another worker), and index 8 (this task, stopped). No guest was removed. The guest disk is 6.83 GiB; C: free space was about 33.09 GiB after the batch, above the 20 GiB audit trigger and the 8 GiB project floor. The post-batch growth report passed against the preflight baseline; the scoped checkout build roots grew by 1.34 GiB (the app intermediates and output pair dominate), while the sync evidence is about 1 MiB. The project-owned JUnit scratch is empty. Small test-owned PNG/freeze directories under `data/build` remain and are recorded in the growth report; no deletion was performed.

## Evidence paths

Local-only evidence, relative to the worktree (Git-ignored):

- `.local-evidence/sync/picker-adapter-sync-10fed82f39d4/` — artifacts, installed bytes, model-store entry, staged fixture identities, results, four instrumentation transcripts, DocQuad and curve logcat, six curve screenshots, the full command transcript, shutdown receipt, and final manifest.
- `.local-evidence/sync/logs/host-full.log`, `build-apk.log`, and `device-run.log` — host matrix, exact build, and device-run command output.
- `.local-evidence/sync/picker-adapter-sync-edc72df91e04/` — the first claimed attempt, which found the prior package pair absent and stopped/released before any install; the driver was corrected to admit a fresh pair.
- `.local-evidence/sync/picker-adapter-sync-3e118a428e91/` — the pre-claim attempt stopped on a test-APK badging parse, with no guest claim.
- `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` — the exact tested pair at the recorded hashes.

## Residual limits and blockers

1. Synthetic pages only on an API 28 LDPlayer emulator. No physical phone, handset performance, thermal, OEM, real-picker, or representative-page fidelity claim.
2. Functional witness only. Provider acceptance, DocQuad accuracy/quality acceptance, UVDoc or GCDRNet re-qualification, process-death recovery, cancellation under load, accessibility review, and release evidence remain open.
3. The DocQuad 80 MiB debug reservation is not qualified by the whole-process `VmHWM` figures; native-only peak memory was not isolated.
4. Model and runtime redistribution remain gated by unresolved native notice correspondence and weight/asset terms. ORT is debug-only; the app has no Internet permission.
5. The ordinary classical case covers default library/editor navigation, rotation, a classical appearance change, save, and reopen with unchanged originals. It does not re-prove every automatic geometry seed or every classical algorithm on device.
6. The synchronized tree equals main; this branch contributes no source delta beyond the merge and this evidence commit. No push, merge into main, version bump, production signing, or release claim was made. The standard debug variant used the existing S-01/I-01 development signer.
7. Independent numerical and provider reviews have not yet been run on this synchronized tip.

## Independent review requests for the lead

- **Numerical curve admission:** review `core/src/main/kotlin/app/pristinepage/core/geometry/AtelierStretchProof.kt`, `AtelierProjectiveContour.kt`, `AtelierCurveProposal.kt`, `image-android/src/main/kotlin/app/pristinepage/image/render/GeometryEngine.kt`, and the `AtelierCurveAdmissionTest`, `AtelierProjectiveContourTest`, and `BezierGeometryEngineTest` cases at `f93313d2`. Confirm the exact-arithmetic injectivity envelope, the subdivision fallback, the actual rounded-sample guard, straight dispatch, and the new Manual/Bézier device results. Record any Critical or Important finding and every residual limit.
- **DocQuad provider and persistence boundary:** review `NeuralPageDetection.kt`, `ProviderRegistry.kt`, `ModelAssetStore.kt`, `DocQuadDetector.kt`, the debug/release `DocQuadCpuRuntime.kt`, `NeuralFrameAction.kt`, `PageEditorScreen.kt`, the manifest policy, and the merged appearance/export integration at `f93313d2`. Confirm the ORT telemetry/network removal, exact asset pin, session and lease ownership, image-ledger admission, first-import state machine, review/discard/accept/adjust/save/reopen/export path, and main's appearance-provider interaction. Record findings and the unresolved rights/notice/quality gates.

The lead should not merge into `main` or publish the branch until both reviews are complete and the remaining acceptance gates are recorded separately.
