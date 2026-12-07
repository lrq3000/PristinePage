# Batch import with automatic processing - handoff

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `75cefb96` (`fix(batch): mark unproven orientation and refuse its OCR`); this handoff, the validation record, the design note and the review records are a follow-up documentation commit with no production code change. Final debug APK: 257,224,928 bytes, SHA-256 `185A0A6E09DD5AF374C87ACBDCBF7C33D1AE29FCE45BCD7D4B557C84ED47441E`, version `0.12.0-debug` (code 30), installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28). Guest 1 was stopped and released with verified player/VM exit and `evidence_saved`; guest 8 `agent-pristinepage-uvdoc-5864224bedf6` was preserved stopped for the neural worker.

## Scope and verdict

**Device-verified truthfulness/refusal fix with recorded residuals; not release accepted.** The batch still performs the guarded automatic pipeline, per-page fallbacks, single publish, cancellation recovery and durable OCR enrollment. The fix removes the LTR/script guess and separates a completed orientation check from a proven orientation:

- A plausible sideways page is never quarter-turned; 090/270, normal right-leading RTL and justified pages remain unrotated and are marked Needs review.
- A horizontal right-aligned page is marked `UPSIDE_DOWN`/unresolved; a left-aligned upright page still resolves. The 180 fixture is caught by the left/right line-start alignment swap.
- The landscape vertical gate recognizes normal-margin columns at 0.60 coverage with at most 40% interior columns.
- Unresolved pages get orientation `UNRESOLVED`, OCR `REFUSED`, outcome `NEEDS_REVIEW`, and are excluded from the immediate OCR hint. They receive a durable canceled OCR generation with `ORIENTATION_UNRESOLVED`, no result and no source pin; startup backfill does not enqueue them as ordinary inputs.
- The upright page still resolves and is the only page with OCR text. The seven unresolved pages have no OCR result.

The ordinary upright path passes. The app's page/memory allowance accepted eight pages in one batch. The previously automatic 090/270 correction is now deliberately refused until OSD/script evidence exists; the operator approved exactly one OSD asset on 7 December 2026, but acquisition and integration start only after this truthfulness batch is reported. The coordinator owns acceptance.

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

## Host verification

- `:core:test`: 355 tests, 0 failures; `TextLineOrientationTest` has 17 cases.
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
- The follow-up documentation commit contains this handoff, the validation record, the design-note correction and the review records.

## Independent reviews

- [UI review](../../../validation/reviews/batch-import-auto-ui-review.md): no Critical or Important reachability regression. `Needs review` and `Refused` are text plus colour, with the orientation note. The progress list still requires scrolling; the cancellation outcome is not a polite live region and does not name the retry; the first Back remains a visual no-op. The prior UI-I1 scroll fix is unchanged.
- [Pipeline review](../../../validation/reviews/batch-import-auto-pipeline-review.md): the truthfulness objective is supported on the exact device evidence. The 180, RTL, justified and vertical pages are unresolved; the upright page resolves; OCR succeeds only for upright. The residual functional cost is that automatic 090/270 correction is disabled for all pages until OSD/script evidence exists. The alignment check is conservative evidence, not proof.
- [Persistence review](../../../validation/reviews/batch-import-auto-persistence-review.md): the canceled OCR generation is terminal with no result; the device DB proves seven refusals and one success. The canceled job has no source pin and the album-deletion inventory treats the explicit orientation refusal as settled rather than unknown producer work. That deletion path was not device-tested. A refused page is only durably excluded when OCR configuration is available at save time.

## Known defects and remaining Important residuals

