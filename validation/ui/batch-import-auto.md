# Batch import with automatic processing - truthfulness and refusal device verification

Date: 2026-12-07. Branch: `feat/batch-import-auto`. Final code tip: `37894a70` (`fix(core): veto upside-down right-aligned pages`), on top of the truthfulness fix `75cefb96` (`fix(batch): mark unproven orientation and refuse its OCR`); this record and the handoff are a follow-up documentation commit with no further production code change. The device journey was collected on `75cefb96` with APK 257,224,928 bytes, SHA-256 `185A0A6E09DD5AF374C87ACBDCBF7C33D1AE29FCE45BCD7D4B557C84ED47441E`, installed and byte-verified on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, serial `emulator-5556`, API 28). The independent review then found the mirror 180-rotated right-aligned/RTL bypass; `37894a70` adds the vertical-baseline veto and its fixture probe. The current APK for `37894a70` is `ABDF22A8DBDF216F674F6B81DE61D0A0EFC4FEC0F7691737865D07AD51E71401`, 257,224,928 bytes, `0.12.0-debug` (30). The guest was stopped and released after the device run with verified player/VM exit; guest `agent-pristinepage-uvdoc-5864224bedf6` (index 8) was preserved stopped for the neural worker.

This record covers the truthfulness/refusal fix. It is not real-photo, camera, native neural, selected-folder, accessibility or release acceptance. The operator approved exactly one future OSD asset on 7 December 2026; no asset was acquired or integrated in this batch.

## Scope

The fix changes the batch's claimed outcome, not just its presentation:

- A plausible sideways page is never quarter-turned. Text-line geometry cannot prove whether the aligned line-start edge is the left leading edge of LTR text or the right leading edge of RTL text; the same geometry fits both a correct correction and its 180-degree-wrong opposite.
- A horizontal page with the line-start edge on the right is marked `UPSIDE_DOWN`/Needs review, because it may be a 180-degree rotation of left-aligned text or ordinary right-aligned/RTL text. A left-aligned horizontal page resolves. Justified/centered horizontal pages are ambiguous.
- The landscape vertical gate uses ordinary page margins (0.60 height coverage with at most 40% interior columns) instead of requiring near-full-bleed columns.
- A page with unresolved orientation gets `BatchStageStatus.UNRESOLVED`, OCR `REFUSED`, outcome `NEEDS_REVIEW`, and a note. It is not sent through the immediate committed-page OCR hint.
- A refused saved page gets a durable canceled OCR generation with `errorCode=ORIENTATION_UNRESOLVED`, no attempt, no lease, no result and no source pin. A later backfill sees terminal work and does not enqueue it as an ordinary input. A deliberate rerun or a recipe edit can still create a fresh generation after review.
- The 180 page is left unrotated and its garbled OCR is not enrolled. The exact OSD need remains the safe route; the operator later approved that asset, but it is not part of this batch.

## Commands and results

Run from the worktree root on the final code tip `75cefb96`:

| Command | Result |
| --- | --- |
| `.\gradlew.bat :core:test` | 355 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:testDebugUnitTest` | 404 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :data:testDebugUnitTest --max-workers=1` | 1476 tests, 0 failures, 0 skipped |
| `.\gradlew.bat :app:lintDebug` | success, 0 errors, 30 warnings, 1 hint |
| `.\gradlew.bat :app:compileDebugAndroidTestKotlin` | success |
| `python -B validation/storage/report_build_growth.py ...` | exit 0; 1,231,594,890 logical bytes, 44,063,670,272 bytes free, no violation, no retained APK |

The default parallel data run hit unrelated Windows temp-folder cleanup failures in two different tests; each failing test passed alone and the full suite passed with `--max-workers=1`. The build-growth check is a post-batch snapshot only: this batch did not capture a matching pre-batch baseline. The prior bounded-polish baseline grew about 0.67 MB; the current footprint is below the 8 GiB free-space floor and the retained-APK budget is empty.

## Focused proof

