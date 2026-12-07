# Batch import with automatic processing - host and device verification

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `eacf38b6` (orientation gate `8fade886`, review-pane scroll `eacf38b6`); this record and the handoff are a follow-up documentation commit with no production code change. Final debug APK: 255,206,363 bytes, SHA-256 `B6F7603C421770E2FEAA259F4A2F1777432A165DB0A88A13C6671368A4FCB831`, version `0.12.0-debug` (code 30). It was installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28). The guest was stopped and released after this run; guest `agent-pristinepage-uvdoc-5864224bedf6` (index 8) was preserved stopped for the neural worker.

This record covers the final host suites and the bounded LDPlayer polish journey. It is not real-photo, camera, native neural, selected-folder, accessibility or release acceptance.

## Scope actually exercised

The accepted design is in [the batch design note](../../docs/superpowers/specs/2026-12-07-batch-import-auto-design.md). The bounded polish adds:

- a scrollable batch review pane so large fonts, import-issue rows and larger bottom insets cannot make the primary action unreachable;
- a line-start alignment gate for sideways orientation: the larger blank must be the aligned leading margin, otherwise the page stays unrotated;
- refusal of larger-trailing-margin and right-aligned/RTL-with-trailing-margin cases;
- early rejection of landscape vertical columns before a sideways proposal is accepted;
- a documented no-guess decision for 180 degrees using the existing text-line evidence.

The existing batch processor, guarded publish, durable OCR enrollment, last-used stage memory and recipe history are unchanged.

## Commands and results

Run from the worktree root on the final code tip `eacf38b6`:

| Command | Result |
| --- | --- |
| `.\gradlew.bat :core:test` | 350 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:testDebugUnitTest` | 397 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:lintDebug` | success, 0 errors, 30 warnings (31 reports including one informational) |
| `.\gradlew.bat :app:compileDebugAndroidTestKotlin` | success |

The app unit-test compile hit the documented Kotlin backup-transaction failure once; one quoted non-incremental `:app:compileDebugUnitTestKotlin "-Pkotlin.incremental=false"` succeeded, then the ordinary test and full suite passed. No global configuration was changed.

The build-growth check ran before and after the final suite over `app/build`, `core/build`, `data/build`, `image-android/build` and the local batch evidence directory, with the 1 GiB unpinned-APK budget and the 8 GiB free-space floor. Both checks passed; the suite added about 0.67 MB of reports and test results, with no directory leak. The 255 MB debug APK is below the APK budget.

## Focused proof

- `TextLineOrientationTest`: 12 cases. The original upright, clockwise, counterclockwise, 180, symmetric, near-threshold, blank/vertical-column and sampler cases still pass. New cases prove: a larger trailing margin stays unrotated; right-aligned/RTL text with a larger trailing margin stays unrotated; landscape vertical columns return `VERTICAL_TEXT`; an upside-down page with asymmetric top/bottom margins still stays at zero turns. The new cases failed before the production change (1, 3 and `AMBIGUOUS`) and pass after.
- `BatchPreviewAnalyzerTest`: 3 cases. The dark-table page regression now has a ragged line end so the line-start gate can identify the left margin; the crop still produces 3 turns. The synthetic clockwise page and neural detached probe cases pass.
- `BatchAutoProcessorTest`: 11 cases; `AutomaticRecipeCodecTest`: 5 cases; `EditorAutomaticChoiceTest`: 2 cases. These existing persistence and fallback covers are unchanged and pass.

## Final LDPlayer journey

The final APK was installed on guest 1. The app data was cleared; the system font was set to 1.5; the eleven new fixtures were present in the `BatchJourneyText` folder. The app's page/memory allowance rejected selections of ten and eleven pages with "The selection exceeds the page or memory allowance. Select fewer or smaller photos."; the accepted eight-page selection and the two-page follow-up therefore split the coverage. This large-font rejection is also the import-issue state for the review-pane reflow check.

1. **Eight-page main run at 1.5 font.** The review pane's primary `Process pages (8)` was clipped at the initial viewport. One upward swipe revealed it fully at `[60,636][331,684]`; this proves the scroll fix. The batch was started and cancelled with one Back press after about one second. The outcome "Batch processing was canceled. Completed page edits and originals are kept in the draft." was shown; the draft remained `ACQUIRING`; no album was published. The retry was below the fold but scrollable and was started.
2. **Publication.** The eight-page retry published `pristinepage_2026-12-07_09-15-40`, document revision 17, in **11.3 seconds** from the start tap to the committed document. The recipes are `0/3/0/1/0/0/0/0` output quarter turns for upright 000, clockwise 090, upside-down 180, counterclockwise 270, symmetric, landscape upright, landscape rotated and blank. All are `perspective_v1` with `paper_gain_v1`; source sizes match the fixture set. The landscape page remains unrotated by the conservative landscape check; the 180 page remains unrotated.
3. **OCR states.** At the final capture the eight-page album had five `SUCCEEDED` pages (0, 1, 2, 6, 7) and three `PENDING` pages (3, 4, 5). The 090 page read the upright `ZERO` text; the 180 page was garbled; the landscape and symmetric pages had recognizable text. The durable queue continues.
4. **Last-used and new cases.** The font was restored to 1.0. The 090 page was edited to Grayscale and applied: revision 3, `appearance=none_v1`, `binary=grayscale_v1`, turns 3 retained; the preference stored the binary. The two-page RTL-trailing and landscape-vertical batch published `pristinepage_2026-12-07_09-25-08`, document revision 5, in **5 seconds**. Both pages are `appearance=none_v1` plus `binary=grayscale_v1`; both have zero output turns, as intended (RTL/trailing refused, landscape vertical rejected). The two-page OCR finished 2/2. This proves last-used reuse and both new orientation cases on the device.
5. **Reopen and originals.** The two-page and eight-page album details were reopened; `Saved pages: 2` and `Saved pages: 8` are shown with the OCR overlays. Eleven fixture files were pulled back and their SHA-256 values match the pushed fixture set exactly (0 mismatches).
6. **Timing and memory.** The eight-page retry took 11.3 s; the two-page last-used batch took 5 s. The memory sampler recorded 123 total-PSS samples, minimum 61,347 KB and maximum 193,032 KB (about 188.5 MiB peak) across the retry, the new-case batch and the OCR start. No out-of-memory event occurred. The first uncached pass was not separately instrumented; the eight-page figure is the post-cancel retry.

