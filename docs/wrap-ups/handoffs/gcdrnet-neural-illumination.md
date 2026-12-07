# GCDRNet Neural illumination - wrap-up handoff

## Scope and verdict

**Status: targeted closure passed for the ordinary 12 MP None-geometry provider path, including the 4032x3024 source boundary, provider Image ZIP and both PDF gates.** Provider, export and release acceptance remain separate and are not granted. No push, merge or version bump was performed.

The closure adds a full-resolution admission predicate that matches the coordinator branch, host boundary tests for 180-degree None, Perspective, Manual and Bezier pages, provider Image ZIP support at the data layer, a corrected encoder `allowUvDoc` gate, the 12 MP cancellation/pin-retirement/batch-Undo/model-removal matrix, an app-incremental 12 MP memory measurement, and an accurate 4032x3024-to-4000x3000 refusal. Neural PDF remains gated; the PDF prepare lambda now allows verified provider assets for a future admitted PDF profile.

## Exact candidate

| Item | Value |
|---|---|
| Source tip | `04838f98`; app/image/data code and the 10-test witness are in this commit |
| App APK | 255,777,965 bytes, SHA-256 `4bf85ce9728ced9d256900e305ee4832ddf38aad73f70b7eb8f5e54ee446e7ef` (`0.12.0-debug`, code 30) |
| Test APK | 5,325,618 bytes, SHA-256 `014c0ea7687351096e5f37ca0546c4d5366f1568ceb403f3517fe6f172dc2c6c` |
| Signer | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| Environment | LDPlayer index 8, API 28, `emulator-5570`; synthetic pages only |
| Instrumentation | `OK (10 tests)`; installed app/test bytes equal the artifacts |
| Cleanup | Owned guest shutdown and usage release verified; player/VM PIDs 61272/14576 exited |
| Build growth | Preflight and post-batch no violations; about 42.26 GB free |
| Private evidence | Full matrix, raw device output and three review records are retained in the project's authorized local evidence store; not linked here |

The first 10-test run failed only at the data-layer ZIP provider freeze; the second failed only at the encoder check's `allowUvDoc` gate for Image ZIP. Both were fixed and the third run passed 10/10.

## What works

- **Admission predicate:** only an exact `GeometryRecipe.None`, zero output turns and exact normalized source size use the settled full-frame formula. A 180-degree None, Perspective, Manual or Bezier page includes the generic geometry charge; the 4032x3024 source at a 4000x3000 target refuses with `export_jpeg_budget` before freeze.
- **J1 12 MP ordinary journey:** import/open/Light save/reopen, Light and Medium 1024x768 previews, and a 4000x3000 named JPEG with one exact GC pin and the frozen Medium revision. The JPEG was 101,252 bytes; prepare 7,985 ms and readback 32 ms.
- **J2/J3 12 MP matrix:** duplicate, Light/Medium batch, batch Undo and reapply; cancel after freeze with CANCELED disposition, zero pins and an intact recipe on the test path (the production UI cancel caller is the P-1 gap below); delete the private GC asset, receive a typed `UNAVAILABLE` result, refuse an invalid import, restore the exact model and render `OK`.
- **Quality:** Light faint retention 0.843 and text 0.996; Medium faint 0.660 and text 0.988; new clipping 0 and no measured shadow banding at 1024x768. Synthetic preview evidence only.
- **Provider Image ZIP:** a two-page provider export produced two JPEG members that decoded at 64x48. The data-layer provider freeze, assembly and retirement gates now admit `IMAGE_ZIP` as well as single-page JPEG.
- **PDF gates:** a Neural PDF is refused with `PROVIDER_UNAVAILABLE/export_provider_freeze_unavailable`; a classical PDF reaches `RESOURCE_LIMIT/export_pdf_profile_unavailable`. The PDF prepare lambda allows verified provider assets for a future admitted PDF profile, but no PDF export is claimed.
- **App-only 12 MP memory:** the measured preview app-incremental PSS peaks were 75,691,008 B (Light) and 64,294,912 B (Medium), within the 192 MiB ledger. The export's 21,291,008 B figure is post-release residual, not an export peak; the export is bounded by the 182 MB full-frame admission formula and did not raise the process VmHWM. The absolute process VmHWM was 391,421,952 B (373.3 MiB), within the 384 MiB large-heap class; absolute PSS peaks were 268,748,800 / 271,583,232 / 228,996,096 B. No OOM occurred. The app-only export peak remains unmeasured.
- **Design parity:** 16 GC comparison runs, 4 exact, worst maximum absolute difference 1 and worst mean 0.009195.

