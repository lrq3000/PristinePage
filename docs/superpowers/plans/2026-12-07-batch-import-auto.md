# Batch import and automatic processing implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an explicit batch mode to the existing capture/import review, process every draft page through orientation, geometry, illumination and OCR enrollment with per-page fallback, publish one album, and reuse only stage-level last-used automatic choices.

**Architecture:** A pure core record and codec persist stage choices. A pure core orientation detector and bounded sample grid provide best-effort upright detection. An app-level `BatchAutoProcessor` orchestrates existing draft checkpoint and renderer ports, one page at a time, with an explicit fallback ladder. The capture ViewModel owns the job, progress and one guarded publish; the capture screen owns the batch toggle and progress rows.

**Tech Stack:** Kotlin, kotlinx.serialization, Compose, existing `RenderCoordinator`, existing Atelier draft checkpoint/publish, existing durable OCR signal.

**Spec:** `docs/superpowers/specs/2026-12-07-batch-import-auto-design.md`

## Global Constraints

- Branch `feat/batch-import-auto` only. No push, merge, version bump, dependency/model acquisition, signing or release claim.
- Preserve every original; automatic work writes draft recipes only.
- Page-specific points never enter the last-used record; only method and page-independent photometric stages.
- No new model or runtime dependency. Tesseract OSD stays unavailable without `osd.traineddata`.
- All user-facing strings are idiomatic English in `strings.xml`.
- Keep stage failures page-scoped; a failed page must not stop later pages.
- Do not label a classical output as neural, and do not retry a conflict with a guessed revision.

## Review Focus

- A page with no detectable boundary must still be saved as whole-image, not fail the batch.
- A provider-backed appearance that is missing at runtime must use the stored classical fallback, not silently show a different method under the provider label.
- A 180° page must not be flipped by a guess; leaving it unrotated is the safe outcome.
- A cancel or save failure must leave every original and the draft recoverable, with no partial album.
- A page conflict must be visible per page and must not overwrite a newer recipe.

---

### Task 1: Typed last-used automatic recipe and strict codec

**Files:**
- Create: `core/src/main/kotlin/app/pristinepage/core/recipe/AutomaticRecipe.kt`
- Create: `core/src/main/kotlin/app/pristinepage/core/recipe/AutomaticRecipeCodec.kt`
- Create: `core/src/main/kotlin/app/pristinepage/core/recipe/StrictRecipeJson.kt`
- Modify: `core/src/main/kotlin/app/pristinepage/core/recipe/RecipeCodec.kt`
- Test: `core/src/test/kotlin/app/pristinepage/core/AutomaticRecipeCodecTest.kt`

**Interfaces:**
- Produces: `AutomaticRecipe(schemaVersion: Int = 1, orientation: AutomaticOrientationChoice, geometry: AutomaticGeometryChoice, appearance: AutomaticAppearance)`.
- Produces: `AutomaticAppearance(selected: AppearanceRecipe, fallback: AppearanceRecipe?, denoise: DenoiseRecipe?, detail: DetailRecipe?, binary: BinaryRecipe?)`.
- Produces: `AutomaticRecipeCodec.encode(recipe): ByteArray` and `decode(bytes): AutomaticRecipe`.
- Produces: `AutomaticRecipe.withAppearance(recipe: Recipe)`, `withGeometry(choice)`, `withOrientation(choice)`.

- [ ] **Step 1: Write the failing codec tests**

Test default round trip, a `DocumentColorV1`/`PaperShadowV1` selection, a provider-backed selected appearance with a classical fallback, geometry/orientation enums, unknown schema/field/duplicate rejection and a size ceiling.

- [ ] **Step 2: Run the focused core test and observe the missing types**

Run: `.\gradlew.bat :core:test --tests app.pristinepage.core.AutomaticRecipeCodecTest`
Expected: compilation fails on the missing `AutomaticRecipe`/`AutomaticRecipeCodec` symbols.

- [ ] **Step 3: Implement the record, merge helpers and codec**

