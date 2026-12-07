# Batch import with automatic processing - persistence boundary review

Date: 2026-12-07. Read-only independent review of the batch branch. Initial reviewed tip: `4b1792b9`. Correction tip rechecked: `04c041cc`. This report is advisory; the coordinator owns dispositions and acceptance.

## Scope

Reviewed the strict automatic-recipe record and codec, the preference adapter, editor method memory, the batch draft freeze, the required review-step navigation, and the single publication path for default and selected libraries. Static inspection only; no build, device or test execution by the reviewer.

## Initial findings and dispositions

| ID | Finding | Disposition |
| --- | --- | --- |
| C1 | The draft was at step 0, but `publishAtelierDraft` requires step 2; the primary batch publish could never succeed. | Corrected. The batch now advances step 0 to 1 to 2 through `RoomAtelierDrafts.checkpoint` before freeze and publish, for both default and selected drafts. Rechecked against the step/generation refusals in `RoomDocumentRepository.publicationSnapshot`. |
| I1 | A definite default publish failure cleared `busy` before the outer handler, so the error was silent and the action stayed enabled. | Corrected. The save failure now writes an `OperationError`, marks check-save only for storage/integrity/processing uncertainty, and reopens acquisition for a definite refusal. |
| I2 | Failure strings promised the page stayed in the draft, while the single publication includes every page. | Corrected. The strings now say the untouched original was saved, matching the reviewed all-page publication. |
| I3 | The preference write sat on the save-success path and could turn a committed save into a reported failure. | Corrected. Encode/write failures are contained; the previous value stays and the save path is not affected. |
| M1 | Geometry memory does not follow the automatic seed or the neural curve choice. | Intentional. The seed is automatic, not a confirmed method; the neural curve is a different geometry family. Explicit Find edges, accepted neural frame and whole-image reset are remembered. |
| M2 | Cancel copy claimed the draft was unchanged after checkpoints. | Corrected. The copy now says completed edits and originals are kept; cancel reopens acquisition. |
| M3 | OCR wording did not match the selected-library binding. | Corrected for the default path; selected still reports unavailable. |
| M4 | Process pages remained enabled while a save was unconfirmed. | Corrected. The action is disabled while save-check is pending. |

## Final recheck

The final recheck found no remaining Critical or Important persistence finding. C1, I1, I2 and I3 were confirmed resolved on the correction tip. The only retained note is a UX asymmetry: a definite selected-folder publish failure does not perform the default branch's acquisition reopen, so the user recovers through the existing frozen review / resume path. That is not a data-loss or truthfulness defect, but it is recorded as a limitation.

## Limits

The review did not execute a publish, a Room transaction, a selected-folder save or process death. The step requirement and receipt replay were verified statically against the data layer.
