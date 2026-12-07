# Batch import and automatic processing — design note

Date: 2026-12-07. Branch: `feat/batch-import-auto`, based on `main` `dfeb7b5bda749a438ffaf842d83522a629deeed7`. This note records the design and the bounded first vertical slice. It does not replace the accepted `docs/specs/IMPLEMENTATION_PLAN.md`.

## Intent

A user can take many photographs or import several pictures, activate batch mode, and have PristinePage make a best-effort automatic pass over every page before opening the saved album. The pass reuses the last manual automatic choices for each stage, never reuses page-specific points, preserves every original, and keeps a failed page or stage from blocking the rest of the batch.

Success for this slice: from the existing capture/import destination, a multi-page draft can be switched to batch mode, processed through orientation, geometry, illumination/color and OCR enrollment, saved as one album, and opened in the existing album view. Every page reports its current step. A page that cannot be processed is published with its untouched original recipe, and the rest continue; the whole draft is published once, never a partial album.

## Common journeys and finish level

Primary journey: Home capture destination → camera or gallery/files import of several pages → review → batch mode → automatic processing with per-page step messages → saved album grid. The album's existing pending-OCR indicator reports the durable recognition work that starts after save.

Failure journeys: one page has no usable page boundary; one page's chosen appearance provider is unavailable; one page's recipe conflicts with a concurrent edit; source preview cannot be decoded; user cancels during processing; final save fails. In every case the original stays owned by the draft or saved album, completed pages keep their last saved recipe, and the failure is reported per page rather than as a batch-wide loss.

Finish level for this delivery is level 3 for the batch journey (main path plus the named failure paths, verified by focused JVM tests and compilation), followed by independent UI, persistence and pipeline reviews. A real LDPlayer run of this exact candidate is a separate device-evidence step; this slice does not claim it until it is performed.

## Approaches considered

### A. Process the album after committing the draft

Import and save normally, then run a batch job over the saved album.

Advantages: the album already exists, per-page writes are independent, and a page failure cannot prevent album creation. Disadvantages: the user briefly sees unprocessed pages, every page receives a second revision after the commit, batch progress and album navigation interleave awkwardly, and a partially processed album is the first thing the user sees. The existing draft checkpoint and publish path already provides atomic album creation, so this approach duplicates transaction logic for no user benefit.

### B. Process the private draft before one publish (chosen)

Finish acquisition into the existing private Atelier draft, run orientation, detection and recipe checkpoints per page, then publish every page through the existing guarded draft publication.

Advantages: originals remain private draft sources until the single publish; recipe checkpoints already render-verify each page and reject unsafe recipes; a page failure leaves the draft intact; the album appears only after the pass; the existing wizard/editor can still reopen and change every page. Disadvantages: the pass must be integrated with the capture ViewModel and must not fight the wizard's own navigation or save path.

### C. A new WorkManager batch queue over imported pages

Advantages: survives process death and can run in the background. Disadvantages: duplicates the existing OCR queue and draft/import lifecycle, introduces a second source of truth for page processing, and is far larger than the requested slice. Existing WorkManager use remains limited to durable OCR work.

Decision: B.

## Architecture

### Entry and mode

The capture destination keeps its current shutter and gallery/files import. The review pane gains an explicit **Batch mode** toggle and an **Process automatically** primary action. The mode is session state on the draft; it does not change camera, picker, draft or save contracts. With batch mode off, the existing three-step wizard and **Finish importing** remain unchanged.

### Pipeline

One `BatchAutoProcessor` iterates the draft pages in order. It is a plain Kotlin orchestrator with injected ports so its failure matrix is testable on the host JVM:

- `SourceAnalyzer`: renders a no-geometry/no-photometric PREVIEW of the page through the existing `RenderCoordinator`, then computes orientation evidence and a classical page-boundary proposal from that borrowed raster. It returns no raster to the processor.
- `RecipeCheckpoint`: calls the existing draft checkpoint for one page, which render-verifies the recipe at PREVIEW size and appends a revision only on success.
- `OcrEnrollment`: after the draft is published, hands the saved page IDs to the existing durable OCR signal. It does not run recognition inline.

For each page the processor reports four stages: `ORIENTATION`, `GEOMETRY`, `ILLUMINATION`, `OCR`. The first three run before publish; `OCR` becomes `QUEUED` after the single publish. A page result is one of completed-clean, completed-degraded, failed-source, failed-conflict or failed-processing. The processor never throws for a page-level failure and never skips a later page because an earlier page failed.

