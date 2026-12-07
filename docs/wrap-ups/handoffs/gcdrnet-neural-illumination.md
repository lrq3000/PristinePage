# GCDRNet neural illumination — wrap-up handoff

## Scope and verdict

**The hardening cycle is implemented and the `dd0f09` 12-test witness passes on the exact candidate.** The Neural illumination provider remains a debug-only, opt-in candidate. Provider, export, persistence and release acceptance are not granted; this record closes the requested hardening findings, not the product gates.

The candidate includes the coordinator-approved provider preview/full-frame/reaccount contract, OPT-in debug GC appearance, full-resolution 12 MP export, 12 MP ZIP, classical boundary, terminal retirement, retained-ticket retry and durable orphan sweep.

## Exact candidate

| Item | Value |
|---|---|
| Code/test tip | `248c461c`; docs-only handoff commit follows |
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

The J1 sampler resets and verifies the VmHWM readback immediately before the export, samples the production `ImageAllocationBudget` high-water, reads VmHWM once after the sampler joins, and asserts both the 192 MiB app-only and 384 MiB process classes. The provider session is released after the appearance raster and before the JPEG bitmap allocation; a later render reopens it.

## Review dispositions

The previous `ff27d152` cycle was not closable (provider PASS WITH LIMITATIONS with two Important findings; export FAIL; persistence FAIL). The exact dispositions and evidence are recorded in `.local-evidence/reviews/gcdrnet-hardening-248c461c.md` (local-only). Summary:

- **Provider P-I1:** fixed structurally; decode, geometry and appearance must share the encoder ledger, with real-coordinator positive and divergent tests.
- **Provider P-I2/PERS-I3:** fixed; ENDED proof is bound to the exact re-read attempt/owner/deadline, with ALIVE/UNKNOWN/changed-row policy tests.
- **Provider P-M1/M2/M3:** fixed; constructor-owned fallback, positive admission test, ledger-release assertion.
- **Export E-I1–E-I5:** fixed; production 7.08 MP device export, exact 12 MP peak, sampler failure detection/identity/lower bound, guarded reset/final VmHWM, and the exact `dd0f09` run.
- **Persistence R-I1:** fixed; terminal journal closure for RETRYABLE/active attempts, device retryable-cancel scenario.
- **Persistence R-I2:** fixed; no state transition while the writer is ALIVE/UNKNOWN; owner race refused.
- **Persistence R-M1/R-M4/R-M5/R-M6:** fixed; orphan filters/no cap/error isolation, activation-switch sweep, dead terminal Cancel removed, sourceCommit/artifacts recorded.
- **Persistence R-M2:** retained by design; the partial `derived.part` is bounded by `BoundedWriter` and the host test asserts its extent. Retirement keeps the bounded evidence row/path.

## Host evidence

- core 370, data 1,490, image 333 (1 skipped), app 408; zero failures.
- Lint: 0 errors, 30 warnings, 1 hint.
- The data suite required a project-owned `java.io.tmpdir`, one test JVM per class and one worker to avoid repeated Windows `TemporaryFolder` cleanup locks in unrelated library tests; the application assertions were unchanged.

## Remaining limits

1. **Synthetic and debug-only.** The candidate is debug-only, opt-in and synthetic-page tested on LDPlayer API 28. Provider/quality/release acceptance, representative real pages, desktop ONNX Runtime 1.32, rights/notices, production signing, physical-device performance and publication remain open.
2. **Process margin.** The 384 MiB process class passes at 373.5 MiB on this run; it is a measured pass, not a claim of broad headroom.
3. **UI paths.** The Compose cancel/retry click is not separately automated; the service and ViewModel paths are covered by code and service/device scenarios.
4. **Orphan sweep.** `retireTerminalOrphans` is best-effort on dialog open; a failure leaves the durable candidate available for a later open.
5. **Partial derived files.** A failed writer leaves the bounded partial for the existing recovery/seal fences; retirement does not delete it. This is intentional and bounded, not an unbounded leak.
6. **APK provenance.** The runner binds the installed APK/test hashes to the recorded source commit and artifact manifest; a bit-exact clean-room rebuild from that commit is not established.
7. **12 MP ZIP cancellation, multi-page ZIP failure and UVDoc PIN/revision** remain untested beyond the listed scenarios.
8. **PDF** remains a refusal-only path; no PDF output is claimed.

## Branch reconciliation for the batch-import worker

- The local tip is `248c461c` on `feat/neural-appearance-gcdrnet`; `main` remains `8ffda2fc` untouched. No push, merge into `main` or version bump occurred.
- The batch-import worker starting from `main` does not see this branch's contract amendment, provider/export hardening, terminal retirement or memory changes. It must not cherry-pick or merge without coordinator authorization.
- The coordinator should integrate the reviewed commits in order after the re-reviews. The approved contract is on this branch, not `main`; the worker must use the existing contract until integration.
- Stable interfaces remain `ProviderAppearanceRuntime` (with the additive default `releaseMemory`), `GcdrNetGc.reference`, `AppearanceRecipe.ProviderAppearanceV1`, `OrdinaryExportProfile`, `FrozenPageRenderer` and `AlbumArtifactEncoder`. No database schema, dependency version or migration changed.

## Next observation

Request the three independent re-reviews on the final docs tip. If they return no Critical or Important finding, the lead may integrate with the next planned minor; this worker does not push, merge, bump or claim acceptance.
