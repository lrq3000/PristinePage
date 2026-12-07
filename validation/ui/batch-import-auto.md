# Batch import with automatic processing - host and device verification

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `8d07ea67` (orientation fix `5553fdd2`, retry-layout fix `8d07ea67`); this record and the handoff are a follow-up documentation commit with no production code change. The final debug APK is 255,205,191 bytes, SHA-256 `318DC17CC3A995A385B9BC4F0783DD99A7196999375C954761816B6ADEC1EAF5`, version `0.12.0-debug` (code 30). It was installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28).

This record covers the final host suites and one controlled synthetic LDPlayer journey. It is not real-photo, camera, native neural, selected-folder, accessibility or release acceptance.

## Scope actually exercised

The design is in [the batch design note](../../docs/superpowers/specs/2026-12-07-batch-import-auto-design.md). The slice adds:

- an explicit batch-mode review action in the existing capture/import destination;
- a strict last-used automatic stage record, with stage-level method memory and no page points;
- a bounded sample grid, page-interior crop and conservative text-line orientation detector;
- a batch processor over the existing draft checkpoint and render-verifier;
- per-page orientation, frame, color/light and OCR stage progress;
- one guarded draft publish, with the required step-1 and step-2 review transitions;
- a provider-neutral neural geometry probe backed by the existing detector when it is installed;
- recovery to acquisition after cancel or a definite publish refusal, and a visible save-check path after an uncertain one;
- a cancellation outcome that keeps the retry action visible on the default 1280x720 layout.

## Commands and results

Run from the worktree root on the final code tip `8d07ea67`:

| Command | Result |
| --- | --- |
| `.\gradlew.bat :core:test` | 346 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:testDebugUnitTest` | 397 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:lintDebug` | success, 0 errors, 30 warnings (31 reports including one informational) |
| `.\gradlew.bat :app:compileDebugAndroidTestKotlin` | success |

The first incremental image compilation after adding the provider overload failed in the Kotlin backup transaction (`kotlin-backups...`), with no compiler diagnostic. One quoted non-incremental run of `:image-android:compileDebugKotlin "-Pkotlin.incremental=false"` succeeded and ordinary incremental runs then passed. This is the documented temporary compilation-transaction symptom, not a code or test result; no global configuration was changed.

The build-growth check ran before and after the final test suite over `app/build`, `core/build`, `data/build`, `image-android/build` and the local batch evidence directory, with the 1 GiB unpinned-APK budget and the 8 GiB free-space floor. Both checks passed; the suite added about 0.68 MB of reports and test results, with no directory leak. The 255 MB debug APK is below the APK budget. Reports are retained in `.local-evidence/storage/`.

## Focused proof

- `TextLineOrientationTest`: 8 cases. An upright text grid stays at zero turns; a portrait grid rotated 90° clockwise is detected as a 3-quarter counterclockwise correction; the opposite rotation is detected as one clockwise turn; a 180° grid is left unrotated; symmetric margins and margins just above the old ratio are ambiguous; blank and portrait vertical-column pages are not rotated; the sampler bounds upscaling and refuses tiny sources.
- `BatchPreviewAnalyzerTest`: 3 cases. A synthetic rotated page is analyzed through the real `SampleGrid` and `TextLineOrientation` on a borrowed preview; the fake renderer asserts the PREVIEW request, no geometry/photometric stage and raster closure. A dark-table page with a bright sheet proves the page-interior crop; the same case fails without the crop (expected 3 turns, observed 0) and passes with it. A normalized neural probe is carried detached.
- `BatchAutoProcessorTest`: 11 cases. Happy path returns the saved page IDs for OCR enrollment; geometry failure falls back to whole image while keeping output turns; provider refusal keeps the detected perspective and uses the classical fallback; source failure and a thrown checkpoint failure do not stop later pages; conflict and resource limit are not silently retried; unavailable and available-but-no-proposal neural geometry are reported distinctly; whole-image choice and OCR note preservation are covered.
- `AutomaticRecipeCodecTest`: 5 cases. Strict canonical round trip, classical stages, provider appearance with a stored classical fallback, method-only updates, unknown version/field/duplicate rejection, malformed UTF-8 and the 16 KiB bound.
- `EditorAutomaticChoiceTest`: 2 cases. A confirmed look emits only photometric stages; whole-image reset emits the geometry method; a plain draft edit emits nothing.

