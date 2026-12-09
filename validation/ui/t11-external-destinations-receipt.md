# T-11 external destinations - device receipt

Date: 2026-12-09. Final branch candidate: `feat/t11-external-destinations` at `80aa2f496ead5e741c2c7cab39941fb4574325e8`; code/test tree at `ded7f8a65caa8e9066ac0147a743f56caa953012`, based on `main` `fd3adc45f41c30f709a4db0f52c243e8a18df6d8` (0.18.0, code 37). Documentation follows the code candidate.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,338,466 | `d7972f76f76dccec1f803c9c9eb46f0398063aaf67b97b242fe2499b94429ec7` |
| Debug Android test | 6,705,675 | `1acb461bb66426db3c8c0a08f1dfcbff7c6e71cd4f224c706d652942fa5774a5` |

Both were copied to the local digest-addressed store before the final run and re-read by the runner from the installed `base.apk`. The app APK is the restored debug app (no export provider); the test APK carries the test-only provider, control service and share recipient. The app source inputs are the base `fd3adc45`; the test inputs are `ded7f8a6`; the runner head is `80aa2f49`, whose test code is identical to `ded7f8a6`. The runner's `run-complete.json` records `app`, `test`, `sourceCommit` and `runnerHead` above.

## Target

One exclusively claimed agent-created LDPlayer 9 guest, `agent-pristinepage-t11-external-635b76d5f7f9`, index 2, serial `emulator-5558`, Android 9 / API 28 (`x86_64` plus 32-bit and arm translation ABIs). The per-index `LdNatNetwork2` engine at process 45648 was already live and was observed, not started a second time. The allocator recorded the claim, both original runtime processes (6972 and 74880), the exact serial, and a verified shutdown. After the evidence and review, the guest was retired by exact index 2 (`ldconsole remove --index 2`, exit 0): `vms/leidian2` is absent, `list2` now shows only the base and the other session's index 1, and free space increased by 3,409,354,752 bytes. The allocator record is `removed`, `storageDeleted=true`, and points to the retirement record. Guest 1 and the shared `LdNatNetwork2` engine (process 45648) were kept; the base guest was untouched.

## Ordinary PDF: Save as and recipient

The ordinary journey selected the PDF chip, generated the verified two-page PDF, and launched the production Save as action. The system `com.android.documentsui/.picker.PickActivity` was started with `act=android.intent.action.CREATE_DOCUMENT`, `typ=application/pdf`, and the visible filename `Album PDF b80f514e-cea6-48c1-9fd0-fe541a14bb1f.pdf`. The exact picker line is retained in the receipt (`saveAsPicker`). The destination URI below is the test-seeded document URI supplied to the app's `export.result`; DocumentsUI did not create or return it, and the test provider's `createDocument` path was not exercised. The real picker launch, action/type and visible title are separate evidence.

| Step | Observed |
| --- | --- |
| Private PDF | 6,301 bytes, SHA-256 `ae7264254a2b0b920e5be1f082a7acd8a24bbf1bc0c7950d909315a75d9e6524`, 2 pages |
| Page shapes | 512x320 and 288x512 points |
| Test-seeded destination URI | `content://com.pristinepage.export.fixture.documents/document/Album%20PDF%20b80f514e-cea6-48c1-9fd0-fe541a14bb1f.pdf` |
| Destination readback | same 6,301 bytes and SHA-256; display name and size match |
| Destination pages | 2 pages, 512x320 and 288x512 points |
| Recipient | the real system chooser selected the test-only `PristinePage QA receiver` |
| Recipient bytes | same 6,301 bytes and SHA-256; name and FileProvider URI recorded |
| Share lease | provider readback, write-mode refusal, stop-sharing removal and revocation observed |

The destination and recipient artifacts are retained as `ordinary-destination.pdf` and `ordinary-received.pdf`; both are byte-identical to `export.pdf` and `shared.pdf`.

## Ordinary failure paths

- **Cancellation:** after a successful Save as, the destination list was captured; a second picker was cancelled. `notice` remained null, the destination list was unchanged, and the export filename remained available.
- **Existing non-empty target:** `conflict.pdf` was seeded with `existing destination bytes`. Save as completed with `PARTIAL_OUTPUT`; the file remained byte-identical and the private export stayed available.
- **Write refusal:** `failure.pdf` was seeded empty and the provider's next non-read open was made to fail. Save as completed with `PARTIAL_OUTPUT`; the destination stayed zero bytes, the private export stayed available, and the later recipient step delivered the same 6,301-byte PDF.