### Geometry and fallback

The classical proposal is the existing `AtelierEdgeDetector.detectRgb` on a bounded sample grid derived from the preview raster. The detector returns normalized corners or no proposal. A proposal becomes `GeometryRecipe.Perspective` with the page's existing `SourceBinding` and `TargetRule.EdgeExtents`; no proposal becomes `GeometryRecipe.None`. Page-specific corners are never read from another page or from the last-used record.

The last-used geometry choice is an enum: `CLASSICAL_EDGES`, `NEURAL_DOC_QUAD`, or `WHOLE_IMAGE`. `NEURAL_DOC_QUAD` asks the existing DocQuad detector through a provider-neutral probe when the runtime and model are available; its pixel proposal is normalized exactly once before the ordinary perspective recipe is built. If the detector is absent, resource-refused, failed or returns no usable frame, the processor uses the classical proposal and reports `NEURAL_UNAVAILABLE` or the no-boundary note; it never substitutes a classical result under a neural label. The saved recipe is a normal deterministic perspective and does not retain provider identity, which is recorded as a limit. A later detector plugs into the same probe without changing the batch, persistence or UI contracts.

Recipe checkpoint fallback order:

1. Chosen geometry plus chosen appearance/finishing.
2. When the first failure is specifically a provider/version refusal and the appearance is provider-backed, the same geometry plus the stored classical fallback appearance. A missing provider is not evidence that the detected frame is wrong.
3. Whole-image geometry plus the chosen appearance/finishing, when a geometric recipe was rejected as `INVALID_MAP`, `PROCESSING_FAILED` or another eligible attempted failure.
4. Whole-image geometry plus the stored classical fallback appearance, when the selected appearance is provider-backed and still rejects as unavailable or failed.
5. Whole-image geometry plus no appearance, denoise, detail or binary.

The first saved attempt wins. Resource, storage, cancellation and integrity failures do not silently degrade; the page is marked failed and the batch continues. A `REVISION_CONFLICT` is reported as a conflict and is never retried with a guessed revision. Any appearance family outside the always-available classical set is treated as fallback-eligible, so a later provider-backed family needs no change here.

### Orientation

The orientation stage has three evaluated inputs:

- **EXIF**: the existing T04 decode contract applies EXIF orientation exactly once and records the normalized source binding. Batch processing therefore treats the decoded raster as the EXIF-corrected baseline and never applies an EXIF rotation a second time. EXIF is evidence that the baseline is already upright, not an extra user turn.
- **Tesseract OSD**: the bundled `ocr-app-standard-r28c` catalog contains 124 language packs and no `osd.traineddata`. The standard OCR engine therefore cannot run OSD without a separately approved asset and catalog update. The design keeps an `OSD_IF_AVAILABLE` choice and reports `OSD_DATA_UNAVAILABLE`; this slice does not call an unverified native OSD path.
- **Compact text-line heuristic**: a pure core detector builds a bounded luma grid, finds candidate horizontal text lines for the axis-aligned and sideways cases, and requires repeated line-shaped bands before accepting a sideways result. It never applies a quarter-turn. Text-line geometry cannot prove whether the aligned line-start edge is the left leading edge of LTR text or the right leading edge of RTL text; the same evidence fits both a correct correction and its 180-degree-wrong opposite. A plausible sideways page is therefore left unrotated and marked unresolved. A horizontal page uses the left/right line-start spread: a left-aligned page is necessary but not sufficient; a right-aligned page is marked `UPSIDE_DOWN`/unresolved because it may be a 180-degree rotation or ordinary RTL/right-aligned text; fully justified or centered text has no decisive side and is ambiguous. A left-aligned result also requires strong bottom-heavy vertical baseline evidence. A top-heavy page is the mirror 180-rotated right-aligned/RTL case and is `UPSIDE_DOWN`; weak evidence is `AMBIGUOUS`; both stay unresolved. The 180 fixture is caught by the combined alignment and baseline evidence, not by a vertical baseline guess alone. It deliberately does not flip a page by 180°: a wrong flip is worse than leaving the page for the user.