## Final LDPlayer journey

The guest was created for this task and exclusively claimed; index 8 remains a stopped neural-worker guest and was not touched. The eight synthetic fixtures are bright Arial text pages on a dark table, generated in the local evidence directory and pushed to `/sdcard/DCIM/BatchJourneyText/`. The source JPEGs stayed unchanged.

1. The app data was cleared and the eight fixtures were imported from the system Photo Picker using its **Albums** tab and the `BatchJourneyText` folder, avoiding the newer UI screenshots in the Photos tab.
2. Review pages reported `Imported: 8`; the eight-page thumbnail strip was shown. Batch mode was enabled and `Process pages (8)` was started.
3. The first attempt was cancelled by one Back press about one second after start. The review pane showed: "Batch processing was canceled. Completed page edits and originals are kept in the draft." The draft remained `ACQUIRING` with all eight pages; no album was published. `Process pages (8)` was visible at `[60,633][230,663]` after the layout fix.
4. The retry completed in 12.354 seconds from the tap to the committed draft and published album `pristinepage_2026-12-07_08-34-30`, document revision 17, `Saved pages: 8`.
5. The published recipes are `0/3/0/1/0/0/0/0` output quarter turns for the fixtures in order: upright 000, clockwise 090, upside-down 180, counterclockwise 270, symmetric, landscape rotated, landscape upright and blank. All eight are `perspective_v1` with `paper_gain_v1`; the source pixel hashes match the earlier correct album and the pulled source SHA-256 values match the local fixtures. The landscape rotated page stays unrotated by the conservative landscape check.
6. The symmetric fixture's stored JPEG is normalized to portrait by its EXIF orientation, so the device page does not exercise the sideways symmetric ambiguity; `TextLineOrientationTest` covers that case. The 180° page is never auto-rotated.
7. OCR is enrolled through the existing durable queue. At the final capture the eight-page album had 5 `SUCCEEDED` and 3 `PENDING`; the two-page album had 2 `SUCCEEDED`. The 090 and 270 pages read the correct upright `ZERO` text, the 180 page's text is garbled because it was not rotated, and the symmetric page returned empty text.
8. The 090 page was edited to Grayscale and applied: the page moved to revision 3 with `appearance=none_v1`, `binary=grayscale_v1`, turns 3 retained; the preference recorded the binary choice. A fresh two-page batch then produced `pristinepage_2026-12-07_08-38-33` with two pages, both `appearance=none_v1` and `binary=grayscale_v1`; the 090 page again auto-rotated with 3 turns. This proves last-used reuse in a new batch.
9. The main album's 090 page was then changed to No enhancement and applied: revision 4, `appearance=none_v1`, `binary=null`, turns 3 retained, and the preference cleared. The page history contains revision 1 (initial none, 0 turns), revision 2 (batch paper gain, 3 turns), revision 3 (Grayscale, 3 turns) and revision 4 (reversed none, 3 turns). This proves recipe revision history and reversal.
10. The two-page album detail was reopened and showed `Saved pages: 2` with both page previews. The eight-page grid was also reopened; the album reports 8 saved pages and the OCR queue overlay.
11. The capture screen reports "Camera access is off. You can still import from the gallery or from files." The gallery Photo Picker entry worked; the camera permission was not granted, so the LDPlayer camera path is not verified.

Timing and memory: the eight-page post-cancel retry took 12.354 s from the start tap to the committed document (tap `1796628949516` ms, document `1796628961870` ms); the two-page last-used batch took about 3 s at the database poll resolution. The memory sampler recorded 122 total-PSS samples, minimum 140,934 KB and maximum 186,949 KB (about 182.6 MiB peak) over the retry and OCR window; no out-of-memory event occurred. The first, uncached eight-page pass was not separately instrumented with a start timestamp, so the 12.354 s figure is the warm post-cancel retry.

The device screenshots and database extracts are retained in the local evidence directory `.local-evidence/batch-device-2026-12-07/` (not published): `final2-canceled.png`, `final2-album.png`, `final2-main-album.png`, `final2-lastused-loaded.png`, `final2-grayscale.png`, `final2-reversed.png`, `recipes-final2.txt`, `recipes-lastused.txt`, `page2-history.txt`, `ocr-final-status.txt`, `ocr-final-text.txt`, `meminfo-correct.csv` and the growth reports. The APK hash, final commits and test counts are recorded in this file and the handoff; the device directory contains no independent build fingerprint.

