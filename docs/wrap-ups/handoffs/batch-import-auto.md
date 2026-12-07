# Batch import with automatic processing - handoff

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Code verification candidate: `30a98ec4`; the validation, review records and this handoff are a follow-up documentation commit with no production code change.

## Scope and verdict

**Host-verified vertical slice, not device accepted.** The batch-mode entry, strict last-used stage memory, conservative auto-orientation, per-page processing with safe fallbacks, one guarded publish and the existing durable OCR enrollment are implemented. Focused JVM tests and compilation pass. No LDPlayer end-to-end journey was run for this candidate, and no camera, picker, native OSD, neural inference, real-page or accessibility acceptance is claimed.

Design: [batch design note](../../superpowers/specs/2026-12-07-batch-import-auto-design.md). Plan: [implementation plan](../../superpowers/plans/2026-12-07-batch-import-auto.md). Host record: [verification](../../../validation/ui/batch-import-auto.md).

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| B1 | Capture/import several pages -> review -> Batch mode -> Process pages | Every page is analyzed, checkpointed and published once; album opens; originals unchanged | Host processor and analyzer tests; compilation | Partial: publish path statically verified, no device |
| B2 | A page has no reliable boundary | Whole-image recipe is saved; later pages continue; original preserved | Geometry fallback test | Host pass |
| B3 | A provider-backed appearance is unavailable | Classical fallback keeps the detected frame; note says the safer result was used | Provider fallback test | Host pass |
| B4 | A page checkpoint throws or conflicts | That page fails; later pages continue; conflict is not retried | Thrown-checkpoint and conflict tests | Host pass |
| B5 | Cancel during processing | Job cancels; acquisition reopens or resume/wizard recovery is offered; completed checkpoints remain | Source review; no device | Unrun |
| B6 | Definite publish refusal | Error is visible; draft reopens if possible; no partial album | Source review | Unrun |
| B7 | Uncertain publish outcome | Review remains visible; Check save is offered; absent receipt also reopens | Source review | Unrun |
| B8 | Default-library OCR | Every published page is handed to the existing durable OCR queue after a confirmed publish | Source review; existing OCR tests | Partial |
| B9 | Selected-folder OCR | Pages are published; OCR is marked unavailable because the current durable recognizer is default-library bound | Source review | Known limitation |
| B10 | Rotated synthetic page | Text-line evidence restores a 90° clockwise page with a counterclockwise turn | `BatchPreviewAnalyzerTest`/`TextLineOrientationTest` | Host pass |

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
- Follow-up documentation commit: this handoff, validation record and three review records.

## Independent reviews

- [UI review](../../../validation/reviews/batch-import-auto-ui-review.md)
- [Persistence review](../../../validation/reviews/batch-import-auto-persistence-review.md)
- [Pipeline review](../../../validation/reviews/batch-import-auto-pipeline-review.md)

The reviews were source-only and advisory. The persistence review's Critical finding about the missing step-2 transition was corrected and rechecked. Pipeline findings about checkpoint isolation, stage truthfulness, provider fallback, neural availability and OCR status were corrected and rechecked. Remaining items are recorded below.

## Known defects and limitations

1. **Auto-orientation is conservative.** It never guesses 180°, and symmetric 90°/270° margins stay unrotated. A landscape page rotated 90° remains portrait and is not auto-rotated by the landscape check.
2. **No Tesseract OSD data.** The bundled catalog has no `osd.traineddata`; no native OSD path was called. The exact acquisition need is in the design note.
3. **Selected-folder OCR is unavailable.** The existing durable recognizer is bound to the default library; batch saves selected-folder pages without claiming recognition.
4. **Neural geometry provenance is not persisted.** A saved automatic perspective is a normal deterministic recipe; it does not record whether the corners came from the classical or DocQuad proposal.
5. **No native neural inference was exercised.** The probe compiles and its normalized output is unit-tested with a fake; model install, runtime, latency and quality remain device evidence.
6. **Per-page cost is two renders.** Analysis preview plus render-verified checkpoint. Batch timing and peak memory are unmeasured.
7. **A failed page is published with its untouched original recipe.** It is not held back in the draft and there is no batch-wide Undo. The original and prior recipe history remain.
8. **Selected-folder unconfirmed save keeps the existing frozen-review limitation.** There is no in-session check action for that path.
9. **No device journey.** Camera/picker, cancellation, process death, large fonts/TalkBack and real-page quality are unrun.

## Neural reconciliation plan

The illumination stage already persists any `AppearanceRecipe`, including `provider_appearance_v1`, with the previous classical appearance as fallback. The separate neural appearance branch can register/store its provider-backed recipe through the existing recipe contract; the batch processor does not name that provider, treats every non-classical appearance family as fallback-eligible, and only swaps to the classical fallback after a provider/version refusal. The geometry probe is similarly provider-neutral: the existing DocQuad detector is used when available, and a future provider adapter can replace the probe without changing the batch, persistence or UI contracts. A future accepted provider should also preserve provider identity in execution provenance; the current perspective recipe does not.

## Next actionable steps

1. Run one exact LDPlayer journey on the next packaged candidate: capture/import three synthetic pages (one rotated), batch mode, verify per-page stages, cancel once, retry, save, reopen album, confirm originals unchanged and OCR pending/ready behavior.
2. Add a data-level host witness for the 0 -> 1 -> 2 review transition and default/selected batch publish, or cover it in that device journey.
3. Decide whether the selected-folder OCR gap and the selected unconfirmed-save recovery are in scope for the next slice.
4. Decide whether to acquire and qualify `osd.traineddata` under a separately recorded asset/provenance update.
5. Obtain native DocQuad inference evidence only when a model is installed under its existing provider gates.

## Exact asset need

`osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, with publisher provenance, notice, exact length/SHA-256, private-pack inventory pin and bundled-OCR verification update. No asset was acquired.
