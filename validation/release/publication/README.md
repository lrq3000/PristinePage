# T-12 publication package — PristinePage 0.18.0

Status: **signed model-inclusive internal-testing candidate prepared; publication is not authorized.** This package prepares the local release build/AAB, the upload key and signed artifacts, the model and notice bundles, the store listing, privacy/data-safety answers, content-rating draft, declarations, rights inventory, internal-track checklist, testing plan and decision record. It does not contain a Play Console app record, an App Signing enrollment, a store upload or a published listing. The independent release-boundary review verdict for this model-inclusive revision is recorded in [`REVIEW.md`](REVIEW.md).

Candidate: the private release source (AAB SHA-256 `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b`; the exact local commit is in the private evidence note), 0.18.0 / Android version code 37, from public `main` base `b8bcc94c4d40b4dbb4aecce655a13f42fde0352a`. The artifact was built in the isolated `release-models-signing` worktree on branch `feat/release-models-signing`. Later documentation, receipt and androidTest-comment changes are test-only or documentation-only and do not change the release artifact bytes.

## Artifacts

| Artifact | Retained path | Bytes | SHA-256 | Signing |
| --- | --- | ---: | --- | --- |
| `app-release.aab` (signed release bundle) | `dist/release-models-signing-publication/app-release.aab` | 289,373,190 | `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b` | One upload-key signer, `CN=PristinePage Upload, O=PristinePage` |
| `app-release.apk` (signed local verification shape) | `dist/release-models-signing-publication/app-release.apk` | 303,553,941 | `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658` | One upload-key signer; v2/v3 APK signature verified |
| `app-release-androidTest.apk` (release-targeted proof only) | `dist/release-models-signing-publication/app-release-androidTest.apk` | 859,448 | `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1` | Targets `app.pristinepage`; `PrivateSourceScopeTest` `OK (1 test)` |

The AAB is the upload-shaped artifact; the APK is only an inspection and local-install shape. Both were built from the exact candidate with the pinned offline toolchain, the approved OCR stage, the four verified model files and the upload key. Raw artifacts are retained outside Git in `dist/release-models-signing-publication/`; the committed receipts identify them by hash and size. The test APK is evidence only and is not part of the release artifact.

## Package contents

| File | Purpose |
| --- | --- |
| [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) | Exact build identity, signing identity, manifest, ABIs, models, notices, size and release defects |
| [`SIGNING-READINESS.md`](SIGNING-READINESS.md) | Upload-key record, Play App Signing plan, secret separation and verification commands |
| [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md) | Exact Play Console internal-testing steps, artifact/hash, tester setup, data-safety/content-rating reuse, privacy-policy hosting and app-size note |
| [`STORE-LISTING.md`](STORE-LISTING.md) | Approved title, short/full description, category, contact fields, localization and asset inventory |
| [`DATA-SAFETY.md`](DATA-SAFETY.md) | Verified data-safety answers, local-only behavior, permissions, backup and retention |
| [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) | Operator-editable privacy-policy draft |
| [`CONTENT-RATING.md`](CONTENT-RATING.md) | Draft IARC questionnaire answers and expected rating |
| [`TARGET-API-AND-DECLARATIONS.md`](TARGET-API-AND-DECLARATIONS.md) | Target/compile SDK, permissions, network, components and backup declarations with file references |
| [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) | Shipped model/native/asset inventory, notice bundle and deferred legal-review record |
| [`TESTING-AND-ROLLOUT.md`](TESTING-AND-ROLLOUT.md) | Internal/closed/open testing and staged production rollout plan |
| [`PUBLICATION-DECISION.md`](PUBLICATION-DECISION.md) | Explicit decision record and every operator-only action |
| [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md) | Claim-to-owning-task evidence and coverage/gap matrix |
| [`REVIEW.md`](REVIEW.md) | Independent release-boundary review verdicts, findings disposition and remaining limits |
| [`store/`](store/) | Listing asset status, icon and the captured draft screenshots |
| [`receipts/`](receipts/) | Manifest, permission, component, AAB/APK inventory, model, notice, signature, alignment, device-journey and release-test receipts |
| [`scripts/`](scripts/) | Reproducible receipt generator for the model-inclusive artifacts |