## Independent final-tip reviews

- **UI:** no Critical. One Important residual: the review pane is a non-scrolling `Column`; the tested 1280x720 cancel path and retry are fixed, but an import-issue row, a larger bottom inset or a large font can still push the retry out of reach. The acceptance contract requires reflow at large font scales and insets. Minor: the cancellation outcome is not a live region; the outcome does not name the retry; first Back on the batch review pane is a visual no-op.
- **Pipeline:** no Critical. Important residuals: the sideways direction assumes a left-to-right leading margin, so a right-to-left or larger-trailing-margin page can be turned to the wrong sideways orientation with a confident status; a landscape page with vertical script is not rejected by the column guard, contrary to the design note's broad claim. The final-tip documentation was stale, which this update closes. Minor: the compound provider/geometry fallback skips the whole-image plus stored-classical rung; the page-interior crop is an axis-aligned bounding box, not a skewed-quad mask; classical analysis runs on the main dispatcher; the single-band guard is dead after the three-band gate; the new gates lack RTL, landscape vertical-script, irregular-spacing, near-threshold and skewed-quad fixtures.
- **Persistence:** pending the final independent result; the prior persistence findings were corrected and the final data evidence is the recipe/revision/preference record above.

The Important residuals are recorded as known limits in the handoff; they are outside the tested left-to-right, default-font, synthetic-page journey. The coordinator owns acceptance.

## Deliberately unrun

- No real camera permission grant, live camera capture, picker cancellation, duplicate callback or camera preview; the guest reports camera access off.
- No real photographs, curved pages, shadows, colored marks, faint handwriting, RTL or vertical-script pages, or skewed quads.
- No native DocQuad inference or model install; the neural probe compiles and is fake-tested, and no model was exercised.
- No Tesseract OSD: the bundled catalog has no `osd.traineddata`; no native OSD call was made.
- No selected-folder batch OCR or selected-folder save recovery run.
- No process death, Activity recreation, TalkBack, large-font, narrow layout, keyboard or navigation-bar inset run; the UI review's reflow residual is source-based.
- No 180° or landscape-rotated auto-correction; both remain documented limits.
- The OCR queue was still pending for three pages at the final capture; the durable queue continues after the record. The memory sample is a min/max window, not a leak or thermal study.

## Known limits on the shipped slice

- 180° pages are never guessed; they stay unrotated and their OCR text can be garbled.
- A sideways page whose rotated form is still portrait (a landscape page rotated 90°) is not auto-rotated by the conservative landscape check.
- A sideways page with symmetric leading/trailing margins is left unrotated; the device symmetric fixture is EXIF-normalized to portrait, so only the host test exercises the sideways symmetric case.
- The sideways 90/270 direction is inferred from the larger margin and assumes a left-to-right leading margin. RTL and larger-trailing-margin pages can receive the opposite sideways turn with a confident status; this needs corroborating evidence or an explicit warning in a later slice.
- Landscape vertical-script columns are not distinguished from a sideways horizontal page by the current column guard.
- The review pane is not reflow-safe for large fonts, import-issue rows or larger navigation-bar insets; the default 1280x720 cancel/retry path is fixed.
- A neural geometry proposal is saved as a normal perspective recipe; provider identity is not recorded in `GeometryRecipe.Perspective`.
- Selected-folder batch publishing saves pages but reports OCR unavailable because the current durable recognizer is bound to the default library.
- A failed page is published with its untouched original recipe; there is no batch-wide Undo beyond the per-page recipe history.
- The classical analysis runs on the main dispatcher; it completed the device pass without an ANR but remains a responsiveness risk.
- The page-interior crop is axis-aligned; a strongly skewed page can retain some table surround, with an ambiguous/no-rotation outcome expected.
- A compound provider-refusal-then-geometry-refusal can skip the whole-image plus stored-classical rung and save the whole image without appearance.
- The 180° page is reported as an orientation `Done` stage even though uprightness cannot be verified by row projection.

## Asset need

To evaluate Tesseract OSD without changing the qualified OCR engine contract, the catalog needs a verified `osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, its publisher provenance and notice, an exact length and SHA-256, an update to the private pack owner's pinned inventory, and an updated bundled-OCR verification receipt. No asset was acquired or added.
