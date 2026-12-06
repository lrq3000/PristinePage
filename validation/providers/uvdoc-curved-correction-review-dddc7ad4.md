# Independent source review: UVDoc export dddc7ad4

Candidate: `dddc7ad40245e770a0fc2feecb6bec95e1cfca12` (parent `7466bb1b21fdedc2c85ef8356328da0d82714747`), branch `feat/uvdoc-curved-correction`, cumulative base `e5bcef8a`. Worktree clean. Delta `7466bb1b..dddc7ad4`: 26 files. Source review only; no build, device, signing, push or merge.

**Verdict: 0 Critical / 0 Important / 6 Minor. Persistence/export boundary accepted at source level. Provider boundary accepted at source level. Exact commit accepted for both source boundaries with the Minor findings below.**

## Accepted

- Named album JPEG export freezes the saved revision, source, provider descriptor and asset pin; re-renders the learned geometry; refuses missing pins, wrong providers or a raster without the completed UVDoc stage; preserves the original PNG; and compares the decoded host JPEG with the independent desktop correction within the stated lossy tolerance.
- The 96 MiB image ledger, 125.31 MiB 1800x1280 requirement and 92.05 MiB 240x171 control are truthful; the UI shows requirement, available memory and total budget.
- M1-M6 are closed: appearance-stage admission, lease release after geometry, deterministic full-page output, private-input recording, exact-path cleanup and typed asset-identity failure.
- 202 host tests across 19 suites are exact in source; four always-on tests need no private inputs; both app variants compiling and zero skips are reported run/build evidence.
- No model bytes in Git or the default APK; no Internet permission; debug-only ORT; classical geometry and DocQuad unchanged.

## Minor findings

- **A:** `AlbumArtifactEncoder.kt:44-57`: export `check` excludes the UVDoc geometry/appearance charge, so a large JPEG can freeze a snapshot and then fail `prepare` with `RESOURCE_LIMIT`. Include the learned charge in `check`.
- **B:** `NeuralFrameAction.kt:99-112`: the budget note is hidden for a selected v2 recipe when `READY` but `needed > headroom`. Show the numbers in that case or in the preview failure.
- **C:** `UvDocAlbumExportTest.kt:157-180`: the host JPEG uses JBR ImageIO, not the Android codec. Keep the host test and add an Android witness, or state the separation explicitly.
- **D:** `NamedAlbumExports.kt:217-225`: the UVDoc pin release and full single-page JPEG producer/retirement lack a direct end-to-end test. Add a focused named-export test.
- **E:** The original device tap did not record free ledger bytes; the 1800x1280 total is hard, but the 240x171 margin and new budget UI remain unmeasured. Record the method return, capacity and free bytes on the next authorized run.
- **F:** The 202-test zero-skip claim depends on private inputs; the count is exact but zero skips is a run result. The four always-on cases remain the source-level guarantee.

## Page-size decision

The 1800x1280 page requires 125.31 MiB against a 96 MiB ledger and is truthfully refused; this is a hard limit for a 192-memory-class device, not a source/provider blocker. The 240x171 control requires 92.05 MiB. A product decision is required: accept the documented limit, add a smaller working profile, or qualify on a larger-memory-class guest. The physical phone remains excluded.

## Evidence limits

Device JPEG export, the new budget UI, Android JNI, device memory and latency, representative-page fidelity, process-death behavior and signing/installation remain unverified. The retained signed pair predates this source. A new authorized pair and device run are required before any device acceptance.

## Implementer's follow-up (separate from the independent verdict)

- **A:** The successor checks the largest overlapping UVDoc, appearance and JPEG reservations at export size. The host regression exercises a one-byte shortfall and an exact fit, plus `freezeNamed` with a saved learned revision, a veto before the first insert, unchanged source references and original bytes, and no encoder output.
- **B:** Required, available and total image MiB are now shown for a selected v2 recipe with insufficient headroom even when the provider is `READY`. The host display test checks both selection states and the exact-fit boundary. The selected-crop estimate is exercised separately. No device UI observation is claimed.
- **C/D:** JBR ImageIO remains the host JPEG codec. The [instrumented named export journey](../../app/src/androidTest/kotlin/app/pristinepage/UvDocNamedExportJourneyTest.kt) connects refusal, a ready JPEG, a second freeze/cancel, exact source and asset pin release, repeat retirement and successful readback of the surviving artifact. The host SQL test exercises the actual Room release predicate against SQLite with competing owners and mismatched descriptors. The instrumented journey awaits guest execution.
- **E:** Direct normal memory class, image ledger capacity and free ledger bytes at both actions remain required on the next authorized run. No retrospective headroom estimate replaces those observations.
- **F:** The 202/19 and zero-skip figures above describe the parent run with both private inputs. See the [provider qualification record](uvdoc-curved-correction.md) for successor results and the separate four-test input-free run.

The original independent acceptance remains specific to `dddc7ad4`. The operator selected larger-memory guest qualification; the read-only installation assessment did not establish a suitable configuration. Neither successor approval nor a new page-size limit follows from this record.