Default orientation `EXIF_THEN_TEXT_LINES`, geometry `CLASSICAL_EDGES`, selected appearance `PaperGainV1()`. Extract the existing canonical JSON and duplicate-field walk from `RecipeCodec` into `StrictRecipeJson` without changing its bytes or behavior. Bound the automatic record to 16384 bytes.

- [ ] **Step 4: Run the focused test**

Run: `.\gradlew.bat :core:test --tests app.pristinepage.core.AutomaticRecipeCodecTest`
Expected: PASS.

- [ ] **Step 5: Run the existing recipe codec regression**

Run: `.\gradlew.bat :core:test --tests app.pristinepage.core.ContractTest --tests app.pristinepage.core.RecipeCodecTest`
Expected: PASS with unchanged golden bytes.

- [ ] **Step 6: Commit**

Commit: `feat(core): add strict last-used automatic recipe record`.

### Task 2: Bounded sample grid and text-line orientation

**Files:**
- Create: `core/src/main/kotlin/app/pristinepage/core/orientation/TextLineOrientation.kt`
- Create: `core/src/main/kotlin/app/pristinepage/core/image/SampleGrid.kt`
- Test: `core/src/test/kotlin/app/pristinepage/core/TextLineOrientationTest.kt`

**Interfaces:**
- Produces: `SampleGrid.fromRgb(image: RgbImage, maxEdge: Int, checkpoint: () -> Unit): SampleGrid?` with `width`, `height`, `packedRgb(x,y): Int`.
- Produces: `TextLineOrientation.detect(grid: SampleGrid, checkpoint: () -> Unit): OrientationEvidence`.
- Produces: `OrientationEvidence(turns: Int, confident: Boolean, reason: OrientationReason, score: Double, marginRatio: Double)`.
- Produces: `OrientationReason { TEXT_LINES, SIDEWAYS_MARGIN, NO_TEXT, AMBIGUOUS, VERTICAL_TEXT, UPSIDE_DOWN_NOT_DETECTED }`.

- [ ] **Step 1: Write the failing orientation tests**

Fixtures: upright horizontal text lines with a top margin (turns 0), the same grid rotated 90° clockwise and with a clear top margin in the sideways frame (turns 3), a 180° grid (turns 0, no flip), a blank grid (`NO_TEXT`), and vertical columns (`VERTICAL_TEXT`, turns 0). Include a symmetric-margin sideways grid (`AMBIGUOUS`, turns 0).

- [ ] **Step 2: Run the focused test and observe RED**

Run: `.\gradlew.bat :core:test --tests app.pristinepage.core.TextLineOrientationTest`
Expected: compilation failure on the missing detector.

- [ ] **Step 3: Implement the sample grid and detector**

The detector computes row profiles for the axis-aligned and sideways candidates, accepts a candidate only when repeated line-shaped bands have width substantially greater than height, compares the two accepted candidates with a margin, and chooses 90° versus 270° from the larger leading blank margin. It never returns 180°.

- [ ] **Step 4: Run the focused test and then the core suite**

Run: `.\gradlew.bat :core:test --tests app.pristinepage.core.TextLineOrientationTest`
Expected: PASS. Then run `.\gradlew.bat :core:test` and expect PASS.

- [ ] **Step 5: Commit**

Commit: `feat(core): add bounded text-line orientation evidence`.

### Task 3: Application preference adapter and editor memory

**Files:**
- Create: `app/src/main/kotlin/app/pristinepage/batch/AutomaticRecipePreferences.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/PristinePageApplication.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/editor/EditorSession.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/editor/EditorViewModel.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/editor/NeuralFrameAction.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/capture/AtelierCaptureViewModel.kt`
- Test: `app/src/test/kotlin/app/pristinepage/EditorAutomaticChoiceTest.kt`

**Interfaces:**
- Produces: `AutomaticRecipePreferences.load(): AutomaticRecipe`, `rememberAppearance(saved: Recipe)`, `rememberGeometry(choice)`, `rememberOrientation(choice)`.
- Produces: `EditorSession` optional trailing `onAutomaticChoice: (AutomaticRecipe) -> Unit` callback; `useDetectedFrame(analysis, quad, method: AutomaticGeometryChoice = CLASSICAL_EDGES)`.
- Consumes: Task 1 record and codec.