## Known defects and limits

1. **The app-only measurement still shares the instrumentation process, and the export was not measured at its peak.** The source bitmap is recycled before each baseline and the quality buffers are created after the measured preview, so the preview PSS deltas are app-incremental peaks. The export's 21.3 MB figure is post-release residual. The export is bounded by the 182 MB full-frame admission formula and did not raise the process VmHWM, but a peak measurement inside the export and a separate-process fixture remain. The process VmHWM 373.3 MiB fits the 384 MiB class; production and real-device memory remain release gates.
2. **Neural PDF remains functionally refused.** The data-layer provider freeze rejects a provider PDF, and a classical PDF reaches the global unmeasured `AlbumPdf` profile gate. Enabling PDF requires a measured writer profile and a data-layer decision; the prepare lambda is fixed for that future gate, not for current execution.
3. **Full-resolution classical-geometry export is refused accurately, not supported.** The generic decode-plus-geometry path exceeds the ordinary ledger for a 12 MP source; the admission now refuses before freeze. It remains outside the supported 12 MP path.
4. **The 4000x3000 JPEG is decoded and dimension-checked, not compared to the desktop/publisher golden.** Full-resolution fidelity and representative real pages remain open.
5. **ZIP provider cancellation/retirement and multi-page ZIP failure paths are not exercised.** The two-page success path is verified; the retirement code was updated symmetrically but its provider-pin path is not witnessed on device.
6. **The 12 MP app UI progress/cancel surface was not exercised.** The export prepare is about 8 seconds; UI behavior remains a separate check.
7. **`PIPELINE_CONTRACTS.md` still needs the coordinator-owned amendment** for the preview/full-frame source-release and reaccount exceptions. The shared file was not edited; the exact proposed text is in the local review draft and is reported for lead approval.
8. **P-1 (Important, pre-existing naming/retention gap): the production cancel path does not retire pins.** `retireUnstarted` has no production caller; `AlbumExportViewModel.cancel()` marks the job CANCELED and drops the ticket. A frozen canceled JPEG or ZIP permanently retains its per-page asset pins, source references, elevated source counts, export pages, snapshot and job. The 12 MP matrix calls `retireUnstarted` directly, so the primitive is verified while the user-facing cancellation retention remains open.
9. **P-2 (Important, pre-existing): FAILED/INTERRUPTED named jobs have no terminal retirement or expiry.** The retirement gate requires CANCELED with attempt 0. A provider ZIP that fails after freeze, such as after the GC model disappears, leaks provider and source pins. This is a storage-retention defect, not observed data loss or corruption.
10. **P-3-P-5 (Minor, pre-existing):** a PENDING job refused by the assembly gate retries forever; stray asset pins on classical pages are invisible until they block retirement; a provider asset set on a non-JPEG/ZIP snapshot is an unrecoverable integrity refusal. These are fail-closed or legacy-state paths.
11. **Classical-appearance source-resolution admission is under-charged (Important, pre-existing).** `AlbumArtifactEncoder.jpegPeakBytes` returns only `codec + 3N` for a non-provider appearance. A 4000x3000 classical JPEG/ZIP can pass `check` at about 133 MB, then the generic render reserves about 169 MB decode plus 72 MB geometry and refuses after decode. This is a false admission and wasted work, not an OOM; the ordinary classical export is reachable through the normal export state. It is outside the six targeted provider/format changes and remains open.
12. **The new host tests do not isolate the generic geometry charge, and the memory oracle is 384 MiB process-wide (Important test-quality).** The camera case would already refuse under the pre-fix formula, so removing the geometry charge would not be caught. The measured app deltas fit the 192 MiB ledger, but the test asserts a 384 MiB envelope; the handoff claim is based on the measurement, not the assertion.
13. **The reaccount path skips a different ledger (Important latent).** `DefaultRenderCoordinator` silently skips `reaccount` when the decode permit is on a different ledger. The application wiring is single-ledger, but the coordinator API permits a two-ledger composition and could use an uncharged retained source. Require the same ledger or refuse before the full-frame branch.

## Untested paths

- 12 MP full-resolution export with Perspective, Manual or Bezier geometry (accurate refusal only); 12 MP classical JPEG/ZIP.
- Neural PDF execution (blocked by the provider freeze and the unmeasured PDF profile).
- ZIP provider cancellation, pin retirement and multi-page failure; 12 MP ZIP.
- Full-resolution pixel fidelity against the desktop/publisher golden; representative real pages.
- Exact desktop ONNX Runtime 1.32, publisher golden, rights/notices, production signing, physical-device performance, provider activation and release.
- A separate-process app memory measurement without the instrumentation baseline; a pathological JPEG verify refusal.

