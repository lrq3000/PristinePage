# Batch import with automatic processing - handoff

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `eacf38b6` (orientation gate `8fade886`, review-pane scroll `eacf38b6`); this handoff, the validation record, the design note and the review records are a follow-up documentation commit with no production code change. Final debug APK: 255,206,363 bytes, SHA-256 `B6F7603C421770E2FEAA259F4A2F1777432A165DB0A88A13C6671368A4FCB831`, version `0.12.0-debug` (code 30), installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28). Guest 1 was stopped and released with `shutdown_ready` and `evidence_saved`; guest 8 `agent-pristinepage-uvdoc-5864224bedf6` was preserved stopped for the neural worker.

## Scope and verdict

**Device-verified bounded polish with recorded residuals; not release accepted.** The batch-mode entry, last-used stage memory, conservative orientation, per-page fallbacks, single guarded publish, cancellation recovery and durable OCR enrollment remain. The polish adds a scrollable review pane, line-start alignment evidence for sideways direction, landscape vertical-script rejection, and a documented 180-degree no-guess decision.

The tested left-to-right default journey passes, including the 1.5-font review/cancel/retry and the two-page RTL/vertical last-used batch. One Important pipeline residual remains: a right-leading RTL page whose larger margin is the leading margin cannot be distinguished from the LTR 270 case without script evidence. The 180-degree case remains intentionally unrotated. The app's page/memory allowance accepted eight pages and rejected ten/eleven, so the new cases ran as a separate two-page batch. The coordinator owns acceptance.

Design: [batch design note](../../superpowers/specs/2026-12-07-batch-import-auto-design.md). Plan: [implementation plan](../../superpowers/plans/2026-12-07-batch-import-auto.md). Verification: [host and device record](../../../validation/ui/batch-import-auto.md).

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| B1 | Eight pages -> review at 1.5 font -> scroll -> Process -> cancel -> retry | Primary reachable; eight pages analyzed and published once; originals unchanged | `09-15-40`, revision 17, 11.3 s, originals 11/11 byte-identical | Device pass |
| B2 | No reliable boundary | Whole-image recipe; later pages continue | Host fallback tests | Host pass |
| B3 | Provider-backed appearance unavailable | Classical fallback keeps geometry | Host tests | Host pass; no provider installed |
| B4 | Checkpoint throw or conflict | Page fails; later pages continue; no retry | Host tests | Host pass |
| B5 | Cancel during processing at 1.5 font | Outcome shown; draft kept; no album; retry reachable after scroll | Large-font cancel screenshot; draft `ACQUIRING`; retry scroll | Device pass |
| B6/B7 | Publish refusal / uncertain outcome | Visible recovery; Check save | Source review | Unrun device |
| B8 | Default-library OCR | Every page enrolled after publish; queue continues | Main 5/8, two-page 2/2; 090 upright text; 180 garbled | Device partial |
| B9 | Selected-folder OCR | Pages saved; OCR unavailable | Source review | Known limitation |
| B10 | 090/270 pages | Turns 3/1 | Main recipes `0/3/0/1/0/0/0/0` | Device pass |
| B11 | 180 page | Never guessed; remains 0 | Host asymmetric-margin case; main 180 recipe 0 | Device/host pass (limit) |
| B12 | Landscape rotated page | Left unrotated | Main recipe 0 | Device pass (limit) |
| B13 | Last-used appearance | New batch reuses confirmed methods | Two-page `09-25-08`: both none+grayscale; preference retained | Device pass |
| B14 | Reversal | Revisions remain reversible | Prior page history 1-4; current 090 revision 3 | Device pass (prior) |
| B15 | Reopen | Saved pages and OCR overlays remain | `Saved pages: 8` and `2`; screenshots | Device pass |
| B16 | Camera/picker | Picker works; camera limitation recorded | Camera access off; gallery import | Picker pass; camera blocked |
| B17 | Larger trailing margin | Refuse the sideways turn | Host test; main/device only eight-page set | Host pass |
| B18 | Right-aligned/RTL with larger trailing margin | Refuse the sideways turn | Two-page RTL page turns 0 | Device pass |
| B19 | Landscape vertical script | Reject as vertical, no turn | Host test; two-page vertical page turns 0 | Device/host pass |
| B20 | Large-font review pane | Scroll to reach primary | Process fully visible at `[60,636][331,684]` after one swipe | Device pass |
| B21 | Ten/eleven-page selection | Clear allowance rejection | Large-font "selection exceeds the page or memory allowance"; eight accepted | Device pass (limit) |
| B22 | Timing and memory | Measure the run | Main 11.3 s; two-page 5 s; 123 samples 61,347-193,032 KB | Measured |

## Host verification

- `:core:test`: 350 tests, 0 failures; `TextLineOrientationTest` has 12 cases.
- `:app:testDebugUnitTest`: 397 tests, 0 failures.
- `:app:lintDebug`: 0 errors, 30 warnings (31 reports including one informational).
- `:app:compileDebugAndroidTestKotlin`: success.
- Growth check before/after: passed; about 0.67 MB of report/test growth; the 255 MB APK is under the 1 GiB budget.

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
- The follow-up documentation commit contains this handoff, the validation record, the design-note correction and the review records.

## Independent reviews