- [ ] **Step 1: Write the failing editor callback test**

Construct a session with a fake load/save/renderer, load a page, call `chooseLook("document-color")`, and assert the callback received `DocumentColorV1` and no source/quad. Call `resetShape()` and assert `WHOLE_IMAGE`. Assert that a plain `edit` does not emit a callback.

- [ ] **Step 2: Run the focused test and observe RED**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests app.pristinepage.EditorAutomaticChoiceTest`
Expected: compilation failure on the missing callback parameter.

- [ ] **Step 3: Implement the callback and preference adapter**

Use a `SharedPreferences` file named `pristinepage.automatic.v1`, one strict-codec string key, and `apply()`. A malformed value returns the documented default. Wire the callback through both production `EditorSession` construction sites. In `EditorViewModel`, remember the saved appearance after a `Saved` result on both the default and selected save paths. In `NeuralFrameAction`, pass `NEURAL_DOC_QUAD`; the classical seed and Find edges keep the default.

- [ ] **Step 4: Run the focused test and app compilation**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests app.pristinepage.EditorAutomaticChoiceTest`
Expected: PASS. Then `.\gradlew.bat :app:compileDebugKotlin`.

- [ ] **Step 5: Commit**

Commit: `feat(app): remember last-used automatic stage choices`.

### Task 4: Batch processor and fallback ladder

**Files:**
- Create: `app/src/main/kotlin/app/pristinepage/batch/BatchAutoProcessor.kt`
- Test: `app/src/test/kotlin/app/pristinepage/batch/BatchAutoProcessorTest.kt`

**Interfaces:**
- Produces: `BatchStage { ORIENTATION, GEOMETRY, ILLUMINATION, OCR }`, `BatchStageStatus`, `BatchPageNote`, `BatchPageProgress`, `BatchRunState`, `BatchPageOutcome`, `BatchRunResult`.
- Produces: `SourceAnalysis(turns: Int, orientationConfident: Boolean, orientationNote: BatchPageNote?, classicalQuad: QuadPx?, neuralQuad: QuadPx?, neuralUnavailable: Boolean)`.
- Produces: `BatchAutoProcessor(pages, choices, analyzer, checkpoint, ocrEnrollment, report).process(): BatchRunResult`.

- [ ] **Step 1: Write the failing processor tests**

Happy path: all stages done, one checkpoint, OCR page IDs returned. Geometry fallback: first checkpoint `Rejected(INVALID_MAP)`, second saved with `GeometryRecipe.None`. Provider fallback: selected provider appearance rejected as `PROVIDER_UNAVAILABLE`, classical fallback saved, note `APPEARANCE_FALLBACK`. Source failure: analyzer returns null, page failed, next page processed. Conflict: no retry. Cancellation: coroutine cancellation propagates.

- [ ] **Step 2: Run the focused test and observe RED**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests app.pristinepage.batch.BatchAutoProcessorTest`
Expected: compilation failure on the missing processor.

- [ ] **Step 3: Implement the processor**

Use the fallback ladder from the design. `checkpoint` outcomes map to `Saved`, `Conflict` and `Rejected`. Do not fallback on `RESOURCE_LIMIT`, `STORAGE_FAILED`, `CANCELED` or integrity failures. The report callback is invoked before and after every stage; OCR is `QUEUED` after the processor returns the saved page IDs, not inside the processor.

- [ ] **Step 4: Run the focused test and the app suite**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests app.pristinepage.batch.BatchAutoProcessorTest`
Expected: PASS. Then `.\gradlew.bat :app:testDebugUnitTest`.

- [ ] **Step 5: Commit**

Commit: `feat(app): add batch stage orchestration and safe fallbacks`.

### Task 5: Draft batch review and single publish

**Files:**
- Modify: `app/src/main/kotlin/app/pristinepage/ApplicationServices.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/capture/SelectedAtelierDraftActions.kt`