This is a best-effort detector, not an OSD replacement. Its limits are recorded in the handoff: 180° and all sideways pages remain unrotated until script/OSD evidence exists; portrait vertical-script columns are rejected. Landscape vertical columns are rejected by a 0.60-page-height coverage check with at most 40% interior columns, so ordinary page margins are covered but dense rotated text can also be classified as a column layout (still unresolved, never turned). The tested left-aligned 180 case is covered; a right-aligned horizontal page is conservatively unresolved and a 180-rotated right-aligned page could look left-aligned. Fully justified/centered text and normal right-leading RTL remain Important residuals.

### Illumination and color

The last-used appearance record stores a complete `AppearanceRecipe` plus optional denoise, detail and binary finishing. Provider-backed appearance (`provider_appearance_v1` and `local_max_gain_v1`) is persisted exactly like a classical one. When a provider-backed appearance is remembered, the previous classical appearance is retained as its fallback. This is the neural reconciliation point: the separate neural branch can register/store a provider-backed recipe through the existing recipe contract; the batch code does not import or name that provider and does not need to change.

### OCR

Recognition continues to run in the existing durable saved-page OCR path. Batch processing enrolls only the saved pages whose orientation resolved, then marks OCR `QUEUED`; a saved page whose orientation is unresolved is marked `REFUSED` and excluded from the immediate hint. It receives a durable canceled OCR generation with `ORIENTATION_UNRESOLVED`, no attempt, no lease, no result and no source pin, so a later startup scan treats it as terminal work rather than an ordinary input. The album's existing pending overlay and the editor's OCR processing panel remain the truth for actual completion. A deliberate rerun or a recipe edit can create a fresh generation after the user reviews the page. This avoids a second recognizer, duplicate writes and a false claim that WorkManager ran immediately, and it prevents garbled OCR from being enrolled as success.

### Persistence

`AutomaticRecipe` is a small typed record with a schema version, orientation choice, geometry choice and appearance choice. It is encoded as strict UTF-8 JSON with canonical keys, no duplicate fields, no unknown fields and a bounded size, sharing the existing strict JSON helpers used by `recipe-json-v1`. Unknown versions or malformed stored values resolve to the documented defaults; they never crash capture. The app adapter uses the existing process-owned `SharedPreferences` pattern and stores no photo, title, source or picker data.

Manual automatic choices update the record:

- a confirmed page save remembers its appearance and finishing stages;
- a confirmed auto-found frame remembers `CLASSICAL_EDGES`;
- an accepted neural frame remembers `NEURAL_DOC_QUAD`;
- a whole-image reset remembers `WHOLE_IMAGE`.

Manual corner points, curve handles and Bézier nodes are never stored in this record. Batch processing loads the record once at the start of the pass so one pass is internally consistent.

## Reversibility and originals

Automatic processing writes draft recipe revisions only. Source bytes are never opened for write. The draft publish path preserves the original and the recipe history as it does for wizard edits. Reopening a page in the editor still supports recipe Undo/Redo, whole-image reset, view comparisons and Apply/Discard. A canceled batch reopens acquisition for the same draft, keeping any completed checkpoints, and never leaves a half-published album. A per-page failure does not hold back the other pages; the single publication includes the failed page with its untouched original recipe.

## UI contract

- Review pane: **Batch mode** chip, short English explanation, primary **Process N pages** action when on, and the existing **Finish importing** when off. A secondary action turns batch mode off and returns to the wizard path. The whole pane scrolls so the primary action remains reachable at large fonts, with an import-issue row or a larger bottom inset; the cancellation outcome is shown and the retry is reachable after scrolling. The pane has no scroll affordance yet, the outcome is not a polite live region and does not name the retry, and the first Back in batch mode is a visual no-op.
- Processing pane: overall progress, one row per page with page number, current stage label, status text and a stable fallback note. Status is not color-only. A **Cancel batch** action is available while processing and before publish.
- After publish, the existing album navigation opens the saved album. OCR pending is shown by the existing album overlay.
- All strings are idiomatic English in `strings.xml`; no French mockup copy is shipped.

## Tests and review boundaries

Host tests: strict automatic-recipe codec and merge behavior; orientation detector on upright, sideways, 180°-ambiguous, blank and vertical-text fixtures; batch processor happy path, geometry fallback, appearance/provider fallback, source failure, conflict and cancellation; editor callback records only method, not points.