## Reviews

- **Persistence:** PASS WITH LIMITATIONS on `04838f98`. The JPEG/Image ZIP provider-gate delta is symmetric, the Neural PDF refusal is pre-write, the classical PDF reaches the global profile gate, and the 10 evidence lines and 1,483-test data suite are authenticated. Important P-1/P-2 retention gaps are recorded above. Persistence/export/release acceptance is not granted.
- **Export:** PASS WITH LIMITATIONS on `04838f98`. The 4000x3000 JPEG, exact GC pin, frozen Medium revision, two-member provider ZIP, camera refusal and both PDF gates are confirmed; settlement ordering and sequential settle/close are confirmed. Important: classical source-resolution admission is under-charged; the generic geometry charge is not isolated by the retained tests; the memory oracle is 384 MiB process-wide rather than 192 MiB app-only. Export/release acceptance is not granted.
- **Provider:** PASS WITH LIMITATIONS on `04838f98`; no Critical provider-path defect. It authenticates the 10/10 run, installed hashes, exact full-frame predicate, generic geometry charge for 180°/Perspective/Manual/Bezier, camera refusal, provider identity, strip exactness and ZIP/PDF gates. Important: the classical false admission; the export peak is not measured (the 20.3 MB figure is post-release residual); the shared contract is stale; the reaccount path silently skips a different ledger. Minor: the host geometry-charge case is not isolated. Provider acceptance is not granted.

The prior reviews on `9313998` and `07d8cc4e` are historical and do not cover the ZIP, PDF, admissions, failure-matrix or app-memory changes. Their full records are retained in the project's authorized local review store.

## PIPELINE_CONTRACTS amendment

The proposed amendment adds the provider preview source-release and provider full-frame reaccount/release exceptions, plus the encoder settlement transition, to the existing OCR exception. It is limited to an exact supported provider recipe, no protection, no rotation, no learned geometry and a verified source binding. The provider review confirms that the current `PIPELINE_CONTRACTS.md` source-retention and peak-permit paragraphs still describe the old model. The shared contract has not been edited or published; the coordinator/lead must approve the exact text. The local draft records the proposed paragraph, rationale and approval block.

## Branch reconciliation for the batch-import worker

- The neural changes are local commits on `feat/neural-appearance-gcdrnet`; the current code/test tip is `04838f98`. No push or merge occurred.
- The batch-import worker starting from `main` will not see the unmerged provider ZIP gate, the 12 MP admission predicate, the encoder `allowUvDoc` changes, the 12 MP failure matrix or the app-memory witness. It must not cherry-pick or merge the neural branch without coordinator authorization.
- The stable contracts it can code against are `ProviderAppearanceRuntime`, `GcdrNetGc.reference`, `AppearanceRecipe.ProviderAppearanceV1`, `OrdinaryExportProfile`, `FrozenPageRenderer` and `AlbumArtifactEncoder`. The neural branch changed behavior in `RoomExportSnapshots`, `RoomFreshExportAssembly`, `NamedAlbumExports` and `AlbumArtifactEncoder`; no database schema, dependency version or migration changed.
- The shared `PIPELINE_CONTRACTS.md` amendment is not approved. The batch-import worker must use the existing contract until the coordinator publishes it.
- The coordinator should integrate `4253d9a6` (admission/ZIP/PDF gates) and `04838f98` (10-test witness) in the appropriate order after review, or provide the batch-import worker an explicit rebased dependency. Do not merge the neural branch into `main` from this worker.

## Next observation

Before the next acceptance claim: fix the classical source-resolution admission and add an isolated geometry-charge assertion; tighten the app-memory oracle to the 192 MiB delta while keeping the 384 MiB process check and measure the export peak inside the export rather than after release; require the same ledger or refuse the full-frame branch when reaccount is skipped; call `retireUnstarted` from the production cancel path and add terminal failed/interrupted retirement or expiry; and obtain the coordinator-owned `PIPELINE_CONTRACTS.md` amendment. After that, the remaining checks are a ZIP provider cancellation/retirement witness, a 12 MP ZIP/classical export witness, a full-resolution fidelity comparison, and a separate-process app-memory measurement. Provider activation, PDF enablement, real-page fidelity, desktop parity, rights and release remain separate decisions.
