# T-11 PNG export and API 26/27 PDF readback attempt - device receipt

Date: 2026-12-10. Branch: `feat/export-png-api26`. Code candidate: `ddaf010cb14374f72b5196d8cbcff0852116195c` (the tested initial code is `62211e3e98c56e7e8c3d938d39d7962ff009bc01`; `ddaf010c` adds only the review's `sBIT`-before-`PLTE` strictness, its container tests and a comment correction), based on `main` `b8bcc94c4d40b4dbb4aecce655a13f42fde0352a`. This receipt covers the PNG single/multi-page export journey, the existing API 28 PDF/share journey, the PNG codec controls, and the unsuccessful API 26/27 AVD attempt.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,283,499 | `573af07827843c2c9c6462dd5cb5945100dee1a674abbe7035a7b5c76df34c18` |
| Debug app test | 5,387,014 | `6077624262e31e365aa8f1e5722d27c61b7c4c7776be43c321c90d3b0be59731` |
| Image self-target test | 42,888,523 | `128b16268c5c28fb016df54121b1fd9bf3bcc6a65a2710722f0b0173d06b2ed0` |

The installed application `base.apk` was re-read from `/data/app/app.pristinepage.debug-rdD2m_rh9MZSMX_PF3jPRw==/base.apk` and matched `573af078...`. The final app test APK was installed for the PNG/PDF journeys; the image self-target test APK was installed separately for the PNG codec class and matched `128b1626...` on the device. Both test APKs share the `app.pristinepage.debug.test` package, so each replaces the other target.

## Target

One agent-created LDPlayer 9 guest, `agent-pp-export-api28-ab210260`, index 2, serial `emulator-5558`, Android 9 / API 28, `ro.product.cpu.abilist=x86_64,x86,arm64-v8a,armeabi-v7a,armeabi`, fingerprint `Android/graceltexx/gracelte:9/PQ3A.190705.09211140/G9700FXXU1APFO:user/release-keys`. The application reports `0.18.0-debug`, version code 37, minSdk 26, targetSdk 36. The guest was launched with `basicSettings.adbDebug=1`; the first transport was `offline` and one serial-scoped `adb reconnect` produced `device`. A stale NAT rule and missing ADB bridge were repaired with the exact `LdNatNetwork2` engine and relaunch; no global ADB reset was used.

## Results

| Case | Command | Result |
| --- | --- | --- |
| PNG single and multi-page UI journey | `app.pristinepage.AlbumExportJourneyTest#pngSingleAndMultiPageExportsKeepPngMembersAndOpaqueColor` | `OK (1 test)`, 5.926 s |
| Existing PDF and FileProvider/share journey | `app.pristinepage.AlbumExportJourneyTest#ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider` | `OK (1 test)`, 9.651 s |
| PNG codec controls (alpha, color, metadata, CRC, wrong pixels, cancellation) | `app.pristinepage.image.export.OrdinaryPngExportTest` | `OK (18 tests)`, 0.141 s |

The PNG journey used a synthetic two-page album with 1280x800 red and 720x1280 green pages and a white off-centre mark. Multi-page PNG exported a `application/zip` artifact named `<title>.zip` whose members were exactly `<title>_1.png` and `<title>_2.png` in reviewed order; both decoded at 1024x640 and 576x1024 with alpha 255 and the expected red/green centre. The single-page selected flow first showed the reviewed `<title>_2.jpg` name, then switched to PNG; the dialog showed the PNG lossless note and no JPEG quality chips, and the artifact was a direct `image/png` `<title>_2.png` at 576x1024 with alpha 255 and the expected green.

The existing PDF journey passed unchanged on API 28: the ordinary album image-only PDF was created, independently rendered in order at 512x320 and 288x512 points, shared through the exact FileProvider lease, read back with provider metadata, refused a write-mode open, and refused reads after revocation. The device run did not re-exercise the external destination or selected-subset rows; those remain covered by their separate receipts.

## Defect found and fixed

The first full PNG codec control failed because the API 28 platform encoder emitted a standard `sBIT` chunk (`Forbidden or unreviewed PNG field sBIT`). The strict container rejected it as metadata, so the first app export job failed with `UNSUPPORTED_FORMAT`. `OrdinaryPngContainer` now accepts only a bounded `sBIT`: three bytes for color type 2 or four bytes for type 6, each value 1..8. It still refuses every other unreviewed carrier, requires the chunk before IDAT, keeps the singleton rule, validates CRC, and compares every decoded pixel exactly. The app journey and all 18 codec controls passed after the fix. The test-side independent envelope audit was updated to the same narrow rule. Independent review then noted that `sBIT` must also precede `PLTE`; `ddaf010c` adds that rejection plus positive RGBA and negative container tests. That later delta is host-tested only and is stricter than the API 28 platform output, so the device journey remains valid for the unchanged exercised path. Review verdict: **PASS WITH LIMITATIONS - 0 Critical, 0 Important, 4 Minor**; [dispositions](../reviews/t11-png-api26-review-dispositions.md).

## API 26/27 PDF readback attempt

The local LDPlayer is version 9.5.39.0 and hosts Android 9 / API 28 only; it has no API 26/27 image. Official `system-images;android-26;google_apis;arm64-v8a` and `system-images;android-27;google_apis;arm64-v8a` were installed with SDK manager 11.0 and one AVD was created. Both a headless and a windowed launch on the x86_64 Windows host failed before Android boot with:

`qemu-system-aarch64.exe: PCI bus not available for hda`
`QEMU main loop exits abnormally with code 1`

The refusal under investigation was `AlbumPdf.readbackSupported` (SDK 28), an evidence gate on the private `PdfRenderer` pixel oracle, not a missing SAF/DocumentsContract branch. On API 28 the Save as path already writes through `ContentResolver.openFileDescriptor`, verifies through `ContentResolver.openInputStream`, and the share path uses the FileProvider lease; those paths were not removed or bypassed. No lower-level provider fallback was available to test without the legacy guest.

No serial reached `device`, no boot completion was observed, and no application test ran. The AVD was deleted and both system images were uninstalled. An x86_64 API 26/27 image cannot install the arm64-v8a application APK without ARM translation, and no physical device was used. The current `AlbumPdf.readbackSupported` gate therefore remains API 28 and the dialog does not offer PDF on API 26/27. This is a documented environment blocker, not a passed legacy-device result; no API 26/27 PDF claim is made.

> 10 December 2026 continuation: this blocker is historical. The documented `-qemu -machine virt` launch fix booted the official ARM64 API 26/27 AVDs. The API 26/27 PNG journeys and the PDF generation plus `PdfRenderer` readback passed. The system Save-as picker did not appear on either AVD, so the system-picker Save-as/share journey is still not claimed. Current evidence: [API 26/27 readback](../export/api26-27-readback/receipt.md).

## Host checks

Strict-offline, locked, dependency-verified host runs on this candidate:

- `:data:testDebugUnitTest`: 1,493 tests, 0 failures, 0 errors, 0 skipped.
- `:image-android:testDebugUnitTest`: 345 tests, 0 failures, 0 errors, 1 known `UvDocCpuParityTest` skip.
- `:app:testDebugUnitTest`: 436 tests, 0 failures, 0 errors, 0 skipped.

The focused new tests include `AlbumExportNamesTest`, `ExportFormatChoicesTest`, the PNG named-settings codec case, `AlbumArchiveTest` PNG order, `AlbumPdfAdmissionTest` gate cases, and `OrdinaryPngContainerTest` `sBIT` acceptance/refusal. Core and fixture modules were unchanged by this slice; their earlier evidence is not re-claimed here. Lint was not rerun for this slice. The data and app full counts are from the tested initial code `62211e3e`; the full image-android suite was rerun on final code `ddaf010c` and passed 345/0 with the same known skip, and the focused `OrdinaryPngContainerTest` passed separately.

## Allocator record reconciliation

An earlier draft of this receipt reported a data-loss collision at index 2. That inference was wrong and is retracted. The release-models allocator record `%LOCALAPPDATA%\agent-emulators\ldplayer\agent-pristinepage-release-models-5a9501ba920c.json` records `state: removed` at `2026-12-09T23:15:23.1884442Z`, with `shutdown_verified: true`, `evidence_saved: true` and `retirementReceipt` at the sibling worktree path `release-models-signing/.local-evidence/release-models-signing-<receipt-id>/guest-retirement.txt`. That receipt records `vms_leidian2_exists=False` and `free_delta=3159220224`, so `vms/leidian2` was already absent before this worker's `ldconsole add`. The worker's own record `%LOCALAPPDATA%\agent-emulators\ldplayer\agent-pp-export-api28-ab210260.json` was removed at `2026-12-09T23:28:10.7314019Z`, after allocating and using the test guest; `allocation-owner.json` records that release at `2026-12-09T23:28:10.7627449Z`. The roughly 2.94 GB `data.vmdk` observed later belonged to this worker's own guest, not to the release guest. No release data or evidence was lost.

The legitimate lesson is procedural: read the allocator record and its retirement receipt before `ldconsole add`; a prior `list2` observation or a remembered index is not current ownership. This worker's test guest was stopped, removed and its storage verified absent after the batch.

## Limits

- The 10 December continuation supersedes the earlier API 26/27 PDF limit: PDF generation and `PdfRenderer` readback now have evidence on API 26 and 27; the system Save-as picker remains unavailable on those AVDs.
- The 10 December continuation supersedes the earlier PNG API 28 limit: PNG has a BitmapFactory readback path on API 26/27 and the single/multi-page journeys pass; profiled/HDR legacy import remains refused.
- PNG-specific Save as and FileProvider share/revocation were not separately exercised. The generic publication/provider paths are format-agnostic, the `.png` provider allowlist is host-tested, and the PDF journey exercises the same lease/readback path; the grouped T-11 summary is not per-format device evidence.
- The PNG UI fixtures are opaque source images. Import-side alpha-to-white composition is covered by the existing decoder evidence, not re-exercised by this export journey; the export writer/verifier enforces opaque output and the 18 codec controls cover RGBA opacity refusal.
- No representative document/photo fidelity, performance/thermal, TalkBack/large-font, real third-party destination, production signing, rights or publication acceptance.
- The index-2 allocator sequence is reconciled above: the release guest was already removed before this worker's add, and no release evidence was lost.
