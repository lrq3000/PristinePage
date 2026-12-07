# GCDRNet neural illumination — wrap-up handoff

## Scope and verdict

**The hardening cycle is implemented and the `dd0f09` 12-test witness passes on the exact candidate.** The Neural illumination provider remains a debug-only, opt-in candidate. Provider, export, persistence and release acceptance are not granted; this record closes the requested hardening findings, not the product gates.

The candidate includes the coordinator-approved provider preview/full-frame/reaccount contract, OPT-in debug GC appearance, full-resolution 12 MP export, 12 MP ZIP, classical boundary, terminal retirement, retained-ticket retry and durable orphan sweep.

## Exact candidate

| Item | Value |
|---|---|
| Code/test tip | `248c461c`; docs-only correction on top of `24f4bbcd` |
| Docs tip | the commit containing this handoff correction (branch tip after `24f4bbcd`) |
| Merge base | `40633216` (main `8ffda2fc` merged into the feature branch; no history rewrite) |
| App APK | 256,243,941 B, SHA-256 `1f3262c60c67c33004e341eb2b7988e40603a83b6bc3247289e4f63f2a872fd3` |
| Test APK | 6,455,530 B, SHA-256 `4b48d6ec1c2055afdfbbd5b574d09601a610d995ad289e2eee6670fe8e24c635` |
| Device | LDPlayer index 8, API 28, `emulator-5570`; synthetic pages only |
| Fixture | `dd0f09b70e62487eac3ea1f1cc522c3e` |
| Instrumentation | `OK (12 tests)` |
| Source commit in result | `248c461c7dd7e582c3007e0e25bb8eb31c0bedbb` |
| Guest | stopped/released; generation `ba765a0a-05e7-4d6a-a865-6600e5a95a01`; owned shutdown verified |

## Device matrix

The final run exercised all twelve tests, including the new cases:

- 12 MP provider JPEG previews and full-resolution export, decode at 4000x3000, exact GC pin and frozen Medium revision.
- 12 MP provider ZIP with two decoded JPEG members.
- 12 MP classical refusal with `export_jpeg_budget` and unchanged recipe.
- 3072x2304 classical production-caller export and decode (`7mp-classical-ok`).
- Post-freeze failure, after-acquire failure, staged-write cancellation, retryable-failure → Cancel → terminal retirement, and durable orphan sweep (`zip-post-freeze-retire-ok`, `zip-after-acquire-retire-ok`, `zip-staged-cancel-retire-ok`, `zip-retryable-cancel-retire-ok`, `zip-orphan-sweep-ok`).
- 12 MP batch apply/Undo/reapply and the safe-failure matrix.

`journey.tsv` on the final run:

- Light VmHWM 367,370,240 B (350.4 MiB).
- Medium VmHWM 372,002,816 B (354.8 MiB).
- Export PSS 351,118,336 B (334.9 MiB); export VmHWM 391,696,384 B (373.5 MiB).
- Export app-only PSS delta 143,982,592 B (137.3 MiB).
- Production ledger peak 182,397,184 B (173.9 MiB).
- Export 101,252 B, decoded 4000x3000; ZIP 2 members / 202,504 B; classical 12 MP refused `export_jpeg_budget`.

**Configuration sensitivity disclosed.** The attempted isolated/warm-up J1 variant is preserved at `failed-dd0f09-b7446059/gcdrnet-dd0f09b70e62487eac3ea1f1cc522c3e-instrumentation-j1.txt`: `medium process VmHWM exceeds the 384 MiB class: 408,227,840` and `Tests run: 1, Failures: 1`. The final combined cold-session matrix measures medium 372,002,816 B and export 391,696,384 B, about 36 MB lower. Pre-warming opened the ORT session before the 169 MB source decode and changed the high-water baseline; the isolated/warm-up variant was reverted because it did not represent the actual 12-test matrix. **The 384 MiB pass is configuration-specific, not broad headroom.**

