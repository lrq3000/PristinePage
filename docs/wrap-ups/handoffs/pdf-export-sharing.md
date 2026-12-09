# PDF export and provider share - handoff

Date: 2026-12-09. Branch: `feat/t11-pdf-share`. Base: `main` `65d5345d15badc2bd45ee4e6c96878f706c1f25a` (0.17.1, code 36). Code candidate: `d06778e2bc244d037e6d1c7cae419e583d054bf5`; documentation follows it. Application APK 255,113,559 bytes, SHA-256 `9af62158b9fb01c70921cd2982b8059a971df4492c3cc85296e6990aff1da9a5`; test APK 6,624,765 bytes, SHA-256 `e8752b9e3c9da8d40eff5eaca49b68ccbcad4c252b13de68a9d16fdf1deecdca`; image self-target profile APK 42,866,120 bytes, SHA-256 `e7a3914e82edebd99b80fa385786d167572b9c98610d95885f86a80bd4155fa8`.

Selected-subset update (9 December 2026): base `main` `eb36e634dcd056f293c22a7ee0f3f7be9b9d4ace` (0.18.0, code 37), final candidate `bf216848fa4f8516b105066ffe15d6630d26540b` (hardened tests at `91ac136f…`); app `df88703e…`, app test `ef229b5c…`, data self-target test `44172610…`. The selected subset is closed for feature validation; see [the selected subset section](#selected-subset-witness-9-december-2026), [its receipt](../../../validation/ui/t11-selected-export-receipt.md) and the [independent review dispositions](../../../validation/reviews/t11-selected-export-review-dispositions.md).

## Scope and verdict

**T-11's ordinary-album PDF row, the FileProvider/share row and the selected-subset PDF/ZIP/JPEG follow-up are closed for feature validation on one LDPlayer API 28 guest.** A synthetic two-page album exported through the ordinary UI to a verified image-only PDF; the test independently rendered both pages in order at the expected mixed-aspect sizes. The selected subset was separately witnessed: pages 1 and 3 were explicitly selected, a saved quarter-turn recipe was frozen, and the selected PDF, ZIP and single-page JPEG were checked against the current recipe rows, exact bytes, page order and provider lease. The bounded writer profile also passed at the measured 2,097,152-pixel envelope.

This is not release acceptance. External destinations, API 26/27, representative-page fidelity, performance, accessibility, signing, rights and publication remain open as stated below.

Receipts: [ordinary PDF/share](../../../validation/ui/t11-pdf-share-receipt.md) and [selected subset](../../../validation/ui/t11-selected-export-receipt.md). Raw transcripts, the exported and provider-read PDFs, selected ZIP/JPEG, receipts and shutdown manifests are retained in the project's local evidence store, not in Git.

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
| P9 | Selected album PDF | Explicit selected subset through the same measured PDF/share path | [Selected subset](#selected-subset-witness-9-december-2026): `OK (1 test)`; 2 pages, positions 1/3 | Device pass |
| P10 | External destination or real recipient | A chosen document provider or receiving app gets the file | None | Not run - separate row |
| P11 | Real document pages, cancellation, interruption | Current PDF bytes survive and recover | None | Not run |

## Confirmed defects and dispositions

- **Fixed:** the compact readback oracle downsampled with a Canvas bilinear filter while `PdfRenderer` uses an area filter, so a correctly written noise PDF was refused as `export_pdf_page_pixels`. The diagnostic compared natural, half, quarter and eighth scales with box averages: mean channel error 0.00, 0.13, 0.28 and 0.38, maximum one level. `AlbumPdf.sampleSource` now renders the placed page at natural 2 px/point and area-averages it to the 128-edge sample. The 2.09 MP profile and the app journey pass with it.
- **Harness only:** the new test method inferred a nullable return and JUnit rejected it as not void; the PDF chip was then clicked while the review dialog was still loading, so the disabled chip ignored it. Both were corrected with an explicit `Unit` return and a condition wait; neither was a product defect.
- **Inherited documentation note:** the T-05 acceptance summary line in `docs/specs/TODO.md` still said the camera row was open although T-05 was integrated. The T-11 documentation commit corrects that summary to accepted with the T-05 receipt link. No code or evidence changes.

## Open unknowns and return triggers

- **Selected album export:** closed for feature validation on 9 December 2026 by the selected PDF/ZIP/JPEG and provider-share witness in [the selected subset section](#selected-subset-witness-9-december-2026). The selected path still uses the measured PDF envelope; larger selected albums remain subject to it.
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

## Selected subset witness (9 December 2026)

Base `main` `eb36e634` (0.18.0, code 37); final candidate `bf216848` (hardened tests at `91ac136f`). Application APK 255,113,563 bytes, SHA-256 `df88703e20e07d014e1e3efeda1bb5923b5713f153f27b367b40e80a7482f2e8`; app test 6,674,290 bytes, SHA-256 `ef229b5c9ef5d36923f40c06e774d2c14250acfeabe489408463dbffb86f4d91`; data self-target test 7,978,700 bytes, SHA-256 `44172610d7d58d38b2beb00d3924324cf31961a69808b840ab16ab99f7e8cecc`. Receipt: [t11-selected-export-receipt.md](../../../validation/ui/t11-selected-export-receipt.md); review dispositions: [t11-selected-export-review-dispositions.md](../../../validation/reviews/t11-selected-export-review-dispositions.md).

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| S1 | Batch grid -> long-press page 1 -> add page 3 | Explicit selected count 2; only those pages chosen | UI selected-count text; 2 page IDs | Device pass |
| S2 | Rotate selection -> Done | Both selected pages save one clockwise quarter turn; unselected pages stay q0; one document revision | Saved revision 6; page recipes q1/q0 | Device pass |
| S3 | Reopen clean selection -> selected PDF | 2 pages in positions 1/3, 320×512 and 512×288 points, exact bytes | PDF 6,424 B, SHA `6e9b4a0d…` | Device pass |
| S4 | Selected ZIP | 2 entries `…_1.jpg`/`…_3.jpg`; 640×1024 / 1024×576; exact archive | ZIP 9,962 B, SHA `134fe983…` | Device pass |
| S5 | Single selected page 3 -> JPEG | `…_3.jpg`, 1024×576, exact bytes | JPEG 4,649 B, SHA `91a67ca8…` | Device pass |
| S6 | Selection-to-export identity | Frozen rows match positions, page IDs, current recipe revisions/hashes, output sizes; mismatch positions reject | Identity records in the receipt; Room guard `OK (1 test)` | Device pass |
| S7 | Share selected PDF | Provider bytes equal the private PDF; metadata/read-only; chooser dismissed; revocation and post-revocation metadata | shared PDF SHA equal; observed markers | Device pass |
| S8 | Unselected page exclusion and later edit | Unselected page absent from the frozen rows; later unselected edit does not change them; full recipe bytes/hash checked | Room guard `OK (1 test)` | Device pass |
| S9 | Dirty-draft export gate | A selected rotation makes the draft dirty; selected export disabled; discard leaves saved artifacts | `dirtyDraftExportDisabled=true` | Device pass |
| S10 | External destination or real recipient | A chosen document provider or receiving app gets the selected file | None | Not run - separate row |
| S11 | API 26/27, provider/neural selected recipes, real documents, cancellation | Current selected bytes survive and recover | None | Not run - separate limits |

Confirmed defects and dispositions:

- **Test fix only:** the selected Room guard passed the document revision to `rotatePage`, whose second argument is the page's expected recipe revision; the test failed its own rotation assertion before the freeze. Corrected to the page revisions.
- **Test fix only:** the app identity query advanced its cursor to prove a single artifact and then read the ID from the exhausted cursor. The ID is captured before the advance.
- **Test fix only:** the selected batch header/export action lives in the lazy grid; selecting page 3 can scroll it out of composition. The test scrolls back to the header before reading the selection or exporting.
- **Independent-review hardening:** M1 exact source guard; M2 full recipe/hash and document-revision assertions; M3 per-page identity in the receipt and PDF/ZIP/JPEG parsing in the runner; M4 selected read-only, post-revocation metadata and derived share markers; M5 dirty-draft device gate. The review returned 0 Critical, 0 Important, 5 Minor; M1-M4 are closed and M5's failed-Done/conflict device control remains a residual minor covered by existing host state tests. See the [dispositions](../../../validation/reviews/t11-selected-export-review-dispositions.md).
- No production code, schema or dependency changed. The selected export path was already implemented; the Room guards, the hardened app journey and the independent review establish the missing feature-validation evidence.

Open limits, each with a return trigger:

- External destinations and real recipients are unexercised. Return with an authorized local provider target and one selected Save as write/readback.
- API 26/27 PDF readback remains unmeasured and refused. Return with an authorized API 26/27 target.
- Selected exports with a provider/neural recipe, masks or accepted-degraded output are unexercised. Return before claiming those selected combinations.
- Real document/photo fidelity, text/stroke edges, selected albums beyond the 2,097,152-pixel envelope, PDF cancellation/process-death, performance/thermal and TalkBack/large-font controls remain untested.
- The full data JVM suite hit one `TemporaryFolder` cleanup failure in a different pre-existing library test on two attempts; each class passed alone. This is an environment/test-cleanup flake, not a selected-export product failure; the full data module is not claimed green on this worktree.

Progress line:

`L6 complete -> T-11 selected subset closed / target met | works: explicit pages 1+3, saved quarter turns, selected PDF/ZIP/JPEG exact bytes, frozen order/recipe identity, provider share and revocation, dirty-draft gate | found: test harness faults and five independent-review minors, no product defect | fixed and verified: two Room guards, hardened selected app journey, runner exact-source/PDF/ZIP/JPEG identity checks on the exact APKs | unresolved: external destinations, API 26/27, provider/neural selected recipes, selected-folder albums, real-document fidelity, performance/accessibility/release, failed-Done/conflict device control (host-covered), data-suite temp cleanup flake [documented limits] | evidence: one API 28 guest, selected receipt and review dispositions; next: lead integrates`.

Version: no production behavior changed. The tested app remains 0.18.0/code 37. If the integration process requires a distinct build identity for the test/evidence merge, the smallest chronological bump is **0.18.1/code 38**.

## Integration

The ordinary PDF/share branch was integrated at `main` `eb36e634` (0.18.0/code 37). The selected-subset branch `feat/t11-selected-export` is local and not pushed or merged. The app/test/data-test APKs are retained by digest; the receipts, the selected section and the review file are the public record. The lead integrates and decides whether external destinations, API 26/27 and the other documented limits move to a later slice.
