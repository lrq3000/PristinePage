# GCDRNet Neural illumination - wrap-up handoff

## Scope and verdict

**Status: final hardening code implemented; L6 closure is blocked at the export and persistence boundaries.** The final 12-test device run passed 11 tests and failed the 12 MP J1 export at `VmHWM 450,150,400` B (429.3 MiB) against the 384 MiB class; the final process-PSS assertion passed. The `410,590,208` PSS failure in the earlier matrix belongs to the `c4ac87b2` run with app `f0f53dfc`, not the retained final artifact. The persistence review returns **FAIL**: started failed/canceled named jobs retain `leaseOwner`/`leaseUntil`, `terminalNamedRetirementAllowed` requires both NULL, the ViewModel routes started cancellation to the unstarted gate, and the P2 witness covers only the admission-stage subset. The export review returns **FAIL**: the export VmHWM is a journey high-water because `/proc/self/clear_refs` is only before the light preview, the app-only 192 check is a sampled process PSS delta rather than the production `ImageAllocationBudget` ledger, and a 7.08 MP classical export is falsely refused by the encode-stage compressed term. The provider review returns **PASS WITH LIMITATIONS** for the provider boundary only: no Critical defect in the shipped FAIL-only path, but two latent defects (borrowed-input transfer under `KEEP_STAGE_INPUT`, and the encoder's missing same-ledger guard) must be fixed before those paths are used. Provider, export, persistence and release acceptance are not granted.

The code now includes the coordinator-approved provider source-release/reaccount contract, attempted production and terminal named-export retirement, classical geometry admission, same-ledger reaccount enforcement and the detached-provider/output-copy reductions. The persistence started-terminal path remains blocked (review FAIL); the provider boundary passes with the two latent limitations recorded below. The prior `04838f98` 10/10 run remains the functional J1a-J1d/J2/J3/Q4 matrix; the final tip's J1 test aborts at the process-memory assertion before writing its journey or running the J3 matrix.

## Exact candidate

| Item | Value |
|---|---|
| Source tip | `897fceb2`; contract `aa89c60b`, persistence `1b407aeb`, export/memory `82688dd2`, witness test/runner `897fceb2` |
| App APK | 255,221,085 bytes, SHA-256 `d9c66152a079bb21768d2069654949e4d337dffd4d2e51646a2060a0c45dc653` |
| Test APK | 5,349,632 bytes, SHA-256 `f37e523636244efcf03f97170c630e78764058482494cbaf488e1e2a342c83e7` |
| Device | LDPlayer index 8, API 28, `emulator-5570`; synthetic pages only |
| Final fixture | `dd0f09b70e62487eac3ea1f1cc522c3e` |
| Instrumentation | 12 tests, 11 passed, 1 failed |
| Final failure | Retained artifact `dd0f09b70e62487eac3ea1f1cc522c3e`: VmHWM 450,150,400 B (429.3 MiB) at line 393; the final process-PSS assertion passed. The 410,590,208 PSS failure is the earlier `c4ac87b2`/`f0f53dfc` run, not this artifact. |
| Guest cleanup | Owned shutdown and usage release verified; player/VM PIDs 127416/42864 exited |
| Shared allocator | The concurrent batch-import worker held the slot; this worker waited for release and did not steal or stop its guest |

## What changed in the final cycle

- **Contract:** `PIPELINE_CONTRACTS.md` now contains the coordinator-approved 2026-12-07 provider preview source-release, full-frame reaccount/release and encoder settlement exceptions, including the same-ledger requirement.
- **P-1:** the production `AlbumExportViewModel.refresh` path calls `retireUnstarted` for canceled jobs and retains the ticket when retirement fails. A started cancel has `attempt>=1` and a retained lease, so the unstarted gate refuses it; the retained-ticket retry is currently a no-op (review I-2/I-3). The Compose/UI cancel click is not exercised.
- **P-2:** `retireTerminal` is implemented for failed, interrupted and started-canceled jobs, but `RoomFreshExportAssembly.failAlbum` retains `leaseOwner`/`leaseUntil` and the terminal gate requires both NULL; every started terminal job is refused (review I-1). The post-freeze provider ZIP witness fails at the admission-stage preflight (attempt 0) and proves only that subset, not the started path.
- **Classical admission:** JPEG/ZIP peak now includes the full decode and generic geometry charge. An isolated host assertion proves the geometry term; a 12 MP classical export refuses `export_jpeg_budget` before freeze.
- **Same-ledger:** the full-frame provider branch requires the decode permit on the same ledger as appearance; a two-ledger composition falls back to the generic geometry path, with a host test.
- **Export memory:** the export PSS sampler measures inside the export; `VmHWM` is reset with `/proc/self/clear_refs` only before the light preview, so the export review finds the export VmHWM is not export-only, and the 192 MiB check is a sampled process PSS delta, not the production ledger. The GC provider declares a detached output, the appearance engine transfers it without a second packed/constructor copy, and the GC field adopts its freshly allocated output through the internal owned-buffer factory.

## What works

- **12 MP provider ZIP:** a two-page export produced two 4000x3000 JPEG members; the data-layer provider freeze/assembly/retirement gates now include `IMAGE_ZIP`.
- **12 MP classical refusal:** the classical JPEG at 4000x3000 is refused with `export_jpeg_budget` before freeze; the page recipe remains intact.
- **Provider ZIP post-freeze failure (admission subset):** removing the GC model after freeze caused a typed failure; terminal retirement released two provider pins and two source pins, expired the snapshot and kept the job as `FAILED` evidence. The started post-freeze case is not witnessed.
- **Prior functional matrix:** the `04838f98` 10/10 run verified J1a-J1d, J2, J3a-J3c, Q4 quality, provider ZIP/PDF gates and the app-only preview deltas. Those results predate the final contract/P-1/P-2/classical/memory changes; the final tip's J1 matrix was not re-witnessed because the process-memory assertion aborts first.
- **Host suites:** core 344, image 328, data 1,483, app 384, zero failures on the final code.

## Memory interpretation

On the retained final artifact `dd0f09`, the app-only PSS delta assertion passed at line 391, the process-PSS assertion passed at line 392, and only the VmHWM assertion failed at line 393 with 450,150,400 B (429.3 MiB). The `410,590,208` B (391.6 MiB) PSS figure belongs to the earlier `c4ac87b2` run with app `f0f53dfc`, not the final artifact. The exact final values were not written because the VmHWM assertion aborts before `journey.tsv`. `clear_refs` is only before the light preview, so the VmHWM is a journey high-water, not an export-only peak; the instrumentation process also holds the test harness and the 12 MP ZIP readback, so this is not an app-only measurement. No OOM occurred. The production app-process envelope and physical-device performance remain release gates.

## Known defects and limits

1. **Persistence P-1/P-2 started-terminal retirement FAILS.** `RoomFreshExportAssembly.failAlbum` deliberately retains `leaseOwner`/`leaseUntil` for a named unwind; `terminalNamedRetirementAllowed` requires both fields to be NULL, so every started failure or cancellation is refused. The P2 device test fails at `admitNamed` preflight (attempt 0, no lease, no journal) and does not prove the started case.
2. **The ViewModel routes every CANCELED disposition to `retireUnstarted`.** A cancel during encoding or writing has `attempt>=1` and a retained lease, so the realistic P-1 cancel cannot retire. After a terminal disposition `generating` is cleared while the dialog still offers an enabled Check button for a retained ticket; the buttons are silent no-ops, the ticket is lost after process death, and `pending()` excludes terminal jobs.
3. **The P2 witness covers only the admission-stage subset.** It calls `retireTerminal` directly, not through the ViewModel, and does not assert attempt, lease, journal, page deletion, `Source.refCount` or second refusal.
4. **The 384 MiB process-memory oracle is not correctly attributed to the export.** `/proc/self/clear_refs` is reset only before the light preview, not immediately before the export baseline/sampler, so the reported export VmHWM is a journey/process high-water. The 192 MiB check is a sampled process PSS delta, not the production `ImageAllocationBudget` ledger. The final artifact's VmHWM 429.3 MiB fails the class; a correct export-only reset/readback and ledger attribution are required before claiming the envelope.
5. **Classical encode-stage admission over-charges.** The generic branch still includes `appearance + codec + compressedJpegLimit`; a 3072x2304 (~7.08 MP) classical `NORMAL` export is falsely refused `export_jpeg_budget` (the decode+geometry term fits, the compressed term does not). The isolated host assertion tests the helper formula, not the production caller; the 12 MP device refusal would still occur with a zero geometry charge.
6. **The final-tip J1 matrix is not re-witnessed.** The J1 test aborts at the VmHWM assertion before writing the journey and before the J3 matrix; the prior `04838f98` matrix is historical relative to the final code.
7. **The Compose/UI cancel click, started-cancel and staged-write paths are not directly exercised.** The service methods and the ViewModel refresh wiring are.
8. **ZIP provider cancellation/retirement, multi-page ZIP failure and 12 MP ZIP cancellation remain untested.** The success ZIP and the admission-stage post-freeze failure retirement are verified.
9. **Full-resolution classical geometry remains an accurate pre-freeze refusal, not a supported path.** Neural PDF remains refused by the data-layer provider freeze; classical PDF reaches the global unmeasured-profile gate; no PDF execution is claimed.
10. **Full-resolution fidelity, real pages, desktop ONNX Runtime 1.32, rights/notices, production signing, physical performance, provider activation and release remain open.**
11. **Additional persistence minors:** the terminal gate lacks a sibling-job check; the `FileTransaction`/file policy is not asserted; the final-device evidence lines are not pulled because the runner stops at the J1 failure; the final-tip 12 MP cancellation/reapply did not execute; the manifest reports `shutdown_verified:false`/`usageReleased:false` in one view.
12. **Provider borrowed-input transfer under `KEEP_STAGE_INPUT` (latent).** `AppearanceEngine.kt:101-107` can transfer the caller's borrowed input when a `returnsDetachedImage = true` runtime fails under `KEEP_STAGE_INPUT`; closing the raster would then close the caller's lease. Production provider requests are `FAIL`-only, so this is latent; it must be fixed before any provider `KEEP_STAGE_INPUT` use.
13. **Encoder same-ledger guard missing (latent).** `AlbumArtifactEncoder.kt:222-227` omits the same-ledger check that `DefaultRenderCoordinator.kt:127` applies. Under a two-ledger composition the encoder could admit the full-frame formula while execution takes the generic geometry path, for which the formula is not a bound. Production wiring is single-ledger.

**Closing conditions for the persistence boundary:** make started terminal jobs retireable without weakening the live-writer guard (accept a positively `ENDED` owner or clear the lease after the terminal journal), route started `CANCELED` to the terminal path, give the retained ticket a real retry, and add device tests that fail after `assembly.acquire` and cancel during a staged write, asserting attempt/lease, both provider and source pins, `Source.refCount`, page deletion, expiry, job/journal retention and second refusal.

## Reviews

Persistence: **FAIL** on `897fceb2` for the started-terminal retirement gap; the shared transaction is otherwise sound. Export: **FAIL** on `897fceb2` for the un-attributed VmHWM oracle, the sampled PSS delta in place of the production ledger, and the 7.08 MP classical false refusal. Provider: **PASS WITH LIMITATIONS** on `897fceb2` for the shipped `FAIL`-only path, with the two latent defects recorded above; the prior `20e420e2` 10/10 run is not final-tip evidence.

## Branch reconciliation for the batch-import worker

- The final local tip is `897fceb2` on `feat/neural-appearance-gcdrnet`; no push or merge occurred.
- The batch-import worker starting from `main` does not see the unmerged contract amendment, attempted P-1/P-2 retirement, classical admission, same-ledger reaccount, detached-output/copy reductions or the final witness. It must not cherry-pick or merge the neural branch without coordinator authorization.
- The approved contract is now in `PIPELINE_CONTRACTS.md` on this branch, not on `main`; the worker must use the existing contract until the coordinator integrates it.
- Stable interfaces remain `ProviderAppearanceRuntime`, `GcdrNetGc.reference`, `AppearanceRecipe.ProviderAppearanceV1`, `OrdinaryExportProfile`, `FrozenPageRenderer` and `AlbumArtifactEncoder`. No database schema, dependency version or migration changed. The new `retireTerminal` and `returnsDetachedImage` are additive but the started-terminal path is not closed.
- The coordinator should integrate `aa89c60b`, `1b407aeb`, `82688dd2` and `897fceb2` in order after review, or give the batch-import worker an explicit rebased dependency. Do not merge the neural branch into `main` from this worker.

## Next observation

Fix the started-terminal retirement path before another closure attempt: accept a positively ended owner or clear the lease after the terminal journal, route started `CANCELED` to the terminal path, provide a real retained-ticket retry, and add the after-acquire/staged-write device witnesses. Then resolve the 384 MiB process-memory oracle (export-only reset and ledger attribution) and the 7.08 MP classical false refusal, fix the two latent provider defects before enabling `KEEP_STAGE_INPUT` or two-ledger admission, rerun the J1 matrix and the 12-test batch, and re-review. No push, merge, version bump, provider acceptance or release claim was made.