The J1 sampler resets and verifies the VmHWM readback immediately before the export, samples the production `ImageAllocationBudget` high-water, reads VmHWM once after the sampler joins, and asserts both the 192 MiB app-only and 384 MiB process classes. The provider session is released after the appearance raster and before the JPEG bitmap allocation; a later render reopens it.

## Review dispositions

The previous `ff27d152` cycle was not closable (provider PASS WITH LIMITATIONS with two Important findings; export FAIL; persistence FAIL). The final independent re-reviews on `24f4bbcd` (code `248c461c`) returned **provider PASS WITH LIMITATIONS, export PASS WITH LIMITATIONS, persistence PASS WITH LIMITATIONS**, with no code Critical or Important defect. The export re-review's Important record-completeness finding — the omitted failed isolated/warm-up J1 variant — is corrected in this docs commit. The detailed evidence is local-only in `.local-evidence/reviews/gcdrnet-hardening-248c461c.md`.

- **Provider P-I1:** fixed structurally; decode, geometry and appearance must share the encoder ledger, with a real-coordinator positive test and divergent-ledger negatives.
- **Provider P-I2/PERS-I3:** fixed; ENDED proof is bound to the exact re-read attempt/owner/deadline, with ALIVE/UNKNOWN/changed-row policy tests.
- **Provider P-M1/M2/M3:** fixed; constructor-owned fallback, positive admission test, ledger-release assertion.
- **Export E-I1–E-I5:** fixed; production 7.08 MP device export, exact 12 MP peak, sampler failure detection/identity/lower bound, guarded reset/final VmHWM, and the exact `dd0f09` run.
- **Persistence R-I1:** fixed; terminal journal closure for RETRYABLE/active attempts, device retryable-cancel scenario.
- **Persistence R-I2:** fixed; no state transition while the writer is ALIVE/UNKNOWN; owner race refused.
- **Persistence R-M1/R-M5/R-M6:** fixed; orphan filters/no cap/error isolation, dead terminal Cancel removed, sourceCommit/artifacts recorded.
- **Persistence R-M4:** **retained known limit, not fixed.** `AlbumExportViewModel.show` (`:64-73`) calls `useDefaultAlbumExport(previousActivation)`; `ApplicationServices.useDefaultAlbumExport` (`:1061-1063`) delegates to `withDefaultLibrary`, which returns null when `graph.activation != issuedAt` or `recordedDefaultActivation() != issuedAt` (`:1367-1382`), and the null path throws `library_activation_changed` (`:1362-1364`). After an activation switch both are false; the launch throws and is swallowed after the ticket was already cleared at `:61`. Old terminal rows/pins/pages remain unswept; no live writer is involved. Impact is bounded to deferred cleanup and recoverable only if the old activation returns and a gated sweep runs. Follow-up: activation-independent durable sweep or persisted ticket queue.
- **Persistence R-M2:** **retained; ceiling is 256 MiB, not the written extent.** `MAX_ARTIFACT_BYTES = 256L * 1024L * 1024L` (`NamedAlbumExports.kt:668`) is passed to `DerivedFiles.stage`; `BoundedWriter` caps it. The host test uses a 4-byte limit and proves only a 4-byte partial. Retirement keeps the partial and journal; follow-up: decide whether terminal retirement should delete it.

**Known non-blocking minors / follow-ups:** provider `releaseMemory` drops the model lease per page (reopen cost and model-removal window); ALIVE/UNKNOWN cancel branches are pure-helper tested only; `SourceDecoder.ledger` is a trusted constructor argument; clean-tree provenance is not asserted; the retained XML subset does not reconstruct the full host matrix; the encoder runtime is not bound to the coordinator provider; the cancellation-race message has no integration witness; P-M1 has no regression test. Export: caller exactness is not asserted through `check` (the 7 MP evidence is the device production path); geometry exactness remains helper-tested; `resetVmHwm` permits `after == before`; the medium preview baseline is not reset; the ledger lower bound is 3N rather than the appearance peak; `assertSame` is true by construction; `AppearanceRaster.close`/`settle` are not synchronized; the terminal candidate sweep is unbounded; `releaseMemory` is debug-only; the 7 MP device fixture uses the default recipe; the Gradle result-file/UP-TO-DATE race remains a test-evidence limitation; the runner records `HEAD` without a clean-tree check. Persistence: no repair path for legacy terminal active-journal/retained-lease rows on an in-place upgrade; the orphan sweep is unbounded; the final manifest's `usageReleased=false` conflicts with the runner/record's stopped/released wording; `DerivedFilesTest` retains scratch under `data/build` without teardown.