1. **Automatic sideways correction is disabled for every page.** The 090/270 LTR pages stay unrotated until OSD/script evidence is available. This is the truthful cost of removing the LTR assumption.
2. **The 180/RTL/justified/vertical pages remain unresolved and unrotated.** The 180 and normal right-leading RTL cannot be safely corrected from text-line evidence; the approved OSD/script route is required. The pages are saved, reviewable and OCR-refused.
3. **The alignment heuristic is not an orientation proof.** A horizontal right-aligned page is marked `UPSIDE_DOWN` even when it may be upright RTL; a 180-rotated right-aligned page could look left-aligned and resolve. The tested left-aligned 180 case is covered, not every script/alignment combination.
4. **Durable OCR refusal depends on an available OCR configuration.** If no configuration is available at save time, no canceled job is written; a later startup with a newly configured engine could enroll the unresolved page. The tested configuration was available.
5. **The canceled OCR job and album-deletion settlement are not device-tested for deletion.** The DB proves the terminal canceled job and absence of OCR results; the deletion inventory path is source-reviewed only.
6. **The memory window misses the first 5.983 seconds.** The measured peak is 142,850 KB over 55 samples; an earlier transient is possible. The window covered the retry processing, publish and OCR start.
7. **The progress list requires scrolling.** Per-page statuses for later pages are not visible at once; the reviewed 180 status is visible after scrolling. The cancellation outcome is not a polite live region and does not name the retry.
8. **Non-default last-used reuse was not re-exercised.** Both albums used the default paper gain; the earlier two-page grayscale evidence remains the last non-default reuse proof.
9. **The app's page/memory allowance still limits a single batch.** Eight pages were accepted; the prior ten/eleven rejection remains a product-limit residual.
10. **The prior latent provider/geometry fallback and the axis-aligned crop, main-dispatcher analysis and unreachable single-band guard remain** from the earlier pipeline review. They were not changed by this fix.
11. **The selected-folder OCR, selected external save/recovery, TalkBack, 2.0 font, nonzero inset and process-death paths remain unrun.**
12. **A failed page is published with its untouched original recipe; there is no batch-wide Undo.**

## Next actionable steps

1. Start the separately approved OSD work only after this batch is reported: record the exact approval in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, acquire only `osd.traineddata`, keep bytes out of Git, and wire it behind the confidence/fallback gate.
2. Resolve the 180 angle by OSD orientation, the RTL leading side by OSD script, and justified/centered by OSD orientation. Vertical script improves only behind the confidence gate; otherwise Needs review.
3. Add the fake OSD adapter, exact four-orientation mapping tests (Tesseract reports the correction, not the current rotation), threshold/fallback tests, missing-file test and mixed/low-confidence script test.
4. Run one real-file device batch: eight fixtures plus 180, RTL, justified and vertical. Upright/090/270 must not regress; 180/RTL/justified must correct; vertical handled or Needs review; blank Needs review; OCR truthfulness holds.
5. Independently review the pipeline and asset/provenance on the exact OSD tip; update the inventory/catalog/notices and growth preflight.
6. Decide whether the eight-page allowance should be raised or documented as a product limit.
7. Address the persistence residual for the missing-OCR-configuration case and the untested album-deletion path.
8. Add a scroll affordance or pin the primary, add a polite live region and fix the first-Back no-op; recheck at 2.0 font and a nonzero bottom inset.
9. Address the latent provider-fallback ladder and prior pipeline Minor items in a hardening pass.
10. Coordinator: refresh the canonical main documentation index and accept or defer the final candidate.

## Exact OSD approval and scope

On 7 December 2026 the operator approved exactly one asset: Tesseract `osd.traineddata` from pinned `tessdata_fast` 4.1.0, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, 10,562,727 bytes, Apache-2.0. No other asset, dependency or language pack is authorised. The work starts only after this truthfulness batch is reported, must be recorded in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, and must keep bytes out of Git. No asset was acquired or added by this batch; its SHA-256 is not yet measured and is not claimed here.

## Local evidence and guest

The device evidence is retained locally in `.local-evidence/batch-refusal-2026-12-07/` and is not published: the progress, cancel/retry, reopen and library screenshots, the DB extract, the pulled originals, the fixture manifest, the host fixture probe, the memory samples, the APK fingerprint and the guest record. Guest 1 was stopped and released with verified player/VM exit; its status note is beside the allocator record. Guest 8 remains stopped and preserved for the neural worker.
