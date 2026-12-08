# Neural curves and DocQuad synchronization handoff

**Historical checkpoint (7 December 2026): functional witness on the corrected synchronized tip; not acceptance at that time.** The merge is content-identical to main, the hardening correction addresses the last provider-review findings, and all five requested LDPlayer journeys passed on the exact final pair. The lead's provider/persistence re-review was outstanding at this checkpoint; the revised verdict and later review status are recorded below.

## Revised verdict — 8 December 2026 operator amendment

**Feature validation accepted on LDPlayer evidence; not release acceptance.** On 8 December 2026 the operator ruled that LDPlayer/emulator evidence is sufficient for feature validation and that physical-device validation is not a feature gate ([U-07](../../specs/OPERATIONAL_PLAN.md#u-07--emulator-evidence-is-sufficient-for-feature-validation-8-december-2026)). The two bounded features in this handoff are accepted for feature validation on the 0.15.0 candidate `73351482682cb86bc2171b6472b5a619fb7146b2` (classic merge `30ec1796d49aff3c8d79655d803a3f68ca2bf303`), whose application/test source is identical to the reviewed `f85946a0f653412280c15449f853e0c0816087b4`; the 0.15.0 tree differs only by the version bump and public-history guard exception. The tested artifacts are the `0.14.0-debug` code-32 pair; no `0.15.0` APK was installed or tested.

- **Numerical curve admission — accepted for feature validation.** The independent review on the reviewed source returned PASS with 0 Critical/0 Important; valid fold-free Manual and Bézier curves are admitted and genuine folds refuse ([curve admission record](../../../validation/geometry/atelier-curve-admission.md), [independent numerical review](../../../validation/geometry/atelier-curve-admission-review.md)). The Manual-side-bow and Bézier tangent-bow save/reopen/export journeys passed on the exact `0.14.0-debug` pair (app `155bdc29f8a5bdb2763811b8901350e7022bfc4bebd2e0f7e1688ed545e4120e`, test `dc93bc30d4e676063f0bc3c206687dd511e705f32b20231be9d647d24eadf543`) on LDPlayer API 28. The fifth case, the ordinary classical library/editor path, also passed on the same pair. Host evidence: 2,618 executed, 0 failures/0 errors, 1 skipped (`UvDocCpuParityTest`), lint 0 errors/30 warnings/1 hint. The six numerical Minors and the non-visual screenshot limit remain review limitations.
- **DocQuad hardening — accepted for feature validation.** The independent provider/persistence review returned PASS WITH LIMITATIONS, 0 Critical/0 Important after the hardening; the targeted confirmation of the comment/test correction delta found no new Critical or Important. The DocQuad first-import/review/discard/accept/adjust/save/reopen/export and DocQuad + Neural medium appearance save/reopen/export journeys passed on the same pair. Raw-head maximum absolute error 6.8665e-5; the appearance preview digest changed from `4035c15c08c9feb1` to `b4764cbb6ce8ae57`; the exported JPEG decoded at 125×196/5,379 B; whole-process `VmHWM` was 335,300 KiB. The repaired-asset path, singleton split, budget state and busy feedback are closed within this slice.

**Remaining non-physical limits.** DocQuad accuracy/quality, the 80 MiB debug reservation and native-only peak memory, first appearance import (the appearance store pre-existed), the M-4 batch provenance gap, the +0.5-pixel training-label question, the +990,446 B packaging delta (about 986,770 B unexplained), representative-page fidelity, UVDoc/GCDRNet re-qualification, process-death/cancellation under load, accessibility, performance/thermal/OEM, rights/redistribution, production signing, publication and release-quality evidence remain open. The operator waiver removes only physical-device validation as a feature gate; it does not imply any of those results and does not authorize physical-device operations.

## Exact tips and merge

| Item | Value |
|---|---|
| Source/app/test tip | `f85946a0` (`fix(provider): correct DocQuad label note and order-independence`) |
| Merge | `f93313d2`; first parent `c945804a`, second parent `580470ee` |
| Merged main | `580470ee` (version 0.14.0) |
| Merge tree | Byte-identical to `580470ee`; no file exists only on the integration branch |
| Docs/evidence tip | This commit; it changes no application source |
| Version | `0.14.0-debug`, Android version code 32 |

**Post-handoff integration, 8 December 2026:** the lead performed the authorized 0.15.0 classic merge at `30ec1796d49aff3c8d79655d803a3f68ca2bf303` and the release commit `73351482682cb86bc2171b6472b5a619fb7146b2`; the application/test source is unchanged from `f85946a0`, and the tree differs only by the version bump and the public-history guard exception. The table above remains the 7 December 2026 checkpoint.

The ten merge conflicts were resolved with main's evolved DocQuad/appearance superset for `NeuralFrameAction.kt`, `PageEditorScreen.kt`, `neural_geometry.xml`, `NeuralPageDetection.kt`, `ProviderRegistry.kt`, the debug/release `DocQuadCpuRuntime.kt`, `OPERATIONAL_PLAN.md`, and the two evidence records. The certified curve-admission source and tests are byte-identical in main. No history was rewritten. The app delta in this correction is documentation/comment-only plus the user-facing `neural_busy` wording; no functional code path changed. The test APK changes are test-only: order-independent detection-asset installation, diagnostics and a single verified-row picker retry.

## Hardening and correction changes

- **I-1 damaged DocQuad asset:** `NeuralPageDetection` maps a detection `ModelAssetStatus.INVALID` to `INVALID_MODEL` and `importModel` uses `repairInvalid = true`. `NeuralFrameAction` offers `Re-import neural page detector` for `INVALID_MODEL`, with the same `model.failed`/`imports++` refresh as the curved provider. `NeuralPageDetectionTest` proves a corrupted detection asset is repaired and a valid one re-acquired; the classical path and user data are untouched.
- **I-2 DocQuad/appearance interaction:** new instrumented `DocQuadEditorJourneyTest#docQuadFrameWithNeuralMediumSavesReopensAndExports` installs the staged detection asset when absent, imports the existing approved GC graph (5,958,076 bytes, SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3`) through the real appearance runtime, runs DocQuad detection, selects the Neural medium chip, asserts the `gcdr_gc` stage ran, the preview pixels changed, the provider recipe saves and reopens exactly, and the exported JPEG decodes. The DocQuad store (`no_backup/geometry-models`) and appearance store (`no_backup/appearance-models`) coexist with separate specs and roots. The case is independent of instrumented method order.
- **M-1:** `CHANGE_NETWORK_STATE` added to `ManifestPolicyTest`'s forbidden set.
- **M-2 corrected:** the DocQuadGeometry comment now states the actual encoder relation `u = (s + 0.5) * scale + frame.x`, its mathematical inverse `s = (u - frame.x) / scale - 0.5`, and the decoder's `s = (u - frame.x) / scale`, which carries a +0.5 preview-pixel bias in source-index units. The training-label convention is unverified; the decoder behavior is unchanged pending independent evidence. The desktop host probe reuses the same decoder and is not independent corner-coordinate evidence.
- **M-3:** detection `availability` reports `INSUFFICIENT_MEMORY` when the detector is selectable but the ledger capacity is below the 80 MiB reservation; the editor shows a dedicated memory message.
- **M-4:** recorded batch follow-up, no schema change. `BatchAutoProcessor` chooses `analysis.neuralQuad ?: analysis.classicalQuad` and persists only `GeometryRecipe.Perspective`; `BatchPageNote` records `NEURAL_UNAVAILABLE`/`NEURAL_NO_PROPOSAL` degradation but the chosen method is not in the recipe. A later batch provenance change must add it without a silent migration.
- **M-5:** `NeuralFrameAction` sets `busy = true` before `beginFrameAnalysis` and shows `neural_busy` instead of silently dropping a Detect tap. The wording is now `Another edit or analysis is in progress. Try again when it completes.` because the session returns null for a busy slot, inactive editor, changed geometry, exit confirmation, drag, or curve analysis.
- **M-6:** `NeuralPageDetection.open` requires the exact application appearance runtime and refuses to replace the process singleton with a different one; `openWithoutAppearance` is the explicit release/test factory. All call sites are corrected (`ApplicationServices`, `AtelierCaptureViewModel`, `SelectedAtelierDraftActions`, `NeuralFrameAction`, `DocQuadEditorJourneyTest`, `UvDocNamedExportJourneyTest`). **Known limit:** the mismatch path throws `IllegalStateException` from the Compose `remember`; the check is `NeuralPageDetection.kt:145` inside the documented block at `:137-148`. No shipped path supplies a different runtime; every production caller passes `services.providerAppearanceRuntime()`. Change the contract before adding a caller with another runtime.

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
| `:data:testDebugUnitTest` (clean rerun) | 1,490 | 0 | 0 | 0 |
| `:image-android:testDebugUnitTest` | 335 | 0 | 0 | 1 |
| `:app:testDebugUnitTest` | 408 | 0 | 0 | 0 |
| **Total** | **2,618** | **0** | **0** | **1** |

The earlier full host run on `effdd5d1` had one `LocalSelectedLibraryAuthorityTest#missingGrantDoesNotFallBackToDefaultAfterReopen` failure in JUnit `TemporaryFolder.after`, not an application assertion; that exact case passed alone in 15 s. The clean data rerun above passed 1,490/0 and is the recorded suite result. The skipped image case is `UvDocCpuParityTest`; it is not counted as a pass. Lint on `f85946a0`: **0 errors, 30 warnings, 1 hint**. Focused checks passed: `NeuralPageDetectionTest` 2, `AtelierCurveAdmissionTest` 5, `AtelierProjectiveContourTest` 14, `BezierGeometryEngineTest` 7, `DocQuadGeometryTest` 6, `DocQuadDetectorTest` 5, `ProviderRegistryTest` 4, `ManifestPolicyTest` 5.

The clean data run left three test-owned roots under `.local-evidence/sync/junit-temp`: `junit15178435306536194928` (empty), `junit2155438675381174007` (one 5-byte `models/demo-look-v2-2cf24dba….asset`), and `junit7768267012859473183` (empty; the earlier cleanup-flake victim). They are preserved for ownership audit; no deletion was performed.

## Exact application pair and packaging delta

| Package | Bytes | SHA-256 | Signer certificate SHA-256 |
|---|---:|---|---|
| `app.pristinepage.debug` | 256,059,656 | `155bdc29f8a5bdb2763811b8901350e7022bfc4bebd2e0f7e1688ed545e4120e` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| `app.pristinepage.debug.test` | 6,553,637 | `dc93bc30d4e676063f0bc3c206687dd511e705f32b20231be9d647d24eadf543` | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |

The pre-hardening app was 255,069,210 B / `289f1d9d…`; the final app is 256,059,656 B, a **+990,446 B** packaging delta. The provider review measured **+3,676 B DEX** and an unchanged native set. The remaining approximately 986,770 B is an **unexplained packaging/compression/resource/alignment delta**; no functional claim is made for it. The final 8 B shrink from the previous correction pair is consistent with resource/zip metadata. The test APK grew from 5,284,422 to 6,553,637 B because of the new instrumentation test and diagnostics; it is test-only. Both APKs pass `apksigner verify --print-certs`, `aapt2 dump badging`, `aapt2 dump xmltree`, `zipalign -c`, and zip-content inspection. The app manifest declares `largeHeap=true` and no `INTERNET`, `ACCESS_NETWORK_STATE`, or `CHANGE_NETWORK_STATE` permission and no `ai.onnxruntime.TelemetryInitializer`; neither APK contains `.ort`/`.onnx` or model-path entries. ORT remains debug-only and calls `setTelemetry(false)`.

## Device matrix

Guest `agent-pristinepage-uvdoc-5864224bedf6`, index 8, serial `emulator-5570`, API 28, ABIs `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`, allocator generation `fc3dce1e-ee36-43be-9640-d3a7db79a69c`. The prior app/test packages were present (`01a7e14c…` / `433ab4e7…`); the final app and test hashes were installed and verified. At entry the detection store contained the pinned `docquad-v1-f0f2f52d….asset`; the runner verified and removed only that exact asset, so the DocQuad first-import case was genuine. The appearance store at entry **already contained** `gcdrnet-gcnet-v1-403e576a….asset`; the appearance case imports/verifies and reuses it, and does **not** prove a first appearance import.

DocQuad input: pinned 13,404,960-byte ORT asset `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a`. Fixture UUID `6715aafc-6839-4a73-afaa-52f899fdb646`; the three 256×256 PNGs and three 64×64 heads were staged at the exact hashes in the local evidence and removed afterwards. The appearance graph was staged at 5,958,076 bytes / `403e576a…`.

| Journey | Exact case | Result | Wall time |
|---|---|---|---|
| Manual bow save/reopen/export | `EditorShapeScreenTest#visibleManualSideBowRendersSavesReopensAndExports` | `OK (1 test)` | 17.256 s |
| Bézier tangent bow save/reopen/export | `EditorShapeScreenTest#visibleBezierTangentBowRendersSavesReopensAndExports` | `OK (1 test)` | 27.387 s |
| DocQuad first import, review, discard, accept, adjust, save, reopen, export | `DocQuadEditorJourneyTest#compareHeadsReviewAdjustSaveReopenAndExport` | `OK (1 test)` | 12.079 s |
| DocQuad frame + Neural medium appearance, save/reopen/export | `DocQuadEditorJourneyTest#docQuadFrameWithNeuralMediumSavesReopensAndExports` | `OK (1 test)` | 17.791 s |
| Ordinary classical library/editor path | `LibraryEditorJourneyTest#nonfirstPageAppliesAndRecreatesThroughDefaultNavigationThenReturnsToThatSamePage` | `OK (1 test)` | 16.674 s |

The DocQuad witness logged first import through system Files, a 124×196 private JPEG at 5,059 bytes, unchanged original bytes, and raw-head parity within the 0.001 bound: blank mask/corners max absolute error 4.5776e-5 / 6.8665e-5, flat 1.9073e-5 / 2.2888e-5, bowed 2.1935e-5 / 2.2888e-5; warm `loadAndRunMs` 172–197 ms. Process-wide `VmHWM` was 313,456 KiB before the first editor inference and 335,300 KiB after the parity runs. The appearance witness changed the preview digest from `4035c15c08c9feb1` to `b4764cbb6ce8ae57`, saved and reopened the exact provider recipe, and decoded the exported JPEG at 125×196, 5,379 bytes. These are whole-process figures, not isolated native peaks.

The allocator shut down index 8 after the journeys and verified both original processes exited with code 0: player PID 58872 (start `134411461456959439`) and VM PID 62348 (start `134411461472875842`). `ldconsole isrunning --index 8` returned `stop`; the record is `stopped-released`, owner null, `shutdown_verified=true`; the allocation slot is released; both VMDKs are retained. The final pre-release manifest SHA-256 is `c4abced27d2de6ced8f64e7e9eeb879207a83a646f5deb3e0c5496ca00e536d2`.

The device-batch audit found index 0 (default/user), index 1 (`agent-pristinepage-batch-94ebea5ddec3`, active under another worker), and index 8 (this task, stopped). No guest was removed. The guest disk is 6.84 GiB; C: free space was 32.98 GiB after the correction batch. The post-batch growth report passed: 1.355 GiB scoped growth, no retained-APK debt, and the preserved JUnit roots above.

## Curve review disposition

The independent numerical curve-admission review on `f93313d2` returned **PASS with no Critical or Important finding**. Valid fold-free Manual and Bézier curves are admitted; genuine folds and invalid maps are refused; the fix does not weaken fold detection or `INVALID_MAP`; the reviewed curve files are byte-identical to main. No curve source change was made in this hardening cycle. The six Minors are retained as review limitations:

1. Zero margin at the extent/support boundary (`AtelierStretchProof.kt:166/:179/:182` versus `AtelierProjectiveContour.kt:163-165`): a valid curve exactly on `-.25` / `W-.75` could be refused because the proof bounds stored coefficients but the renderer evaluates in a different order. Refusal-side only, never admission.
2. The per-box conditioning gate (`StretchProof:156`, `kappa+1/kappa <= 1000`) is marginally stricter than the fast path (`:71`, `>= kappa`); a nearly degenerate map at kappa ~1000 could be refused after subdivision. Knife-edge, not an ordinary-page regression.
3. A pathological fold could exhaust the 100,000-box schedule and surface `RESOURCE_LIMIT` / `cubic_validation_work_limit` instead of `INVALID_MAP`; no pixels publish. Not observed; theoretical user-facing key divergence.
4. Coverage gaps: no test forces combinations > 16, `MAX_DEPTH` for the Jacobian path, the extent-only budget boundary, or full 100,000-box exhaustion.
5. The retained curve screenshots do not visually witness the bow: the review found the reopened screenshots differ only in the status-bar clock region; both show a uniform grey canvas. The functional witness is the in-test bitmap assertion tied to the current draft; the PNGs are UI-state evidence only.
6. Evidence metadata: `claim.json` is a claim-time snapshot (`running`, `shutdown_verified` false, `retained` true, `runtime_evidence` pointing at an earlier attempt); the final manifest names `validation/decode/run_picker_adapter.py` while the actual orchestrator was `.local-evidence/sync/device-run.py`; APK-to-commit binding relies on clean-tree, mtimes and DEX strings, not a reproducible build.

## Retained failed attempts

The final evidence directory is `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/`. Earlier failures are preserved, not rewritten: `picker-adapter-sync-5c636929ff0b` and `picker-adapter-sync-53c62e9b4d59` stopped at the API 28 DocumentsUI confirmation tap; `picker-adapter-sync-2bfac9a84d04` and `picker-adapter-sync-3642c2e73128` reached `gcdr_gc:OK` but timed out on a test assertion that compared a Recipe to a RenderRequest; `picker-adapter-sync-0a4b02e59041` passed the provider and failed a shape-panel control assertion while the looks panel was open. These were test/picker defects, not provider or application regressions; each guest was stopped and released. The final test includes a single verified-row retry and the corrected order-independent detection installation.

## Residual limits and blockers

**Reader note, 8 December 2026:** this list is the 7 December 2026 checkpoint. Under U-07, the absence of a physical phone in item 1 is not a feature-validation gap; the remaining handset-performance, thermal, OEM and fidelity absences are separate non-feature limits. Item 2's provider/quality/release limits remain open and are not waived by the feature-validation verdict. Item 13 is resolved by the independent re-review recorded in the 0.15.0 merge intention. Items 3–12 remain as recorded except where they are explicitly performance, fidelity or release claims.

1. Synthetic pages only on an API 28 LDPlayer emulator. No physical phone, handset performance, thermal, OEM, real-picker, or representative-page fidelity claim.
2. Functional witness only. Provider acceptance, DocQuad accuracy/quality acceptance, UVDoc or GCDRNet re-qualification, process-death recovery, cancellation under load, accessibility review, and release evidence remain open.
3. The DocQuad 80 MiB debug reservation is not qualified by the whole-process `VmHWM` figures; native-only peak memory was not isolated. The appearance case exports one 125×196 synthetic page; it is not a provider-quality or 12 MP gate.
4. Model and runtime redistribution remain gated by unresolved native notice correspondence and weight/asset terms. ORT is debug-only; the app has no Internet permission.
5. The appearance store already contained the pinned GC asset at entry; this run verifies/reuses it and does not prove a first appearance import. The detection store was emptied of its exact pinned asset and was genuinely first-imported in this run.
6. The batch provenance gap remains: a `NEURAL_DOC_QUAD` batch request that degrades to a classical Perspective persists only the perspective geometry; the selected method is not in the recipe (M-4).
7. The ordinary classical case covers default library/editor navigation, rotation, a classical appearance change, save, and reopen with unchanged originals. It does not re-prove every automatic geometry seed or every classical algorithm on device.
8. The curve review's six Minors, including the non-visual screenshots and the claim/manifest metadata limits, remain recorded.
9. The app packaging delta is +990,446 B with +3,676 B reviewed DEX growth and unchanged native set; the remainder is unexplained packaging/compression/resource/alignment growth, not a functional claim. The test APK growth is instrumentation/test-only.
10. The clean data run left three test-owned JUnit roots (two empty, one 5-byte `demo-look-v2` asset) under `.local-evidence/sync/junit-temp`; they are preserved for ownership audit and were not deleted. The earlier `TemporaryFolder.after` flake victim and focused pass are retained in the logs.
11. The `NeuralPageDetection.open` mismatch path is a documented known limit that throws `IllegalStateException` at `NeuralPageDetection.kt:145` (block `:137-148`); no shipped caller supplies a different runtime.
12. No push, merge into main, version bump, production signing, or release claim was made. The standard debug variant used the existing S-01/I-01 development signer. The application delta is comment-only plus the user-facing busy-string wording; no functional code path changed.
13. **Resolved 8 December 2026:** the independent provider/persistence re-review was completed before the 0.15.0 merge; see the revised verdict above and the `30ec179` merge intention. The historical text below remains the 7 December 2026 checkpoint: independent provider/persistence re-review had not yet been run on `f85946a0`.

## Independent review requests for the lead

- **Numerical curve admission:** confirm the curve files remain unchanged from the reviewed `f93313d2` content. The PASS verdict and six Minors stand; no new curve code is present.
- **DocQuad provider and persistence boundary:** review `NeuralPageDetection.kt`, `ProviderRegistry.kt`, `ModelAssetStore.kt`, `DocQuadDetector.kt`, the debug/release `DocQuadCpuRuntime.kt`, `NeuralFrameAction.kt`, `PageEditorScreen.kt`, the manifest policy, and the merged appearance/export integration at `f85946a0`. Confirm the corrected M-2 comment, I-1 repair path and UI, the order-independent I-2 case and store coexistence, M-1/M-3/M-5/M-6 dispositions, the exact packaging delta, the recorded appearance-store entry state, the preserved JUnit roots and the M-4 follow-up. Record every Critical, Important and residual finding.

**Status, 8 December 2026:** both review requests were completed before the 0.15.0 merge. The curve-admission review is PASS 0C/0I with six Minors; the DocQuad provider/persistence review is PASS WITH LIMITATIONS 0C/0I after the hardening, with the targeted correction-delta confirmation. The lead then performed the classic merge and the 0.15.0 release commit. The sentence below is the 7 December 2026 instruction and is retained as history; this handoff claims no worker push or merge.

The lead should then perform the 0.15.0 classic merge, guard and non-force push; no worker push, merge, bump or release claim is included here.

## Evidence paths

- `.local-evidence/sync/picker-adapter-sync-86b9edb2bfae/` — final artifacts, installed bytes, detection-store entry/removal, appearance-store entry, staged identities, results, five instrumentation transcripts, logcat, curve screenshots, full command transcript, shutdown receipt and final manifest.
- `.local-evidence/sync/logs/host-hardening.log`, `host-hardening-remaining.log`, `data-clean-run.log`, `final-host-correction.log`, `final-lint.log`, `build-apk-correction.log`, `device-run-correction.log`.
- `.local-evidence/sync/picker-adapter-sync-5c636929ff0b`, `...53c62e9b4d59`, `...2bfac9a84d04`, `...3642c2e73128`, `...0a4b02e59041` — retained failed attempts listed above.
- `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` — the exact tested pair at the recorded hashes.
