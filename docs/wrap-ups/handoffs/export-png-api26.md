# PNG export and API 26/27 PDF readback attempt - handoff

Date: 2026-12-10. Branch `feat/export-png-api26`. Code candidate `ddaf010cb14374f72b5196d8cbcff0852116195c` (tested initial code `62211e3e98c56e7e8c3d938d39d7962ff009bc01`; `ddaf010c` adds only the review's `sBIT`-before-`PLTE` strictness, its container tests and a comment correction), based on sanitized `main` `b8bcc94c4d40b4dbb4aecce655a13f42fde0352a` (0.18.0, code 37). This is a bounded local slice; no push, merge, tag, version bump or publication was performed.

## 10 December 2026 continuation - API 26/27 AVD evidence

Code tip `6edbab4a` (initial API 26/27 implementation `922c019a`, review fixes `6edbab4a`), merged onto `main` `9b2f598f` at `46faffdc`; evidence at `5ffecf6b`. Integration candidate version: **0.20.0 / code 39**; the device evidence was captured on 0.19.0 / code 38, and this integration adds only docs and the version bump. The earlier API 26/27 boot blocker is reopened and substantially cleared by the documented `-qemu -machine virt` fix. Both official ARM64 `google_apis` AVDs booted and reported the expected SDK, ABI, boot and package-manager properties. PNG single/multi-page journeys passed on API 26 and 27; PDF generation and `PdfRenderer` readback passed on both. The system `ACTION_CREATE_DOCUMENT` Save-as picker did not appear on either AVD, so no API 26/27 system-picker Save-as/share pass is claimed.

### What changed

- API 26/27 source import now has a bounded `BitmapFactory` path for unprofiled SDR JPEG/PNG/WebP with a distinct `android-bitmapfactory-v1` identity. Profiled and HDR sources remain refused.
- Every API 28+ `ImageDecoder` reference moved out of classes loaded on API 26/27, so the app can start there.
- PDF/PNG/JPEG format gates and readback paths now admit API 26/27 only where the real platform readback is tested.
- `DerivedFiles.moveExclusive` falls back to a checked atomic rename when API 26/27 SELinux denies the app-private hard link; a host test proves the fallback.
- The album export journeys use longer waits, chip-enable waits, and lightweight accessibility focus probes. The real system picker path is unchanged.

### Evidence

Primary receipt: [API 26/27 readback](../../../validation/export/api26-27-readback/receipt.md). PNG journeys: `OK (1 test)` on both APIs. PDF artifacts: 6,420 bytes / `8a3c574d...` on API 26 and 6,301 bytes / `728e5615...` on API 27, both two pages and independently read back with `PdfRenderer` before Save-as. Focused controls: legacy PNG 2/2, JPEG 2/2, PDF 4/4 on each API. Legacy source control: `OrientationDecodeTest` `OK (8 tests)` on each API for alpha composition, EXIF 1-8, invalid/profile refusal, byte identity, accounting and low-bit PNG; the two strict `ImageDecoder` controls remain API 28+.

### Remaining limits

- The system Save-as picker was not observed on API 26/27; the app-side publication/readback after the picker and the share chooser are not claimed there.
- Profiled/HDR legacy import remains refused until legacy conversion is measured.
- Every source imported on API 26/27 carries the `android-bitmapfactory-v1` identity and is intentionally non-portable to API 28+; `SourceDecoder` refuses the fingerprint change with `source_conversion_unavailable` and requires an explicit re-import/re-decode migration.
- API 26/27 `BitmapFactory` cannot reject a container-valid PNG whose compressed stream is corrupt; the strict `ImageDecoder` control is API 28+ only. Container, CRC, dimension and declared-color checks still apply.
- No release, publication, signing, physical-device, thermal or performance acceptance.
- Independent review of this API 26/27 slice: **PASS WITH LIMITATIONS** (0 Critical, 2 Important, several Minor). Both Important conditions are fixed: the portable policy carries the codec family, and the legacy non-portability text plus the `OrientationDecodeTest` source control are recorded. See [review dispositions](../../../validation/reviews/t11-api26-27-readback-review-dispositions.md).

## Scope and verdict

PNG is now a first-class still-image format for the named album export path. A single reviewed page is a direct `.png`; multiple reviewed pages are an ordered ZIP of `.png` members. Names, MIME, frozen page order, reviewed metadata, the journal, Save as, FileProvider share/revocation and cancellation follow the existing JPEG/ZIP path. The final raster is opaque sRGB: source alpha is composited to white at import, and the closed PNG is independently decoded and compared exactly to the rendered RGB. The API 28 platform encoder's benign `sBIT` chunk is accepted only in its bounded 3/4-byte, 1..8 form; other unreviewed carriers stay refused.

The API 26/27 PDF readback row is **not closed**. The available ARM64 API 26/27 AVDs failed to boot on this x86_64 Windows host, LDPlayer 9.5.39.0 is API 28 only, and no physical device was used. `AlbumPdf.readbackSupported` therefore stays at API 28 and the dialog hides PDF on API 26/27. The legacy API-level gate is host-tested; the API 26/27 PDF writer, readback and share were not run and have no legacy-device evidence.

> The 10 December continuation at the top of this handoff supersedes this blocker paragraph: the legacy AVDs booted, and the PNG journeys plus PDF generation/`PdfRenderer` readback passed. Only the system Save-as picker remains blocked.

Receipt: [PNG/API 26-27 receipt](../../../validation/ui/t11-png-api26-receipt.md). Existing PDF receipt: [ordinary PDF/share](../../../validation/ui/t11-pdf-share-receipt.md).

## Journeys and evidence

| ID | Start -> action | Expected outcome | Observed | Status |
| --- | --- | --- | --- | --- |
| P1 | Album -> Export album -> PNG -> Create export | Ordered ZIP of PNG members, exact colors and opacity | `<title>_1.png`/`<title>_2.png` at 1024x640 and 576x1024; alpha 255; red/green centres; `OK (1 test)` 5.926 s | Device pass, LDPlayer API 28 |
| P2 | Selected page -> Export selected -> PNG | Direct `.png`, no JPEG quality chips | `image/png` `<title>_2.png` at 576x1024; alpha 255; green centre | Device pass |
| P3 | PNG codec controls | Alpha, color, metadata, CRC, wrong-pixel and cancellation boundaries | `OrdinaryPngExportTest` `OK (18 tests)` 0.141 s | Device pass |
| P4 | Existing PDF/share journey | Unchanged API 28 PDF verification and provider lease | `OK (1 test)` 9.651 s | Device pass |
| P5 | API 26/27 AVD | PDF readback and share on legacy API | No boot: `qemu-system-aarch64: PCI bus not available for hda`; no serial or test | Blocked, no evidence |
| P6 | Real third-party destination, representative pages, performance/accessibility | Separate gates | Not run here | Not run |

## Host checks

Data 1,493 tests, image 345 tests (one known `UvDocCpuParityTest` skip) and app 436 tests, all 0 failures/0 errors. Lint was not rerun for this slice. The focused new cases cover PNG names, container MIME, format selection, named PNG settings, ZIP member order, PDF gate levels, and `sBIT` acceptance/refusal.

## API 26/27 blocker

Official `system-images;android-26;google_apis;arm64-v8a` and `system-images;android-27;google_apis;arm64-v8a` were installed. One AVD was created and launched both headless and windowed; QEMU exited before Android boot with the PCI/hda error above. The AVD was deleted and both images were uninstalled. An x86_64 image cannot install the arm64-v8a app APK without ARM translation. The exact images, attempts and cleanup are in the receipt. No API 26/27 PDF claim is made.

## Allocator record reconciliation

An earlier draft of this handoff reported that the index-2 test guest had overwritten the sibling release-models guest's data. That claim is retracted. The release record `%LOCALAPPDATA%\agent-emulators\ldplayer\agent-pristinepage-release-models-5a9501ba920c.json` records `state: removed` at `2026-12-09T23:15:23.1884442Z`, `shutdown_verified: true`, `evidence_saved: true` and `retirementReceipt` at the sibling worktree path `release-models-signing/.local-evidence/release-models-signing-<receipt-id>/guest-retirement.txt`. That retirement receipt records `vms_leidian2_exists=False` and `free_delta=3159220224`, so the release guest was already absent before this worker's `ldconsole add`. This worker's own record `%LOCALAPPDATA%\agent-emulators\ldplayer\agent-pp-export-api28-ab210260.json` was removed at `2026-12-09T23:28:10.7314019Z`; its later `vms/leidian2/data.vmdk` was the test guest's own disk. No release data or evidence was lost.

The legitimate lesson is to read the allocator record and retirement receipt before `ldconsole add`; a prior `list2` observation or remembered index is not current ownership. The test guest was stopped, removed, and its storage absence verified. Do not treat the index-2 guest history as a product result.

## Open items and next observations

- API 26/27 PDF readback: exact ARM64 AVD or a verified ARM64-capable backend; then run the PDF/share journey and the writer/readback control before changing the gate.
- PNG below API 28: not implemented; a different strict readback path would need its own evidence and contract.
- Real third-party destination, picker-returned URI/`createDocument`, short-write/revoked-grant, representative fidelity, performance/accessibility and release gates remain separate.
- PNG-specific Save as and FileProvider share/revocation were not separately exercised. The generic publication/provider paths are format-agnostic, the `.png` provider allowlist is host-tested, and the PDF device journey exercises the same lease/readback path; the grouped T-11 summary is not per-format device evidence.
- Independent export/persistence review: **PASS WITH LIMITATIONS - 0 Critical, 0 Important, 4 Minor**; M-1 fixed at `ddaf010c`, M-2/M-3 corrected, M-4 documented. See [review dispositions](../../../validation/reviews/t11-png-api26-review-dispositions.md). No release acceptance follows.
