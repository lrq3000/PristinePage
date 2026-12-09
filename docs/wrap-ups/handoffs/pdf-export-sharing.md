# PDF export and provider share - handoff

Date: 2026-12-09. Branch: `feat/t11-pdf-share`. Base: `main` `65d5345d15badc2bd45ee4e6c96878f706c1f25a` (0.17.1, code 36). Code candidate: `d06778e2bc244d037e6d1c7cae419e583d054bf5`; documentation follows it. Application APK 255,113,559 bytes, SHA-256 `9af62158b9fb01c70921cd2982b8059a971df4492c3cc85296e6990aff1da9a5`; test APK 6,624,765 bytes, SHA-256 `e8752b9e3c9da8d40eff5eaca49b68ccbcad4c252b13de68a9d16fdf1deecdca`; image self-target profile APK 42,866,120 bytes, SHA-256 `e7a3914e82edebd99b80fa385786d167572b9c98610d95885f86a80bd4155fa8`.

## Scope and verdict

**T-11's ordinary-album PDF row and the FileProvider/share row are closed for feature validation on one LDPlayer API 28 guest.** A synthetic two-page album exported through the ordinary UI to a verified image-only PDF; the test independently rendered both pages in order at the expected mixed-aspect sizes. The app created a share copy of exactly those bytes, served them through the existing durable FileProvider lease, and refused new reads after Stop sharing. The bounded writer profile also passed at the measured 2,097,152-pixel envelope.

This is not release acceptance. Selected album export, external destinations, API 26/27, representative-page fidelity, performance, accessibility, signing, rights and publication remain open as stated below.

Receipt: [t11-pdf-share-receipt.md](../../../validation/ui/t11-pdf-share-receipt.md). Raw transcripts, the exported and provider-read PDFs, receipts and shutdown manifests are retained in the project's local evidence store, not in Git.

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| P1 | Album -> Export album -> PDF -> Create export | Verified private image-only PDF in the journaled named-export store; requested page order and aspect | `OK (1 test)`; PDF SHA-256 `ae726425…`; 6,301 bytes; 2 pages | Device pass |
| P2 | Open the private PDF independently | Pages 1 and 2 are 512×320 and 288×512 points with the expected fills and marks | `PdfRenderer` at natural 2× in the test | Device pass |
| P3 | Save as | The verified PDF is offered to the accepted local Save as path | Button enabled; the private bytes are the exact artifact | Partial - no destination committed |
| P4 | Share | The app copies the exact PDF, records a durable lease and returns a readable FileProvider URI | Provider copy SHA-256 equals the private PDF; display name and byte count match | Device pass |
| P5 | Chooser | The system chooser opens without a recipient being selected | Chooser started and dismissed; `chooserDismissed=true` | Device pass |
| P6 | Write-mode provider open | A read-only share refuses writes | `openFileDescriptor(uri, "rw")` refused | Device pass |
| P7 | Stop sharing | New reads and metadata queries fail; the share copy is deleted; the UI returns to ready | `shareRevoked=true`; file absent; provider open refused | Device pass |
| P8 | Capacity and readback | 2.09 MP mixed-aspect profile passes; 6 COMPACT pages refuse; API 26/27 refuse | Three-cycle profile `OK (1 test)`; 5 admission tests; `export_pdf_envelope` / `export_pdf_readback_api` | Pass / bounded |
| P9 | Selected album PDF | Same code path, dedicated witness | None | Not run - separate row |
| P10 | External destination or real recipient | A chosen document provider or receiving app gets the file | None | Not run - separate row |
| P11 | Real document pages, cancellation, interruption | Current PDF bytes survive and recover | None | Not run |

## Confirmed defects and dispositions

- **Fixed:** the compact readback oracle downsampled with a Canvas bilinear filter while `PdfRenderer` uses an area filter, so a correctly written noise PDF was refused as `export_pdf_page_pixels`. The diagnostic compared natural, half, quarter and eighth scales with box averages: mean channel error 0.00, 0.13, 0.28 and 0.38, maximum one level. `AlbumPdf.sampleSource` now renders the placed page at natural 2 px/point and area-averages it to the 128-edge sample. The 2.09 MP profile and the app journey pass with it.
- **Harness only:** the new test method inferred a nullable return and JUnit rejected it as not void; the PDF chip was then clicked while the review dialog was still loading, so the disabled chip ignored it. Both were corrected with an explicit `Unit` return and a condition wait; neither was a product defect.
- **Inherited documentation note:** the T-05 acceptance summary line in `docs/specs/TODO.md` still said the camera row was open although T-05 was integrated. The T-11 documentation commit corrects that summary to accepted with the T-05 receipt link. No code or evidence changes.

## Open unknowns and return triggers

- **Selected album PDF export:** the same `AlbumExportViewModel` and encoder path handles a selected page set, but no dedicated device journey ran. Return when the Selected album export row is claimed; reuse this receipt's APK pair only if the source is unchanged, otherwise build a new pair and run one selected-album PDF journey.
- **External destinations:** no document provider or share recipient was selected, so the destination-specific behavior is unverified. The accepted JPEG/ZIP local Save as evidence covers the shared publication code. Return with an authorized local provider target and one PDF Save as write/readback.
- **API 26/27:** PDF readback was not measured there; the app refuses `export_pdf_readback_api` and does not offer the format. Return with an authorized API 26/27 target and the same profile plus one app journey.
- **Capacity beyond 2,097,152 px:** six COMPACT pages are refused by the explicit envelope. Raising it requires a larger measured profile and an integrated multi-page app export, not a coefficient change alone. Return when a common album needs more than two COMPACT 4:3 pages; cost is one profile run plus one app journey.
- **Representative fidelity and performance:** the pages are synthetic solid fills with marks and the profile uses noise; text/stroke edges, real photographs, thermal behavior and latency are not established. Return before any fidelity or release-quality claim.
- **Accessibility:** TalkBack and large-font operation of the PDF chips, capacity note, Save as and Share controls was not exercised. Return with the accessibility journey before that acceptance.
- **PDF cancellation/interruption:** the journal and recovery paths are shared with JPEG/ZIP, but no PDF-specific cancellation or process-death witness exists. Return before claiming PDF recovery.
- **Direct Save as launch/write:** the button was enabled and the private bytes were ready; the launch/cancel and destination copy were not exercised for PDF. The accepted JPEG/ZIP Save as evidence covers the same publication path.

## Progress line

`L6 complete -> T-11 ordinary PDF and provider share closed / target met | works: two-page COMPACT PDF from the ordinary UI, independent 2-page render, exact private bytes, FileProvider metadata/read/share and revocation | found: compact readback oracle used a bilinear filter and refused a correct noise PDF | fixed and verified: box-average sampling, 2.09 MP three-cycle profile, five admission tests, exact app journey | unresolved: Selected album export, external destinations, API 26/27, representative fidelity/performance/accessibility/release [documented limits] | evidence: one API 28 guest with the exact APK pair and profile APK above; budget used: one warm guest across five device runs | next: lead integrates; then the remaining T-11 rows or T-12 as decided`

## Version

The slice adds a user-visible format and sharing capability with no schema or dependency change. The chronological SemVer recommendation is **0.18.0** with Android version code **37**.

## Integration

The branch is local and not pushed or merged. The app pair and the image profile APK are retained by digest; the receipt, this handoff and the TODO rows are the public record. The lead integrates and decides whether the remaining T-11 rows stay open or move to a later slice.
