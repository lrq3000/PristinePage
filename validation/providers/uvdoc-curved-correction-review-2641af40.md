# UVDoc source review: `2641af40`

**Reviewed commit:** `2641af40549e8d8fc5f8c6258f839916e02a0f28`. **Independent source review verdict: 0 Critical / 0 Important / 6 Minor.** The persistence/export and provider boundaries were accepted at source level. Android JPEG export and the budget UI were unqualified. The 1800 × 1280 page's 125.31 MiB preview and 134.23 MiB full-size export exceeded the 96 MiB ledger even when idle: a hard limit on that ledger. Using the fixed image's 384 MiB large heap was a viable product option.

## Dispositions in `bf2d1d27`

The six Minors were **A, C, D, E, F and G**. The earlier selected-`READY` budget-note finding (B) was closed in `2641af40` and was not a Minor in this review.

| Topic | Disposition in the large-heap change |
|---|---|
| A. JPEG readback length was omitted at freeze | **Fixed in source and host tests.** Admission includes retained appearance, codec workspace and a conservative compressed-file bound; the writer enforces the same bound. For the 2881 × 2000 test page, 175,514,212 bytes fit exactly. One byte less refuses before any snapshot, job, pin or output, preserving the original and saved recipe. |
| C. Host and Android JPEG codecs differ | **Pending device qualification.** The host codec uses JBR ImageIO and ignores `JpegSettings`. Its pixel comparison does not verify Android compression quality, sampling or readback. |
| D. Android named-export journey | **Compiled, not run.** On-device Room freeze, JPEG publication, pin retirement and readback await an authorized run of `UvDocNamedExportJourneyTest` with the private fixture. |
| E. Memory observations at preview and export | **Pending the next authorized device run.** Record `getMemoryClass()`, `getLargeMemoryClass()`, ledger capacity and free ledger bytes at both actions for both page sizes. The modeled peaks do not measure free memory at a tap. |
| F. Zero skips depend on private inputs | **Run evidence.** The private-model and desktop-reference tests executed with their inputs present. The four input-free checks in the `2641af40` qualification were a separate run. |
| G. Large-heap option was not implemented | **Implemented in source.** Both merged app manifests opt into `android:largeHeap`. The app uses `largeMemoryClass` for its shared image ledger: a 384 MiB class yields the 192 MiB application cap. Host checks admit the 1800 × 1280 preview and full JPEG at 192 MiB and refuse both at 96 MiB. Device qualification remains open. |

## Verification recorded for `bf2d1d27`

With both verified private inputs present, the [full host run](uvdoc-curved-correction.md#memory-limits-and-device-reentry) executed **2,514 cases in 264 suites: 2,513 passed, one failed, zero skipped**. The sole failure was an unrelated JUnit temporary-directory teardown in `LocalLibraryMergeJournalTest.aByteIdenticalMoveCompletionSubstitutedDuringItsLinkBarrierCannotBeAcknowledged`. That case passed on isolated retry without a code change. All **9 SQLite named-export tests** passed separately. Debug and release app Kotlin sources and Android instrumentation sources compiled.

| Retained APK verified unchanged | SHA-256 |
|---|---|
| UVDoc debug app | `6e127476aab3e6e2a37bc520adbccbe2b6631f6c89dec31db1e24418a5c86aa6` |
| UVDoc instrumentation | `66d3ef27b521d58f3bae122105f424247958d7cae025a14b76b961ad2557824c` |
| 0.10.2 debug app | `3d3d1010ce52c280022a3b64a2f2a2e039243ff5b675a2641a6850243d785c14` |

The historical 0.10.2 instrumentation APKs were absent from the retained release and were not rehashed.

The review of `2641af40` predates the manifest, ledger and JPEG admission changes. It does not accept the successor. A fresh exact-commit review of both boundaries is required before device qualification.
