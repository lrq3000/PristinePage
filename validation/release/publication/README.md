# T-12 publication package — PristinePage 0.19.0

Status: **signed model-inclusive 0.19.0 integration candidate prepared; publication is not authorized and the candidate is not upload-ready.** The integrated branch carries the accepted `9b2f598f` build/proof and the substituted-offer rebuild from `e99ad946`. The packaged offer now names public source `9b2f598f`, the public repository and 0.19.0/38, and discloses the one-commit metadata offset. The final public-commit decision, independent release-boundary review, legal review, Play Console upload and App Signing enrollment remain open. No Play Console app record, store upload or published listing exists.

Candidate: `e99ad9468ec94def8e6a6416a4af8801bb288aba` (metadata build commit, exactly one commit above sanitized `main` `9b2f598f`), 0.19.0 / Android version code 38. The artifact was built in the clean `release-integration` worktree. The accepted `9b2f598f` build and proof remain recorded as the pre-substitution record. The CI/docs/pin commits after `e99ad946` change no packaged application bytes; the only `app/` change is the CI gate's build-script verification task.

## Artifacts

| Artifact | Retained path | Bytes | SHA-256 | Signing |
| --- | --- | ---: | --- | --- |
| `app-release.aab` (rebuilt substituted-offer bundle) | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab` | 289,372,947 | `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` | One upload-key signer, `CN=PristinePage Upload, O=PristinePage` |
| `app-release.apk` (rebuilt local verification shape) | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk` | 303,553,679 | `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89` | One upload-key signer; v2/v3 APK signature verified |

The AAB is the upload-shaped artifact; the APK is only an inspection and local-install shape. Both were built from `e99ad946` with the pinned offline toolchain, the approved OCR stage, the four verified model files and the upload key. Raw artifacts are retained outside Git in `dist/release-publication-9b2f598f-offer-e99ad946/`; the committed receipts identify them by hash and size. The accepted `9b2f598f` pair remains retained at `dist/release-publication-9b2f598f/` and recorded in [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md). [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) records the substituted rebuild, its one-commit offset and its clean-install proof. No new release-targeted test APK was built for 0.19.0; the prior 0.18.0 test APK evidence is historical.

## Package contents

| File | Purpose |
| --- | --- |
| [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) | Exact build identity, signing identity, manifest, ABIs, models, notices, size, device proof and release defects for the accepted `9b2f598f` build |
| [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) | Substituted-offer metadata build, one-commit offset, rebuilt artifact hashes, API 28 proof and open gates |
| [`SIGNING-READINESS.md`](SIGNING-READINESS.md) | Upload-key record, Play App Signing plan, secret separation and verification commands |
| [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md) | Play Console internal-testing steps, artifact/hash, tester setup, data-safety/content-rating reuse and app-size note |
| [`STORE-LISTING.md`](STORE-LISTING.md) | Approved title, short/full description, category, contact fields, localization and asset inventory |
| [`DATA-SAFETY.md`](DATA-SAFETY.md) | Data-safety answers, local-only behavior, permissions, backup and retention |
| [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) | Operator-editable privacy-policy draft |
| [`CONTENT-RATING.md`](CONTENT-RATING.md) | Draft IARC questionnaire answers and expected rating |
| [`TARGET-API-AND-DECLARATIONS.md`](TARGET-API-AND-DECLARATIONS.md) | Target/compile SDK, permissions, network, components and backup declarations |
| [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) | Shipped model/native/asset inventory, notice bundle and deferred legal-review record |
| [`TESTING-AND-ROLLOUT.md`](TESTING-AND-ROLLOUT.md) | Internal/closed/open testing and staged production rollout plan |
| [`PUBLICATION-DECISION.md`](PUBLICATION-DECISION.md) | Decision record and operator-only actions |
| [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md) | Claim-to-owning-task evidence and coverage/gap matrix |
| [`REVIEW.md`](REVIEW.md) | Independent release-boundary review records; the 0.19.0 substituted-offer review is recorded there, including the initial findings, corrections and focused re-review |
| [`store/`](store/) | Listing asset status, icon and captured draft screenshots |
| [`receipts/`](receipts/) | Manifest, permission, component, AAB/APK inventory, model, notice, signature, alignment, device and source-offer receipts |
| [`scripts/`](scripts/) | Reproducible receipt generator for the model-inclusive artifacts |

## Decision summary

