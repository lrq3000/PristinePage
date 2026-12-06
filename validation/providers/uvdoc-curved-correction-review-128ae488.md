# Independent UVDoc source review: `128ae488`

**Verdict: 0 Critical / 0 Important / 6 Minor.** Both the persistence/export and provider boundaries were accepted for `128ae48857b6c78a72c94123a46a279c23bd8cec`. Named JPEG freeze checks the overlapping readback charge before writes; the encoder enforces the same bound. The model lease, saved provider identity and required execution stages remain intact. The 1800 × 1280 preview (125.31 MiB) and full JPEG (134.23 MiB) exceed an idle 96 MiB ledger and fit the capped 192 MiB ledger; the 240 × 171 control fits both.

| Minor | Finding and disposition at source review |
|---|---|
| A | The shared image ledger does not bound total process RSS, native allocations, Compose, Room or OCR. Retain the 192 MiB cap; measure process memory on the device. |
| B | The JPEG allowance (1 MiB plus 4,096 bytes per 16 × 16 block, capped at 100 MiB) can refuse a page whose actual JPEG would fit. The conservative bound is intentional; the writer and strict reader still enforce their limits. |
| C | The host ImageIO encoder ignores `JpegSettings`. Android encoding and comparison of the decoded JPEG require a device witness. |
| D | `UvDocNamedExportJourneyTest` compiled but did not run. Room freeze, publication, cancellation, pin release, retirement and readback require execution with `uvdocFixture=true`. |
| E | Neither memory-class method return nor action-time ledger capacity and free bytes were measured on the guest. The modeled peaks and host UI assertions cannot establish these observations. |
| F | The [host qualification](uvdoc-curved-correction.md#memory-limits-and-device-reentry) reported 2,514 cases in 264 suites with private inputs: 2,513 passed, one JUnit teardown failed, zero skipped; its isolated retry passed unchanged. Nine SQLite cases passed separately. Those are results from named runs, not source invariants. |

This review did not qualify Android JNI, Android JPEG fidelity, on-device persistence/export, visible budget feedback, process-death behavior or physical-device performance. The large-heap manifest and class selection were accepted in source; a 384 MiB class and sufficient free bytes at the tap remained to be observed. The [device scope](../../docs/specs/OPERATIONAL_PLAN.md#t08-uvdoc-device-02---uvdoc-large-heap-qualification) identifies the separate verification run.

**Subsequent device disposition:** the [index-8 run](uvdoc-device-02.md#review-dispositions-and-shutdown) closed C, D and E for the signed pair and two specified synthetic page sizes. A and B remain documented limitations; F remains attributed host-run evidence.
