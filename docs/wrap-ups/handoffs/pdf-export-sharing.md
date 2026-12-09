# PDF export and provider share - handoff

Date: 2026-12-09. Branch: `feat/t11-pdf-share`. Base: `main` `65d5345d15badc2bd45ee4e6c96878f706c1f25a` (0.17.1, code 36). Code candidate: `d06778e2bc244d037e6d1c7cae419e583d054bf5`; documentation follows it. Application APK 255,113,559 bytes, SHA-256 `9af62158b9fb01c70921cd2982b8059a971df4492c3cc85296e6990aff1da9a5`; test APK 6,624,765 bytes, SHA-256 `e8752b9e3c9da8d40eff5eaca49b68ccbcad4c252b13de68a9d16fdf1deecdca`; image self-target profile APK 42,866,120 bytes, SHA-256 `e7a3914e82edebd99b80fa385786d167572b9c98610d95885f86a80bd4155fa8`.

Selected-subset update (9 December 2026): base `main` `eb36e634dcd056f293c22a7ee0f3f7be9b9d4ace` (0.18.0, code 37), final candidate `bf216848fa4f8516b105066ffe15d6630d26540b` (hardened tests at `91ac136f…`); app `df88703e…`, app test `ef229b5c…`, data self-target test `44172610…`. The selected subset is closed for feature validation; see [the selected subset section](#selected-subset-witness-9-december-2026), [its receipt](../../../validation/ui/t11-selected-export-receipt.md) and the [independent review dispositions](../../../validation/reviews/t11-selected-export-review-dispositions.md).

External-destination update (9 December 2026): base `main` `fd3adc45f41c30f709a4db0f52c243e8a18df6d8` (0.18.0, code 37), final candidate `80aa2f496ead5e741c2c7cab39941fb4574325e8` (code/test tree `ded7f8a6…`); app `d7972f76…`, app test `1acb461b…`. The synthetic local external-destination row is closed for feature validation; see [the external-destination section](#external-destination-witness-9-december-2026) and [its receipt](../../../validation/ui/t11-external-destinations-receipt.md). The real picker launch is verified; the destination URI is test-seeded and supplied as the Save as result, and the provider's `createDocument` path is not exercised. Real third-party destinations remain open.

## Scope and verdict

**T-11's ordinary-album PDF row, the FileProvider/share row, the selected-subset PDF/ZIP/JPEG follow-up and the synthetic external-destination row are closed for feature validation on one LDPlayer API 28 guest.** A synthetic two-page album exported through the ordinary UI to a verified image-only PDF; the test independently rendered both pages in order at the expected mixed-aspect sizes. The selected subset was separately witnessed: pages 1 and 3 were explicitly selected, a saved quarter-turn recipe was frozen, and the selected PDF, ZIP and single-page JPEG were checked against the current recipe rows, exact bytes, page order and provider lease. The bounded writer profile also passed at the measured 2,097,152-pixel envelope. The external-destination follow-up launched the real system `ACTION_CREATE_DOCUMENT` UI, verified its action/type and visible title, and delivered a test-seeded local `DocumentsProvider` URI to the production Save as result/write/readback path; DocumentsUI did not create or return the URI, and the provider's `createDocument` path was not exercised. It wrote and read back the exact ordinary and selected PDFs, exercised cancellation, an existing non-empty target and a write refusal, and selected a test-only local ACTION_SEND recipient through the real chooser.

This is not release acceptance. Real third-party providers, apps and recipients, API 26/27, representative-page fidelity, performance, accessibility, signing, rights and publication remain open as stated below.

Receipts: [ordinary PDF/share](../../../validation/ui/t11-pdf-share-receipt.md), [selected subset](../../../validation/ui/t11-selected-export-receipt.md) and [external destinations](../../../validation/ui/t11-external-destinations-receipt.md). Raw transcripts, the exported and provider-read PDFs, selected ZIP/JPEG, destination and recipient copies, receipts and shutdown manifests are retained in the project's local evidence store, not in Git.

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| P1 | Album -> Export album -> PDF -> Create export | Verified private image-only PDF in the journaled named-export store; requested page order and aspect | `OK (1 test)`; PDF SHA-256 `ae726425…`; 6,301 bytes; 2 pages | Device pass |
| P2 | Open the private PDF independently | Pages 1 and 2 are 512×320 and 288×512 points with the expected fills and marks | `PdfRenderer` at natural 2× in the test | Device pass |
| P3 | Save as | The real `CREATE_DOCUMENT` picker is launched; a test-seeded local document-provider URI is delivered to the production result/write/readback path | `CREATE_DOCUMENT` picker; destination SHA equals the private PDF; 6,301 bytes; 2 pages | Device pass |
| P4 | Share | The app copies the exact PDF, records a durable lease and returns a readable FileProvider URI | Provider copy SHA-256 equals the private PDF; display name and byte count match | Device pass |
| P5 | Chooser | The system chooser opens and the synthetic local recipient is selected | `ChooserActivity`; recipient broadcast carries the exact bytes and SHA-256 | Device pass |
| P6 | Write-mode provider open | A read-only share refuses writes | `openFileDescriptor(uri, "rw")` refused | Device pass |
| P7 | Stop sharing | New reads and metadata queries fail; the share copy is deleted; the UI returns to ready | `shareRevoked=true`; file absent; provider open refused | Device pass |
| P8 | Capacity and readback | 2.09 MP mixed-aspect profile passes; 6 COMPACT pages refuse; API 26/27 refuse | Three-cycle profile `OK (1 test)`; 5 admission tests; `export_pdf_envelope` / `export_pdf_readback_api` | Pass / bounded |
| P9 | Selected album PDF | Explicit selected subset through the same measured PDF/share path | [Selected subset](#selected-subset-witness-9-december-2026): `OK (1 test)`; 2 pages, positions 1/3 | Device pass |
| P10 | Synthetic external destination and recipient | The exact ordinary and selected PDFs reach a test-seeded local document-provider URI and a locally selected ACTION_SEND recipient | [External destinations](#external-destination-witness-9-december-2026): ordinary 6,301 B and selected 6,424 B exact in both destinations; cancellation/conflict/refusal | Device pass (synthetic) |
| P11 | Real document pages, PDF cancellation/interruption | Current PDF bytes survive and recover | None | Not run |

## Confirmed defects and dispositions

- **Fixed:** the compact readback oracle downsampled with a Canvas bilinear filter while `PdfRenderer` uses an area filter, so a correctly written noise PDF was refused as `export_pdf_page_pixels`. The diagnostic compared natural, half, quarter and eighth scales with box averages: mean channel error 0.00, 0.13, 0.28 and 0.38, maximum one level. `AlbumPdf.sampleSource` now renders the placed page at natural 2 px/point and area-averages it to the 128-edge sample. The 2.09 MP profile and the app journey pass with it.
- **Harness only:** the new test method inferred a nullable return and JUnit rejected it as not void; the PDF chip was then clicked while the review dialog was still loading, so the disabled chip ignored it. Both were corrected with an explicit `Unit` return and a condition wait; neither was a product defect.
- **Inherited documentation note:** the T-05 acceptance summary line in `docs/specs/TODO.md` still said the camera row was open although T-05 was integrated. The T-11 documentation commit corrects that summary to accepted with the T-05 receipt link. No code or evidence changes.

## Open unknowns and return triggers

- **Selected album export:** closed for feature validation on 9 December 2026 by the selected PDF/ZIP/JPEG and provider-share witness in [the selected subset section](#selected-subset-witness-9-december-2026). The selected path still uses the measured PDF envelope; larger selected albums remain subject to it.
- **Synthetic external destinations:** closed for feature validation on 9 December 2026 by the [external-destination section](#external-destination-witness-9-december-2026). The provider and recipient are test-only local components; real third-party providers, cloud/network destinations and human recipients remain unverified. Return with an authorized real destination before claiming those.
- **API 26/27:** PDF readback was not measured there; the app refuses `export_pdf_readback_api` and does not offer the format. Return with an authorized API 26/27 target and the same profile plus one app journey.
- **Capacity beyond 2,097,152 px:** six COMPACT pages are refused by the explicit envelope. Raising it requires a larger measured profile and an integrated multi-page app export, not a coefficient change alone. Return when a common album needs more than two COMPACT 4:3 pages; cost is one profile run plus one app journey.
- **Representative fidelity and performance:** the pages are synthetic solid fills with marks and the profile uses noise; text/stroke edges, real photographs, thermal behavior and latency are not established. Return before any fidelity or release-quality claim.
- **Accessibility:** TalkBack and large-font operation of the PDF chips, capacity note, Save as and Share controls was not exercised. Return with the accessibility journey before that acceptance.
- **PDF cancellation/interruption:** the journal and recovery paths are shared with JPEG/ZIP, but no PDF-specific cancellation or process-death witness exists. Return before claiming PDF recovery.
- **PDF Save as launch/write:** the ordinary and selected PDF Save as launch, exact destination write/readback, cancellation, existing-name refusal and provider write refusal are covered by the [external-destination section](#external-destination-witness-9-december-2026). PDF generation cancellation/process death remains untested; the journal and recovery paths are shared with JPEG/ZIP.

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
| S10 | Synthetic external destination and recipient | The selected PDF reaches a test-seeded local document-provider URI and a locally selected ACTION_SEND recipient | [External destinations](#external-destination-witness-9-december-2026): selected PDF 6,424 B exact in both; failure paths | Device pass (synthetic) |
| S11 | API 26/27, provider/neural selected recipes, real documents, cancellation | Current selected bytes survive and recover | None | Not run - separate limits |

Confirmed defects and dispositions:

- **Test fix only:** the selected Room guard passed the document revision to `rotatePage`, whose second argument is the page's expected recipe revision; the test failed its own rotation assertion before the freeze. Corrected to the page revisions.
- **Test fix only:** the app identity query advanced its cursor to prove a single artifact and then read the ID from the exhausted cursor. The ID is captured before the advance.
- **Test fix only:** the selected batch header/export action lives in the lazy grid; selecting page 3 can scroll it out of composition. The test scrolls back to the header before reading the selection or exporting.
- **Independent-review hardening:** M1 exact source guard; M2 full recipe/hash and document-revision assertions; M3 per-page identity in the receipt and PDF/ZIP/JPEG parsing in the runner; M4 selected read-only, post-revocation metadata and derived share markers; M5 dirty-draft device gate. The review returned 0 Critical, 0 Important, 5 Minor; M1-M4 are closed and M5's failed-Done/conflict device control remains a residual minor covered by existing host state tests. See the [dispositions](../../../validation/reviews/t11-selected-export-review-dispositions.md).
- No production code, schema or dependency changed. The selected export path was already implemented; the Room guards, the hardened app journey and the independent review establish the missing feature-validation evidence.

Open limits, each with a return trigger:

- Real third-party destinations and recipients remain unexercised; the synthetic local destination/recipient is covered in [the external-destination section](#external-destination-witness-9-december-2026).
- API 26/27 PDF readback remains unmeasured and refused. Return with an authorized API 26/27 target.
- Selected exports with a provider/neural recipe, masks or accepted-degraded output are unexercised. Return before claiming those selected combinations.
- Real document/photo fidelity, text/stroke edges, selected albums beyond the 2,097,152-pixel envelope, PDF cancellation/process-death, performance/thermal and TalkBack/large-font controls remain untested.
- The full data JVM suite hit one `TemporaryFolder` cleanup failure in a different pre-existing library test on two attempts; each class passed alone. This is an environment/test-cleanup flake, not a selected-export product failure; the full data module is not claimed green on this worktree.

Progress line:

`L6 complete -> T-11 selected subset closed / target met | works: explicit pages 1+3, saved quarter turns, selected PDF/ZIP/JPEG exact bytes, frozen order/recipe identity, provider share and revocation, dirty-draft gate | found: test harness faults and five independent-review minors, no product defect | fixed and verified: two Room guards, hardened selected app journey, runner exact-source/PDF/ZIP/JPEG identity checks on the exact APKs | unresolved: real third-party destinations/recipients, API 26/27, provider/neural selected recipes, selected-folder albums, real-document fidelity, performance/accessibility/release, failed-Done/conflict device control (host-covered), data-suite temp cleanup flake [documented limits] | evidence: one API 28 guest, selected receipt and review dispositions; next: lead integrates`.

Version: no production behavior changed. The tested app remains 0.18.0/code 37. If the integration process requires a distinct build identity for the test/evidence merge, the smallest chronological bump is **0.18.1/code 38**.

## External-destination witness (9 December 2026)

Base `main` `fd3adc45` (0.18.0, code 37); final candidate `80aa2f49` (code/test tree `ded7f8a6`). Application APK 255,338,466 bytes, SHA-256 `d7972f76f76dccec1f803c9c9eb46f0398063aaf67b97b242fe2499b94429ec7`; app test 6,705,675 bytes, SHA-256 `1acb461bb66426db3c8c0a08f1dfcbff7c6e71cd4f224c706d652942fa5774a5`. Receipt: [t11-external-destinations-receipt.md](../../../validation/ui/t11-external-destinations-receipt.md); review dispositions: [t11-external-destinations-review-dispositions.md](../../../validation/reviews/t11-external-destinations-review-dispositions.md) (pending final verdict). Guest `agent-pristinepage-t11-external-635b76d5f7f9`, index 2, API 28, serial `emulator-5558`; the running `LdNatNetwork2` engine was observed at process 45648; the allocator released the claim after both original processes exited. After the review, the guest was retired by exact index 2 (`ldconsole remove --index 2`, exit 0; `vms/leidian2` absent; free space +3,409,354,752 bytes); guest 1, the base guest and the shared NAT engine were kept. The worktree build outputs were then removed (+1,397,530,624 bytes); the exact APK pair and evidence remain in the digest store and `.local-evidence`.

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| E1 | Ordinary PDF -> Save as -> local DocumentsProvider | The real `ACTION_CREATE_DOCUMENT` picker is launched; a test-seeded provider URI is supplied as the result; the exact PDF is written and read back | `OK (1 test)`; PDF 6,301 B, SHA `ae726425…`; destination SHA/bytes/pages equal | Device pass |
| E2 | Save as cancelled | No destination is created; the private export remains available | Destination names unchanged; `notice=null`; filename retained | Device pass |
| E3 | Save as to an existing non-empty target | The app refuses to overwrite; the existing bytes remain | `PARTIAL_OUTPUT`; seeded bytes unchanged | Device pass |
| E4 | Save as with a provider write refusal | The app reports a partial external result and retains the private export | `PARTIAL_OUTPUT`; destination 0 bytes; later share uses the same PDF | Device pass |
| E5 | Ordinary PDF -> Share -> system chooser -> local recipient | The real chooser selects the test recipient; the recipient reads the FileProvider URI | Recipient broadcast: 6,301 B, same SHA, display name and FileProvider URI | Device pass |
| E6 | Selected PDF -> Save as -> local DocumentsProvider | The selected PDF reaches the same real picker launch and test-seeded provider URI/write/readback path | PDF 6,424 B, SHA `6e9b4a0d…`; 2 pages 320×512 and 512×288; destination exact | Device pass |
| E7 | Selected identity | Positions 1/3, page IDs, recipe revisions/hashes and outputs match the frozen selection | Receipt identity/current rows; `pdfIdentity` 2 rows | Device pass |
| E8 | Selected PDF -> Share -> local recipient | The real chooser selects the recipient for the selected PDF | Recipient broadcast: 6,424 B, same SHA | Device pass |
| E9 | Selected ZIP/JPEG and dirty gate | ZIP members and JPEG match the selected recipes; a dirty draft disables export | ZIP 9,962 B, `…_1.jpg`/`…_3.jpg`; JPEG 4,649 B; `dirtyDraftExportDisabled=true` | Device pass |
| E10 | Provider/control boundary | The protected provider is seeded by a test-UID service that grants the URI to the app; the app never receives a DocumentsUI-created URI | Cross-UID grant; app eligibility/write/readback/refusal; app APK has no export provider | Device pass (test harness) |

Confirmed defects and dispositions:

- **Test harness only:** a `DocumentsProvider` declared without `MANAGE_DOCUMENTS` crashed its test process; a provider in the debug app then failed the cross-UID write-grant check; the final design keeps the provider in the test APK and uses a test-UID bound `Messenger` service to seed it and grant the URI to the app. The app's production path was not changed.
- **Test harness only:** the Save as picker evidence initially polled the transient `launch` intent, then relied on the stable `waitingForTarget` state plus the real DocumentsUI `CREATE_DOCUMENT` line and visible filename. The chooser tap initially hit the list rather than the row, then retried while the chooser stayed foreground. The witness pull created the parent directory only; the final runner creates `witness/ordinary` and `witness/selected`.
- **Selected ZIP hash:** the selected PDF and JPEG bytes match the prior selected receipt; the ZIP container hash is run-specific because the writer timestamps the archive. The member names, JPEG bytes, order and dimensions are the stable selected identity.
- **Review correction (documentation only):** the real picker was launched, but the destination URI was test-seeded and injected; DocumentsUI did not create or return it, and the provider's `createDocument` path was not exercised. Earlier draft wording that implied a picker-selected URI is corrected here and in the receipt/TODO.

Open limits:

- Real third-party providers, apps and recipients, cloud/network destinations and human receipt are unexercised; only the test-only local components are closed.
- The picker-returned URI and the provider `createDocument` path are not exercised; the destination is PDF-only, and the selected ZIP/JPEG remain local artifacts.
- The visible filename was matched by text search rather than isolated to the filename `EditText`; the raw `EXTRA_TITLE` is not read and no picker screenshot/hierarchy is retained.
- Short-write, close/readback failure, revoked grant/permission loss and partial external copy are not exercised; the tested refusal is an open refusal. Conflict non-destructiveness uses a non-truncating provider.
- The test-only control service and recipient are exported without a permission; they exist only on the controlled disposable guest. The test APK was built at `ded7f8a6` and the runner head is `80aa2f49` (identical test code); the app inputs are `fd3adc45`.
- API 26/27 PDF readback, representative document/photo fidelity, selected albums beyond the 2,097,152-pixel envelope, PDF generation cancellation/process death, performance/thermal and TalkBack/large-font controls remain untested.
- The test-only provider/control service/recipient are harness evidence, not production hardening. No production provider, route, schema, dependency or release source changed.
- The full data JVM suite retains the previously documented environmental `TemporaryFolder` cleanup flake.

Independent review: **PASS WITH LIMITATIONS - 0 Critical, 1 Important, 8 Minor** on `80aa2f49`. The Important was the public claim that DocumentsUI selected and returned the URI; the underlying SAF write/readback evidence is retained, and the claim is corrected here and in the receipt/TODO. The eight Minor limits and dispositions are in [t11-external-destinations-review-dispositions.md](../../../validation/reviews/t11-external-destinations-review-dispositions.md). No production or test behavior changed by the documentation correction.

Progress line:

`L6 complete -> T-11 synthetic external destinations closed / target met | works: real CREATE_DOCUMENT picker launch plus test-seeded provider URI, exact destination write/readback, cancellation, existing-name and write-refusal behavior, selected identity, real chooser to a local recipient, selected ZIP/JPEG | found: test-only provider permission/grant/chooser/witness-pull harness defects and one Important documentation claim, no product defect | fixed and verified: test-UID provider/control service, picker-state evidence, chooser row retry, witness directories, exact APK pair and runner checks; corrected picker-returned-URI claim | unresolved: real third-party destinations/recipients, picker-returned URI/createDocument, PDF-only external coverage, short-write/revoked grant, API 26/27, representative fidelity, PDF cancellation/process death, performance/accessibility/release, data-suite temp cleanup flake [documented limits] | evidence: one API 28 guest, external-destination receipt and durable evidence copy; review PASS WITH LIMITATIONS (0 Critical, 1 Important corrected, 8 Minor); next: lead integrates`.

## Integration

The ordinary PDF/share branch was integrated at `main` `eb36e634` (0.18.0/code 37). The selected-subset branch `feat/t11-selected-export` is local and not pushed or merged. The external-destination branch `feat/t11-external-destinations` is also local and not pushed or merged; its app/test APKs are retained by digest, its receipt, the external section and the review dispositions are the public record, and the index-2 guest and worktree build outputs were retired after the evidence. The lead integrates and decides whether real third-party destinations, API 26/27 and the other documented limits move to a later slice.
