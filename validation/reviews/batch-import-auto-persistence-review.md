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

## Final-tip recheck (8d07ea67)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `8d07ea67` (orientation fix `5553fdd2`), the prior review, the design note, the host/device record, the handoff, the source and the final device evidence. No file was modified and no build, adb, sqlite, install or device command was run.

- **Critical: none.**
- **Important: none.** The strict automatic-recipe record and codec are bounded, canonical and strict; the process-owned preference adapter contains encode/write failures; the batch freeze and step 0→1→2 path feed the single publication; the revision history is appended; the orientation and UI fixes do not touch persistence. The eight-page album (`documentRevision 17`, turns `0/3/0/1/0/0/0/0`) and the two-page last-used album are consistent with that path.
- **Minor M1:** the provider-refusal → perspective-failure ladder can skip the whole-image plus stored-classical step and fall through to no appearance. The path is latent because provider appearance is currently rejected at the data layer; the page, original and revision history remain intact. It is recorded in the handoff.
- **Notes:** the batch freeze does not itself check step 2, but the repository's `publicationSnapshot` refuses an incomplete step, so the failure is a late refusal rather than a partial album; the transient editor wrapper carries the full recipe although the preference consumer copies only the automatic stages; the raw preference XML was not in the worktree at review time (the recorded transitions are consistent with the adapter and the page history); OCR enrollment is proven for all eight pages but four recognitions were pending at capture; the selected-folder path and process-death recovery remain unrun; the preference uses asynchronous `apply`, which is acceptable for a convenience memory.
- **Final host record:** the final-tip record reports core 346/0, app 397/0, lint 0 errors/30 warnings and AndroidTest source compilation; the earlier 396 count was pre-orientation-test.
- **Limits:** no independent live Room transaction or process-death run; the supplied guest dumps and screenshots are the device evidence; the raw preference file is an evidence limit.

The default-library batch import and publish journey is persistence-sound for the reviewed scope. The Minor latent fallback and the explicit limits are recorded in the handoff; the coordinator owns acceptance.

## Bounded-polish recheck (eacf38b6)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `eacf38b6` (orientation gate `8fade886`, review-pane scroll `eacf38b6`), the diff `8d07ea67..eacf38b6` (no persistence-layer file), the prior review and the device evidence. No file was modified and no build/test/device command was run.

- **Critical/Important: none in the persistence layer.** The strict automatic-recipe record and codec, process-owned preference adapter, step 0→1→2 transition, append-only revisions and single witnessed publication remain sound. The new UI/orientation code changes only transient presentation and the computed quarter-turn evidence written into the existing recipe.
- **Minor M-1:** the named `recipes-polish-main.txt` is a pre-edit snapshot (090 at revision 2, paper gain); the final polish 090 revision 3 (none + grayscale) and the polish album's document revision are not in a retained DB extract. The revision mechanism is proven by the earlier page history; this is an evidence-record gap.
- **Minor M-2:** the grayscale preference XML was not retained; only the post-reversal XML (none/binary null) is present. The two-page recipes prove the preference was none+grayscale at 09:25 because the fresh default is paper gain.
- **Minor M-3:** the prior compound provider/geometry fallback can still skip the whole-image plus stored-classical rung; latent because provider appearance is refused at the data layer. Page, original and history remain intact.
- **Notes:** the appearance memory is written on look selection before Apply (selection-as-confirmation should be documented); the batch freeze itself does not check step 2 (the repository refuses it); the preference uses asynchronous `apply`; the tracked final-tip records/fingerprint were stale (closed by the bounded-polish documentation commit); selected-folder, process death, TalkBack and native neural paths remain unrun; three main OCR pages were pending at capture.
- **Device evidence:** the two-page album both pages `appearance=none_v1` + `binary=grayscale_v1` and zero turns; the main eight-page album published once and the OCR enrollment rows are complete. The exact polish final main-page revision and preference XML are the remaining evidence-record gaps.

The persistence boundary is sound for the default-library batch path. The Minor evidence gaps and the latent fallback are recorded in the handoff; the coordinator owns acceptance.

## Truthfulness/refusal recheck (75cefb96)

Date: 2026-12-07. Implementer recheck of tip `75cefb96` (core `892ccd8f`) against the device DB and evidence in `.local-evidence/batch-refusal-2026-12-07/`; an independent reviewer was requested on the same tip. No production persistence file was changed by this recheck beyond the reviewed `RoomOcrQueue` and `RoomAlbumDeletion` changes.