- [UI review](../../../validation/reviews/batch-import-auto-ui-review.md): the prior Important UI-I1 is resolved by the scroll on the tested state. Remaining Minor: no polite live region; the outcome does not name the retry; first Back is a visual no-op; the cancel state hides the primary entirely until scrolled and there is no scroll affordance. The review's Important stale-record finding is closed by this update.
- [Persistence review](../../../validation/reviews/batch-import-auto-persistence-review.md): no Critical or Important finding; the new UI/orientation code does not touch persistence. The two-page recipes prove last-used reuse. The Minor evidence gaps are the unretained polish final revision-3 recipe and grayscale preference XML; the latent provider-fallback Minor remains.
- [Pipeline review](../../../validation/reviews/batch-import-auto-pipeline-review.md): the trailing/RTL-with-trailing and near-full landscape-vertical cases are addressed, but four Important residuals remain. The right-leading RTL page with a larger leading margin still gets the wrong turn. Fully justified/centered text is now refused; the prior justified fixtures would no longer rotate, and the polish device set uses regenerated ragged fixtures. The 180 page is left unrotated but still reports orientation Done and its garbled OCR is marked succeeded. The 95% vertical gate does not cover a normal-margin vertical page. The exact OSD need is below.

## Known defects and limitations

1. **Normal right-leading RTL remains indistinguishable.** A right-leading RTL page whose larger margin is the leading margin has the same text-line margin/alignment evidence as an LTR page rotated the other way. The detector refuses the tested trailing-margin/RTL-trailing cases but cannot prove the script; it can still choose the LTR-correct turn for the normal RTL geometry.
2. **180° pages are never guessed.** They stay unrotated; the 180 device page's OCR is garbled. Safe detection requires an orientation/script model. The page is still reported as orientation Done and its garbled OCR is enrolled and marked succeeded; the status does not distinguish horizontal-line detection from verified uprightness.
3. **Fully justified or centered text is now refused.** The line-start alignment is ambiguous when both ends align, so the page stays unrotated. The prior fully justified 090/270 fixtures would no longer rotate; the polish device eight-page fixtures were regenerated with ragged ends, so the polish 3/1 result does not prove the old justified path is preserved.
4. **The app's page/memory allowance accepted eight pages.** Ten and eleven were rejected with a clear message. The RTL and landscape-vertical pages ran as a separate two-page batch; the LTR-trailing case is host-only.
5. **The review pane is scrollable but has no scroll affordance.** At large font the primary is fully visible only after a scroll; the cancel state hides it entirely until scrolled.
6. **The cancellation outcome is not a polite live region and does not name the retry.**
7. **The first Back on the batch review pane is a visual no-op** because the pane is also forced by batch mode.
8. **Landscape vertical detection requires near-full-page columns** (95% coverage); a normal-margin vertical page at 80-90% can remain ambiguous.
9. **The frozen-review and resume-choice panes remain non-scrolling.**
10. **Selected-folder OCR is unavailable**; the selected external save/recovery is unrun.
11. **Neural geometry provenance is not persisted; no model was exercised.**
12. **The page-interior crop is axis-aligned; the compound fallback can skip the classical rung; classical analysis runs on the main dispatcher; the single-band guard is unreachable.**
13. **A failed page is published with its untouched original recipe; there is no batch-wide Undo.**
14. **The memory sample covers the retry, the new-case batch and the OCR start; it is not a leak or thermal study.**
15. **The first uncached eight-page pass was not separately instrumented.**

## Next actionable steps

1. Decide whether the app should keep the conservative refusal of fully justified/centered text or add script evidence; if justified documents are in acceptance, this is a regression to resolve before accepting the slice.
2. Decide whether to add a script hint (the exact OSD need below) or an OCR-language hint to refuse the normal right-leading RTL geometry; add the corresponding fixture.
3. Decide whether the 180 page's Done status and garbled OCR success should be distinguished with a warning note before the OSD path is available.
4. Decide whether the 95% landscape vertical threshold should be lowered or a layout/script classifier added for normal-margin vertical pages.
5. Decide whether the app's eight-page allowance should be raised or documented as a product limit; the new-case coverage currently requires two batches.
6. Add a scroll affordance or pin the primary action and consider naming "Try again" in the cancellation outcome; add a polite live region and fix the first-Back no-op. Recheck at 2.0 font, with a nonzero bottom inset and a review-pane import issue.
7. Add a scrolled cancel screenshot and a TalkBack/Compose check for the review pane.
8. Address the persistence Minor provider-fallback ladder and the prior pipeline Minor items in a hardening pass.
9. Acquire and qualify `osd.traineddata` only under a separately recorded asset/provenance update. Obtain native DocQuad inference evidence only when a model is installed under its existing provider gates.
10. Coordinator: refresh the canonical main documentation index and accept or defer the final candidate.

## Exact asset need

`osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, exact length 10,562,727 bytes, with publisher provenance, notice, exact SHA-256, private-pack inventory pin, `ocr-app-standard-r28c` catalog update and bundled-OCR verification receipt. The current 124-pack approval explicitly excludes OSD; a separate recorded asset/provenance approval is required. No asset was acquired. A later OCR-language hint could alternatively provide script evidence, but that is a separate pipeline scope.

## Local evidence and guest

The device evidence is retained locally in `.local-evidence/batch-device-2026-12-07/` and is not published: the large-font review/scroll/cancel/rejected-import screenshots, the large-font album, the two-page new-case album, the main-album reopen, the recipe/OCR extracts, the memory samples, the fixture hashes and the build fingerprint. Guest 1 was stopped and released with the app data and pending OCR queue retained; its status note is beside the allocator record. Guest 8 remains stopped and preserved for the neural worker.
