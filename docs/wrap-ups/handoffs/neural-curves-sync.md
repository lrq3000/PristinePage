# Neural curves and DocQuad synchronization handoff

**Functional witness on the hardened synchronized tip; not acceptance.** The merge is content-identical to main, the hardening cycle closes the two DocQuad Important findings and records the six curve Minors, and all five requested LDPlayer journeys passed on the exact final pair. Independent provider re-review remains outstanding.

## Exact tips and merge

| Item | Value |
|---|---|
| Source/app tip | `effdd5d1` (`fix(provider): harden DocQuad repair and appearance runtime`) |
| Test tip | `76c2332c` (test-only diagnostics, assertion corrections and one picker-row retry) |
| Merge | `f93313d2`; first parent `c945804a`, second parent `580470ee` |
| Merged main | `580470ee` (version 0.14.0) |
| Merge tree | Byte-identical to `580470ee`; no file exists only on the integration branch |
| Docs/evidence tip | This commit; it changes no application source |
| Version | `0.14.0-debug`, Android version code 32 |

The ten merge conflicts were resolved with main's evolved DocQuad/appearance superset for `NeuralFrameAction.kt`, `PageEditorScreen.kt`, `neural_geometry.xml`, `NeuralPageDetection.kt`, `ProviderRegistry.kt`, the debug/release `DocQuadCpuRuntime.kt`, `OPERATIONAL_PLAN.md`, and the two evidence records. The certified curve-admission source and tests are byte-identical in main. No history was rewritten.

## Hardening changes