| Decision | State |
| --- | --- |
| Local signed release AAB/APK | **Passed** for the accepted `9b2f598f` build and the `e99ad946` substituted-offer rebuild; hashes and inventories recorded |
| Model bundling | **Passed** — four exact model files in `assets/models/`; total 67,062,252 bytes; default/debug builds model-free |
| Publication build fail-closed verification | **Passed** — missing directory/file or wrong length/hash stops the build; the release-CI notice gate is integrated on this branch |
| Release artifact contains an unexpected network capability | **No**; no `INTERNET` or `ACCESS_NETWORK_STATE` in the merged manifest, APK or installed package |
| Release artifact contains model bytes | **Yes, only the four intended `assets/models/` files**; no other `.onnx`/`.ort` entry |
| Production upload key | **Created locally**; RSA 4096, 10000 days, alias `pristinepage-upload`, outside Git and `.local-evidence` |
| Signed upload AAB | **Created locally**; rebuilt upload-shaped AAB `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68`; upload certificate SHA-256 `DA:24:83:57:62:B5:EF:53:8A:E8:C5:06:4E:2C:9F:83:25:3E:7D:03:7F:DF:54:37:EB:E8:39:91:AD:2D:90:E1` |
| Play Console account, App Signing enrollment or store upload | **Not performed and not authorized** |
| Privacy-policy hosting | **Not performed**; draft only |
| Publication | **Not authorized** |
| Rights and notices | **Notices packaged; legal review deferred** by the operator; not a clearance |
| U-01 distributable neural methods | **Bundled and runtime-provisioned**; the 0.19.0 clean-install API 28 proof opened the private library and exercised GC, UVDoc and DocQuad; GC is UI/provider plus persisted Neural medium, UVDoc is selection plus persisted recipe, DocQuad is detection/frame; no output-fidelity claim |
| API 26/27 export readback | **Open**; documented T-11 limit, operator decision required |
| PNG export vs PRD FR-12 | **Open**; current UI offers JPEG, image ZIP and PDF only |
| Store screenshots | **Partial draft**; five older captures, not refreshed for the 0.19.0 build |
| Feature graphic | **Not produced**; required by Play and therefore a store-listing blocker |
| Independent release-boundary review | **PASS WITH LIMITATIONS for the clean 0.19.0 candidate**; no Critical finding. The 0.18.0 verdict is historical. See [`REVIEW.md`](REVIEW.md) |
| Source offer | **Substituted; not upload-ready** — names `9b2f598f`, 0.19.0 and the public repository, and discloses the one-commit build offset; final public-commit decision, independent review and legal review remain open |

## Release blockers

1. **The source offer now names `9b2f598f` and discloses the one-commit build offset, but upload is still blocked.** The artifact was built from the local metadata commit `e99ad946`; the release owner must publish that commit (or publish a final commit, substitute it and rebuild), complete the independent review and disposition the deferred legal review. The packaged offer points at `RELEASE-IDENTITY.md`, so the updated record must be published before distribution; otherwise a rebuild with a corrected pointer is required.
2. **The deferred legal review is not a clearance.** ONNX Runtime native notice correspondence, the Paddle UVDoc binary/terms, GCDRNet external checkpoint terms and the MakeACopy/Sheet/FairScan provenance remain deferred legal questions. See [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).
3. **The supported OS range is narrower than the manifest claims for export.** T-11 refused PDF readback on API 26/27; `minSdk` remains 26. Either narrow distribution explicitly or add tested API 26/27 export support.
4. **PNG export is absent.** The current UI and accepted T-11 evidence cover JPEG, image ZIP and PDF; PRD FR-12 names JPEG and PNG. Do not advertise PNG.
5. **Store screenshots/feature graphic are not refreshed for the 0.19.0 build.** The listing must not use the older model-free captures as if they showed the neural methods.
6. **The 0.19.0 device proof is one synthetic page set on one emulator.** Physical performance, thermal, OEM, representative-page fidelity and output-quality claims remain open.
7. **The guest disk is retained.** The guest is stopped and released after the proof; its disk remains for operator cleanup.

The API 28 `private_store_open_failed` defect is closed by the earlier release-private-store fix; the 0.19.0 clean install opened the private library without that failure.

## Validation performed