- **Critical/Important: none in the tested path.** The strict recipe record, step 0→1→2 transition, append-only revisions and single witnessed publication are unchanged. Both albums are revision 17 with eight pages.
- **Canceled OCR generation:** the first album has the upright page `SUCCEEDED` (one `OcrResult`) and seven `CANCELED` jobs with `ORIENTATION_UNRESOLVED`, attempt 0, no lease and no `resultJobId`. The retry album has the same pattern with upright at ordinal 1. The canceled jobs have no source pin and no result. The durable backfill did not turn them into ordinary OCR inputs within the run.
- **Album deletion:** `RoomAlbumDeletion` now treats a canceled `ORIENTATION_UNRESOLVED` job as an explicit settled refusal rather than unknown producer work. This path was source-reviewed only and was not exercised by an album deletion. If the inventory/catalog persistence changes later for OSD, this must be rechecked.
- **Schema:** no database migration or schema change. The canceled job uses the existing `Job`/`OcrPageWork` tables and the existing `OcrError` enum value; existing rows are unaffected.
- **Remaining Important P-1:** the refusal is durable only when an OCR configuration is available at save time. `SavedOcrScheduling` writes the canceled generation through a qualified session; with no configuration it returns incomplete and no terminal row is written, so a later startup with a new configuration could enroll the unresolved page.
- **Remaining Important P-2:** the album-deletion settlement and the no-source-pin canceled job are not device-tested. The DB proves the job shape, but not deletion behavior.
- **Minor:** both albums kept the default paper gain, so no `pristinepage.automatic.v1` preference XML was written and non-default last-used reuse was not re-exercised; the memory sampler is not a persistence measurement; the progress record is captured but the later page rows require scrolling.
- **Limits:** implementer recheck; independent review pending. No process-death, selected-folder, album-deletion or missing-configuration run was performed.

### Independent review result

The independent reviewer examined the queue, backfill, status, job/pin and album-deletion invariants against the device DB.

- **No-source-pin invariant: supported for the committed case.** The canceled job is `CANCELED`, attempt 0, no lease, no `resultJobId`, no `JOB` source reference; `RoomOcrAttempts.hasConsistentStoredState` accepts it, `readStatus` reads it without a pin, backfill returns no target, and album deletion treats it as settled. The DB has 14 canceled jobs, no canceled `JOB` pin, no canceled `resultJobId`, and all `Source.refCount` values consistent. `AlbumDeletionQueries` emits `OCR_PRODUCER` only when `resultJobId` is present, which the refusal does not set. Album deletion itself was not executed.
- **C2 (Critical), open:** the refusal is not atomic with the save and there is no durable page-level marker. The save commits, then `acceptSave` sends a fire-and-forget refusal; if the process dies, the write fails, the configuration is missing, or a concurrent ordinary enrollment wins, no canceled job exists and a later startup backfill can enqueue the page. The UI has already shown `REFUSED`. A durable marker or atomic save-plus-refusal is required.
- **I1/I2/I3 (Important):** explicit rerun, batch-edit/editor save and a concurrent producer can create a fresh generation without an orientation proof. `RoomOcrQueue.refuse` deliberately does not overwrite PENDING/ADMITTED/RUNNING.
- **I5 (Important):** no executed store-level test for `RoomOcrQueue.refuse`, backfill suppression, `readStatus` without a pin, or album-deletion settlement. The device DB proves the job shape, not the lifecycle paths.
- **Minor:** canceled-state consistency is not validated by backfill; a prior OCR result can remain attached to a refused page; the preference XML is absent because the run kept the default paper gain.
- **Limits:** read-only; no album deletion, process death, missing-configuration or concurrent-enrollment run. The no-source-pin conclusion is code-read plus DB shape, not a full lifecycle test.

## C2 durable marker implementation (4ca69694)

Date: 2026-12-07. Implementer record of the C2 change and device probe; the independent persistence verdict was returned on the code tip, then the findings were corrected at `fc0ce5aa` and `b2bb6d9c`.

- **Schema:** private database v10 adds `PageOrientationReview(pageId PRIMARY KEY, reason, recipeRevision, recipeSha256, orientationSignature, createdAt)` with a cascading foreign key to `Page`. Migration 9→10 creates the table empty. The portable v8 catalog is unchanged. The migration is local and requires coordinator approval before merge.
- **Atomic publication:** `RoomDocumentRepository.publishAtelierDraft` accepts orientation-review records, remaps draft page IDs to saved page IDs (including append), uses the actual saved revision/hash, and writes the markers inside the publication transaction before the receipt/commit. The store test creates a failing marker trigger and proves the draft remains `EDITING` and no marker/partial publication remains.
- **Device probe:** schema migrated to v10, preserving two old albums; album `pristinepage_2026-12-07_14-00-29` revision 17, 9.246 s; upright no marker/one result; seven unresolved pages, including C1 `page_180_right_aligned.jpg`, each with a marker, canceled `ORIENTATION_UNRESOLVED` job and no result. Album deletion reported `Unresolved work at review: 0` and tombstoned the album; markers remain with tombstoned pages and cascade on physical page deletion (store test).
- **Limits:** the vertical fixture was omitted from the nine-page C2 probe; album tombstone leaves marker rows until page retirement.

