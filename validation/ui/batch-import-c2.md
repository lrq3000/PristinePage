# Batch import C2 - durable orientation review

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final C2 code tips: `fc0ce5aa` (`fix(data): make orientation review survive edits and appends`) and `b2bb6d9c` (`fix(library): refuse portable copies of an unresolved orientation stop`), on top of the truthfulness fix `75cefb96` and the C1 veto `37894a70`. Final C2 APK: 257,226,852 bytes, SHA-256 `51F1E4FFF994DEE12481134E46F6F3429C06550EE6BB7ADBDD3BF0536F51B173`, version `0.12.0-debug` (code 30). Final data test APK: 8,088,403 bytes, SHA-256 `1C12FC93EDFC364441BC9FAEFA8184AC5B3C94C0717B7EE1CAE762DC3B3175AE`. The C2 schema migration is v10 (`PageOrientationReview`), recorded here for coordinator approval; no merge, push, version bump or release claim was made.

## What changed

The old refusal was a fire-and-forget OCR hint after the page save. C2 replaces it with a page-level `PageOrientationReview` row written in the same Room transaction as the publication. The row records the unresolved reason, the reviewed recipe revision/hash and a versioned orientation signature containing only the normalized output quarter turn. The exact recipe hash is compared first; a color, light, crop, perspective or curve edit cannot clear the marker, and a legacy or unknown signature fails closed.

- The publication transaction inserts the marker for each refused draft page; on append it remaps the draft page ID to the newly created page ID, uses the actual saved revision/hash, rejects unknown or duplicate requests, and requires the inserted count to equal the request.
- `RoomOcrBackfill` returns no target while the marker is not released. It does not clear a marker before a queue transaction exists, so a missing OCR configuration cannot destroy the stop.
- `RoomOcrQueue.enqueue` refuses with `ocr_orientation_review_required` unless the caller confirms orientation or the output turn changed. Explicit confirmation clears the marker and creates a fresh generation inside the same transaction.
- Pre-v10 `CANCELED/ORIENTATION_UNRESOLVED` jobs without a marker are treated as the same review stop; a turn change or explicit confirmation releases them.
- `RoomOcrSearch.readStatus` returns `NEEDS_REVIEW` with `ORIENTATION_UNRESOLVED` even when no OCR job exists. The review-only status has a nullable configuration; ordinary rerun is hidden, and the processing panel exposes **Confirm orientation and run text recognition**.
- The batch processor shows OCR `PENDING` before publish. `AtelierCaptureViewModel` marks `REFUSED` only after `saveDefaultAtelier` returns the atomic marker; append notifications use the saved page IDs.
- The marker cascades with the page on physical retirement; album deletion tombstones the album and reports no unresolved work while the marker rows remain with the tombstoned pages.
- The portable v8 catalog cannot carry the private marker. A portable backup, populated move or Default original retirement now refuses with an orientation-review notice while any marker exists; the portable schema is unchanged.

## Host and store tests

| Check | Result |
| --- | --- |
| `:core:test` | 356/356 |
| `:app:testDebugUnitTest` | 404/404 |
| `:data:testDebugUnitTest` | 1481/1481 |
| `:data:compileDebugAndroidTestKotlin` | success |
| Executed `RoomOcrIndexIntegrationTest` + `RoomAtelierDraftIntegrationTest` on LDPlayer API 28 | **101/101** |

The executed store-level tests include:
- `publicationWritesTheOrientationMarkerAtomicallyAndRollsItBackOnFailure`: a marker insert failure rolls the publication back; the draft remains `EDITING` and no marker is written.
- `appendPublicationRemapsOrientationReviewToTheCreatedPageIds`: append creates new page IDs and the marker follows the saved page, not the draft page.
- `publicationRejectsAnOrientationReviewForAPageOutsideTheWitnessSet`: an unknown review request rolls the publication back.
- `migratedV10OrientationTableSpacingMatchesFreshAndLegacyRetirementComparators`: a real v9→v10 migration and both SQL spacing forms match the retirement comparator.
- `orientationMarkerBlocksBackfillQueueAndStatusUntilOrientationChanges`: marker blocks queue/backfill/status; an appearance-only change does not release it; an output-turn change clears it and enqueues.
- `orientationConfirmationClearsTheMarkerAndCreatesAFreshGeneration`: explicit confirmation clears the marker and creates a fresh job.
- `canceledLegacyOrientationWithoutMarkerBlocksOrdinaryRerunUntilTurnOrConfirmation`: a pre-v10 canceled job without a marker reports `NEEDS_REVIEW` and refuses ordinary rerun until a turn change.
- `portableExportRefusesWhileAPageOrientationReviewIsPending`: a guarded portable capture refuses while a marker exists; an ordinary private capture still succeeds.
- `orientationMarkerCascadesWithPageDeletion`: deleting the page (within the deferred-FK transaction) removes the marker.
- `populatedV1ToV8Migrate...`: the v1-v9 migration loop now opens at v10, preserves the existing album, and starts with zero orientation markers.

## Device probe