## Decision summary

| Decision | State |
| --- | --- |
| Local signed release AAB/APK | **Passed** from the exact candidate; hashes and inventory recorded |
| Model bundling | **Passed** — four exact model files in `assets/models/`; total 67,062,252 bytes; default/debug builds model-free |
| Publication build fail-closed verification | **Passed** — missing directory/file or wrong length/hash stops the build |
| Release artifact contains an unexpected network capability | **No**; no `INTERNET` or `ACCESS_NETWORK_STATE` in the merged manifest, APK or installed package |
| Release artifact contains model bytes | **Yes, only the four intended `assets/models/` files**; no other `.onnx`/`.ort` entry |
| Production upload key | **Created locally**; RSA 4096, 10000 days, alias `pristinepage-upload`, outside Git and `.local-evidence` |
| Signed upload AAB | **Created locally**; upload certificate SHA-256 `DA:24:83:57:62:B5:EF:53:8A:E8:C5:06:4E:2C:9F:83:25:3E:7D:03:7F:DF:54:37:EB:E8:39:91:AD:2D:90:E1` |
| Play Console account, App Signing enrollment or store upload | **Not performed and not authorized** |
| Privacy-policy hosting | **Not performed**; draft only |
| Publication | **Not authorized** |
| Rights and notices | **Notices packaged; legal review deferred** by the operator; not a clearance |
| U-01 distributable neural methods | **Bundled and runtime-provisioned**; the release API 28 journey opened the private library and exercised UVDoc, DocQuad and the GC illumination UI gate; the persisted album recipe is UVDoc, so no GC persisted-recipe fidelity claim |
| API 26/27 export readback | **Open**; documented T-11 limit, operator decision required |
| PNG export vs PRD FR-12 | **Open**; current UI offers JPEG, image ZIP and PDF only |
| Store screenshots | **Partial draft**; five older captures, not refreshed for the model-inclusive build |
| Feature graphic | **Not produced**; required by Play and therefore a store-listing blocker |
| Independent release-boundary review | **PASS WITH LIMITATIONS** for the corrected artifact (the private release source): three Important and three Minor record findings corrected, focused re-check found no remaining Critical/Important; the earlier model-inclusive verdict is historical. See [`REVIEW.md`](REVIEW.md) |

## Release blockers

1. **The deferred legal review is not a clearance.** ONNX Runtime native notice correspondence, the Paddle UVDoc binary/terms, GCDRNet external checkpoint terms and the MakeACopy/Sheet/FairScan provenance remain recorded as deferred legal questions. See [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).
2. **The final public corresponding-source commit is not yet known.** The packaged AGPL offer identifies the public base commit and must be rebound to the exact final `main` commit before upload.
3. **The supported OS range is narrower than the manifest claims for export.** T-11 refused PDF readback on API 26/27; `minSdk` remains 26. Either narrow distribution explicitly or add tested API 26/27 export support.
4. **PNG export is absent.** The current UI and accepted T-11 evidence cover JPEG, image ZIP and PDF; PRD FR-12 names JPEG and PNG. Do not advertise PNG; the operator must accept the reduced format set or authorize a feature slice.
5. **Store screenshots/feature graphic are not refreshed for the model-inclusive build.** The listing must not use the older model-free captures as if they showed the neural methods.
6. **The release API 28 journey is one synthetic page set on one emulator, not a general release-quality claim.** Physical performance, thermal, OEM, representative-page fidelity and the GC persisted-recipe limit remain open.

The previously blocking API 28 `private_store_open_failed` is closed by the private release source; the release package opened its private library and passed the release-targeted `PrivateSourceScopeTest` in the non-debuggable process.

## Validation performed

