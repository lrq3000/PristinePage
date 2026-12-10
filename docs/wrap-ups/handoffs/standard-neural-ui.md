# Standard neural UI exposure — wrap-up handoff

## Scope and verdict

**The standard-build neural exposure is implemented and functionally witnessed; it is not release acceptance.** The debug package on the exact LDPlayer guest executed DocQuad page detection, UVDoc curved correction and GCDRNet GC illumination on one synthetic page, saved and reopened the exact provider recipe, and exported a verified JPEG naming both providers. The standard release APK builds, contains the real provider bridges and ONNX Runtime 1.32.0 native libraries, and has no model bytes, network permission or telemetry provider. The standard release package could not open its private library on the same API 28 guest (the pre-existing `private_store_open_failed` / descriptor-ancestry defect), so the release-package runtime journey is unperformed.

**Superseded release-runtime note (10 December 2026):** the release private-store defect was fixed in the private release source; the rebuilt signed package now opens its private library and runs the release import/save/reopen/UVDoc/DocQuad/export journey on the tested API 28 guest, and a release-targeted `PrivateSourceScopeTest` passed in the non-debuggable process. See [RELEASE-IDENTITY.md](../../../validation/release/publication/RELEASE-IDENTITY.md). The debug-package evidence and the limits below remain historical; the persisted recipe is UVDoc, not a persisted-GC-fidelity claim.

The independent provider, persistence and UI reviews returned **no Critical**. The corrected Important findings are in `3e380950` and `572cd251`: unchecked availability/detection/import failures now map to the honest unavailable state, a transient GC store-cleanup failure is retried rather than cached permanently, GC interrupted-stage cleanup is off the Compose main thread, a runtime/CPU-version mismatch is unavailable rather than device-unsupported, and the GC session/asset lease is released independently of a failing close. Both focused re-checks closed the corrected findings (UI R-1/R-3 and provider I-1R/M-2) with no new Critical or Important. The local development exposure may close on this basis; release acceptance remains outside it.

The remaining Important items are recorded limits, not claims: the pre-existing release library/runtime gate, GC availability ledger accuracy, no process-wide neural admission, GC session retention until `releaseMemory`/process end, the latent GC export-stage profile/variant/strength check, and the unused release allowlist/rights gate. See the canonical record at [validation/providers/standard-neural-ui.md](../../../validation/providers/standard-neural-ui.md).

## Exact candidate

| Item | Value |
|---|---|
| Code exposure | `12a4376f` (`feat(provider): expose neural providers in standard builds`) |
| Correction | `3e380950` (`fix(provider): contain neural runtime failures`) and `572cd251` (`fix(provider): recover from transient GC store failures`) |
| Docs/evidence tip | `0fa86b65` plus the commit containing this handoff |
| Debug journey APK | 255,073,070 B, SHA-256 `0aa244ae00dce14f6836ea6558a26268b53154084fb856dd098c978ab3f992f4`; pre-correction `12a4376f` build |
| Unsigned release APK | 241,076,581 B, SHA-256 `1ef1b01db3af172dc44af011ce2613227804417239ab02add7944d736899bcd6` |
| Signed local-test release APK | 241,152,052 B, SHA-256 `6ef5084e5379519b069991c48513015fccceca49f11fc4f65e019000689f7f8c` |
| Release certificate | `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` (S-01/I-01 local development) |
| Device | LDPlayer 9 index 8, `emulator-5570`, Android 9 / API 28, `arm64-v8a`, 1280x720 |
| Guest disposition | stopped/released/removed; generation `177d9171-9e6c-4f8d-8472-bfa09b6ad7c5`; shutdown manifest SHA-256 `f4373736384d07846a5cd1a65a74ab4cc245eb688305f3bd698146d171db9259` |

## Device matrix

The journey used the debug package because the standard release package could not open its private library. The guest was claimed exclusively, all three models were imported through the system Files picker, and the private stores were re-hashed on the guest:

| Entry | Exact evidence |
|---|---|
| Absent states | Illumination “The private neural illumination model is not installed…” + install action; crop “Import neural page detector”; curve “Import UVDoc correction model”. |
| GCDRNet GC | 5,958,076-byte `gcdrnet-gcnet-v1-403e576a…asset`; Medium selected; `Neural illumination selected at Medium strength.`; preview rendered. |
| DocQuad | 13,404,960-byte `docquad-v1-f0f2f52d…asset`; `Detect page (neural)` opened the review dialog; corners accepted from a whole-image reset; saved `perspective_v1` revision 5. |
| UVDoc | 31,684,150-byte `paddle-uvdoc-v1-54cab30d…asset`; `Neural curved correction` selected; saved `rough_crop_dewarp_v1` revision 6 with provider `paddle_uvdoc_image_source_v1`, profile `b336c1ea…`, variant `bgr_chw_crop_fit712_rgb8_output_v2`; the same revision retained `gcdr_gc` at strength 0.5. |
| Reopen | Page 1 re-rendered the stored recipe as `Requested page preview: Neural medium` with no unavailable state. |
| Export | Artifact `b0be7cea-c4a7-43a9-bdcd-535add13f2e4`, 10,903 bytes, SHA-256 `6faa51cb…`, verification `NAMED_ALBUM_READBACK_V1`, `READY`; `ExportPage` named both UVDoc and GC on `onnxruntime-android-1.32.0-cpu`; the saved 256x256 JPEG was pulled back and hashed identically. |
| Source integrity | Source blob `aa9fd787…/original.bin`, 968 bytes, SHA-256 `2e950092…`, mtime 2026-12-07 20:45, unchanged. |

Raw screenshots and database copies are in the project's ignored local evidence store and are not committed.

## Review dispositions

