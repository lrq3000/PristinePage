# Batch import C2 - durable orientation review

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final C2 code tip: `4ca69694` (`feat(data): make the orientation review marker durable`), on top of the truthfulness fix `75cefb96` and the C1 veto `37894a70`. C2 APK: 257,225,484 bytes, SHA-256 `48347D8EAC605CB0B6F5761939CA4F70A06C6FA5EBF735D2AFC1F84EE055B6C1`, version `0.12.0-debug` (code 30). The C2 schema migration is v10 (`PageOrientationReview`), recorded here for coordinator approval; no merge, push, version bump or release claim was made.

## What changed

The old refusal was a fire-and-forget OCR hint after the page save. C2 replaces it with a page-level `PageOrientationReview` row written in the same Room transaction as the publication. The row records the unresolved reason, the reviewed recipe revision/hash and an orientation signature (`geometry.toString()`), so a later color/light edit cannot clear it while a rotation, crop or other geometry change can.

- The publication transaction inserts the marker for each refused draft page; on append it remaps the draft page ID to the newly created page ID and uses the actual saved revision/hash.
- `RoomOcrBackfill` returns no target while the marker exists and clears it only when the current recipe's orientation signature differs.
- `RoomOcrQueue.enqueue` refuses with `ocr_orientation_review_required` unless the caller confirms orientation or the signature differs. Explicit confirmation clears the marker and creates a fresh generation.
- `RoomOcrSearch.readStatus` returns `NEEDS_REVIEW` with `ORIENTATION_UNRESOLVED` even when no OCR job exists. The review-only status has no configuration; ordinary rerun is hidden, and the UI directs the user to the editor.
- The batch processor shows OCR `PENDING` before publish. `AtelierCaptureViewModel` marks `REFUSED` only after `saveDefaultAtelier` returns the atomic marker; a failed save cannot show a false refusal.
- The marker cascades with the page on physical retirement; album deletion tombstones the album and reports no unresolved work while the marker rows remain with the tombstoned pages.
- No portable-catalog or schema-version change outside the private v10 database; the portable v8 schema is unchanged.

## Host and store tests

| Check | Result |
| --- | --- |
| `:core:test` | 356/356 |
| `:app:testDebugUnitTest` | 404/404 |
| `:data:testDebugUnitTest --max-workers=1` | 1476/1476 |
| `:data:compileDebugAndroidTestKotlin` | success |
| Executed `RoomOcrIndexIntegrationTest` + `RoomAtelierDraftIntegrationTest` on LDPlayer API 28 | **96/96** |

The executed store-level tests include:
- `publicationWritesTheOrientationMarkerAtomicallyAndRollsItBackOnFailure`: a marker insert failure rolls the publication back; the draft remains `EDITING` and no marker is written.
- `orientationMarkerBlocksBackfillQueueAndStatusUntilOrientationChanges`: marker blocks queue/backfill/status; a geometry change clears it and enqueues; status is `NEEDS_REVIEW` with no binding while blocked.
- `orientationConfirmationClearsTheMarkerAndCreatesAFreshGeneration`: explicit confirmation clears the marker and creates a fresh job.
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

## Residuals

- The normal-margin vertical fixture was not in the 8-page C2 device probe because nine pages exceeded the allowance; it was covered by the earlier truthfulness device batch and remains in the next OSD batch.
- The device probe did not exercise an explicit rerun confirmation or a color-only edit; the executed store tests cover both the confirmation path and the signature comparison.
- Album deletion is a tombstone: marker rows remain with tombstoned pages until retirement. They are not backfill-eligible; physical page deletion cascades the marker (store test).
- The private schema migration to v10 is local and requires coordinator approval before merge.
- The device marker probe is on the C2 APK; the OSD work will add its own device batch and must re-run the C1 and marker cases with the final APK.

## Independent review

The independent persistence review on `4ca69694` is recorded in [the persistence review](../reviews/batch-import-auto-persistence-review.md). Its verdict and any required correction must be resolved before OSD acquisition.