The C2 APK was installed over the existing app on guest 1. The app migrated the private database from v9 to v10 (`PRAGMA user_version = 10`), preserved the two prior albums and showed zero markers on historical pages.

The 8-page probe used upright, 180-upside-down, blank, normal right-leading RTL, 270, justified, **180-right-aligned** and 090; the normal-margin vertical page was excluded because the app rejected a nine-page selection (page/memory allowance). It published `pristinepage_2026-12-07_14-00-29`, document revision 17, in **9.246 s** from the start tap to the committed document.

| Ordinal | Fixture | Turns | Marker | OCR |
| --- | --- | --- | --- | --- |
| 0 | upright | 0 | none | `SUCCEEDED`, 1 result |
| 1 | 180 upside-down | 0 | `orientation_unresolved` | `CANCELED/ORIENTATION_UNRESOLVED`, 0 results |
| 2 | blank | 0 | marker | canceled, 0 results |
| 3 | normal right-leading RTL | 0 | marker | canceled, 0 results |
| 4 | 270 | 0 | marker | canceled, 0 results |
| 5 | justified | 0 | marker | canceled, 0 results |
| 6 | **180-right-aligned** | 0 | marker | canceled, 0 results |
| 7 | 090 | 0 | marker | canceled, 0 results |

The progress screen while saving showed Page 1 `Orientation: Done`, `Text recognition: Waiting`, and Page 2 `Orientation: Needs review`, `Text recognition: Waiting`, with the orientation note. The rows become Refused only after the atomic save. The DB then has seven marker rows, seven canceled jobs with no `resultJobId`, and one OCR result for upright.

Album deletion showed **Unresolved work at review: 0** and tombstoned `14-00-29`; the marker rows remain attached to the eight tombstoned pages (the existing deletion model retains pages until retirement), and the store test proves the marker cascades when the page is physically deleted. The album is no longer active and its pages are not backfill-eligible.

The C1 180-right-aligned fixture is present on the device and is unresolved with a marker; the host probe on the real JPEG returns `AMBIGUOUS`, 0 turns, not confident.

### Post-review correction device check (final APK)

The final APK was installed over the preserved C2 data and verified by pulling the installed base APK: 257,226,852 bytes, SHA-256 `51F1E4FFF994DEE12481134E46F6F3429C06550EE6BB7ADBDD3BF0536F51B173`. The pulled data test APK matched `1C12FC93EDFC364441BC9FAEFA8184AC5B3C94C0717B7EE1CAE762DC3B3175AE`.

- The preserved database is still `PRAGMA user_version = 10`. Its `PageOrientationReview` SQL is the legacy no-space form ending `ON DELETE CASCADE)`, which is the CR-1 comparator case. The seven marker rows retain their legacy full-geometry signatures, so the new hash-first/turn-only proof fails closed on them.
- The seven marked pages still have `CANCELED/ORIENTATION_UNRESOLVED` jobs and no result. Album `14-00-29` remains tombstoned; the active older albums are unchanged.
- On an older-album page with a pre-v10 canceled orientation job and no marker, Processing details shows **Text recognition needs review**, 0 attempts, the orientation note, and the explicit **Confirm orientation and run text recognition** action. Ordinary rerun actions are hidden. This is the device evidence for IM-1 and the confirmation path; the action was not pressed, so the retained albums were not modified.
- The executed store suites on this APK/test pair were **90/90** and **11/11**, including the new migration, append, legacy-canceled, color-only and portable-refusal cases.
- Evidence: `.local-evidence/c2-fix-2026-12-07/` (screenshots, logs, DB extract, result summary).

## Residuals

- The normal-margin vertical fixture was not in the 8-page C2 device probe because nine pages exceeded the allowance; it was covered by the earlier truthfulness device batch and remains in the next OSD batch.
- The confirmation action is shown on the device and the store test enqueues a fresh generation; the device action was not pressed to preserve the retained evidence albums. A color-only edit was not device-exercised, but the store test proves the marker remains.
- Album deletion is a tombstone: marker rows remain with tombstoned pages until retirement. They are not backfill-eligible; physical page deletion cascades the marker (store test).
- The portable v8 catalog cannot represent the marker. A backup, populated move or Default original retirement is refused while a marker exists; a portable v9/sidecar or import-time orientation re-evaluation is a coordinator decision before release. This is containment, not a completed portable representation.
- The private schema migration to v10 is local and requires coordinator approval before merge.
- The device marker probe is on the C2 APK; the OSD work will add its own device batch and must re-run the C1 and marker cases with the final APK.

## Independent review

The independent persistence review on `4ca69694` is recorded in [the persistence review](../reviews/batch-import-auto-persistence-review.md). It found two Critical (retirement comparator, editor crop release) and five Important findings. All Critical and Important findings now have a correction or recorded disposition: `fc0ce5aa` fixes CR-1, CR-2, IM-1, IM-2, IM-4 and IM-5; `b2bb6d9c` contains IM-3 by refusing portable copies while a marker exists. The portable representation decision remains with the coordinator. OSD acquisition may proceed; the final OSD device batch must re-run the C1 and marker cases.