**Interfaces:**
- Produces: `ApplicationServices.freezeDefaultAtelierBatchSave(issuedAt, draft): AtelierSave`.
- Produces: `ApplicationServices.freezeSelectedAtelierBatchSave(issuedAt, draft): AtelierSave`.
- Produces: `SelectedAtelierDraftActions.batchReview(issuedAt, draft): List<EditablePage>`.

- [ ] **Step 1: Implement the batch review loaders**

Refresh the exact draft, require no pending import and the same generation, load every page live, and build the existing `AtelierSave`. The caller advances the draft through steps 1 and 2 because the repository's publication snapshot requires step 2; this method itself has no selected editor page. Let the existing publish path perform its own final witness and render checks.

- [ ] **Step 2: Compile**

Run: `.\gradlew.bat :app:compileDebugKotlin`
Expected: PASS.

- [ ] **Step 3: Commit**

Commit: `feat(app): add guarded batch review and publish inputs`.

### Task 6: Capture batch mode, progress UI and one publish

**Files:**
- Modify: `app/src/main/kotlin/app/pristinepage/capture/AtelierCaptureViewModel.kt`
- Modify: `app/src/main/kotlin/app/pristinepage/capture/AtelierCaptureScreen.kt`
- Modify: `app/src/main/res/values/strings.xml`
- Test: `app/src/test/kotlin/app/pristinepage/BatchCaptureStateTest.kt`

**Interfaces:**
- Produces: `AtelierCaptureState.batchMode: Boolean`, `batch: BatchRunState?`.
- Produces: `AtelierCaptureViewModel.setBatchMode(enabled)`, `startBatch()`, `cancelBatch()`.

- [ ] **Step 1: Write the failing state test**

Test that batch mode cannot start with a pending import or empty page list, that cancel clears the run and keeps the draft, and that a successful run exposes saved page IDs. Use a fake processor port if the ViewModel allows injection; otherwise test the pure run-state reducer extracted in this task.

- [ ] **Step 2: Run RED**

Run: `.\gradlew.bat :app:testDebugUnitTest --tests app.pristinepage.BatchCaptureStateTest`
Expected: compilation failure on the missing state/actions.

- [ ] **Step 3: Implement the ViewModel flow and screen**

Finish acquisition, build the preview analyzer and checkpoint ports from the existing draft helpers, run `BatchAutoProcessor`, advance to the review step, publish once, send the existing committed OCR signal, and set `saved`. On page failures, publish the untouched original and report per-page notes. On cancel, clear the run and reopen acquisition (or offer Resume/wizard recovery). Add the review toggle, primary/secondary actions, progress rows and cancel action with 48dp targets and non-color status text.

- [ ] **Step 4: Compile and run the app tests**

Run: `.\gradlew.bat :app:testDebugUnitTest`
Expected: PASS. Then `.\gradlew.bat :app:lintDebug` and `.\gradlew.bat :app:compileDebugAndroidTestKotlin`.

- [ ] **Step 5: Commit**

Commit: `feat(app): add batch capture mode and per-page progress`.

### Task 7: Verification record, handoff and independent reviews

**Files:**
- Create: `validation/ui/batch-import-auto.md`
- Create: `docs/wrap-ups/handoffs/batch-import-auto.md`

- [ ] **Step 1: Run the focused and full host checks once on the final candidate**

Run `:core:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:compileDebugAndroidTestKotlin`. Record exact commands, counts and candidate commit.
- [ ] **Step 2: Dispatch independent UI, persistence and pipeline reviews**

Review prompts name the exact files and ask for Critical/Important/Minor findings with evidence. Do not ask for broad redesign.
- [ ] **Step 3: Address still-valid findings in separate commits, rerun affected checks**
- [ ] **Step 4: Write the handoff with the journey/failure matrix, known defects, untested paths and the unrun LDPlayer boundary**
- [ ] **Step 5: Commit the verification record and handoff**

Commit: `docs(batch): record batch import verification and limits`.
