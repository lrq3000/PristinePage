# Batch import with automatic processing - pipeline boundary review

Date: 2026-12-07. Read-only independent review of the batch branch. Initial reviewed tip: `4b1792b9`. Correction tip rechecked: `04c041cc`. Advisory report; no build, device or native inference was run by the reviewer.

## Scope

Reviewed the batch processor, preview analyzer, text-line orientation detector, sample grid, neural probe adapter, fallback classification, raster lifetime and the focused tests. The review checked both the initial implementation and the corrections.

## Initial findings and dispositions

| ID | Finding | Disposition |
| --- | --- | --- |
| I1 | A checkpoint exception escaped the page and aborted every remaining page. | Corrected. `attemptCheckpoint` converts page-level `RepositoryFailure`/unexpected exceptions into that page's refusal, rethrows cancellation, and never retries a conflict. |
| I2 | Stage status could say DONE while the chosen method was not used; illumination could be marked degraded by a geometry-only fallback. | Corrected. Orientation is degraded when a note is present; geometry is degraded for neural/whole-image fallback; illumination degrades only when the appearance is actually replaced or removed. |
| I3 | The 90/270 direction gate was too permissive for near-symmetric margins. | Corrected. The margin ratio is now 1.35 with a four-row floor, and the just-above-old-threshold case is tested as ambiguous. |
| I4 | Every analysis failure was reported as source unavailable. | Corrected. `SourceAnalysisFailure` carries resource, storage, source or processing notes, and cancellation is rethrown. |
| I5 | The neural geometry seam was only a label; the installed detector was not used. | Corrected. The analyzer uses the existing `NeuralPageDetection` through a provider-neutral probe on the borrowed preview, normalizes its pixel corners exactly once, and reports unavailable only when the method did not complete. A saved recipe is still an ordinary perspective; provider identity is not retained. |
| I6 | Provider appearance fallback discarded a valid detected frame. | Corrected. A provider/version refusal first retries the accepted geometry with the stored classical appearance. |
| I7 | OCR status could claim a failed page was skipped while the album queued it, and the note could be overwritten. | Corrected. All published pages are marked queued after a confirmed default publish; `withOcr` preserves an earlier fallback note. Selected folders report unavailable. |

## Later rechecks

- Checkpoint exception isolation and conflict/cancellation handling: resolved.
- Stage status truthfulness and illumination separation: resolved.
- Strict orientation direction threshold and test: resolved.
- Failure note mapping: resolved.
- Neural detector adapter, normalization, availability semantics and raster lifetime: resolved; provider identity limitation recorded.
- Provider fallback preserving geometry: resolved.
- OCR enrollment and note preservation: resolved.

The final recheck found no remaining Critical or Important pipeline finding on the batch path. A later `30a98ec4` note-only change distinguishes an available neural detector that returned no proposal from an unavailable detector; the classical fallback is then marked degraded with the substitution note.

## Limits

Static source inspection only. No test was run by the reviewer, no native DocQuad inference was exercised, and no device or real-page quality evidence exists. The synthetic analyzer test is a host proof of request shape and raster closure, not native inference acceptance.

## Final-tip recheck (8d07ea67)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `8d07ea67` (orientation fix `5553fdd2`), the final diff, this prior review, the design note, the host/device record, the handoff and the final device evidence. No file was modified and no build, test, install or device command was run.