- `TextLineOrientationTest`: 17 cases. Upright resolves; clockwise/counterclockwise, normal right-leading RTL, larger trailing margin, symmetric margins, near-threshold margins and fully justified sideways text all stay at zero turns and are unresolved; a horizontal right-aligned page is `UPSIDE_DOWN`; a 180 page (including asymmetric top/bottom margins) is `UPSIDE_DOWN`; normal-margin and near-full landscape vertical columns are `VERTICAL_TEXT`; blank and portrait columns remain no-turn.
- `BatchPreviewAnalyzerTest`: upright -> resolved; clockwise and dark-table pages -> 0 turns, unresolved; 180 -> 0 turns, `ORIENTATION_UPSIDE_DOWN`. The orientation sample is 768 px on the preview; geometry remains at the detector's 384 px bound.
- `BatchAutoProcessorTest`: unresolved orientation -> `NEEDS_REVIEW`, orientation `UNRESOLVED`, OCR `REFUSED`, note preserved through a geometry fallback; resolved -> `DONE`, OCR `PENDING`, eligible for enrollment.
- `SavedOcrSchedulingTest`: refusals are recorded before eligible pages are enrolled; a failed refusal makes the notification incomplete.
- The real fixture probe (host, ImageIO) on the eight JPEGs returned: upright `TEXT_LINES` resolved; 090/270/RTL `SIDEWAYS_UNPROVEN`; 180 `UPSIDE_DOWN`; blank `NO_TEXT`; justified and normal-margin vertical `VERTICAL_TEXT`; all 0 turns. The probe is retained as `host-fixture-probe.txt`, not as a portable test.

## LDPlayer journey

The APK was installed on the claimed guest and app data was cleared. The eight files were imported from `/sdcard/Download/BatchRefusalText`; the system picker showed all eight.

1. **First publish.** `pristinepage_2026-12-07_12-33-53`, document revision 17, committed 10,822 ms after the start tap. Page map (ordinal, fixture, turns, OCR): 0 upright 0 `SUCCEEDED`; 1 normal-margin vertical 0 `CANCELED/ORIENTATION_UNRESOLVED`; 2 180 0 canceled; 3 blank 0 canceled; 4 normal right-leading RTL 0 canceled; 5 270 0 canceled; 6 justified 0 canceled; 7 090 0 canceled. All recipes are `perspective_v1` / `paper_gain_v1`.
2. **Progress truthfulness.** `26-progress-scrolled.png` shows Page 3 (the 180 fixture): Orientation **Needs review**, Frame Done, Color and light Done, Text recognition **Refused**, with the note "The page may be upside down or right-to-left; it was left unrotated. Review it before using text recognition."
3. **Cancel and retry.** `27-canceled.png` shows "Batch processing was canceled. Completed page edits and originals are kept in the draft." and the retry action. The retry published `pristinepage_2026-12-07_12-47-02`, revision 17. Its tap-to-commit was 26,822 ms, including an approximately 8 s pre-processing delay after the canceled attempt; the progress screen was visible for 9.82 s. Page map: 0 vertical canceled; 1 upright `SUCCEEDED`; 2 180 canceled; 3 blank canceled; 4 RTL canceled; 5 270 canceled; 6 justified canceled; 7 090 canceled. All turns 0, `perspective_v1` / `paper_gain_v1`.
4. **OCR truthfulness.** Only the upright page has an `OcrResult`; its text is the correct `ZERO` / `SYNTHETIC LINE 01..12` block. Every other page has a canceled `Job` with error `ORIENTATION_UNRESOLVED`, attempt 0, no lease and no `resultJobId`. No refused page has OCR text. The canceled job is terminal work and was not re-enqueued by the startup/backfill path.
5. **Originals.** All eight `files/store/sources/*/original.bin` files were pulled and SHA-256 matched the database `byteSha256` and the fixture manifest exactly (8/8).
6. **Reopen.** `29-library-two.png` shows both albums with `Saved pages: 8`; `30-retry-reopen.png` shows the reopened retry album with eight pages and the OCR overlays.
7. **Memory.** The retry sampler recorded 55 total-PSS samples, minimum 86,485 KB and maximum 142,850 KB at 31,621 ms. The first sample was at 5,983 ms because `dumpsys meminfo` startup was slow, so the first six seconds are not covered. The peak includes the publish and OCR start; it is not a leak or thermal study.
8. **Last-used reuse.** Both albums kept the default `paper_gain_v1` / `perspective_v1` choices. No `pristinepage.automatic.v1` preference XML was created because the run made no non-default choice; non-default last-used reuse was not re-exercised in this batch.

The device evidence is retained locally in `.local-evidence/batch-refusal-2026-12-07/` (not published): the progress, cancel/retry, reopen and library screenshots, the DB extract, the pulled originals, the fixture manifest, the host fixture probe, the memory samples, the APK fingerprint and the guest record. The guest was stopped and released; its player and VM identities were captured before quit and verified absent.