Boundary reviews: one independent UI review of the capture/progress contract and accessibility; one persistence review of codec, defaults and preference ownership; one pipeline review of stage order, fallback classification and original/recipe ownership. Reviews are advisory findings; any accepted correction is a separate verified commit.

## Known limits of this slice

- No `osd.traineddata` is bundled; OSD remains an explicit, unavailable option.
- 180° and every sideways case are not auto-flipped. A plausible sideways page is left unrotated and marked unresolved; the 180 page is caught only when the line-start alignment and vertical baseline are consistent with a 180 rotation and is then marked `UPSIDE_DOWN`/unresolved. The mirror 180-rotated right-aligned/RTL case is `AMBIGUOUS`/unresolved. An upside-down page is no longer reported as Done and its garbled OCR is not enrolled; the device run has one upright OCR success and seven refused pages. The C1 mirror fix is host-probed; its device re-run is pending.
- **The refusal is not atomic with the save (independent Critical C2).** The canceled OCR job is written after the save through a fire-and-forget signal, and there is no durable page-level orientation marker. A process death, refusal-write failure, missing OCR configuration, or concurrent ordinary enrollment can leave no canceled job; a later startup backfill can then enroll the page as an ordinary input. A durable page marker or atomic save-plus-refusal is required. Explicit rerun, batch-edit and editor saves can also create a fresh OCR generation without an orientation proof (Important I1/I2); `refuse` does not overwrite an active producer (I3).
- **Upright fully justified/centered pages lose OCR (Important I4).** This is a deliberate conservative trade-off, but it is a significant coverage regression and needs a product decision; centered horizontal pages have no fixture (I6), and no store-level test executes the canceled-job queue/backfill/status/album-deletion invariants (I5).
- Fully justified or centered text is refused because both band ends align and the leading side is unknown. A horizontal justified page is ambiguous; a sideways justified page is unresolved. The earlier fully justified 090/270 fixtures would not rotate.
- Automatic 090/270 correction is disabled for every page until OSD/script evidence exists. The normal right-leading RTL case and the LTR 090/270 case are geometrically indistinguishable without script evidence. Landscape vertical columns are rejected at 0.60 page-height coverage with at most 40% interior columns; a dense rotated text page can also be classified as a column layout and remains unresolved rather than turned.
- The app's page/memory allowance accepted eight pages and rejected ten/eleven. The truthfulness device batch used one eight-page set containing all four new cases; the prior two-page split remains historical evidence.
- `NEURAL_DOC_QUAD` uses the existing DocQuad detector when it is installed and runnable; no model was installed or exercised in this slice. A saved automatic perspective does not record whether the corners came from the classical or neural proposal.
- OCR enrollment is asynchronous; batch progress ends at `QUEUED`, and the album/editor shows actual recognition state. The selected-folder path saves the pages but marks OCR unavailable because that durable recognizer is currently bound to the default library.
- A failed page is still published with its whole-image/original recipe so the user does not lose it; the failure is visible in the batch pass, not as a second destructive action.
- A controlled synthetic LDPlayer truthfulness batch was executed on the final candidate; its results and remaining limits are in [the host and device record](../../../validation/ui/batch-import-auto.md) and the handoff. Real-photo, camera, native neural, selected-folder and accessibility acceptance remain outside this slice.
- The review pane still scrolls, so the primary action is reachable at large fonts, with rejected-import issue rows or larger navigation-bar insets. The cancel state hides the primary until scrolled and there is no scroll affordance; the frozen-review and resume-choice panes remain non-scrolling. The processing list also requires scrolling to see later page rows.
- The operator approved exactly one OSD asset on 7 December 2026: `osd.traineddata` from pinned `tessdata_fast` 4.1.0, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, 10,562,727 bytes, Apache-2.0. No other asset, dependency or language pack is authorised. The asset is not acquired or integrated in this slice; its SHA-256 is not yet measured. The OSD work starts only after this truthfulness batch is reported and must record the approval in `docs/specs/OPERATIONAL_PLAN.md` before acquisition.

## Exact asset need

The operator approved exactly one asset on 7 December 2026: `osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, exact length 10,562,727 bytes, Apache-2.0. No other asset, dependency or language pack is authorised. The work starts only after this truthfulness batch is reported, must record the approval and exact scope in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, and must keep bytes out of Git; only the pin, notice and verification receipt are committed. The asset SHA-256 is not yet measured because no asset was acquired or added by this slice.