## Independent C2 persistence verdict and corrections

Date: 2026-12-07. The independent persistence reviewer examined `4ca69694` and the device database read-only. It confirmed the atomic publication placement, the C1 fixture, the marker/canceled-job shape and the tombstone behavior, but found two Critical and five Important gaps. The corrections are at `fc0ce5aa` and `b2bb6d9c`. The reviewer did not execute the tests or a device command; the evidence below is the implementer's current-build run.

| Finding | Correction and evidence |
| --- | --- |
| **CR-1** The v9→v10 migrated table SQL is the legacy no-space form, but the Default retirement comparator accepted only a fixed list that omitted `PageOrientationReview`. | `fc0ce5aa` adds `PageOrientationReview` to the legacy allowlist and aligns the migration to the fresh spaced form. `migratedV10OrientationTableSpacingMatchesFreshAndLegacyRetirementComparators` migrates v9→v10 and compares both SQL forms. The preserved device DB still contains the legacy no-space SQL. |
| **CR-2** A crop/perspective editor save changed the geometry signature and released the stop without an orientation proof; explicit confirmation had no caller. | `fc0ce5aa` replaces the geometry `toString` with a versioned output-turn signature, compares the exact recipe hash first, and releases only on a turn change or explicit confirmation. Backfill never clears before a queue transaction exists. The editor Processing details now exposes **Confirm orientation and run text recognition**, resolving current verified defaults. The device screenshot `c2fix-details.png` shows the action and hidden ordinary rerun. |
| **IM-1** Pre-v10 canceled `ORIENTATION_UNRESOLVED` jobs have no marker and could be rerun. | `RoomOcrSearch.readStatus` and `RoomOcrQueue.enqueue` now treat a canceled orientation job as a review stop unless the old recipe's output turn differs or the user confirms. `canceledLegacyOrientationWithoutMarkerBlocksOrdinaryRerunUntilTurnOrConfirmation` passes on the device; the final APK shows the review state on the older album. |
| **IM-2** Append refusal used draft IDs against saved IDs, and the marker write was not count-proven. | Publication now maps every review record by witnessed ordinal, rejects unknown or duplicate requests, and requires the writer's inserted count to equal the request. `AtelierSavedPages` carries the draft→saved map; append notifications use saved IDs. `appendPublicationRemapsOrientationReviewToTheCreatedPageIds` and `publicationRejectsAnOrientationReviewForAPageOutsideTheWitnessSet` pass. |
| **IM-3** Portable backup/import and retirement drop the private marker. | `b2bb6d9c` keeps the portable v8 schema pinned and refuses a portable backup, populated move or Default original retirement while any marker exists (`OrientationReviewPendingException`). Library backup shows an explicit orientation-review notice. `portableExportRefusesWhileAPageOrientationReviewIsPending` passes. A portable v9/sidecar or import-time re-evaluation remains a coordinator decision before release; the refusal is the temporary containment, not a completed portable representation. |
| **IM-4** The stored signature was a Kotlin `toString`, so a format-only change could release an unchanged recipe. | The exact recipe hash is compared first; a legacy or unknown signature fails closed. `OrientationReviewTest` covers unchanged hash, legacy signature, appearance change, crop change and turn change. The preserved seven legacy markers still fail closed on the upgraded APK. |
| **IM-5** `PageStatus.configuration` was a throwing getter on a legitimate review-only value. | `configuration` is nullable and returns `configurationOrNull`; production call sites already use the nullable form. |

### Current C2 test and device record

- Host: data **1481/1481**, app **404/404**; core is unchanged at 356/356.
- Executed on LDPlayer API 28: `RoomOcrIndexIntegrationTest` **90/90** and `RoomAtelierDraftIntegrationTest` **11/11**, total **101/101**.
- App APK: 257,226,852 bytes, SHA-256 `51F1E4FFF994DEE12481134E46F6F3429C06550EE6BB7ADBDD3BF0536F51B173`.
- Data test APK: 8,088,403 bytes, SHA-256 `1C12FC93EDFC364441BC9FAEFA8184AC5B3C94C0717B7EE1CAE762DC3B3175AE`.
- The pulled installed APKs match those hashes. The preserved DB is v10 with the legacy no-space table SQL, seven legacy markers and seven canceled jobs.
- Durable evidence: `.local-evidence/c2-fix-2026-12-07/` (screenshots, store-test logs, DB extract, result summary; Git-ignored).

### Remaining limits

- The portable-copy refusal contains IM-3 but does not provide a portable representation; the coordinator must choose a v9/sidecar or import-time orientation re-evaluation before release.
- The confirmation action is proven by the store test and shown on the device, but was not pressed, so the retained evidence albums were not modified.
- The normal-margin vertical fixture remains for the OSD batch.
- The private v10 migration remains a coordinator approval gate before merge. No merge, push, version bump or release claim was made.