- **Critical: none.**
- **Important I-1:** `TextLineOrientation.sidewaysDirection` chooses turn 3 when the top blank is larger and turn 1 otherwise, assuming a left-to-right leading margin. An RTL page, or an LTR page with a larger trailing margin, can receive the opposite sideways turn with a confident `SIDEWAYS_MARGIN` status. The device fixtures are left-heavy Latin; no RTL or right-heavy fixture was run. A later slice should corroborate the leading side or return an explicit ambiguity/warning.
- **Important I-2:** `sidewaysColumnLike` runs only when both the upright and sideways candidates are null. A landscape page with vertical script can produce a valid sideways candidate and be rotated. The host vertical-column test uses a portrait grid, so it does not exercise this path. The design note's broad rejection claim has been corrected to the portrait case.
- **Important I-3:** the tracked host record and handoff named `30a98ec4` and said no device journey; this update refreshes them to `8d07ea67`, the final APK and the device evidence.
- **Minor:** M-1, a compound provider-refusal-then-geometry-refusal can skip the whole-image plus stored-classical rung; M-2, `SampleGrid.cropped` is an axis-aligned bounding box, not a skewed-quad mask; M-3, the classical sampling and detectors run on the main dispatcher; M-4, the single-band guard is dead after the three-band gate; M-5, the new gates lack RTL, landscape vertical-script, irregular-spacing, near-threshold and skewed-quad fixtures.
- **Device result:** the tested LTR path is sound. The final eight fixtures produced `0/3/0/1/0/0/0/0` turns with `perspective_v1`; the 090 and 270 OCR read the correct upright `ZERO` text; the 180 page is garble; the main album had 5 `SUCCEEDED` and 3 `PENDING`; the two-page album had 2/2; the retry took 12.354 s; 122 memory samples ranged 140,934-186,949 KB. The 090 and 270 source hashes match the earlier correct album.
- **Limits:** no native neural inference, camera, RTL/vertical-script/skewed device fixture, selected-folder OCR or accessibility run. The 12.354 s timing is the warm post-cancel retry; the first uncached pass was not separately instrumented.

The Important residuals are recorded in the handoff; the design note and candidate record are corrected. The coordinator owns acceptance.

## Bounded-polish recheck (eacf38b6)

Date: 2026-12-07. Independent read-only reviewer. Reviewed tip `eacf38b6` (orientation gate `8fade886`), the diff `8d07ea67..eacf38b6`, the prior review, the design note, the validation/handoff and the device evidence. No file was modified and no build/test/device command was run.

- **Critical: none.**
- **Important P-1:** a right-leading RTL page whose larger margin is the leading margin still gets the confident 180-degree-wrong turn. The gate now refuses an RTL page with a larger *trailing* margin (the committed test and device fixture), but `rightAligned(leftMargin = 30, rightMargin = 60)` is not covered and would return turn 1 instead of 3 after a clockwise rotation. Text-line evidence alone cannot prove the script.
- **Important P-2:** fully justified/centered text now returns `AMBIGUOUS` because both band ends have equal spread. The earlier fully justified 090/270 device fixtures would no longer rotate; the new device evidence uses regenerated ragged-edge fixtures, so it does not prove the old justified path is preserved. If justified documents are in acceptance, this is a functional regression.
- **Important P-3:** the 180-degree no-guess decision is correct, but an upside-down page is still reported as Orientation `Done` and its garbled OCR is enrolled and marked `SUCCEEDED`. The per-page status claims uprightness that the text-line evidence cannot establish.
- **Important P-4:** the 95% landscape-column gate rejects near-full-bleed vertical script (96% device, 95.8% host) but not a normal-margin vertical page at 80-90% coverage. The prior I-2 is only partially closed.
- **Important R-1:** the tracked handoff/validation/design/fingerprint still name `8d07ea67` and the old APK; this bounded-polish documentation commit refreshes them.
- **Minor:** the 95% gate can falsely reject a legitimate sideways page with a near-full-height line or retained table edge; the max-min spread is sensitive to one outlier line; tests lack RTL-leading, justified/centered, normal-margin vertical and near-threshold cases; the app's page/memory allowance limited the device coverage to 8 + 2 pages.
- **Device soundness:** the ragged LTR eight-page album records `0/3/0/1/0/0/0/0`; the 090 OCR reads upright `ZERO`; the 270 was still pending at capture. The two-page RTL-trailing and landscape-vertical album is 0/0 with the remembered grayscale; the 180 remains 0 with garbled OCR.

