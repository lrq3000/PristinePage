# UVDoc source review: `2641af40`

**Reviewed commit:** `2641af40549e8d8fc5f8c6258f839916e02a0f28`. **Operator-reported verdict: 0 Critical / 0 Important / 6 Minor.** The persistence/export and provider boundaries were accepted at source level. Android JPEG export and the budget UI were unqualified. The 1800 × 1280 page's 125.31 MiB preview and 134.23 MiB full-size export exceeded the 96 MiB ledger even when idle. Using the fixed image's large heap was a viable product option, not a result observed on a guest.

## Dispositions

The operator identified residual Minor A explicitly. The following tracks the six topics against the [preceding review and follow-up](uvdoc-curved-correction-review-dddc7ad4.md); it is an implementer's disposition, not a quotation of the independent review.

| Topic | Disposition in the large-heap change |
|---|---|
| A. JPEG readback length was omitted at freeze | Include retained appearance, codec workspace and a conservative compressed-file bound in the overlapping readback charge. The writer enforces that same bound. The host regression uses an odd-width 2881 × 2000 page where readback dominates: 175,514,212 bytes fit exactly, one byte less refuses before any snapshot, job, pin or output. The original and saved recipe remain unchanged. |
| B. Selected and unselected budget feedback | Both show required, available and total bytes expressed in MiB, including when a ready preview fits. Only a shortfall prompts a smaller page. Host presentation assertions cover exact fit, a one-byte shortfall and a free 192 MiB ledger; on-screen observation remains open. |
| C. JPEG codec evidence | Host JPEG fidelity uses JBR ImageIO. It does not qualify Android Bitmap compression or Android ImageDecoder. Android readback and pixel comparison require a separately authorized run. |
| D. Pin retirement and publication | Keep the host freeze veto and owner-specific SQL checks. `UvDocNamedExportJourneyTest` exercises the intended Room/codec sequence when run with its private fixture; compilation alone cannot establish that it executed. |
| E. Memory at the action | The fixed-image product path now requests the large heap and sizes one shared ledger from `largeMemoryClass`. The previous 96 MiB limit is still tested. Collect both class method returns and actual free ledger bytes at the preview and export actions on the next authorized build. |
| F. Test count and private inputs | Attribute test counts to the specific run and selected tests. Private-model and desktop-reference tests must actually execute to support a zero-skip qualification. See the [provider record](uvdoc-curved-correction.md). |

The review of `2641af40` predates the manifest, ledger and JPEG admission changes. It does not accept the successor. A fresh exact-commit review of both boundaries is required before device qualification.
