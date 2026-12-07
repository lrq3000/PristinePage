# Batch import with automatic processing - handoff

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `8d07ea67` (orientation fix `5553fdd2`, retry-layout fix `8d07ea67`); this handoff, the validation record, the design-note correction and the three review records are a follow-up documentation commit with no production code change. Final debug APK: 255,205,191 bytes, SHA-256 `318DC17CC3A995A385B9BC4F0783DD99A7196999375C954761816B6ADEC1EAF5`, version `0.12.0-debug` (code 30), installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28).

## Scope and verdict

**Device-verified vertical slice with recorded residuals; not release accepted.** The batch-mode entry, strict last-used stage memory, conservative auto-orientation, per-page processing with safe fallbacks, one guarded publish, cancellation recovery and durable OCR enrollment are implemented. The final host suites pass and one controlled synthetic LDPlayer journey exercised import, cancel, retry, publish, reopen, OCR, last-used reuse and reversal.

The tested left-to-right, default-font, synthetic-page journey passes. Three Important review residuals remain outside that exact path: the review pane is not reflow-safe for large fonts or larger insets, the sideways direction assumes a left-to-right leading margin, and landscape vertical script is not rejected. They are recorded below; the coordinator owns acceptance.

Design: [batch design note](../../superpowers/specs/2026-12-07-batch-import-auto-design.md). Plan: [implementation plan](../../superpowers/plans/2026-12-07-batch-import-auto.md). Verification: [host and device record](../../../validation/ui/batch-import-auto.md).

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| B1 | Import eight pages -> review -> Batch mode -> Process -> cancel -> retry | Every page analyzed, checkpointed and published once; album opens; originals unchanged | Final album `pristinepage_2026-12-07_08-34-30`, document revision 17, eight recipes, 12.354 s retry, pulled source hashes match | Device pass |
| B2 | A page has no reliable boundary | Whole-image recipe is saved; later pages continue; original preserved | Geometry fallback host test; synthetic fixture path | Host pass; device fixture path not isolated |
| B3 | A provider-backed appearance is unavailable | Classical fallback keeps the detected frame; note says the safer result was used | Provider fallback host test | Host pass; no provider installed |
| B4 | A page checkpoint throws or conflicts | That page fails; later pages continue; conflict is not retried | Thrown-checkpoint and conflict host tests | Host pass |
| B5 | Cancel during processing | Job cancels; acquisition reopens; completed checkpoints remain; no partial album | Final cancel: outcome text, `ACQUIRING` draft, no album, visible `Process pages (8)`; retry published | Device pass |
| B6 | Definite publish refusal | Error is visible; draft reopens if possible; no partial album | Source review | Unrun device |
| B7 | Uncertain publish outcome | Review remains visible; Check save is offered; absent receipt also reopens | Source review | Unrun device |
| B8 | Default-library OCR | Every published page is handed to the durable OCR queue after a confirmed publish | Main album 5 `SUCCEEDED` and 3 `PENDING` at capture; two-page album 2/2; 090/270 read upright text; 180 garbled | Device partial |
| B9 | Selected-folder OCR | Pages are published; OCR is marked unavailable | Source review | Known limitation |
| B10 | Rotated synthetic pages | 090 restored with 3 turns; 270 with 1; 180 stays 0; landscape and blank stay 0 | Final recipes `0/3/0/1/0/0/0/0`; all `perspective_v1` | Device pass |
| B11 | Symmetric sideways margins | Left unrotated | Host `TextLineOrientationTest`; device fixture is EXIF-normalized to portrait, so only the host covers the sideways case | Host pass; device limit |
| B12 | Last-used appearance | A new batch reuses the confirmed stage methods | Two-page album `pristinepage_2026-12-07_08-38-33`: both pages `appearance=none_v1`, `binary=grayscale_v1`; 090 turns 3 | Device pass |
| B13 | Reversal | The user can reverse an applied look and the revisions remain | 090 page revisions 1/2/3/4; final revision 4 `none_v1`, turns 3; preference cleared | Device pass |
| B14 | Camera or picker entry | Import works; camera limitation recorded | Capture reports camera access off; gallery Photo Picker imported eight pages | Picker pass; camera blocked by guest |
| B15 | Reopen album | Saved pages and OCR overlay remain | Album detail `Saved pages: 8` and `Saved pages: 2`; page previews; OCR queue overlay | Device pass |
| B16 | Timing and memory | Measure the batch | Retry 12.354 s; 122 samples 140,934-186,949 KB | Measured |

## Host verification

- `:core:test`: 346 tests, 0 failures.
- `:app:testDebugUnitTest`: 397 tests, 0 failures.
- `:app:lintDebug`: 0 errors, 30 warnings (31 reports including one informational).
- `:app:compileDebugAndroidTestKotlin`: success.
- Build-growth check before and after the suite: both passed; about 0.68 MB of report/test growth; the 255 MB APK is under the 1 GiB budget.

The new dark-table crop regression fails without the crop (`expected 3, observed 0`) and passes with it.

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
- The follow-up documentation commit contains this handoff, the validation record, the design-note correction and the review records.

The first documentation follow-up at `409733a0` and `ace219a9` remains in history.

## Independent reviews

