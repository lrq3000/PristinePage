# Batch import with automatic processing - handoff

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `37894a70` (`fix(core): veto upside-down right-aligned pages`), on top of the truthfulness fix `75cefb96`; this handoff, the validation record, the design note and the review records are a follow-up documentation commit with no further production code change. The device journey was collected on `75cefb96` with APK 257,224,928 bytes, SHA-256 `185A0A6E09DD5AF374C87ACBDCBF7C33D1AE29FCE45BCD7D4B557C84ED47441E`, installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28). The independent review then found the mirror 180-rotated right-aligned/RTL bypass; `37894a70` adds the vertical-baseline veto and fixture probe. The current APK for `37894a70` is `ABDF22A8DBDF216F674F6B81DE61D0A0EFC4FEC0F7691737865D07AD51E71401`, 257,224,928 bytes, `0.12.0-debug` (30). Guest 1 was stopped and released with verified player/VM exit and `evidence_saved`; guest 8 `agent-pristinepage-uvdoc-5864224bedf6` was preserved stopped for the neural worker.

## Scope and verdict

**Device-verified truthfulness/refusal fix with recorded residuals; not release accepted.** The batch still performs the guarded automatic pipeline, per-page fallbacks, single publish, cancellation recovery and durable OCR enrollment. The fix removes the LTR/script guess and separates a completed orientation check from a proven orientation:

- A plausible sideways page is never quarter-turned; 090/270, normal right-leading RTL and justified pages remain unrotated and are marked Needs review.
- A horizontal right-aligned page is marked `UPSIDE_DOWN`/unresolved; a left-aligned upright page still resolves. The 180 fixture is caught by the left/right line-start alignment swap.
- The landscape vertical gate recognizes normal-margin columns at 0.60 coverage with at most 40% interior columns.
- Unresolved pages get orientation `UNRESOLVED`, OCR `REFUSED`, outcome `NEEDS_REVIEW`, and are excluded from the immediate OCR hint. They receive a durable canceled OCR generation with `ORIENTATION_UNRESOLVED`, no result and no source pin; startup backfill does not enqueue them as ordinary inputs.
- The upright page still resolves and is the only page with OCR text. The seven unresolved pages have no OCR result.

The ordinary upright path passes. The app's page/memory allowance accepted eight pages in one batch. The previously automatic 090/270 correction is now deliberately refused until OSD/script evidence exists; the operator approved exactly one OSD asset on 7 December 2026, but acquisition and integration start only after this truthfulness batch is reported. The independent review found two Critical truthfulness gaps. C1, the mirror 180-rotated right-aligned/RTL page, is fixed by the vertical-baseline veto at `37894a70` and host-probed on the real JPEGs; its device re-run is pending. C2, the non-atomic post-save refusal and missing durable page-level orientation marker, remains open. The coordinator owns acceptance.