- Offline, strict-verification Gradle build of `:app:bundleRelease` and `:app:assembleRelease` from the exact candidate with `-PpristinepagePublication=true`, the verified model directory and the untracked signing properties; `BUILD SUCCESSFUL`.
- AAB ZIP inventory: 727 entries, 289,232,074 compressed bytes, 536,562,607 uncompressed bytes; base module 275,362,812 compressed bytes; 124 traineddata files (344,846,851 bytes); 9 native `arm64-v8a` libraries (44,282,048 bytes); 87 app-notice files (808,780 bytes); 8 OCR notice files (989,721 bytes); 4 model files (67,062,252 bytes).
- APK inventory: 719 entries; 303,362,317 compressed bytes; 500,214,865 uncompressed bytes; 4 model files; 9 native libraries; same notice and OCR payload.
- Merged release manifest: package `app.pristinepage`, version 0.18.0/code 37, minSdk 26, targetSdk 36; only `CAMERA`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` and the app-private dynamic-receiver permission; no network permission. The merged manifest is byte-identical to the previous publication manifest (SHA-256 `bac0bbcd21c39a91bbb63adfa5f24b284b0bf6d815ca2c6cba235abd04952e6e`).
- `apksigner verify --print-certs`: `Verifies`, one signer, `CN=PristinePage Upload`, certificate SHA-256 `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1`, v2/v3 true.
- `jarsigner -verify -verbose -certs` on the AAB: `jar verified`, same upload signer, self-signed/no-timestamp warnings expected for an upload key.
- `zipalign -c -P 16 -v 4`: `Verification successful`.
- One exclusively claimed LDPlayer API 28 guest (`agent-pristinepage-batch-94ebea5ddec3`, index 1, serial `emulator-5556`): installed the exact signed APK (303,553,941 bytes, SHA-256 `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658`; current on-device measurement in [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt)), version 0.18.0/37, launch `Status: ok` in 797 ms, no network permission. The private library opened without `private_store_open_failed`; a synthetic page was imported, saved and reopened, the UVDoc recipe persisted, DocQuad returned and accepted four corners, the GC illumination card accepted Medium (UI/provider gate only), and the JPEG export destination copy was saved and verified (34,665 bytes, SHA-256 `784c74b7f3c468f6399b6bbdc0b7bff1f24a2ef216454efe5e340b37fd42fc21`). The persisted album recipe is UVDoc; GC is a UI/provider gate, not a persisted-GC-fidelity claim.
- Release-targeted `PrivateSourceScopeTest`: test APK 859,448 bytes / SHA-256 `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1`, target `app.pristinepage`, `OK (1 test)`, Time 0,151; `run-as app.pristinepage id` reports `package not debuggable`; no `private_store_open_failed`/`library-failed` in the captured logcat.
- Host tests: the focused `:data:testDebugUnitTest` policy test is `tests=2 failures=0 errors=0 skipped=0`; `:app:compileDebugAndroidTestKotlin` succeeded. Full unit/lint suites were not rerun for the private release source; the previous package counts and lint result are historical and are not claimed for this commit.
- No feature acceptance suite was re-run; feature claims use the owning task evidence in [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md). No physical device, Play Console action, upload or publication occurred.

## Evidence and retention

The receipts for this package are under [`receipts/`](receipts/). The signed AAB/APK and the release-targeted test APK are in `dist/release-models-signing-publication/`, which is ignored by Git. The installed-base APK was byte-verified against the retained signed APK; its exact hash and byte count are retained in the receipts. The signing key, password, recovery record and signing properties are in the restricted operator-local directory, not in Git or `.local-evidence`. The LDPlayer guest remains running under its existing allocation claim at operator direction; the operator will release the host-wide allocation lock and retire index 1 after the export worker's API 26/27 AVD retry finishes. Its exact identity and player/VM process identities are recorded in the allocator record and the device receipt; guest retirement is an open cleanup item, not a release-proof blocker.

## Recommended next step

The operator should review this package, disposition the deferred legal review and the API 26/27/PNG scope, host the privacy policy and create the Play Console app record. Then follow [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md). Publication remains blocked until the internal track and a fresh release-boundary review pass. The API 28 private-library defect is fixed and has release-process evidence; the remaining limits are the deferred legal review, the final public source commit, API 26/27 export, PNG scope and store assets, plus the emulator-only nature of the device proof.