- Offline, strict-verification Gradle build of `:app:bundleRelease` and `:app:assembleRelease` from `9b2f598f` with `-PpristinepagePublication=true`, the verified model directory and the untracked signing properties; `BUILD SUCCESSFUL in 11m 21s`, 139 tasks.
- AAB ZIP inventory: 727 entries, 289,231,989 compressed bytes, 536,562,222 uncompressed bytes; base module 275,362,736 compressed bytes; 124 traineddata files (344,846,851 bytes); 9 native `arm64-v8a` libraries (44,282,048 bytes); 87 app-notice files (808,395 bytes); 8 OCR notice files (989,721 bytes); 4 model files (67,062,252 bytes).
- APK inventory: 719 entries; 303,362,217 compressed bytes; 500,214,480 uncompressed bytes; 4 model files; 9 native libraries; same notice and OCR payload.
- Merged release manifest: package `app.pristinepage`, version 0.19.0/code 38, minSdk 26, targetSdk 36; only `CAMERA`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` and the app-private dynamic-receiver permission; no network permission. Manifest SHA-256 `aec1ba7ca9861aeff3eabfc3d08bccf1ff6b1ffccf47c964227768054fd8deeb`.
- `apksigner verify --print-certs`: `Verifies`, one signer, `CN=PristinePage Upload`, certificate SHA-256 `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1`, v2/v3 true.
- `jarsigner -verify -verbose -certs` on the AAB: `jar verified`, same upload signer, self-signed/no-timestamp warnings expected for an upload key.
- `zipalign -c -P 16 -v 4`: `Verification successful`.
- Clean-install LDPlayer API 28 guest `agent-pristinepage-batch-94ebea5ddec3`, index 1, serial `emulator-5556`: installed the exact signed APK (303,553,841 bytes, SHA-256 `0ff755b449f81e71431fd5fc98cf3ef40183624d9fea96bd507416dbff7b018f`), version 0.19.0/38, first launch `Status: ok` in 1,823 ms, no network permission. The private library opened without `private_store_open_failed`; a synthetic page was imported, saved and reopened across a process restart; page 1 retained Neural medium (GC), page 2 retained UVDoc, page 3 accepted and saved DocQuad four-corner detection; the JPEG export destination copy was saved and verified (111,361 bytes, SHA-256 `1e478bd822f81561df70818f258c698967fe3e4793b869a4e8364e41a489e4e9`, 640×480). The app-only log had 0 private failures, 0 save-resource failures, 0 fatal exceptions and 5 `OrtSession_run` entries.
- Release CI publication-asset gate: 9 focused tests and the full `validation/release` suite 27 tests OK / 1 skipped; source notice check 87; AAB/APK artifact check 4 models / 87 notices. The gate is committed and integrated on this branch.
- Integrated rebuilt pair: AAB `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` (289,372,947 bytes) and APK `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89` (303,553,679 bytes), one upload signer, four models (67,062,252 bytes), 87 notices, no network permission and 16 KiB alignment. The offer is 1,516 bytes `26825b021b217fc1fda253a61e1fa4aa91a529f5b939c45ac24f2021a28a06f8`, byte-identical in source/AAB/APK; entry comparison leaves 723 AAB and 715 APK entries unchanged, with only the offer and signature metadata differing.
- Canonical gate after the pin update: source 87 notices; AAB and APK 4 models / 87 notices; focused 9 OK; full 27 OK / 1 skipped.
- Rebuilt-APK clean-install API 28 proof: the installed base matched the retained APK; the private library opened, synthetic import/save/reopen passed, GC Neural medium and UVDoc persisted across restarts, DocQuad four-corner detection was accepted and saved, and the JPEG destination copy was verified (54,783 bytes, SHA-256 `a1161610fbe2475bbb7a1c55d4dba11830388c112ac35093b267d6a1f2aea984`, 640x480). The app-only log had 0 private failures, 0 save-resource failures, 0 fatal exceptions and 5 `OrtSession_run` entries.
- Host app unit/lint suites were not rerun for 0.19.0; the publication build ran `lintVitalRelease` successfully.
- No feature acceptance suite was re-run; feature claims use the owning task evidence in [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md). No physical device, Play Console action, upload or publication occurred.

## Evidence and retention

The receipts for this package are under [`receipts/`](receipts/). The rebuilt substituted-offer AAB/APK are in `dist/release-publication-9b2f598f-offer-e99ad946/`; the accepted pre-substitution pair remains in `dist/release-publication-9b2f598f/`. Both directories are ignored by Git. The accepted `9b2f598f` installed-base measurement is in [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt); the rebuilt clean-install measurement is in [`receipts/offer-rebuild/device-proof.md`](receipts/offer-rebuild/device-proof.md). The signing key, password, recovery record and signing properties are in the restricted operator-local directory, not in Git or `.local-evidence`. The LDPlayer guest is stopped and released; its current disk (6,909,750,452 bytes) remains for operator cleanup. The final allocator record is `stopped-released`; the raw allocator JSON and process-exit captures remain in the ignored `.local-evidence/release-0.19.0-substituted/device/` store, while the committed device proof records the verified shutdown and release.

## Recommended next step

The lead should review and push only the clean candidate `integration/release-0.19.0-publication-clean` (or the final renamed clean ref) with an explicit refspec, then complete the final public-commit decision (publish `e99ad946` and accept the disclosed offset, or substitute the final published commit and rebuild), publish the updated release record so the packaged offer pointer resolves, and disposition the deferred legal review, API 26/27/PNG scope, store assets and Play App Signing/privacy-policy/upload gates. Do not push `integration/release-0.19.0-publication-unsanitized` or the original unsanitized CI/metadata branches. Publication remains unauthorized.