Design: [batch design note](../../superpowers/specs/2026-12-07-batch-import-auto-design.md). Plan: [implementation plan](../../superpowers/plans/2026-12-07-batch-import-auto.md). Verification: [host and device record](../../../validation/ui/batch-import-auto.md).

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| T1 | Eight mixed-orientation pages -> Batch mode -> Process | One album, eight pages, originals unchanged | `12-33-53`, revision 17, 10.822 s; `12-47-02`, revision 17 | Device pass |
| T2 | Upright LTR page | Orientation Done; OCR enrolled and correct | First album page 0, retry page 1 `SUCCEEDED`; correct `ZERO` / `SYNTHETIC LINE` text | Device pass |
| T3 | 090/270 pages | No quarter-turn; Needs review; OCR refused | Both albums: 0 turns, `CANCELED/ORIENTATION_UNRESOLVED`, no result | Device pass |
| T4 | Normal right-leading RTL | No quarter-turn; Needs review; OCR refused | Both albums: 0 turns, canceled, no result | Device pass |
| T5 | 180 page | No flip; `UPSIDE_DOWN`; Needs review; OCR refused | Both albums: 0 turns, canceled; progress screenshot shows Page 3 Needs review/Refused | Device pass |
| T6 | Justified/centered text | No turn; ambiguous/unresolved; OCR refused | Both albums: 0 turns, canceled, no result | Device pass |
| T7 | Normal-margin vertical | `VERTICAL_TEXT`; no turn; Needs review; OCR refused | Both albums: 0 turns, canceled, no result | Device pass |
| T8 | Blank page | `NO_TEXT`; unresolved; OCR refused | Both albums: 0 turns, canceled, no result | Device pass |
| T9 | Cancel during processing | Outcome shown; draft kept; retry reachable | `27-canceled.png`; retry published `12-47-02` | Device pass |
| T10 | Progress truthfulness | Statuses say Needs review/Refused, not Done/Queued | `26-progress-scrolled.png` | Device pass |
| T11 | Reopen | Eight saved pages remain | `29-library-two.png`, `30-retry-reopen.png` | Device pass |
| T12 | Originals | Byte-identical to pushed fixtures | 8/8 pulled hash match | Device pass |
| T13 | OCR queue after startup/backfill | Refused pages stay terminal; no later success | DB `Job` rows CANCELED `ORIENTATION_UNRESOLVED`, no `OcrResult` | Device pass (within the run) |
| T14 | Memory | Peak measured | 55 samples, 86,485-142,850 KB; first sample at 5.983 s | Measured (window limit) |
| T15 | Last-used non-default reuse | New batch reuses a confirmed method | Both albums default paper gain; no preference XML | Not re-exercised |
| T16 | Album deletion with a canceled orientation job | Deletion treats the refusal as settled | Source change only | Unrun |
| T17 | Missing OCR configuration at save time | Refusal should remain durable | Source review | Unverified residual |
| T18 | Ten/eleven-page selection | Clear allowance rejection | Prior polish evidence; eight accepted here | Prior device pass |
| T19 | 180-rotated right-aligned/RTL | Not accepted as upright; unresolved; OCR refused | `page_180_right_aligned.jpg` host probe: 0 turns, `AMBIGUOUS`; new core test | Host pass; device unrun |
| T20 | Save/refusal interruption, write failure, missing OCR config or concurrent enrollment | Refusal remains durable | Independent review C2; no page-level marker; source only | Critical residual |
| T21 | Explicit rerun or recipe edit on an unresolved page | Must not become an ordinary OCR success without orientation proof | OCR panel rerun; batch-edit/editor hint; source only | Important residual |
| T22 | Store-level queue/backfill/status/album-deletion tests | Execute the canceled-job invariants | No store-level test in this change | Unrun |

## Host verification

- `:core:test`: 356 tests, 0 failures; `TextLineOrientationTest` has 18 cases. The C1 veto probe on the real JPEGs returns `AMBIGUOUS` for `page_180_right_aligned.jpg` and still `TEXT_LINES` for the upright fixture.
- `:app:testDebugUnitTest`: 404 tests, 0 failures.
- `:data:testDebugUnitTest --max-workers=1`: 1476 tests, 0 failures. The default parallel run hit unrelated Windows temp-folder cleanup failures; each failing test passed alone.
- `:app:lintDebug`: 0 errors, 30 warnings, 1 hint.
- `:app:compileDebugAndroidTestKotlin`: success.
- Growth snapshot: 1,231,594,890 logical bytes, 44,063,670,272 bytes free, no violation, no retained APK. No matching pre-batch baseline was captured for this batch.

## Commits

- `aeff3629` docs(batch): design automatic batch import and safe fallbacks
- `da38be44` feat(core): persist last-used automatic stage choices
- `8bbdee7b` feat(core): add bounded text-line orientation evidence
- `ccc96cff` feat(app): remember last-used automatic stage choices
- `f844679a` feat(app): orchestrate batch stages with safe fallbacks
- `3b70a448` feat(app): add guarded batch review and publish inputs
- `4b1792b9` feat(app): add batch capture mode and per-page progress
- `e000ee6f` fix(batch): close review gaps in publish, fallback and recovery
- `04c041cc` fix(batch): queue OCR only after a confirmed publish
- `0fdb7b66` fix(batch): recover from pre-publish failures and expose add-more
- `30a98ec4` fix(batch): distinguish unavailable neural detection from no proposal
- `5553fdd2` fix(batch): analyze orientation from the detected page interior
- `8d07ea67` fix(capture): keep the batch retry action visible after cancel
- `8fade886` fix(core): require line-start evidence for sideways orientation
- `eacf38b6` fix(capture): scroll the batch review pane
- `892ccd8f` fix(core): refuse unproven sideways turns and flag likely upside-down pages
- `75cefb96` fix(batch): mark unproven orientation and refuse its OCR
- `37894a70` fix(core): veto upside-down right-aligned pages
- The follow-up documentation commit contains this handoff, the validation record, the design-note correction and the review records.

## Independent reviews

