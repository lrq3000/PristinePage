# Batch import with automatic processing - UI boundary review

Date: 2026-12-07. Read-only independent review of the batch branch. Initial reviewed tip: `4b1792b9`. Rechecked correction tip: `04c041cc`. The final `0fdb7b66` corrections were source-reviewed by the implementing agent after the reviewer's last pass; they were not independently re-run. Advisory report; no device, Compose execution or accessibility run was performed.

## Initial findings and dispositions

| ID | Finding | Disposition |
| --- | --- | --- |
| C1 | Cancel after the draft was frozen left an EDITING draft with no editor; camera and picker controls were inert and the wizard could not finish again. | Corrected. Cancel now refreshes and reopens acquisition; if that fails it opens the wizard; if both fail it offers Resume. The final correction also covers a failure before the save branch. |
| I1 | A default publish failure was silent, the review pane was closed, and the batch action remained enabled. | Corrected. Definite failures write an error, reopen acquisition and keep the review visible. Uncertain failures force the review pane, hide the batch action, and show Check save. The final correction handles a failure in the pre-save freeze through the same recovery. |
| I2 | A double cancel-recovery failure returned to an inert editing draft. | Corrected. Both failure paths set `resumeChoice`, which is shown before the review and viewfinder branches. |
| I3 | OCR marking overwrote the fallback note. | Corrected. `withOcr` preserves the earlier note. |
| I4 | OCR PENDING already read "Queued" before enrollment. | Corrected. PENDING reads Waiting; only QUEUED reads Queued. |
| I5 | Cancel copy claimed the draft was unchanged after checkpoints. | Corrected. It now says completed page edits and originals are kept. |
| I6 | The mode description promised OCR for every page, contradicting the selected-folder path. | Corrected. It now says text recognition is queued where available and the pipeline attempts the other stages. |
| I7 | The progress screen did not consume Back, and cancel disappeared too early. | Corrected. Back is consumed; cancel remains during the pre-publish freeze and is hidden only while the publish is saving. |
| I8 | Illumination was marked degraded by a geometry-only fallback. | Corrected. A separate appearance-fallback flag drives the illumination status. |
| I9/I10 | Neural/appearance fallback notes overclaimed the actual result. | Corrected in the strings; the neural note no longer claims a classical frame was always used. |
| I11 | Overall progress had no completed count. | Corrected with a page-complete count that excludes the still-pending OCR stage. |
| I12 | The selected-folder unconfirmed save has no in-session check. | Retained as an existing selected-save limitation, not introduced by batch. |

## Final recheck and residual

The reviewer's final pass on `04c041cc` found two remaining Important items:

1. A failure in the pre-save freeze, outside the save catch, could still leave a step-2 editing draft with no editor.
2. The forced-open review pane made **Take another photo or import** set `review=false` without leaving the pane, so only toggling batch mode off reached the camera.

Both were corrected in `0fdb7b66` (with a later `30a98ec4` note-only distinction for an available neural detector that returned no proposal): `failBatch` reopens acquisition or offers Resume for a post-finish failure, and the add-more action disables batch mode before returning to the camera. The screen also disables add-more while a save check is pending or the draft is editing. A follow-up read-only recheck of `0fdb7b66` confirmed both residuals resolved with no new Critical or Important UI finding. These corrections compile; they were not exercised on a device.

## Checked and handled

- One clear batch action in the normal review state; 48dp chip, secondary action and cancel.
- Status is text plus colour, not colour-only.
- Success still reaches the existing album navigation through `acceptSave`/`publishBatchSelected`.
- Batch state survives recomposition in the ViewModel; the review pane is forced open while batch mode or save-check requires it.
- No user-facing text claims neural or OCR completion that did not occur; OCR remains asynchronous and the album overlay is the completion truth.

## Limits

No Compose UI test, TalkBack/large-font run, camera/picker journey, process death, Activity recreation or LDPlayer execution. The review is source-only and limited to the commit it names.

## Final-tip recheck (8d07ea67)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `8d07ea67` (orientation fix `5553fdd2`). Read the final diff, this prior review, the design note, the host/device record, the handoff and the final device evidence. No file was modified and no build, test, install or device command was run.