## Selected PDF: Save as, identity and recipient

The selected journey explicitly selected pages 1 and 3, saved one clockwise quarter turn through Done, reopened the clean selection, and exported the selected subset. The batch/UI revision was 6; the snapshot's `documentRevision` is asserted by the prior `RoomExportSnapshotIntegrationTest` selected guard, not reasserted by this journey. The exact selected identity in this run is:

| Position | Page ID | Recipe revision | Recipe SHA-256 | Output |
| ---: | --- | ---: | --- | --- |
| 1 | `73752546-1b2d-4a3d-a692-af7ba94fcdce` | 2 | `9e67ab212b0033fde38450374b75660f35837e5a81b2dfa47d5c8e26327360bb` | 640x1024 |
| 3 | `f05c112b-538f-4950-b13f-d7943191975c` | 2 | `b76303d362984fdfea5591df1ccf987b0ce244dc53a965ce79cae71485422c8b` | 1024x576 |

The production Save as action started the same DocumentsUI `PickActivity` with `act=android.intent.action.CREATE_DOCUMENT`, `typ=application/pdf`, and the visible selected filename. The exact picker line is retained (`selectedSaveAsPicker`). The destination URI below is again test-seeded and supplied to `export.result`; DocumentsUI did not create or return it, and the provider's `createDocument` path was not exercised.

| Step | Observed |
| --- | --- |
| Selected PDF | 6,424 bytes, SHA-256 `6e9b4a0d92a4c222842b9843a56ec7d4e1bbd5d0ee639f6c925ec88f81f08c02`, 2 pages |
| Page shapes | 320x512 and 512x288 points |
| Test-seeded destination URI | `content://com.pristinepage.export.fixture.documents/document/Selected%20export%20a13230b5-9a52-48f1-be3e-bb5dc3dd55a5.pdf` |
| Destination readback | same 6,424 bytes and SHA-256; display name and size match |
| Destination pages | 2 pages, 320x512 and 512x288 points |
| Recipient | the real system chooser selected the test-only recipient |
| Recipient bytes | same 6,424 bytes and SHA-256; name and FileProvider URI recorded |
| Share lease | provider readback, write-mode refusal, stop-sharing removal and revocation observed |

The selected ZIP and single-page JPEG are the same frozen selection and recipes:

| Artifact | Bytes | SHA-256 | Shape / members |
| --- | ---: | --- | --- |
| Selected ZIP | 9,962 | `13636f2d5a6c6f3c628a18c33e5c3ba6c2e9bf8f8175d4ea23be5907cb48942d` | `..._1.jpg` and `..._3.jpg`; 640x1024 and 1024x576 |
| Selected JPEG | 4,649 | `91a67ca80a69f2acb2da31b0454b261d09df431e5b14c74a46b2e2adf9afe94b` | `..._3.jpg`; 1024x576 |

The selected PDF and JPEG bytes match the prior selected-subset receipt. The ZIP container hash is run-specific because the writer timestamps the archive; its member names, JPEG bytes, order and dimensions are the stable selected identity. The selected test also retained the dirty-draft gate: after a rotation the selected export action was disabled, and discarding the draft left the saved artifacts unchanged.

## Harness boundary

- The test-only `ExportDestinationProvider` is a real `DocumentsProvider` and therefore must be protected by `android.permission.MANAGE_DOCUMENTS`. The app cannot hold that platform permission and cannot call the provider's control method.
- A test-only exported bound service in the same test UID owns the provider's cache and grants the selected document URI to the app across UIDs. The app's production `eligible`, write, readback and permission checks then run unchanged against a foreign provider authority (`com.pristinepage.export.fixture.documents`).
- The real picker is a launch/action/type/title witness; it is not the source of the destination URI. The URI is created and granted by the test control service and supplied as the Save as result.
- The test-only `ExportShareRecipientActivity` is selected through the real `com.android.internal.app.ChooserActivity`, reads the app's `FinishedExportProvider` URI and broadcasts the exact received bytes and digest to the instrumentation process.
- No production provider, route, schema, dependency, signing or release source set changed. The app APK contains no test export provider.

## Runner and evidence

The runner verified the retained app/test APK hashes, installed both, re-read each installed `base.apk`, required the exact instrumentation registration, and ran one focused case at a time. It cleared app/test data before the journeys, required `OK (1 test)` for each, captured full logcat plus dropbox/tombstones before any shutdown, pulled the witness files and parsed the receipts and PDF `/MediaBox`/`/Count`. Both cases passed:

| Case | Command | Result |
| --- | --- | --- |
| Ordinary PDF, Save as, failure paths and recipient | `app.pristinepage.AlbumExportJourneyTest#ordinaryAlbumPdfIsVerifiedAndSharedThroughTheFileProvider` | `OK (1 test)` |
| Selected PDF, identity, Save as, recipient, ZIP/JPEG and dirty gate | `app.pristinepage.AlbumExportJourneyTest#selectedPagesExportWithFrozenOrderRecipesAndSharedBytes` | `OK (1 test)` |

Raw evidence is under `validation/raw/ui/t11-external-destinations-f2f779e3dd0c` (Git-ignored) and the durable copy is under `.local-evidence/t11-external-destinations-f2f779e3dd0c/` in the project store. The durable copy includes the evidence tree, the exact app/test APKs by digest, the APK manifest, the guest record before retirement, the runner log, the growth reports and an `evidence-manifest.json` with per-file hashes; `guest-retirement.json` records the exact removal and free-space delta. The final instrumented logcat contains no fatal exception, `am_crash` or tombstone for either journey; earlier provider/service harness crashes were test-only defects corrected before this run. After the review, the worktree build outputs were removed by exact path (+1,397,530,624 bytes); the final observed free space was 29,220,245,504 bytes.

## Independent review

The independent export/persistence review returned **PASS WITH LIMITATIONS - 0 Critical, 1 Important, 8 Minor** on candidate `80aa2f49`. The Important finding was the public claim that DocumentsUI selected and returned the provider URI: the test launched the real picker and observed its action/type/visible title, but the URI was test-seeded and injected, and the provider's `createDocument` path was not exercised. The claim is corrected in this receipt, the handoff and the TODO; the underlying SAF write/readback evidence is unchanged. The eight Minor limits and dispositions are in [t11-external-destinations-review-dispositions.md](../reviews/t11-external-destinations-review-dispositions.md). No production or test behavior changed by this documentation correction.

## Limits

- The external destinations are synthetic and test-only: one local create-capable document provider and one local ACTION_SEND recipient. No real third-party document provider, cloud provider, messaging app or human recipient was exercised.
- The external destination is PDF-only; the selected ZIP/JPEG are local private artifacts, not provider or recipient deliveries.
- The picker-returned URI and the provider `createDocument` path are not exercised; the destination URI is test-seeded and injected. The real picker launch/action/type and visible filename are separate evidence.
- The visible filename was matched by text search, not isolated to the filename `EditText`; the raw `EXTRA_TITLE` is not read and no picker screenshot/hierarchy is retained. The picker action/type logcat line is the independent launch witness.
- Short-write, close/readback failure, revoked grant/permission loss and partial external copy are not exercised; the tested refusal is an open refusal.
- Conflict non-destructiveness is proven with a non-truncating provider; the app opens `rw` and checks `statSize`, and a provider that truncates on `rw` would violate the expected document-provider contract.
- The test-only control service and recipient are exported without a permission; they exist only on the controlled disposable guest.
- The test APK was built at `ded7f8a6` and the runner head is `80aa2f49` (identical test code); the app APK inputs are `fd3adc45`. Exact-head binding is recorded, not a literal test-APK-from-80aa2f49 build.
- The snapshot `documentRevision` is covered by the prior Room selected guard, not reasserted here.
- API 28 LDPlayer only; API 26/27 PDF readback remains refused and unmeasured; physical performance, thermal, OEM and release signing remain separate.
- The selected ZIP container hash is run-specific (archive timestamps); the selected PDF/JPEG bytes and ZIP member identity are stable. Representative document fidelity, provider/neural selected recipes, masks, accepted-degraded output and larger-than-envelope selected albums remain untested.
- The test-only provider/service grant and chooser tap are harness evidence, not production hardening. The production Save as/eligibility/write/readback/refusal code was not changed.
- The full data JVM suite remains subject to the previously documented environmental `TemporaryFolder` cleanup flake; no green full-suite claim is made for this test-only branch.
- No push, merge, release signing, store upload or publication is part of this receipt.

## Version

No production, schema, dependency or build behavior changed; the app remains 0.18.0/code 37. The branch adds tests, a test-only provider/control service/recipient and a validation runner. If the integration process requires a distinct build identity, the smallest chronological bump is **0.18.1/code 38**; otherwise retain 0.18.0/code 37.