- [UI review](../../../validation/reviews/batch-import-auto-ui-review.md): no Critical or Important reachability regression. `Needs review` and `Refused` are text plus colour, with the orientation note. The progress list still requires scrolling; the cancellation outcome is not a polite live region and does not name the retry; the first Back remains a visual no-op. The prior UI-I1 scroll fix is unchanged.
- [Pipeline review](../../../validation/reviews/batch-import-auto-pipeline-review.md): the truthfulness objective is supported on the exact device evidence. The 180, RTL, justified and vertical pages are unresolved; the upright page resolves; OCR succeeds only for upright. The residual functional cost is that automatic 090/270 correction is disabled for all pages until OSD/script evidence exists. The alignment check is conservative evidence, not proof.
- [Persistence review](../../../validation/reviews/batch-import-auto-persistence-review.md): the canceled OCR generation is terminal with no result; the device DB proves seven refusals and one success. The canceled job has no source pin and the album-deletion inventory treats the explicit orientation refusal as settled rather than unknown producer work. That deletion path was not device-tested. A refused page is only durably excluded when OCR configuration is available at save time.

### Independent truthfulness review

The independent read-only reviewer examined `75cefb96`, the queue/backfill/status/album-deletion invariants and the device DB. It found two Critical gaps and several Important ones; the original claim was partially supported.

- **C1, corrected at `37894a70`:** a right-aligned/RTL page rotated 180 presents a stable left line-start edge, so alignment alone accepted it as upright and could enroll upside-down OCR. `37894a70` requires bottom-heavy vertical baseline evidence for a left-aligned resolution; a top-heavy page is `UPSIDE_DOWN`, weak evidence is `AMBIGUOUS`, both unresolved and OCR-refused. The real JPEG probe returns `AMBIGUOUS` for `page_180_right_aligned.jpg`; the upright fixture still resolves; the left-aligned 180 fixture still returns `UPSIDE_DOWN`. This is host-probed, not yet device-run.
- **C2, remains open:** the refusal is a fire-and-forget write after the save, not atomic with publication, and there is no durable page-level orientation marker. A process death, refusal-write failure, missing OCR configuration, or concurrent ordinary enrollment can leave the page enrollable at a later startup. A durable marker or atomic save-plus-refusal is required.
- **I1/I2/I3, remain Important:** the “needs review” panel offers ordinary rerun; batch-edit and editor saves send the ordinary hint after a recipe revision; `RoomOcrQueue.refuse` does not overwrite an active producer. These can re-enroll an unresolved page without an orientation proof.
- **I4, accepted trade-off:** upright fully justified/centered pages lose OCR. **I5:** no store-level test executes `RoomOcrQueue.refuse`, backfill suppression, status without a pin, or album-deletion settlement. **I6:** centered horizontal pages have no fixture.
- **Minor:** `page_justified_090` is `VERTICAL_TEXT`; the vertical gate lower bound is `low >= 3` and excludes 5% edge strips; `OSD_IF_AVAILABLE` does not call OSD yet; the implementation plan still names old orientation reasons; canceled-state validation is skipped by backfill; a prior OCR result can remain attached to a refused page.
- **No-source-pin invariant:** the reviewer confirmed the committed canceled job is consistent with queue, backfill, status and album-deletion code; the device DB has 14 canceled jobs, no canceled job with a `JOB` source reference, no canceled `resultJobId`, and all `Source.refCount` values consistent. Album deletion itself was not executed.

## Known defects and remaining Important residuals