- **Critical: none.**
- **Important UI-I1 remains:** the review pane is a fixed non-scrolling `Column` with the primary action as its last child. The tested 1280x720 cancel path is fixed: the outcome is shown, the long mode description is suppressed, and `Process pages (8)` is visible at `[60,633][230,663]`. A rejected-import issue row, a larger bottom navigation-bar inset or a large font can still push the primary below the edge, and the Atelier contract requires reflow at large font scales and insets. The exact tested state passes; the structural reflow residual remains.
- **Minor:** UI-M1, the cancellation outcome and progress are plain `Text` with no polite live region; UI-M2, the outcome does not name the retry; UI-M3, the first Back on the batch review pane is a visual no-op because the branch includes `state.batchMode`.
- **Prior findings:** the earlier Critical/Important corrections (`cancelBatch` recovery, `failBatch` recovery, forced review pane, add-more fix) remain present; the final five-line description suppression does not reopen them.
- **Evidence notes:** the final screenshots are 1280x720. The two-page album was recaptured loaded as `final2-lastused-loaded.png`; the earlier `final2-lastused.png` was a loading state. `final2-album.png` shows the eight-page count with a partially visible grid; the recipes and database record prove eight pages. The `final2-grayscale.png` and `final2-reversed.png` screenshots both show Page 2; the method claims rest on the recipe and revision records.
- **Limits:** source plus screenshots; no live Compose test, TalkBack, large-font, narrow, keyboard or inset run. The APK hash matches the commit message; no rebuild was performed under this review.

The tested default cancel/retry path passes. The reflow residual is recorded in the handoff for a later slice.

## Bounded-polish recheck (eacf38b6)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `eacf38b6` (scroll fix), the diff `8d07ea67..eacf38b6`, the prior review and the device evidence. No file was modified and no build/test/device command was run.

- **Prior Important UI-I1: resolved for reachability.** The review pane now applies `verticalScroll(rememberScrollState())` to the whole `Column`; `safeDrawingPadding()` is outside the scroll, so larger insets reduce the viewport and extend the scroll range instead of hiding the last child. At 1.5 font the initial state clips the primary, one upward swipe reveals `Process pages (8)` fully at `[60,636][331,684]`, and the cancel state is reachable through the same container. The accepted "scrollable content" remedy is implemented.
- **Important R-1 (record):** the tracked handoff/validation/design/build fingerprint still named `8d07ea67`/`318D…`; the bounded-polish documentation commit refreshes them to `eacf38b6`/`B6F7603C…`.
- **New Minor UI-M4:** the pane has no scroll affordance or scrollbar; in the 1.5-font cancel state the primary is entirely below the fold until scrolled. This is discoverability, not unreachability. The prior Minor M1 (no polite live region), M2 (the outcome does not name the retry) and M3 (first Back is a no-op) remain. UI-M5 note: the frozen-review and resume-choice panes remain non-scrolling.
- **Device evidence:** `polish-review-large.png` (clipped primary), `polish-review-large-scrolled.png` (fully visible after one swipe), `polish-cancel-large.png` (cancel outcome at 1.5 font), `polish-rejected-large.png` (page/memory allowance rejection), `polish-album-large.png` and `polish-newcases.png`. The rejected-import screenshot is the acquisition error, not the review-pane issue row; a review-pane issue row, nonzero bottom inset, 2.0 font, TalkBack and a scrolled cancel capture remain unrun. The retained lint report predates the final tip; the final host suite reports 0 errors/30 warnings.

No Critical or Important UI reachability defect remains. The remaining UI items are discoverability and announcement Minor items.

## Truthfulness/refusal recheck (75cefb96)

Date: 2026-12-07. Implementer recheck of tip `75cefb96` against the device evidence in `.local-evidence/batch-refusal-2026-12-07/`; an independent reviewer was requested on the same tip. No new production UI file was changed by this recheck.

