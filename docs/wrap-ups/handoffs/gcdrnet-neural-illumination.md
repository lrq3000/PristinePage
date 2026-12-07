# GCDRNet Neural illumination - wrap-up handoff

## Scope and verdict

**Status: L6 ordinary synthetic journey passed for the opt-in Neural illumination debug candidate.** Provider acceptance, release approval, real-page fidelity, exact desktop ONNX Runtime 1.32, rights/notices and physical-device performance remain separate gates and are not claimed. No push or merge was performed.

The candidate is the opt-in `gcdr_gc` protected appearance provider on the ordinary synthetic document journey. The new work covers the 12 MP full-page path: a preview-specific downscale before appearance, a byte-exact strip compositor for large rasters, a full-frame full-resolution export branch that avoids an identity geometry copy and reaccounts the decode permit, and stage settlement before JPEG allocation. The exact app/test pair produced `OK (8 tests)` on LDPlayer API 28 and a PASS at the presented 1024-edge synthetic quality thresholds.

## Exact candidate

| Item | Value |
|---|---|
| Source tip | `9313998`; application/image code `598e35f2`, device witness test `9313998` |
| App APK | 254,917,919 bytes, SHA-256 `a7735307fb460c4f6a0e414c2400ce369da097bb45345bbbb8f05569814c1d10` (`0.12.0-debug`, code 30) |
| Test APK | 5,285,317 bytes, SHA-256 `3a659e22b29dec3a4ad8df200a3e9e4e95a2bf5243c138f93593d1004b876538` |
| Signer | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` |
| Environment | LDPlayer index 8, API 28, `emulator-5570`; synthetic pages only |
| Instrumentation | `OK (8 tests)`; app and test installed bytes verified against the artifacts |
| Cleanup | Owned guest shutdown and usage release verified; both player/VM processes exited |
| Private evidence | Full matrix, raw device output and review records are retained in the project's authorized local evidence store; not linked here |

## What works

- **J1a Import/open/save:** a 4000x3000 synthetic page imports, opens, saves Neural Light, reopens with the recipe intact and a 512x384 working raster.
- **J1b/J1c 12 MP previews:** Light and Medium reach the ordinary 1024x768 preview through the new downscale-before-appearance path. Light took 2,221 ms and Medium 2,045 ms in the witness; the full-source decode was released before the appearance graph and no OOM occurred.
- **J1d Full-resolution export:** a named 4000x3000 JPEG was produced and decoded at the exact size (101,252 bytes, 13,273 ms), with one exact GC asset pin and the frozen Medium recipe revision.
- **J2 Two-page batch:** a duplicated 12 MP source accepted a Light/Medium batch atomically and both recipes persisted.
- **J3 Safe-failure matrix (64x48 ordinary fixture):** cancellation after freeze was observed, the unstarted export retired with zero pins, the page recipe survived; a stale batch was refused, a valid batch applied and Undo restored the prior recipes; deleting the private GC asset produced a typed `UNAVAILABLE` result with no image and an intact recipe; an invalid model import was refused; restoring the exact model returned `OK`.
- **Named JPEG and combined UV+GC export:** the real Room paths produced valid named JPEGs, exact GC (and combined UV+GC) asset pins and the expected source references.
- **J4 Presented-scale quality:** at 1024x768 the synthetic thresholds passed. Light faint retention 0.843 and text retention 0.996; Medium faint retention 0.660 and text retention 0.988; new clipping 0 and no measured shadow banding. This is synthetic preview evidence, not real-page acceptance.
- **Design parity:** 16 GC comparison runs, 4 exact, worst maximum absolute difference 1 and worst mean 0.009195 against the desktop reference.

## Known defects and limits

1. **The 192 MiB ledger is admission, not a PSS cap.** The measured test-process preview PSS was about 293-296 MB with VmHWM 385-387 MB; the export PSS was about 248 MB with VmHWM 407.5 MB. No OOM occurred, but the export high-water exceeds the nominal 384 MiB large-heap class by about 23 MB, and the witness process also creates the 12 MP fixture and PNG/quality buffers. A focused app-only measurement is required before claiming any 384 MiB memory envelope; production and real-device memory remain release gates.
2. **Full-resolution export latency is high (13.3 s for one synthetic page).** The 13,273 ms figure covers export, reopen, the full 12 MP JPEG decode and database queries, not the encoder alone. The UI progress and cancellation behavior for a 12 MP export was not exercised. The exported JPEG is decoded in-test and not retained for post-hoc inspection. User effect: a 12 MP export needs a responsive progress/cancel surface; this is not a performance acceptance result.
3. **The full-resolution admission is imprecise for other geometries.** The admission helper selects the settled full-frame formula from the output size alone, while the coordinator skips the identity geometry copy only for `None` with zero turns. A source-sized Perspective/Manual/Bezier or 180° `None` page can pass the pre-freeze check and then refuse `RESOURCE_LIMIT` after the decode. This is a false admission and wasted work, not an OOM or data loss; every allocation still follows a successful reservation. The full-resolution classical-geometry path is not implemented or verified. The fix is to match the admission predicate to the coordinator's `None`/no-rotation branch or include the generic geometry charge.
4. **Neural-appearance PDF is functionally refused at `prepare`.** The PDF path calls the renderer without `allowUvDoc`, so a frozen Neural page fails with `export_frozen_capability_unavailable`; the frozen page and pins exist, but no PDF is produced. This is a functional export gap, not a memory-only limitation. `IMAGE_ZIP` and other non-JPEG paths are untested.
5. **J3 passes on the 64x48 ordinary fixture, not on the 12 MP page.** The cancellation, pin-retirement, batch rollback/Undo and model-unavailable matrix has not been repeated at 12 MP.
6. **Host-only coverage gaps remain.** A dedicated host `FrozenPageRenderer` UV+GC test and classical-geometry provider admission precision are still not implemented; the device combined export passed.
7. **Concurrent settlement/close is a hardening item.** `AppearanceRaster.settle` is synchronized while `close` is not; a concurrent close during settlement could leak a ledger token. The current JPEG encoder uses one sequential consumer, so this is not observed on the tested path.
8. **The shared pipeline contract is stale.** `PIPELINE_CONTRACTS.md` still records only OCR as releasing the source before appearance, not the new provider preview/full-frame reaccount and release exceptions. The code's accounting is safe, but the coordinator-owned contract needs an amendment before acceptance; this worker did not edit the shared contract.
9. **A 4032x3024 phone source at a 4000x3000 export target does not take the full-frame branch.** The branch requires output size equal to the normalized source, so that common photo size falls back to the generic decode-plus-geometry path and is refused at freeze. The 12 MP witness uses an exact 4000x3000 source. The ordinary source-resolution path at 4032x3024 is untested; extend the branch or record the supported-size boundary.
10. **Minor provider-path notes.** The preview downscale uses the geometry half-pixel sampler rather than the clamped resize sampler; all non-READY provider states collapse to `gcdr_model_unavailable` in the render warning even though the availability API distinguishes them. Neither was observed as a user-visible failure in the witness; revisit with UI and visual tests.

## Untested paths

- 12 MP full-resolution export with Perspective, Manual or Bezier geometry, and classical-geometry provider admission precision.
- 12 MP PDF and `IMAGE_ZIP` export; a pathological JPEG that exceeds the verify-stage ledger.
- 12 MP cancellation/pin-retirement/batch rollback/model removal.
- Full-resolution pixel fidelity against the desktop/publisher golden; representative real pages.
- Exact desktop ONNX Runtime 1.32 execution, publisher golden, rights/notices, production signing, physical-device performance, provider activation and release.
- Host combined `FrozenPageRenderer` UV+GC test.

## Reviews

Prior provider, export and final-artifact reviews passed **candidate integration only** on `07d8cc4e`; they do not cover the streamed/full-resolution changes. On the exact tip `9313998`:

- **Export/persistence:** PASS WITH LIMITATIONS. The 12 MP `GeometryRecipe.None` JPEG export, exact GC pin, frozen Medium revision, typed missing-model refusal and recipe survival are verified. The limits are the false full-frame admission for non-`None`/180° geometry, the functional Neural-PDF refusal at prepare, and the sequential-only settle/close assumption. Export/release acceptance is not granted.
- **Provider/pipeline:** PASS WITH LIMITATIONS; zero Critical, two Important, four Minor. It authenticates the 37x23 strip oracle, the 8/8 witness, the APK hashes and the canonical profile hash. Important: the same full-frame admission predicate mismatch, and the stale coordinator-owned `PIPELINE_CONTRACTS.md` source-release exception. Minor: preview sampler choice, collapsed non-READY warning, settle/close lock, and the 8 B/px/reserve composition. Provider acceptance is not granted.
- **Additional limit:** a common 4032x3024 phone source at a 4000x3000 export target does not take the full-frame branch and is refused at freeze; the source-resolution path at that size is untested.

Both reviews are read-only; no source, test, build file or existing evidence was changed by them. Their full records are retained in the project's authorized local review store.

## Next observation

The smallest next fix is the full-frame admission predicate: only select the settled formula for `GeometryRecipe.None` with zero output turns, or include the generic geometry charge, and add a host geometry-admission test. That must be followed by the coordinator-owned `PIPELINE_CONTRACTS.md` amendment and a focused export-boundary re-review. After that, the remaining checks are a focused app-only memory measurement of the 12 MP preview and export, a 12 MP cancellation/rollback/model-removal run, and the 4032x3024 source-to-4000x3000 boundary. None is authorized by this handoff alone. Provider activation, real-page fidelity, desktop parity, rights, physical performance and release remain separate decisions.