| Boundary | Important | Disposition |
|---|---|---|
| UI | I-1 unchecked provider/storage failures escape the UI | Fixed in `3e380950`; cancellation-safe catches in the availability effects, detection and import; throwing-probe test added. Re-review closed crash containment and found R-1. |
| UI | R-1 transient GC cleanup cached as permanent unavailable | Fixed in `572cd251`: clear the failure flag on success, do not cache UNAVAILABLE, retry on the next availability check; recovery test added. Re-check closed R-1 and R-3 with no new Critical or Important; only a Minor bounded re-probe of a permanent UNAVAILABLE on render/admission. |
| UI | Minors M-1…M-6, R-2…R-5 | Recorded: shared busy/feedback absent; GC memory state unreachable; selected-state identity checks incomplete; batch sheet is a second entry; import causes collapse; proposal semantics incomplete; deferred cleanup can still run on the main thread through batch admission; broad catches discard cause; close/session and UI catches lack direct host coverage. |
| Persistence | I-1 release private-library failure | Pre-existing and documented; release runtime unperformed; no release persistence claim. |
| Persistence | I-2 GC export-stage provenance | Deferred latent gap; current adapter refuses every other identity. Return trigger: second GC runtime/profile or changed export descriptor. |
| Persistence | M-1/M-3 | Fixed by deferred store cleanup and independent session/lease release. |
| Persistence | M-2/M-4/M-5 | Recorded; the throwing-probe test narrows the coverage gap. |
| Provider | I-1, I-3, I-4, I-1R, M-2 | Fixed: constructor I/O deferred, runtime mismatch unavailable, lease released on failure, transient cleanup retryable, and `SessionOptions` close non-masking. Provider re-check: I-1R and M-2 closed; M-3 corrected; no new Critical or Important; M-1 session-factory test gap and M-4 OOM policy accepted as Minor limits. |
| Provider | I-2, I-5, I-6, I-9 | Recorded limits: ledger/memory-state accuracy, no process-wide neural admission, session retention/no trim hook, unused allowlist/rights gate. |
| Provider | I-7 | Partly fixed: cancellation-safe UI/provider catches; preview bitmap not separately reserved; recycled-bitmap failure now maps to unavailable. |
| Provider | I-8 | Documented: no standard-release on-device runtime journey. |
| Provider | Minors M-1…M-10 | Recorded; the stale GC adapter comment was corrected. |

## Verifications

- Host suites: image 338 tests / 0 failures / 1 skipped (`UvDocCpuParityTest`); app 415 tests / 0 failures. The added cases are the throwing availability-probe and GC cleanup failure-then-recovery tests.
- Lint: debug 0 errors / 30 warnings / 1 hint; release 0 errors / 31 warnings / 1 hint.
- Release: `:app:assembleRelease` succeeded; signed artifact reports `app.pristinepage` 0.15.0, minSdk 26, target 36; no `INTERNET`, `ACCESS_NETWORK_STATE` or `CHANGE_NETWORK_STATE`; no `.onnx`/`.ort` entries; `lib/arm64-v8a/libonnxruntime.so` and `libonnxruntime4j_jni.so` present; DEX contains all provider classes.
- Device: one journey on the debug package; exact recipe, export and source evidence above.
- Storage: own guest index 8 retired after verified shutdown and absence checks; other worker's index 1 and base index 0 preserved. C: free rose from 16.61 GiB to 27.35 GiB after the correction build; obsolete diagnostic APKs removed; final release APKs and device evidence retained.

## Remaining limits

1. **Release runtime (superseded by the 10 December 2026 note above).** The historical standard release package could not open its private library on the tested API 28 guest (`private_store_open_failed`, descriptor ancestry unavailable). The fixed private release source package now opens it and runs the release journey; see [RELEASE-IDENTITY.md](../../../validation/release/publication/RELEASE-IDENTITY.md).
2. **GC availability and ledger accuracy.** The GC runtime never returns `INSUFFICIENT_MEMORY`; the detector compares its reservation with total capacity rather than current headroom; the curve estimate omits the GC workspace; the illumination memory message is unreachable. The actual render/action still refuses safely. A permanent runtime `UNAVAILABLE` is re-probed on later render or admission; the work is bounded by user actions and is not a tight retry loop.
3. **Process-wide admission and retention.** GC and geometry sessions can overlap; the GC session remains until `releaseMemory` (album encoder) or process end, with no trim-memory or editor-leave hook.
4. **GC export provenance.** The export stage guard checks provider id, asset hash and outcome, not the executed profile/variant/strength. Latent because the current adapter enforces the exact identity.
5. **Release gates.** `releaseProviderAllowlist` is unused; the ORT native notice and GC asset rights remain unresolved; no publication, distribution or release acceptance is claimed.
6. **UI/batch minors.** Shared busy/feedback, selected-state identity checks, import-cause messages, proposal semantics, and the batch sheet’s admission-only neural presets remain recorded.
7. **Evidence scope and close policy.** One synthetic 256x256 page on API 28; no representative-page, publisher-golden, API 29+, physical-device performance or production acceptance. The corrections `3e380950` and `572cd251` are host-tested and release-built, not re-run on the device. The session-construction lease-release path is source-reviewed but not fault-injected; close guards cover `Exception` and `LinkageError`, while an `OutOfMemoryError` or other `Error` during availability/close remains outside the containment policy.

## Next observation

Diagnose the API 28 release descriptor-ancestry failure and run a release-class import/save/reopen/export journey. Before a second GC runtime/profile or a changed export descriptor, add the full GC stage identity check. Before release or performance acceptance, add process-wide neural admission, trim-memory release and the representative-page/provider-quality gates. No push, merge, version bump or publication was performed by this worker.