- **Critical: none.**
- **Important UI-I1 remains resolved:** the review pane is still scrollable and the primary is reachable at the tested font; the new status work did not change the review layout. `20-batch-review.png` shows Batch mode on and `Process pages (8)`.
- **Truthful statuses:** the processing row now renders `Orientation: Needs review`, `Text recognition: Refused`, and the orientation note. `26-progress-scrolled.png` shows Page 3 (the 180 fixture) with this exact state; the DB confirms the same terminal state for the other six refused fixtures. The labels are text plus colour, not colour-only.
- **Cancel/retry:** `27-canceled.png` shows the existing cancellation outcome and the retry action; the retry published a second eight-page album. The prior cancellation recovery is unchanged.
- **Reopen:** `29-library-two.png` shows both albums with `Saved pages: 8`; `30-retry-reopen.png` shows the reopened retry album.
- **Remaining Minor UI-M1:** the cancellation outcome is still not a polite live region and does not name the retry.
- **Remaining Minor UI-M4:** the review pane has no scroll affordance; the processing list also requires scrolling to see later page rows. The later pages are not all visible at once.
- **Remaining Minor UI-M3:** the first Back on the batch review pane remains a visual no-op because the pane is also forced by batch mode.
- **Remaining Minor UI-M5:** the frozen-review and resume-choice panes remain non-scrolling.
- **Limits:** implementer recheck from screenshots and DB, not a live Compose/TalkBack/large-font run. The new labels were not exercised at 2.0 font or a nonzero bottom inset. No user-facing layout was added; the note and status strings are app-owned English.

### Independent review result and C1 correction

The independent reviewer confirmed the device-visible truthfulness evidence: the 180 page shows Needs review/Refused, the upright page succeeds, and the seven other pages have no OCR result. It also found:

- **C1 (Critical), corrected at `37894a70`:** a 180-rotated right-aligned/RTL page could be accepted as upright. The fix is a core veto; the UI now receives `AMBIGUOUS`/unresolved for the real `page_180_right_aligned.jpg` probe, so it will show Needs review/Refused. The device re-run is pending.
- **I1 (Important):** the “needs review” OCR panel offers “Rerun with defaults” and “Rerun with saved settings” directly below the warning. A one-tap rerun can create ordinary OCR for the unresolved page without orientation confirmation. The UI should require an explicit orientation review before rerun, or the consequence must be stated.
- **I2 (Important):** a batch-edit or editor save can re-enroll the page after any recipe revision; the UI does not distinguish an orientation-correcting edit from an unrelated color/crop edit.
- **I4 (Important):** upright fully justified/centered pages now show Needs review/Refused and lose OCR. The copy is truthful, but the coverage loss is significant.
- **Minor:** the progress list still requires scrolling; the cancellation outcome is not a polite live region and does not name the retry; the first Back remains a no-op.
- **Limits:** the independent review was read-only and did not run Compose, TalkBack or the C1 device fixture. The rerun panel was not exercised.

## C2 durable marker recheck (4ca69694)

Date: 2026-12-07. Implementer recheck of the C2 device probe in `.local-evidence/c2-osd-2026-12-07/`; independent persistence review is pending on `4ca69694`.

- **Critical/Important UI reachability: none.** No review/progress layout changed. The batch progress now shows OCR `Waiting` before the publish and `Refused` only after the atomic save. `progress/p020.png` shows Page 2 `Orientation: Needs review`, `Text recognition: Waiting` while "Saving the album"; the marker is written in that save, and the ViewModel marks Refused after it returns.
- **Review-only status:** `RoomOcrSearch` returns `NEEDS_REVIEW` with `ORIENTATION_UNRESOLVED` and no configuration. The OCR details hide the ordinary rerun buttons and show the orientation-review message; the user is directed to the editor to rotate/crop the page. The explicit confirmation button was not added in this cycle; the re-evaluation path is the editor's geometry change, which clears the marker and allows a new generation.
- **Device matrix:** upright resolves and is the only OCR success; seven unresolved pages, including `page_180_right_aligned.jpg`, have markers and no OCR result. Album deletion reports `Unresolved work at review: 0`.
- **Remaining Minor:** the review-only status still has no explicit "I reviewed the orientation" confirmation action; the user must edit geometry. The cancel/scroll/announcement Minors from the truthfulness review are unchanged.
- **Limits:** no live Compose/TalkBack/large-font run; no device exercise of the explicit confirmation or a color-only edit (store tests cover both). The nine-page selection was rejected by the allowance, so the vertical fixture was omitted from the C2 probe.
