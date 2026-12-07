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