## Host evidence

- core 370, data 1,490, image 333 (1 skipped), app 408; zero failures.
- Lint: 0 errors, 30 warnings, 1 hint.
- The data suite required a project-owned `java.io.tmpdir`, one test JVM per class and one worker to avoid repeated Windows `TemporaryFolder` cleanup locks in unrelated library tests; the application assertions were unchanged.

## Remaining limits

1. **Synthetic and debug-only.** The candidate is debug-only, opt-in and synthetic-page tested on LDPlayer API 28. Provider/quality/release acceptance, representative real pages, desktop ONNX Runtime 1.32, rights/notices, production signing, physical-device performance and publication remain open.
2. **Process margin and configuration sensitivity.** The combined cold-session matrix passes at 373.5 MiB export VmHWM; the failed isolated/warm-up variant measured 408,227,840 B (medium) and is preserved. The pass is configuration-specific, not broad headroom.
3. **UI paths.** The Compose cancel/retry click is not separately automated; the service and ViewModel paths are covered by code and service/device scenarios.
4. **Orphan sweep / R-M4.** The gated sweep is best-effort on dialog open. On an activation switch, `show` calls the old activation's `useDefaultAlbumExport`, which returns null after both activation checks fail; the launch throws `library_activation_changed` and is swallowed after the ticket is cleared. Old terminal rows/pins/pages remain unswept until that activation returns and a sweep succeeds. Follow-up: activation-independent durable sweep or persisted ticket queue.
5. **Partial derived files / R-M2.** A failed writer can leave a `derived.part` up to the `MAX_ARTIFACT_BYTES` ceiling (256 MiB), not merely the written extent; the host test uses a 4-byte limit. Retirement keeps it. This is a known storage-retention limit and follow-up cleanup decision.
6. **APK provenance.** The runner records `sourceCommit`, model sources and app/test hashes; it does not prove a clean tree, dex-level rebuild identity or bit-exact reproduction from that commit.
7. **12 MP ZIP cancellation, multi-page ZIP failure and UVDoc PIN/revision** remain untested beyond the listed scenarios.
8. **PDF** remains a refusal-only path; no PDF output is claimed.

## Branch reconciliation for the batch-import worker

- The local code/test tip is `248c461c`; the docs-only correction is on top of `24f4bbcd`. `main` remains `8ffda2fc` untouched. No push, merge into `main` or version bump occurred.
- The batch-import worker starting from `main` does not see this branch's contract amendment, provider/export hardening, terminal retirement or memory changes. It must not cherry-pick or merge without coordinator authorization.
- The coordinator should integrate the reviewed commits in order; the re-reviews passed. The approved contract is on this branch, not `main`; the worker must use the existing contract until integration.
- Stable interfaces remain `ProviderAppearanceRuntime` (with the additive default `releaseMemory`), `GcdrNetGc.reference`, `AppearanceRecipe.ProviderAppearanceV1`, `OrdinaryExportProfile`, `FrozenPageRenderer` and `AlbumArtifactEncoder`. No database schema, dependency version or migration changed.

## Next observation

The three independent re-reviews on `24f4bbcd` returned provider PASS WITH LIMITATIONS, export PASS WITH LIMITATIONS and persistence PASS WITH LIMITATIONS, with no code Critical/Important finding. The lead may perform the classic two-parent merge, the 0.14.0 bump, the public-history guard and the non-force push; this worker does not push, merge, bump or claim acceptance.
