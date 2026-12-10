# API 26/27 export readback evidence

Candidate: `feat/export-png-api26` at product code tip `6edbab4a` (initial API 26/27 implementation `922c019a`, review fixes `6edbab4a`), merged onto `main` `9b2f598f` at `46faffdc`. Evidence/docs tip: `5ffecf6b` plus the final pin correction. Integration candidate version: **0.20.0 / code 39**; the device evidence was captured on 0.19.0 / code 38, and the merge adds no product-code rewrite. No release, publication, signing, physical-device, thermal or performance acceptance is claimed.

Scope: single/multi-page PNG export, PDF generation and `PdfRenderer` readback, PNG/JPEG/PDF readback controls, and the Save-as/share publication path on official `google_apis` ARM64 API 26 and API 27 Android Studio AVDs.

## AVDs

Both AVDs were created from `system-images;android-26;google_apis;arm64-v8a` and `system-images;android-27;google_apis;arm64-v8a` and launched one at a time with the documented QEMU workaround:

```text
emulator -avd <name> -sysdir <sdk>/system-images/android-<26|27>/google_apis/arm64-v8a -port <5562|5560> -gpu swiftshader_indirect -accel off -memory 4096 -cores 4 -no-snapshot -no-boot-anim -no-audio -no-window -qemu -machine virt
```

`-no-window` was added for the headless agent session; all other flags are the documented configuration. Exact serial properties are in `api26-avd-properties.txt` and `api27-avd-properties.txt`:

| API | sdk | abi | sys.boot_completed | pm path android |
| --- | --- | --- | --- | --- |
| 26 | 26 | arm64-v8a | 1 | `package:/system/framework/framework-res.apk` |
| 27 | 27 | arm64-v8a | 1 | `package:/system/framework/framework-res.apk` |

API 26 fingerprint: `google/sdk_gphone_arm64/generic_arm64:8.0.0/OSR1.180418.028.A3/10734686:userdebug/dev-keys`. API 27 fingerprint: `google/sdk_gphone_arm64/generic_arm64:8.1.0/OSM1.180201.044.D3/10734665:userdebug/dev-keys`.

## Results

| Journey | API 26 | API 27 | Evidence |
| --- | --- | --- | --- |
| PNG single/multi-page export through the app dialog and SAF-free private artifact readback | PASS, `OK (1 test)` | PASS, `OK (1 test)` | `api26-png-journey.log`, `api27-png-journey.log` |
| PDF generation and `PdfRenderer` page/color readback inside the app journey | PASS before the Save-as stage | PASS before the Save-as stage | `api26-pdf-artifact.pdf`, `api27-pdf-artifact.pdf`, `api26-pdf-picker-failure.log`, `api27-pdf-picker-failure.log` |
| PDF Save-as through the system `ACTION_CREATE_DOCUMENT` picker | BLOCKED: picker not observed | BLOCKED: picker not observed, `com.android.systemui` ANR | `api26-pdf-picker-failure.log`, `api27-pdf-picker-failure.log` |
| PDF share through the system chooser | not reached (blocked behind Save-as) | not reached (blocked behind Save-as) | same logs |
| Legacy PNG opaque-sRGB writer/verifier control | PASS, `OK (2 tests)` | PASS, `OK (2 tests)` | `api26-LegacyPngReadbackTest.log`, `api27-LegacyPngReadbackTest.log` |
| JPEG writer/readback control | PASS, `OK (2 tests)` | PASS, `OK (2 tests)` | `api26-AlbumJpegExportTest.log`, `api27-AlbumJpegExportTest.log` |
| PDF writer/readback control | PASS, `OK (4 tests)` | PASS, `OK (4 tests)` | `api26-AlbumPdfExportTest.log`, `api27-AlbumPdfExportTest.log` |
| Legacy source decode control (alpha, EXIF 1-8, invalid/profile refusal, accounting) | PASS, `OK (8 tests)` | PASS, `OK (8 tests)` | `api26-OrientationDecodeTest.log`, `api27-OrientationDecodeTest.log` |

## Capture point

The PNG/PDF journeys and the focused PNG/JPEG/PDF export controls were captured on the merged product code after `46faffdc`, before the review fix `6edbab4a`. That fix changes the portable source policy, the legacy non-portability comment and a stale verifier annotation; it does not change the PNG/PDF writer, readback or publication paths. The `OrientationDecodeTest` legacy source control was rerun on `6edbab4a` on both APIs and passed 8/8 each.

## PDF artifacts