- [UI review](../../../validation/reviews/batch-import-auto-ui-review.md): no Critical; one Important residual UI-I1 (the review pane is a non-scrolling Column and can push the retry below the edge with a large font, an import-issue row or a larger bottom inset; the tested 1280x720 cancel path is fixed). Minor UI-M1 (no polite live region), UI-M2 (the outcome does not name the retry), UI-M3 (first Back on the batch review pane is a visual no-op).
- [Persistence review](../../../validation/reviews/batch-import-auto-persistence-review.md): the prior Critical/Important findings were corrected; the final device recipe, revision and preference record is described in the validation record. The final independent result is recorded in the review file.
- [Pipeline review](../../../validation/reviews/batch-import-auto-pipeline-review.md): no Critical; Important I-1 (sideways direction assumes an LTR leading margin; RTL or larger-trailing-margin pages can be turned to the wrong sideways orientation with a confident status), I-2 (landscape vertical script is not rejected), I-3 (stale candidate record, closed by this update). Minor M-1 (compound fallback skips the whole-image plus stored-classical rung), M-2 (the crop is an axis-aligned bounding box, not a skewed-quad mask), M-3 (classical analysis on the main dispatcher), M-4 (dead single-band guard), M-5 (new gate/crop test-coverage gaps).

## Known defects and limitations

1. **Sideways direction is LTR-assumed.** The larger blank margin is treated as the line-start margin. An RTL page, or an LTR page whose trailing margin is larger, can receive the opposite sideways turn with a confident status. The tested device pages are left-heavy Latin pages; no RTL or right-heavy device fixture was run.
2. **Landscape vertical script is not rejected.** The column-like guard runs only when both the upright and sideways candidates are null; a landscape page with vertical columns can be rotated. The design note's broad rejection claim has been corrected.
3. **The review pane is not reflow-safe.** Large fonts, a rejected-import issue row or a larger navigation-bar inset can push the primary action below the edge. The default 1280x720 cancel path is fixed and device-tested.
4. **180° pages are never guessed.** They stay unrotated; the 180 device page's OCR text is garbled. The orientation stage still reports Done because row projection cannot verify uprightness.
5. **A landscape page rotated 90° is not auto-rotated.** The conservative landscape check leaves it portrait, as documented.
6. **The device symmetric fixture is EXIF-normalized to portrait.** The sideways symmetric ambiguity is covered only by `TextLineOrientationTest`, not by that device page.
7. **Selected-folder OCR is unavailable.** The durable recognizer is default-library bound; the pages are saved without a recognition claim.
8. **Neural geometry provenance is not persisted.** A saved automatic perspective does not record whether the corners came from the classical or DocQuad proposal. No model was installed or exercised.
9. **Camera is not verified.** The guest reports camera access off; the gallery Photo Picker path worked.
10. **OCR remains asynchronous.** The main album had 5 succeeded and 3 pending at capture; the two-page album had 2/2. The durable queue continues; the 180 and symmetric pages did not yield usable text.
11. **The compound fallback skips one rung.** A provider refusal followed by a geometry refusal can save the whole image without the stored classical appearance.
12. **The page-interior crop is axis-aligned.** A strongly skewed page can retain some table surround; an ambiguous/no-rotation result is expected.
13. **Classical analysis runs on the main dispatcher.** The device pass completed in 12.354 s without an ANR, but this remains a responsiveness risk.
14. **No UI or Android instrumentation test covers the batch review/cancel layout.** The evidence is a device screenshot and database record.
15. **A failed page is published with its untouched original recipe.** There is no batch-wide Undo beyond the per-page recipe history.
16. **The first uncached eight-page pass was not separately instrumented.** The 12.354 s figure is the warm post-cancel retry; the two-page last-used batch took about 3 s at the database poll resolution.

## Neural reconciliation plan

The illumination stage already persists any `AppearanceRecipe`, including `provider_appearance_v1`, with the previous classical appearance as fallback. The separate neural appearance branch can register and store its provider-backed recipe through the existing recipe contract; the batch processor does not name that provider, treats every non-classical appearance family as fallback-eligible, and only swaps to the classical fallback after a provider/version refusal. The geometry probe is provider-neutral: the existing DocQuad detector is used when available, and a future provider adapter can replace the probe without changing the batch, persistence or UI contracts. A future accepted provider should also preserve provider identity in execution provenance; the current perspective recipe does not.

## Next actionable steps

1. Decide and, if accepted, correct the sideways-direction evidence: add RTL and larger-trailing-margin fixtures; add corroborating line-start evidence or return an explicit ambiguity/warning instead of a confident `Done` status. This is pipeline I-1.
2. Decide the landscape vertical-script policy: add a landscape vertical-column fixture and reject or warn before the sideways turn. This is pipeline I-2.
3. Make the batch review pane reflow-safe (scrollable content or a pinned primary action) and verify large-font, rejected-import and larger-inset states. This is UI-I1.
4. Add the named host fixtures for irregular spacing, the near-threshold aspect, RTL, landscape vertical script, skewed quads and the sub-24-pixel crop fallback; add a Compose or screenshot regression for the cancel layout.
5. Address the compound fallback rung, the axis-aligned crop and the main-dispatcher classical work in a hardening pass.
6. Continue the OCR queue to completion on the existing guest and record the final statuses; do not claim the pending pages as recognized.
7. Decide the selected-folder OCR gap and the selected unconfirmed-save recovery for the next slice.
8. Acquire and qualify `osd.traineddata` only under a separately recorded asset/provenance update.
9. Obtain native DocQuad inference evidence only when a model is installed under its existing provider gates.
10. The coordinator should refresh the canonical main documentation index and the final APK/test provenance before integration.

## Exact asset need

`osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, with publisher provenance, notice, exact length/SHA-256, private-pack inventory pin and bundled-OCR verification update. No asset was acquired.

## Local evidence

The device evidence is retained locally in `.local-evidence/batch-device-2026-12-07/` and is not published: the final cancel/retry screenshots, the eight-page and two-page album screenshots, the editor Grayscale/reversal screenshots, the recipe/revision/OCR text extracts, the memory samples and the build-growth reports. The device directory does not contain an independent APK fingerprint; the APK hash and commits are recorded above.