1. **Automatic sideways correction is disabled for every page.** The 090/270 LTR pages stay unrotated until OSD/script evidence is available. This is the truthful cost of removing the LTR assumption.
2. **The 180/RTL/justified/vertical pages remain unresolved and unrotated.** The 180 and normal right-leading RTL cannot be safely corrected from text-line evidence; the approved OSD/script route is required. The pages are saved, reviewable and OCR-refused.
3. **The alignment-plus-baseline heuristic is not an orientation proof.** A horizontal right-aligned page is marked `UPSIDE_DOWN` even when it may be upright RTL. C1 fixed the mirror 180-rotated right-aligned/RTL case with a vertical-baseline veto; the real fixture is `AMBIGUOUS`, not confident. The veto is host-probed, not device-run, and a page with weak vertical evidence is conservatively unresolved.
4. **C2 remains Critical: the refusal is not atomic with the save and has no durable page-level orientation marker.** A process death, refusal-write failure, missing OCR configuration or concurrent enrollment can leave no canceled job; a later startup can enroll the page as an ordinary input while the UI has already shown `REFUSED`. A durable marker or atomic save-plus-refusal is required.
5. **I1/I2/I3 remain Important: explicit rerun, batch-edit/editor save and a concurrent producer can re-enroll an unresolved page.** The OCR panel offers rerun without orientation confirmation; an unrelated recipe edit is not an orientation proof; `refuse` does not overwrite an active producer.
6. **I4: ordinary upright fully justified/centered pages lose OCR.** This is a deliberate conservative trade-off but a significant coverage regression and needs a product decision.
7. **I5: no store-level test executes the canceled-job queue, backfill suppression, status-without-pin or album-deletion settlement.** The device DB proves the job shape; the lifecycle paths are code-read only. Album deletion was not executed.
8. **I6: centered horizontal pages have no fixture.** The IQR heuristic may return a side for some centered layouts; the claim is unverified.
9. **The canceled OCR job and album-deletion settlement are not device-tested for deletion.** The DB proves the terminal canceled job and absence of OCR results; the deletion inventory path is source-reviewed only.
10. **The C1 fix is not in the device journey.** The eight-page device evidence belongs to `75cefb96`/`185A0A6E...`; the post-veto APK is `ABDF22A8...`/`37894a70`, host-probed on the real fixtures. The next device batch must include `page_180_right_aligned.jpg` and re-check the upright page.
11. **The memory window misses the first 5.983 seconds.** The measured peak is 142,850 KB over 55 samples; an earlier transient is possible. The window covered the retry processing, publish and OCR start.
12. **The progress list requires scrolling.** Per-page statuses for later pages are not visible at once; the reviewed 180 status is visible after scrolling. The cancellation outcome is not a polite live region and does not name the retry.
13. **Non-default last-used reuse was not re-exercised.** Both albums used the default paper gain; the earlier two-page grayscale evidence remains the last non-default reuse proof.
14. **The app's page/memory allowance still limits a single batch.** Eight pages were accepted; the prior ten/eleven rejection remains a product-limit residual.
15. **The prior latent provider/geometry fallback and the axis-aligned crop, main-dispatcher analysis and unreachable single-band guard remain** from the earlier pipeline review. They were not changed by this fix.
16. **The selected-folder OCR, selected external save/recovery, TalkBack, 2.0 font, nonzero inset and process-death paths remain unrun.**
17. **A failed page is published with its untouched original recipe; there is no batch-wide Undo.**

## Next actionable steps

1. Decide C2 before or alongside OSD: add a durable page-level orientation marker or an atomic save-plus-refusal transaction, or explicitly accept the crash/write-failure/missing-config/concurrent-enrollment residual. The current refusal is not durable enough for the unqualified claim.
2. Start the separately approved OSD work after this report: record the exact approval in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, acquire only `osd.traineddata`, keep bytes out of Git, and wire it behind the confidence/fallback gate.
3. Resolve the 180 angle by OSD orientation, the RTL leading side by OSD script, and justified/centered by OSD orientation. Vertical script improves only behind the confidence gate; otherwise Needs review.
4. Add the fake OSD adapter, exact four-orientation mapping tests (Tesseract reports the correction, not the current rotation), threshold/fallback tests, missing-file test and mixed/low-confidence script test.
5. Run one real-file device batch: eight fixtures plus 180, the new 180-rotated right-aligned/RTL fixture, RTL, justified and vertical. Upright/090/270 must not regress; 180/RTL/justified must correct; vertical handled or Needs review; blank Needs review; OCR truthfulness holds.
6. Independently review the pipeline and asset/provenance on the exact OSD tip; update the inventory/catalog/notices and growth preflight.
7. Require an orientation confirmation before an explicit rerun of an `ORIENTATION_UNRESOLVED` page, and decide whether a non-orientation recipe edit should re-enroll OCR.
8. Executed store-level tests for the canceled job, backfill suppression, status without a pin and album-deletion settlement.
9. Decide the I4 product trade-off: upright fully justified/centered pages currently lose OCR. Add a centered fixture and decide whether the heuristic is acceptable.
10. Decide whether the eight-page allowance should be raised or documented as a product limit.
11. Add a scroll affordance or pin the primary, add a polite live region and fix the first-Back no-op; recheck at 2.0 font and a nonzero bottom inset.
12. Address the latent provider-fallback ladder and prior pipeline Minor items in a hardening pass.
13. Coordinator: refresh the canonical main documentation index and accept or defer the final candidate.

## Exact OSD approval and scope

On 7 December 2026 the operator approved exactly one asset: Tesseract `osd.traineddata` from pinned `tessdata_fast` 4.1.0, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, 10,562,727 bytes, Apache-2.0. No other asset, dependency or language pack is authorised. The work starts only after this truthfulness batch is reported, must be recorded in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, and must keep bytes out of Git. No asset was acquired or added by this batch; its SHA-256 is not yet measured and is not claimed here.

## Local evidence and guest

The device evidence is retained locally in `.local-evidence/batch-refusal-2026-12-07/` and is not published: the progress, cancel/retry, reopen and library screenshots, the DB extract, the pulled originals, the fixture manifest, the host fixture probe, the memory samples, the APK fingerprint and the guest record. Guest 1 was stopped and released with verified player/VM exit; its status note is beside the allocator record. Guest 8 remains stopped and preserved for the neural worker.