The app generated each PDF with its own `AlbumPdf` writer, verified the complete raster readback with `PdfRenderer` (two pages, 512x320 and 288x512, opaque page colors and a white off-center mark), and exposed the private artifact row as `READY` with verification `NAMED_ALBUM_READBACK_V1`. The exact private bytes were copied from the app's store:

| API | bytes | pages | SHA-256 | file |
| --- | --- | --- | --- | --- |
| 26 | 6420 | 2 | `8a3c574d7f073fa0408fb1e98a56db8e5dc25ce4f3005299116b24efc9b5cad1` | `api26-pdf-artifact.pdf` |
| 27 | 6301 | 2 | `728e5615be45b7c83a60d0faaf831d0537d374a9d7814667c475feddf557f613` | `api27-pdf-artifact.pdf` |

These are synthetic two-page PDFs produced by the app, not external PDF inputs. Their page sizes and colors are asserted by the journey before the Save-as stage.

## Save-as platform limitation

On both APIs the journey generated and verified the PDF, clicked Save-as, waited for `export.state.value.waitingForTarget`, and then waited for the system `ACTION_CREATE_DOCUMENT` activity. The activity was not observed:

- API 26: `java.lang.IllegalStateException: The system CREATE_DOCUMENT picker was not observed for application/pdf`.
- API 27: the same picker absence, with `mCurrentFocus=Window{... Application Not Responding: com.android.systemui}` and system UI/phone crash-loop entries in logcat.

The lightweight accessibility focus probe and throttled shell polling in `AlbumExportJourneyTest` reduced the shell pressure but did not make DocumentsUI appear. This is recorded as a platform/emulator limitation. It is not a passed Save-as journey, and the app-side publication/readback after the picker is not claimed for API 26/27. The API 28+ path keeps the real system picker and its prior evidence remains the accepted Save-as/share evidence for that environment.

## Host tests

The following focused host checks passed on the reviewed code:

```text
:data:testDebugUnitTest --tests app.pristinepage.data.DerivedFilesTest
:image-android:testDebugUnitTest --tests app.pristinepage.image.decode.LegacySourceDecodePolicyTest --tests app.pristinepage.image.export.JpegReadbackGateTest --tests app.pristinepage.image.export.AlbumPdfAdmissionTest --tests app.pristinepage.image.export.OrdinaryPngPreflightTest
:app:testDebugUnitTest --tests app.pristinepage.export.ExportFormatChoicesTest
:app:assembleDebug :app:assembleDebugAndroidTest :image-android:assembleDebugAndroidTest
```

`DerivedFilesTest.linkRefusalFallsBackToCheckedAtomicRename` simulates the API 26/27 `AccessDeniedException` from `Files.createLink` and proves the named export reaches the verified final path without weakening the exclusive lease. `LegacySourceDecodePolicyTest` covers the `android-bitmapfactory-v1` identity, profile refusal, forged API-26 ImageDecoder identity refusal, and portable-pixel policy.

## Known limits

- API 26/27 import admits only unprofiled SDR JPEG/PNG/WebP. Profiled and HDR inputs remain refused with `source_conversion_unavailable`; legacy profile conversion has not been measured.
- Every source imported on API 26/27 carries the `android-bitmapfactory-v1` identity. It is intentionally non-portable to API 28+: `SourceDecoder` refuses the fingerprint change with `source_conversion_unavailable`, and an explicit re-import or re-decode migration is required. No automatic identity rewrite exists.
- API 26/27 `BitmapFactory` cannot reject a container-valid PNG whose compressed stream is corrupt; the strict `ImageDecoder` control is API 28+ only. Container, CRC, dimension and declared-color checks still apply, and only unprofiled SDR input is admitted.
- The system Save-as picker did not appear on these unaccelerated ARM AVDs; the app-side publication/readback and share chooser were not completed on API 26/27.
- No release-quality, physical-device, thermal, OEM, performance or publication acceptance is claimed.
- The PNG and PDF artifacts are app-owned synthetic evidence; they do not prove third-party source compatibility beyond the focused format controls.

## Review

Independent review of the API 26/27 slice returned **PASS WITH LIMITATIONS** (0 Critical, 2 Important, several Minor). Both Important conditions are resolved: the portable identity now carries the codec family, and the legacy non-portability wording plus the `OrientationDecodeTest` source control are recorded (`OK (8 tests)` on API 26 and 27; the two strict `ImageDecoder` controls are API 28+). See [review dispositions](../../reviews/t11-api26-27-readback-review-dispositions.md). The residual minors and the legacy corrupt-compressed-stream limitation are documented. No acceptance beyond the scoped slice follows.