- **I-1 damaged DocQuad asset:** `NeuralPageDetection` now maps a detection `ModelAssetStatus.INVALID` to `INVALID_MODEL` and `importModel` uses `repairInvalid = true`. `NeuralFrameAction` offers `Re-import neural page detector` for `INVALID_MODEL`, with the same `model.failed`/`imports++` refresh as the curved provider. `NeuralPageDetectionTest` proves a corrupted detection asset is repaired and a valid one re-acquired; the classical path and user data are untouched.
- **I-2 DocQuad/appearance interaction:** new instrumented `DocQuadEditorJourneyTest#docQuadFrameWithNeuralMediumSavesReopensAndExports` imports the existing approved GC graph (5,958,076 bytes, SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3`) through the real appearance runtime, runs DocQuad detection, selects the Neural medium chip, asserts the `gcdr_gc` stage ran, the preview pixels changed, the provider recipe saves and reopens exactly, and the exported JPEG decodes. The DocQuad store (`no_backup/geometry-models`) and appearance store (`no_backup/appearance-models`) coexist with separate specs and roots.
- **M-1:** `CHANGE_NETWORK_STATE` added to `ManifestPolicyTest`'s forbidden set.
- **M-2:** `DocQuadGeometry.propose` now documents that trained heatmap labels use nominal input-grid coordinates (cell centre `(cell + .5) × 4`) and that the destination-centre `-.5` belongs to the RGB sampler, not to the label convention. The existing nominal-inverse test and desktop host oracle pin this contract; no parity reference changed.
- **M-3:** detection `availability` now reports `INSUFFICIENT_MEMORY` when the detector is selectable but the ledger capacity is below the 80 MiB reservation; the editor shows a dedicated memory message.
- **M-4:** recorded batch follow-up, no schema change. `BatchAutoProcessor` chooses `analysis.neuralQuad ?: analysis.classicalQuad` and persists only `GeometryRecipe.Perspective`; `BatchPageNote` records `NEURAL_UNAVAILABLE`/`NEURAL_NO_PROPOSAL` degradation but the chosen method is not in the recipe. A later batch provenance change must add it without a silent migration.
- **M-5:** `NeuralFrameAction` sets `busy = true` before `beginFrameAnalysis` and shows `neural_busy` instead of silently dropping a Detect tap during the first-import seed or another frame analysis.
- **M-6:** `NeuralPageDetection.open` now requires the exact application appearance runtime and refuses to replace the process singleton with a different one; `openWithoutAppearance` is the explicit release/test factory. All call sites were corrected: `ApplicationServices`, `AtelierCaptureViewModel`, `SelectedAtelierDraftActions`, `NeuralFrameAction`, `DocQuadEditorJourneyTest`, and `UvDocNamedExportJourneyTest`.

## Host matrix

Command, from the assigned worktree, with the project-owned JUnit scratch and pinned offline toolchain:

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=2 --dependency-verification=strict -Pandroid.builder.sdkDownload=false -I .local-evidence/sync/junit-temp.init.gradle :core:test :test-fixtures:test :data:testDebugUnitTest :image-android:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug
```

The fresh worktree had no local signing directory and no private OCR stage. The verified `validation/raw/providers/ocr-app-standard-r28c` stage was copied unchanged from the main clone (136 files, 337.4 MiB; the build task re-verified its hashes), and the standard debug variant was pointed at the existing S-01/I-01 development keystore through a local-only init script. No new key, dependency acquisition, model acquisition, production signing, or release artifact was created.

| Suite | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|
| `:core:test` | 370 | 0 | 0 | 0 |
| `:test-fixtures:test` | 15 | 0 | 0 | 0 |
| `:data:testDebugUnitTest` | 1,490 | 1 cleanup-only | 0 | 0 |
| `:image-android:testDebugUnitTest` | 335 | 0 | 0 | 1 |
| `:app:testDebugUnitTest` | 408 | 0 | 0 | 0 |
| **Total executed** | **2,618** | **1 cleanup-only** | **0** | **1** |

The host suite ran on `effdd5d1`; the later `76c2332c` changes are androidTest-only, and the final `:app:testDebugUnitTest` plus lint on that test-only tip also passed. The sole data failure was `LocalSelectedLibraryAuthorityTest#missingGrantDoesNotFallBackToDefaultAfterReopen` in JUnit `TemporaryFolder.after`, not an application assertion. The exact case passed alone in 15 s with the same scratch root. The skipped image case is `UvDocCpuParityTest`; it is not counted as a pass. Lint on the final test-only tip: **0 errors, 30 warnings, 1 hint**. The focused hardening checks passed: `NeuralPageDetectionTest` 2, `AtelierCurveAdmissionTest` 5, `AtelierProjectiveContourTest` 14, `BezierGeometryEngineTest` 7, `DocQuadGeometryTest` 6, `DocQuadDetectorTest` 5, `ProviderRegistryTest` 4, `ManifestPolicyTest` 5.

## Exact application pair

| Package | Bytes | SHA-256 | Signer certificate SHA-256 |
|---|---:|---|---|
| `app.pristinepage.debug` | 256,059,664 | `01a7e14c8919a9eddb7506207d240aaee27bc82941fb4f9373f768ec5338b335` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| `app.pristinepage.debug.test` | 6,553,637 | `433ab4e7388d661aa316055f0d6b135979b0b4a5b005abf4ee0139eb4d340a38` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |

The app APK built at `76c2332c` is byte-identical to the `effdd5d1` app APK (`01a7e14c…`), because only androidTest changed. Both `apksigner verify --print-certs`, `aapt2 dump badging`, `aapt2 dump xmltree`, `zipalign -c`, and zip-content inspection passed. The app manifest declares `largeHeap=true` and contains no `INTERNET`, `ACCESS_NETWORK_STATE`, or `CHANGE_NETWORK_STATE` permission and no `ai.onnxruntime.TelemetryInitializer`. Neither APK contains an `.onnx` or `.ort` entry or a model-path entry. The runtime still calls `setTelemetry(false)`, checks ONNX Runtime 1.32.0 and the CPU provider, and uses one thread per ORT pool. ORT remains debug-only; release redistribution rights and the native notice correspondence remain open.

## Device matrix

Guest `agent-pristinepage-uvdoc-5864224bedf6`, index 8, serial `emulator-5570`, API 28, ABIs `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`, allocator generation `9fae3325-fe11-439b-8697-b20e6c048e36`. The prior `app.pristinepage.debug` and test packages were present; the app hash stayed `01a7e14c…` and only the test package changed. The app geometry model store was empty at entry, so the DocQuad case was a real first import. The DocQuad input was the pinned 13,404,960-byte ORT asset with SHA-256 `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a`. Fixture UUID `212bf769-1ce7-4709-8947-8fe64b2daff6`; the three 256×256 PNGs and three 64×64 heads were staged with the exact hashes in the local evidence and removed afterwards. The appearance graph was staged at the exact 5,958,076-byte / `403e576a…` identity and imported through the real appearance runtime.

| Journey | Exact case | Result | Wall time |
|---|---|---|---|
| Manual bow save/reopen/export | `EditorShapeScreenTest#visibleManualSideBowRendersSavesReopensAndExports` | `OK (1 test)` | 18.338 s |
| Bézier tangent bow save/reopen/export | `EditorShapeScreenTest#visibleBezierTangentBowRendersSavesReopensAndExports` | `OK (1 test)` | 28.581 s |
| DocQuad first import, review, discard, accept, adjust, save, reopen, export | `DocQuadEditorJourneyTest#compareHeadsReviewAdjustSaveReopenAndExport` | `OK (1 test)` | 21.756 s |
| DocQuad frame + Neural medium appearance, save/reopen/export | `DocQuadEditorJourneyTest#docQuadFrameWithNeuralMediumSavesReopensAndExports` | `OK (1 test)` | 18.925 s |
| Ordinary classical library/editor path | `LibraryEditorJourneyTest#nonfirstPageAppliesAndRecreatesThroughDefaultNavigationThenReturnsToThatSamePage` | `OK (1 test)` | 15.643 s |

The DocQuad witness logged first import through system Files, a 124×196 private JPEG at 5,059 bytes, unchanged original bytes, and raw-head parity within the 0.001 test bound: blank mask/corners max absolute error 4.5776e-5 / 6.8665e-5, flat 1.9073e-5 / 2.2888e-5, bowed 2.0981e-5 / 2.2888e-5; warm `loadAndRunMs` 167–196 ms. Process-wide `VmHWM` was 293,636 KiB before the first editor inference and 340,356 KiB after the three parity runs. The appearance witness changed the preview digest from `4035c15c08c9feb1` to `b4764cbb6ce8ae57`, saved and reopened the exact provider recipe, and decoded the exported JPEG at 125×196, 5,379 bytes. These are whole-process figures, not isolated native peaks.

The allocator shut down index 8 after the journeys and verified both original processes exited with code 0: player PID 65684 (start `134411450322493087`) and VM PID 51752 (start `134411450335447948`). `ldconsole isrunning --index 8` returned `stop`; the record is `stopped-released`, owner null, `shutdown_verified=true`; the allocation slot is released; both VMDKs are retained. The final pre-release manifest SHA-256 is `6a2e94ff8f8a2f6e3388f92e4d8b28ce081fce545c2bd586785d4626f0cf5647`.

The device-batch audit found index 0 (default/user), index 1 (`agent-pristinepage-batch-94ebea5ddec3`, active under another worker), and index 8 (this task, stopped). No guest was removed. The guest disk is 6.84 GiB; C: free space was 33.01 GiB after the batch, above the 20 GiB audit trigger and the 8 GiB project floor. The post-batch growth report passed against the preflight baseline: 1.348 GiB scoped growth, no retained-APK debt, and an empty project-owned JUnit scratch.

## Curve review disposition

The independent numerical curve-admission review on `f93313d2` returned **PASS with no Critical or Important finding**. Valid fold-free Manual and Bézier curves are admitted; genuine folds and invalid maps are refused; the fix does not weaken fold detection or `INVALID_MAP`; the reviewed curve files are byte-identical to main. No curve source change was made in this hardening cycle. The six Minors are retained as review limitations:

1. Zero margin at the extent/support boundary (`AtelierStretchProof.kt:166/:179/:182` versus `AtelierProjectiveContour.kt:163-165`): a valid curve exactly on `-.25` / `W-.75` could be refused because the proof bounds stored coefficients but the renderer evaluates in a different order. Refusal-side only, never admission.
2. The per-box conditioning gate (`StretchProof:156`, `kappa+1/kappa <= 1000`) is marginally stricter than the fast path (`:71`, `>= kappa`); a nearly degenerate map at kappa ~1000 could be refused after subdivision. Knife-edge, not an ordinary-page regression.
3. A pathological fold could exhaust the 100,000-box schedule and surface `RESOURCE_LIMIT` / `cubic_validation_work_limit` instead of `INVALID_MAP`; no pixels publish. Not observed; theoretical user-facing key divergence.
4. Coverage gaps: no test forces combinations > 16, `MAX_DEPTH` for the Jacobian path, the extent-only budget boundary, or full 100,000-box exhaustion.
5. The retained curve screenshots do not visually witness the bow: `manual-reopened.png` and `bezier-reopened.png` differ only in the status-bar clock region; both show a uniform grey canvas. The functional witness is the in-test bitmap assertion tied to the current draft; the PNGs are UI-state evidence only.
6. Evidence metadata: `claim.json` is a claim-time snapshot (`running`, `shutdown_verified` false, `retained` true, `runtime_evidence` pointing at an earlier attempt); the final manifest names `validation/decode/run_picker_adapter.py` while the actual orchestrator was `.local-evidence/sync/device-run.py`; APK-to-commit binding relies on clean-tree, mtimes and DEX strings, not a reproducible build.

## Retained failed attempts

The final evidence directory is `.local-evidence/sync/picker-adapter-sync-53f2911dfc6e/`. Earlier failures are preserved, not rewritten: `picker-adapter-sync-5c636929ff0b` and `picker-adapter-sync-53c62e9b4d59` stopped at the API 28 DocumentsUI confirmation tap; `picker-adapter-sync-2bfac9a84d04` and `picker-adapter-sync-3642c2e73128` reached `gcdr_gc:OK` but timed out on a test assertion that compared a Recipe to a RenderRequest; `picker-adapter-sync-0a4b02e59041` passed the provider and failed a shape-panel control assertion while the looks panel was open. These were test/picker defects, not provider or application regressions; each guest was stopped and released. The final test adds a single verified-row retry and the corrected assertions.

## Residual limits and blockers

1. Synthetic pages only on an API 28 LDPlayer emulator. No physical phone, handset performance, thermal, OEM, real-picker, or representative-page fidelity claim.
2. Functional witness only. Provider acceptance, DocQuad accuracy/quality acceptance, UVDoc or GCDRNet re-qualification, process-death recovery, cancellation under load, accessibility review, and release evidence remain open.
3. The DocQuad 80 MiB debug reservation is not qualified by the whole-process `VmHWM` figures; native-only peak memory was not isolated. The appearance test exports one 125×196 synthetic page; it is not a provider-quality or 12 MP gate.
4. Model and runtime redistribution remain gated by unresolved native notice correspondence and weight/asset terms. ORT is debug-only; the app has no Internet permission.
5. The DocQuad and appearance assets use separate stores and coexist; the combined editor preview/export is evidenced, but the named-export pin matrix for a DocQuad+GC document is not separately asserted beyond the decoded artifact.
6. The batch provenance gap remains: a `NEURAL_DOC_QUAD` batch request that degrades to a classical Perspective persists only the perspective geometry; the selected method is not in the recipe (M-4).
7. The ordinary classical case covers default library/editor navigation, rotation, a classical appearance change, save, and reopen with unchanged originals. It does not re-prove every automatic geometry seed or every classical algorithm on device.
8. The curve review's six Minors, including the non-visual screenshots and the claim/manifest metadata limits, remain recorded.
9. The host data suite's one `TemporaryFolder.after` cleanup failure is an infrastructure observation; the exact case passes alone. The full data suite was not repeated merely to obtain a second count.
10. The synchronized tree equals main only at the merge commit; the hardening commit changes provider/editor behavior, and the test-only commits change instrumentation. No push, merge into main, version bump, production signing, or release claim was made. The standard debug variant used the existing S-01/I-01 development signer.
11. Independent numerical and provider re-reviews have not yet been run on the hardened tip.

## Independent review requests for the lead

- **Numerical curve admission:** confirm the curve files remain unchanged from the reviewed `f93313d2` content at the hardened tip. The review stands PASS with the six Minors above; no new curve code is present. Re-run only if the lead requires a fresh signature on the final commit.
- **DocQuad provider and persistence boundary:** review `NeuralPageDetection.kt`, `ProviderRegistry.kt`, `ModelAssetStore.kt`, `DocQuadDetector.kt`, the debug/release `DocQuadCpuRuntime.kt`, `NeuralFrameAction.kt`, `PageEditorScreen.kt`, the manifest policy, and the merged appearance/export integration at `effdd5d1` (app) / `76c2332c` (test). Confirm the I-1 repair path and UI, the I-2 DocQuad+appearance journey and store coexistence, M-1/M-3/M-5/M-6 dispositions, the M-4 follow-up, and the unresolved rights/notice/quality limits. Record every Critical, Important and residual finding.

The lead should not merge into `main` or publish until the provider/persistence re-review is complete and the remaining acceptance gates are recorded separately.

## Evidence paths

- `.local-evidence/sync/picker-adapter-sync-53f2911dfc6e/` — final artifacts, installed bytes, model-store entry, staged fixture identities, results, five instrumentation transcripts, DocQuad and curve logcat, curve screenshots, full command transcript, shutdown receipt and final manifest.
- `.local-evidence/sync/logs/host-hardening.log`, `host-hardening-remaining.log`, `focused-data-flake.log`, `final-lint.log`, `build-apk-final3.log`, `device-run-final3.log`.
- `.local-evidence/sync/picker-adapter-sync-5c636929ff0b`, `...53c62e9b4d59`, `...2bfac9a84d04`, `...3642c2e73128`, `...0a4b02e59041` — retained failed attempts listed above.
- `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` — the exact tested pair at the recorded hashes.
