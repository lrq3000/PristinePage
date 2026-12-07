# Batch import with automatic processing - host verification

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Verified source commit: `30a98ec4`. This record covers host compilation and JVM tests only. It is not device, camera, picker, native OCR, native neural-inference or accessibility acceptance.

## Scope actually exercised

The design is in [the batch design note](../../docs/superpowers/specs/2026-12-07-batch-import-auto-design.md). The slice adds:

- an explicit batch-mode review action in the existing capture/import destination;
- a strict last-used automatic stage record, with stage-level method memory and no page points;
- a bounded sample grid and conservative text-line orientation detector;
- a batch processor over the existing draft checkpoint and render-verifier;
- per-page orientation, frame, color/light and OCR stage progress;
- one guarded draft publish, with the required step-1 and step-2 review transitions;
- a provider-neutral neural geometry probe backed by the existing detector when it is installed;
- recovery to acquisition after cancel or a definite publish refusal, and a visible save-check path after an uncertain one.

## Commands and results

Run from the worktree root on the exact source commit:

| Command | Result |
| --- | --- |
| `.\gradlew.bat :core:test` | 346 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:testDebugUnitTest` | 396 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:lintDebug` | success, 0 errors, 30 warnings |
| `.\gradlew.bat :app:compileDebugAndroidTestKotlin` | success |

The first incremental image compilation after adding the provider overload failed in the Kotlin backup transaction (`kotlin-backups...`), with no compiler diagnostic. One quoted non-incremental run of `:image-android:compileDebugKotlin "-Pkotlin.incremental=false"` succeeded and the ordinary incremental run then passed. This is the documented temporary compilation-transaction symptom, not a code or test result; no global configuration was changed.

## Focused proof

- `TextLineOrientationTest`: 8 cases. An upright text grid stays at zero turns; a portrait grid rotated 90° clockwise is detected as a 3-quarter counterclockwise correction; the opposite rotation is detected as one clockwise turn; a 180° grid is left unrotated; symmetric margins and margins just above the old ratio are ambiguous; blank and vertical-column pages are not rotated; the sampler bounds upscaling and refuses tiny sources.
- `BatchPreviewAnalyzerTest`: 2 cases. A synthetic rotated page is analyzed through the real `SampleGrid` and `TextLineOrientation` on a borrowed preview, and the fake renderer asserts the analysis request is a PREVIEW with no geometry and no photometric stage and that the borrowed raster is closed after analysis. A normalized neural probe is carried detached.
- `BatchAutoProcessorTest`: 11 cases. Happy path returns the saved page IDs for OCR enrollment; geometry failure falls back to whole image while keeping output turns; provider refusal keeps the detected perspective and uses the classical fallback; source failure and a thrown checkpoint failure do not stop later pages; conflict and resource limit are not silently retried; unavailable and available-but-no-proposal neural geometry are reported distinctly; whole-image choice and OCR note preservation are covered.
- `AutomaticRecipeCodecTest`: 5 cases. Strict canonical round trip, classical stages, provider appearance with a stored classical fallback, method-only updates, unknown version/field/duplicate rejection, malformed UTF-8 and the 16 KiB bound.
- `EditorAutomaticChoiceTest`: 2 cases. A confirmed look emits only photometric stages; whole-image reset emits the geometry method; a plain draft edit emits nothing.

## Deliberately unrun

- No LDPlayer launch, install or end-to-end capture/import/publish journey. The source-level step-2 requirement was checked against `RoomAtelierDrafts` and `RoomDocumentRepository`, not executed on a device.
- No real camera permission grant/refusal, picker cancellation, duplicate callback, process death or Activity recreation during batch processing.
- No Tesseract OSD: the bundled catalog has no `osd.traineddata`; no native OSD call was made.
- No neural model was installed or run. The probe code compiles and its normalized result is unit-tested with a fake; actual DocQuad inference on a device is unverified.
- No real photographs, curved pages, shadows, colored marks, faint handwriting or visual-quality comparison.
- No TalkBack, large-font, keyboard, Switch Access or reduced-motion run.
- No performance, peak-memory, battery or thermal measurement. Each page currently performs an analysis preview and then a checkpoint render, so batch cost exceeds one render per page.
- No batch-wide Undo. The original and prior recipe history remain available; a batch is a normal recipe revision, not a new destructive operation.

## Asset need

To evaluate Tesseract OSD without changing the qualified OCR engine contract, the catalog needs a verified `osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, its publisher provenance and notice, an exact length and SHA-256, an update to the private pack owner's pinned inventory, and an updated bundled-OCR verification receipt. No asset was acquired or added.

## Known limits on the shipped slice

- 180° pages are never guessed; they stay unrotated.
- A sideways page whose rotated form is still portrait (a landscape page rotated 90°) is not auto-rotated by the conservative landscape check.
- Selected-folder batch publishing saves pages but reports OCR unavailable because the current durable recognizer is bound to the default library.
- A neural geometry proposal is saved as a normal perspective recipe; provider identity is not recorded in `GeometryRecipe.Perspective`. The result is deterministic and is not labeled neural after save.
- A failed page is published with its untouched original recipe; the note says so. The batch does not hold the album open for a page-level retry.
- A selected-folder unconfirmed save retains the existing frozen-review limitation: no in-session check action is offered.