The device evidence is retained locally in `.local-evidence/batch-device-2026-12-07/` (not published): the large-font review, the scrolled review, the cancelled large-font state, the large-font rejected selection, the large-font album, the two-page new-case album, the main-album reopen, the recipe and OCR extracts, the memory samples, the fixture hashes and the build fingerprint.

## Independent final-tip reviews

- **UI:** the prior Important UI-I1 is **resolved** by the scroll on the tested state: the primary is reachable after one swipe at 1.5 font, with the import-issue state and the safe-inset structure. Remaining Minor items: the cancellation outcome is not a polite live region; the outcome does not name the retry; the first Back on the batch review pane is a visual no-op; the cancel state hides the primary entirely until scrolled and there is no scroll affordance. The review's Important record/provenance finding was the stale tracked record; this document and the handoff now name the final tip and APK.
- **Pipeline:** no Critical. Important P-1: a right-leading RTL page whose larger margin is the leading margin still gets the wrong sideways turn; text-line evidence cannot prove the script. P-2: fully justified/centered text is now refused; the prior fully justified fixtures would no longer rotate, and the polish device evidence uses regenerated ragged fixtures. P-3: the 180 page is left unrotated but still reports orientation Done and its garbled OCR is marked succeeded. P-4: the 95% landscape gate rejects near-full vertical columns but not a normal-margin vertical page. R-1: the records were stale; this update closes it.
- **Persistence:** no Critical or Important. Minor evidence gaps: the polish main final revision-3 recipe and the grayscale preference XML were not retained; the two-page recipes and prior history prove the mechanism. The latent provider-fallback Minor remains.

The coordinator owns acceptance.

## Deliberately unrun

- No real camera permission, live capture, picker cancellation or duplicate callback; the guest reports camera access off.
- No real photographs, curved pages, shadows, faint handwriting, normal right-leading RTL text, skewed quads or vertical-script OCR quality.
- No native DocQuad inference; no model installed.
- No Tesseract OSD; the 180 and normal-RTL script evidence remain unavailable.
- No selected-folder batch OCR or selected-save recovery run.
- No TalkBack, 2.0 font, narrow portrait, keyboard, nonzero bottom-inset or process-death run; the UI review's reflow evidence is one 1.5-font device state.
- The OCR queue still had three pending pages on the main album and no pending on the two-page album at the final capture; the guest was then stopped and released with the app data and queue retained.

## Known limits on the shipped slice

- 180° pages are never guessed; they stay unrotated and their OCR can be garbled. Safe detection needs an orientation/script model; the exact asset need is below.
- A right-leading RTL page whose larger margin is the leading margin is geometrically indistinguishable from the LTR 270 case using text-line evidence alone. The detector refuses the tested trailing-margin/RTL-trailing cases but cannot prove the script; a script/OSD model or an OCR-language hint is required for that residual.
- Fully justified or centered text is now refused because the line-start alignment is ambiguous. The prior fully justified 090/270 fixtures would stay at zero turns; the polish device eight-page fixtures were regenerated with ragged line ends, so the polish 3/1 result does not prove the old justified path is preserved.
- The 180 page is left unrotated but is still reported as orientation Done, and its garbled OCR is enrolled as succeeded. The stage status does not distinguish horizontal-line detection from verified uprightness.
- Landscape vertical columns are rejected at 95% page-height coverage; a landscape vertical layout with much shorter columns could still be ambiguous.
- The app's page/memory allowance accepted eight pages for this selection and rejected ten/eleven. The new-case RTL and landscape-vertical pages were exercised as a separate two-page batch; the LTR-trailing case is host-only.
- The review pane is scrollable and the primary is reachable, but the cancel state hides the primary until scrolled and there is no scroll affordance; the cancellation outcome is not announced as a polite live region and does not name the retry. The frozen-review and resume-choice panes remain non-scrolling.
- A selected-folder unconfirmed save retains the existing frozen-review limitation.
- A neural geometry proposal is saved as a normal perspective recipe; provider identity is not recorded.
- A failed page is published with its untouched original recipe; no batch-wide Undo.
- The classical analysis runs on the main dispatcher; the compound provider/geometry fallback can skip the stored classical rung; the page-interior crop is axis-aligned; the single-band guard is unreachable after the three-band gate. These remain recorded from the prior pipeline review.

## Asset need

To make the 180° and normal-RTL/justified direction safe without guessing, the OCR catalog needs a verified `osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, exact length 10,562,727 bytes, with publisher provenance and notice, exact SHA-256, a private-pack inventory pin, a catalog update and an updated bundled-OCR verification receipt. The current 124-pack approval excludes OSD; a separate asset/provenance approval is required. No asset was acquired or added. A later OCR-language hint could alternatively provide script evidence, but that is a separate pipeline scope.
