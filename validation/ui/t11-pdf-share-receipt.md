# T-11 ordinary album PDF and share - device receipt

Date: 2026-12-09. Candidate: `feat/t11-pdf-share` at `d06778e2bc244d037e6d1c7cae419e583d054bf5`, based on `main` `65d5345d15badc2bd45ee4e6c96878f706c1f25a` (0.17.1, code 36). The source build is 11 commits above the base.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,113,559 | `9af62158b9fb01c70921cd2982b8059a971df4492c3cc85296e6990aff1da9a5` |
| Debug Android test | 6,624,765 | `e8752b9e3c9da8d40eff5eaca49b68ccbcad4c252b13de68a9d16fdf1deecdca` |
| Image self-target profile test | 42,866,120 | `e7a3914e82edebd99b80fa385786d167572b9c98610d95885f86a80bd4155fa8` |

The app and test pair was copied to the local digest-addressed store before the device run; the image test APK was copied before the profile run. The runner re-read each installed `base.apk` hash and required the exact instrumentation registration. The app pair and the image self-target pair share the test package name, so each runner removes the other target first.

## Target

One exclusively claimed agent-created LDPlayer 9 guest, `agent-pristinepage-t11-d1dd1faa96a4`, index 2, serial `emulator-5558`, Android 9 / API 28, x86_64 with ARM64 translation. `ActivityManager.memoryClass` reports 192; the application ledger is therefore 96 MiB. The allocator recorded the claim and released it after both original processes exited.

## Results

| Case | Command | Result |
| --- | --- | --- |
| Ordinary album PDF and provider share | `app.pristinepage.AlbumExportJourneyTest#ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider` | `OK (1 test)` |
| Mixed-aspect PDF writer profile, three cycles | `app.pristinepage.image.export.AlbumPdfExportTest#recordMemoryThroughRepeatedMixedAspectCandidateWritesAndReadback` | `OK (1 test)` |

The app journey opened Export album for a synthetic two-page album, selected PDF, created and verified the private artifact, and independently rendered it: 2 pages in the requested order at 512×320 and 288×512 points, with the expected red/green fills and white off-centre marks. The PDF is 6,301 bytes, SHA-256 `ae7264254a2b0b920e5be1f082a7acd8a24bbf1bc0c7950d909315a75d9e6524`. Save as and Share were offered as enabled. Share copied exactly those bytes to `shared-exports/<id>/<name>.pdf`, recorded the durable lease, returned the same display name and byte count through the FileProvider, served the same 2-page PDF, refused a write-mode open, and after Stop sharing refused new reads while deleting the copy. The chooser was started and dismissed without selecting a recipient.

The profile used the measured 2,097,152-pixel boundary (1024×1024 plus 768×1360), three write/readback cycles, and a 64 MiB ledger. The charge was 50,266,112 bytes; process-lifetime peak RSS was 120,452 kB from a 99,176 kB baseline; the PDF was 6,282,649 bytes. The box-average readback agreed with the platform renderer at every scale (mean channel error 0.00 at natural, 0.13 at half, 0.28 at quarter and 0.38 at eighth; maximum one level). A six-page COMPACT request (4,718,592 px) is refused by the explicit aggregate envelope before allocation.

## Defect found and fixed

The first native probe wrote a correct noise PDF and then failed readback with `export_pdf_page_pixels`. The old compact oracle downsampled with a Canvas bilinear filter while the renderer uses an area filter; on incompressible noise the two disagree far beyond the strict tolerance. The diagnostic rendered the same page at natural, half, quarter and eighth scale and compared each with a box average of the source; the results above identified the oracle, not the PDF, as the failing component. `AlbumPdf.sampleSource` now renders the placed page at its natural 2 px/point size, including white margins, and area-averages that page to the existing 128-edge compact sample. The API 28 profile and the app journey both pass with that oracle.

Two harness failures preceded the passing journey and are retained as evidence, not product failures: the new method initially inferred a nullable return and JUnit rejected it as not void, and the PDF chip was clicked while the review dialog was still loading, so a disabled chip ignored the click.

## Host checks

The code candidate passed strict offline `:core:test :test-fixtures:test :data:testDebugUnitTest :image-android:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug` (137 tasks, 3m11s): 2,649 JVM tests, 0 failures, 0 errors and one known `UvDocCpuParityTest` skip. Lint reports 0 errors, 31 warnings and 1 hint; none is specific to the PDF changes. The new `AlbumPdfAdmissionTest` is 5/5, covering admission, the six-page aggregate refusal, the edge refusal, the ledger refusal and the settings-profile refusal. Both APK builds used the offline, strict dependency-verification invocation.

## Admission and capacity

- Envelope: 1 to 12 pages, maximum page edge 1440 px, aggregate 2,097,152 px. The measured profile is the evidence for that boundary; the six-page COMPACT case is intentionally refused.
- Admission computes the writer plus readback charge and refuses `export_pdf_budget` when the shared image ledger cannot hold it. `prepare` renders each frozen page through the ordinary coordinator and holds the writer until native close.
- Pixel readback is accepted on API 28 and later. API 26/27 refuse `export_pdf_readback_api`, and the dialog does not offer PDF there. API 26/27 were not measured.
- The profile test used a 64 MiB ledger; the app's API 28 ledger is 96 MiB. The ordinary two-page COMPACT export (1,245,184 px, about 33 MiB charge) passed together with the renderer on that ledger.
- Large albums at the selected size are a normal resource refusal with the dialog's capacity note: "PDF export supports up to 12 pages and about 2 million pixels in total. Choose a smaller image size or fewer pages if this album is refused."

## Version

The slice adds a user-visible format and sharing capability with no schema or dependency change. The chronological SemVer recommendation is **0.18.0** with Android version code **37**.

## Limits

- Selected album PDF export uses the same code path but has no dedicated device witness; the Selected album export row remains separate.
- No external Save as destination was committed and no share recipient was selected. The accepted JPEG/ZIP local Save as evidence covers the shared publication path; the chooser was only started and dismissed.
- No representative document or photograph, text/stroke edge fidelity, large-album integration, PDF cancellation/interruption, API 26/27, performance/thermal, TalkBack or large-font export controls, release signing, rights or publication acceptance.
- The product readback compares a compact area sample, not every pixel; the natural-scale diagnostic was exact for the noise page, but the admitted oracle remains a bounded integrity check.
- Descriptors opened before share revocation can remain readable by their holder; the provider blocks new opens and queries. That contract is unchanged.
