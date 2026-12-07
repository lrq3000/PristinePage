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