The exact OSD need: `osd.traineddata` from the pinned `tessdata_fast` 4.1.0 source, commit `65727574dfcd264acbb0c3e07860e4e9e9b22185`, 10,562,727 bytes, with publisher provenance/notice, SHA-256, private-pack inventory, catalog update and bundled-OCR verification receipt. The current 124-pack approval excludes OSD; a separate asset approval is required. The 180, the RTL leading side and justified/centered direction cannot be made safe without OSD/script evidence or a dedicated orientation classifier. The 180 no-guess decision should remain; the robust fix is the verified OSD path, not another text-line-only guess.

## Truthfulness/refusal recheck (75cefb96)

Date: 2026-12-07. Implementer recheck of tip `75cefb96` (core `892ccd8f`) against the device evidence in `.local-evidence/batch-refusal-2026-12-07/`; an independent reviewer was requested on the same tip. No new production file was changed by this recheck.

- **Critical: none.** The upright path still resolves and is the only page with OCR text. The seven other fixtures are 0 turns and `CANCELED/ORIENTATION_UNRESOLVED` with no `OcrResult`; no wrong quarter-turn or false OCR success was observed.
- **Important P-1 is addressed for the tested cases, with a functional cost:** the detector no longer applies any quarter-turn. Normal right-leading RTL, 090/270, justified and vertical pages are unresolved rather than confidently wrong. Automatic 090/270 LTR correction is therefore disabled until OSD/script evidence exists. This is a regression in automatic convenience, not a truthfulness defect; the operator approved the OSD path.
- **Important P-2 is addressed:** the 180 page is `UPSIDE_DOWN`/unresolved and is not OCR-enrolled. The real fixture probe and both device albums show 0 turns and no OCR result. The upright page still resolves.
- **Important P-3 is addressed:** the 180 page no longer reports Done or enrolls garbled OCR. The progress screenshot shows Orientation Needs review and Text recognition Refused with the orientation note.
- **Important P-4 is addressed for the tested vertical case:** the 0.60 coverage / at most 40% interior-column gate classified both the near-full and normal-margin vertical fixtures as `VERTICAL_TEXT`. A dense rotated text page can also be classified as a vertical layout; it remains unresolved and is never turned.
- **Remaining Important P-5:** the alignment check is conservative evidence, not proof. A horizontal right-aligned page is marked `UPSIDE_DOWN` even when it may be upright RTL, and a 180-rotated right-aligned page could look left-aligned. The tested left-aligned 180 case is covered; every script/alignment combination is not.
- **Remaining Important P-6:** the durable refusal depends on an available OCR configuration at save time. If no configuration is available, no canceled job is written and a later startup with a newly configured engine could enroll the unresolved page. The tested configuration was available and the seven refusals were durable within the run.
- **Remaining Important P-7:** the canceled orientation job and the album-deletion settlement were not device-tested for deletion. The DB proves the terminal canceled job, no source pin and no OCR result; the deletion inventory change is source-reviewed only.
- **Minor:** the 0.60/40% vertical thresholds are calibrated on synthetic fixtures, not a real-document corpus; the cancellation state still hides the primary until scrolled; the processing list requires scrolling; non-default last-used reuse was not re-exercised; the memory sampler missed the first 5.983 s.
- **Device evidence:** first album `pristinepage_2026-12-07_12-33-53` revision 17, 10.822 s, page map upright/vertical/180/blank/RTL/270/justified/090; retry `pristinepage_2026-12-07_12-47-02` revision 17, 26.822 s tap-to-commit (9.82 s progress-to-album), page map vertical/upright/180/blank/RTL/270/justified/090. All turns 0; only upright has OCR. Originals 8/8 byte-identical. Memory 55 samples, 86,485-142,850 KB.
- **Limits:** the implementer performed the recheck; independent review is pending. No real photo, OSD, selected-folder, process-death or album-deletion run. The OSD asset approval is not part of this recheck and no asset was acquired.

### Independent review result and C1 correction

The independent reviewer examined `75cefb96`, the queue/backfill/status/album-deletion invariants and the device DB. The original claim was **partially supported**:

- **C1 (Critical), corrected at `37894a70`:** a right-aligned/RTL page rotated 180 presents a stable left line-start edge; alignment alone accepted it as upright and could enroll upside-down OCR. The detector now requires strong bottom-heavy vertical baseline evidence for a left-aligned resolution. A top-heavy page is `UPSIDE_DOWN`, weak evidence is `AMBIGUOUS`, both unresolved and OCR-refused. The real `page_180_right_aligned.jpg` probe returns `AMBIGUOUS`; the upright fixture still returns `TEXT_LINES`; the left-aligned 180 fixture still returns `UPSIDE_DOWN`. This is host-probed, not device-run.
- **C2 (Critical), open:** the refusal is a fire-and-forget write after the save, not atomic with publication, and there is no durable page-level orientation marker. Process death, refusal-write failure, missing OCR configuration or a concurrent ordinary enrollment can leave the page enrollable at a later startup. The UI can already have shown `REFUSED`. A durable marker or atomic save-plus-refusal is required.
- **I1:** the “needs review” OCR panel offers an ordinary rerun without orientation confirmation.
- **I2:** batch-edit and editor saves send the ordinary hint after any recipe revision; an unrelated edit is not an orientation proof.
- **I3:** `RoomOcrQueue.refuse` does not overwrite PENDING/ADMITTED/RUNNING, so a concurrent enrollment can win.
- **I4:** ordinary upright fully justified/centered pages lose OCR; a significant conservative coverage trade-off.
- **I5:** no executed store-level test for the canceled-job queue, backfill suppression, status without a pin, or album-deletion settlement.
- **I6:** centered horizontal pages have no fixture; the IQR heuristic may return a side for some centered layouts.
- **Minors:** `page_justified_090` is `VERTICAL_TEXT`; the vertical gate’s lower bound is `low >= 3` with 5% edge exclusion; `OSD_IF_AVAILABLE` does not call OSD; the implementation plan still names old orientation reasons; canceled-state validation is skipped by backfill; a prior OCR result can remain attached to a refused page.
- **No-source-pin invariant:** the reviewer confirmed the committed canceled job is consistent with queue, backfill, status and album-deletion code; the device DB has 14 canceled jobs, no canceled job with a `JOB` source reference, no canceled `resultJobId`, and all `Source.refCount` values consistent. Album deletion itself was not executed.
- **Limits:** independent review was read-only; C1 is analytical plus host-probed, not device-run; C2/I1-I3/I5 were not device-exercised.

## C2 durable marker recheck (4ca69694)

Date: 2026-12-07. Implementer recheck of the C2 device probe in `.local-evidence/c2-osd-2026-12-07/`; independent persistence review is pending on `4ca69694`.

- **Critical/Important OCR truthfulness: addressed in the tested path.** The publication transaction writes the `PageOrientationReview` marker; backfill returns no target, queue enqueue refuses with `ocr_orientation_review_required` unless the orientation signature changed or the caller confirms, and status reports `NEEDS_REVIEW`. The device album `14-00-29` has one upright OCR success and seven marked pages, including the C1 `page_180_right_aligned.jpg`, each with a canceled `ORIENTATION_UNRESOLVED` job and no result. A color/light edit leaves the signature unchanged and stays blocked; a geometry edit clears it (store test). The explicit-confirmation path is covered by the store test, not the device UI.
- **The missing-config/crash window is closed for the publication path:** the marker is in the same transaction as the page, so a failed save leaves no page/marker and a successful save leaves the marker even when no OCR configuration exists. The old post-save fire-and-forget refusal remains as an additional status hint, not the authority.
- **Album deletion:** the device tombstone shows `Unresolved work at review: 0`; markers remain with tombstoned pages and are not backfill-eligible. The store test proves the marker cascades on physical page deletion.
- **Residual:** the nine-page selection was rejected by the page/memory allowance, so the normal-margin vertical fixture was omitted from the C2 device probe; it was covered by the earlier truthfulness device batch and remains in the next OSD batch.
- **Limits:** the independent persistence review is pending; the explicit-confirmation and color-only-edit paths are store-tested, not device-tested; the C2 migration requires coordinator approval.