## Independent review and C1 correction

An independent read-only reviewer examined `75cefb96`, the queue/backfill/status/album-deletion invariants and the device DB. The review found **two Critical truthfulness gaps** and several Important ones; the original claim was therefore only partially supported.

- **C1, fixed at `37894a70`:** a right-aligned/RTL page rotated 180 presents a stable left line-start edge, so alignment alone accepted it as upright and could enroll upside-down OCR. A left-aligned result now also requires strong bottom-heavy vertical baseline evidence. A top-heavy page is `UPSIDE_DOWN`; weak evidence is `AMBIGUOUS`; both remain unresolved and OCR-refused. The real fixture `page_180_right_aligned.jpg` returns `AMBIGUOUS` (0 turns, not confident), the upright fixture still returns `TEXT_LINES` confident, the left-aligned 180 fixture still returns `UPSIDE_DOWN`, and all other fixtures are unchanged. Core tests are 356/356. This is host-probed on the exact JPEGs; the device re-run is the next batch.
- **C2, remains Critical:** the refusal is a fire-and-forget write after the save, not atomic with the publication, and there is no durable page-level orientation marker. If the process dies between save and refusal, the refusal write fails, the save happens while no qualified OCR configuration exists, or a concurrent ordinary enrollment wins, the page can be discovered by a later startup backfill as an ordinary OCR input. The UI has already shown `REFUSED` in those cases. A durable page marker or an atomic save-plus-refusal transaction is required; the current batch does not provide it.
- **I1, remains Important:** the “needs review” OCR panel still offers an ordinary rerun, which creates a fresh PENDING generation and can succeed without an orientation confirmation.
- **I2, remains Important:** a batch edit or editor save that changes the recipe revision sends the ordinary committed-page hint and can re-enroll the page; an unrelated color/crop edit is not an orientation proof.
- **I3, remains Important:** `RoomOcrQueue.refuse` deliberately does not overwrite a PENDING/ADMITTED/RUNNING producer, so a concurrent enrollment can win the race.
- **I4, accepted trade-off:** ordinary upright fully justified/centered pages are now unresolved and lose OCR. This is the conservative price of refusing a guess; the user-facing text is truthful, but the OCR coverage loss is a product decision.
- **I5, test gap:** there is no executed store-level test for `RoomOcrQueue.refuse`, `RoomOcrBackfill` suppression, `RoomOcrSearch.readStatus` without a pin, or `RoomAlbumDeletion` settlement. The device DB proves the job shape; the other paths are code-read only.
- **I6, claim gap:** centered horizontal pages have no fixture; the IQR heuristic may return a side for some centered layouts.
- **Minor:** `page_justified_090` is classified `VERTICAL_TEXT` (still unresolved); the vertical gate’s actual lower bound is `low >= 3` and it excludes 5% edge strips; `OSD_IF_AVAILABLE` does not call OSD yet; the implementation plan’s orientation enum still names the old reasons; canceled-state validation is skipped by backfill; a prior OCR result can remain attached to a refused page if one existed before the refusal.

## Boundary reviews

- **UI:** no Critical or Important reachability regression. The new labels are text plus colour: `Needs review` and `Refused`, with the orientation note. The progress list still requires scrolling to see later pages; the cancellation outcome is not a polite live region and does not name the retry; the first Back remains a visual no-op. The prior UI-I1 scroll fix is unchanged.
- **Pipeline:** the truthfulness objective is supported on the exact device evidence for `75cefb96`; the independent review then found C1, fixed at `37894a70` and host-probed (real `page_180_right_aligned.jpg` returns `AMBIGUOUS`, not confident; upright still resolves; left-aligned 180 still `UPSIDE_DOWN`). The detector refuses rather than guessing; the 180, RTL, justified and vertical pages are unresolved; OCR is refused for the seven unresolved pages and succeeds only for upright. The residual functional cost is that automatic 090/270 correction is disabled for all pages until OSD/script evidence exists. The alignment-plus-baseline result is still evidence, not proof; the approved OSD work is the robust route.
- **Persistence:** the canceled OCR generation is terminal and has no result; the device DB proves the seven refusals and the one success. The canceled job has no source pin and the album-deletion inventory was updated to treat the explicit orientation refusal as settled rather than unknown producer work. That deletion path was not device-tested. **Independent Critical C2 remains:** the refusal is not atomic with the save and there is no durable page-level orientation marker, so a crash/write failure/missing configuration/concurrent enrollment can still leave the page enrollable at a later startup. Explicit rerun and recipe edits can also create a new generation without an orientation proof (I1/I2).

