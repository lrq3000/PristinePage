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