The independent truthfulness recheck is recorded in the three review files on the same tip. The coordinator owns acceptance.

## Deliberately unrun

- No real camera, live capture, picker cancellation or duplicate callback; the guest reports camera access off.
- No real photographs, curved pages, shadows, faint handwriting, skewed quads or vertical-script OCR quality.
- No native DocQuad inference; no model installed.
- No OSD asset, OSD run or OSD calibration in this batch.
- No selected-folder batch OCR or selected-save recovery.
- No TalkBack, 2.0 font, narrow portrait, keyboard, nonzero bottom-inset or process-death run.
- No non-default last-used preference change; both albums used the default paper gain.
- No album deletion with a canceled orientation job.

## Known limits and remaining Important residuals

1. **Automatic sideways correction is disabled for every page.** The 090/270 LTR pages stay unrotated until OSD/script evidence is available. This is the truthful cost of removing the LTR assumption; the approved OSD path is the next step.
2. **The 180/RTL/justified/vertical pages remain unresolved and unrotated.** The 180 and normal right-leading RTL cannot be safely corrected from text-line evidence; the OSD/script route is required. The page is saved and reviewable, with OCR refused.
3. **The alignment heuristic is not an orientation proof.** A horizontal right-aligned page is marked `UPSIDE_DOWN` even when it may be upright RTL; a 180-rotated right-aligned page could look left-aligned and resolve. The fixture coverage proves the tested left-aligned 180 case, not every script/alignment combination.
4. **The refusal is not atomic with the save and has no durable page-level marker (independent Critical C2).** A process death, refusal-write failure, missing OCR configuration or concurrent enrollment can leave no canceled job; a later startup backfill can then enroll the page as an ordinary input. The UI has already shown `REFUSED`. A durable page marker or atomic save-plus-refusal is required.
5. **The canceled OCR job and album-deletion settlement are not device-tested for deletion.** The DB proves the terminal canceled job and the absence of OCR results; the deletion inventory path is source-reviewed only; no store-level test executes it.
6. **Explicit rerun, batch edit and editor save can re-enroll an unresolved page (independent Important I1/I2).** The OCR panel offers rerun without an orientation confirmation, and any recipe revision sends the ordinary hint. A deliberate rerun or an orientation-correcting edit is reasonable; an unrelated edit is not proof.
7. **The C1 veto is host-probed, not device-run.** The post-veto APK `ABDF22A8...` has not been through the eight-page device journey; the device evidence belongs to `185A0A6E...`/`75cefb96`. The next device batch must include `page_180_right_aligned.jpg` and re-check the upright page.
8. **Ordinary upright fully justified/centered pages lose OCR (independent Important I4).** This is a deliberate conservative trade-off, but it is a significant coverage regression and needs a product decision.
9. **The centered case remains unverified (I6), and the store/queue/backfill/album-deletion paths have no executed store-level test (I5).** The DB shape is proven; the lifecycle paths are code-read only.
10. **The memory window misses the first 5.983 seconds.** The measured peak is 142,850 KB over 55 samples; an earlier transient is possible. The sampler covered the retry processing, publish and OCR start.
11. **The progress list requires scrolling.** The per-page statuses for later pages are not visible at once; the reviewed 180 status is visible after scrolling. The cancellation outcome is not a polite live region and does not name the retry.
12. **Non-default last-used reuse was not re-exercised.** Both albums used the default paper gain; the earlier two-page grayscale evidence remains the last non-default reuse proof.
13. **The app's page/memory allowance still limits a single batch.** Eight pages were accepted; the prior ten/eleven rejection remains a product-limit residual.
14. **The prior latent provider/geometry fallback and the axis-aligned crop, main-dispatcher analysis and unreachable single-band guard remain** from the earlier pipeline review. They were not changed by this fix.

## OSD approval and exact scope

On 7 December 2026 the operator approved exactly one asset: Tesseract `osd.traineddata` from pinned `tessdata_fast` 4.1.0, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, 10,562,727 bytes, Apache-2.0. No other asset, dependency or language pack is authorised. The work starts only after this truthfulness batch is reported, must be recorded in `docs/specs/OPERATIONAL_PLAN.md` before acquisition, and must keep bytes out of Git. No asset was acquired or added by this batch; its SHA-256 is therefore not yet measured and is not claimed here.
