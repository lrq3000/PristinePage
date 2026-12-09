# T-12 publication package — PristinePage 0.18.0

Status: **complete for operator review; publication is not authorized.** This package prepares the local release build, store listing, privacy/data-safety answers, content-rating draft, declarations, rights inventory, testing plan and decision record. It does not contain a production key, a signed production artifact, a Play Console upload or a published listing. The independent release-boundary review verdict is **PASS WITH LIMITATIONS**; see [`REVIEW.md`](REVIEW.md).

Candidate: `f1a8943ab3888982e58f52dfa3e69c2d54a9e648` (`main`, 0.18.0, Android version code 37), built in the isolated worktree `.worktrees/t12-publication-package` on branch `feat/t12-publication-package`. No tracked application, build, dependency or schema file was changed to produce this package.

## Artifacts

| Artifact | Bytes | SHA-256 | Signing |
| --- | ---: | --- | --- |
| `app-release.aab` (unsigned release bundle) | 226,964,260 | `2541858ad858226c02c9805e4814563b35880fd130036c8709f3c016921d3391` | Unsigned; no `META-INF` signature entries |
| `app-release-unsigned.apk` (inspection artifact) | 241,117,009 | `1eaf80af263c66039bacaf883ed6081e0b3e2238436ed8499132b128912b149c` | `apksigner` reports unsigned; 16 KiB zip alignment verified |

The AAB is the upload-shaped artifact; the APK is only an inspection and local-install shape. Both were built from the exact candidate with the existing pinned toolchain and the approved local OCR stage. Raw artifacts are retained outside Git in `.local-evidence/t12-release-f1a8943a/` in the build worktree; the committed receipts identify them by hash and size.

## Package contents

| File | Purpose |
| --- | --- |
| [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) | Exact build identity, manifest, ABIs, assets, model-byte check, size and release defects |
| [`SIGNING-READINESS.md`](SIGNING-READINESS.md) | Development-signer separation and the Play App Signing/upload-key plan; no key created |
| [`STORE-LISTING.md`](STORE-LISTING.md) | Approved title, short/full description, category, contact fields, localization and asset inventory |
| [`DATA-SAFETY.md`](DATA-SAFETY.md) | Verified data-safety answers, local-only behavior, permissions, backup and retention |
| [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) | Operator-editable privacy-policy draft |
| [`CONTENT-RATING.md`](CONTENT-RATING.md) | Draft IARC questionnaire answers and expected rating |
| [`TARGET-API-AND-DECLARATIONS.md`](TARGET-API-AND-DECLARATIONS.md) | Target/compile SDK, permissions, network, components and backup declarations with file references |
| [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) | Shipped native/asset inventory and current clearance/redistribution status |
| [`TESTING-AND-ROLLOUT.md`](TESTING-AND-ROLLOUT.md) | Internal/closed/open testing and staged production rollout plan |
| [`PUBLICATION-DECISION.md`](PUBLICATION-DECISION.md) | Explicit decision record and every operator-only action |
| [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md) | Claim-to-owning-task evidence and coverage/gap matrix |
| [`REVIEW.md`](REVIEW.md) | Independent release-boundary review verdicts, findings disposition and mandatory squash condition |
| [`store/`](store/) | Listing asset status, icon, and the captured draft screenshots |
| [`receipts/`](receipts/) | Manifest, permission, component, AAB/APK inventory and signature/alignment receipts |

## Decision summary

| Decision | State |
| --- | --- |
| Local release AAB build | **Passed** from the exact candidate; hash and inventory recorded |
| Release artifact contains an unexpected network capability | **No**; no `INTERNET` or `ACCESS_NETWORK_STATE` in the merged manifest or APK |
| Release artifact contains model bytes | **No**; no DocQuad, UVDoc or GCDRNet model bytes are packaged |
| Production signing | **Not performed and not authorized** |
| Play Console account, listing submission or store upload | **Not performed and not authorized** |
| Privacy-policy hosting | **Not performed**; draft only |
| Publication | **Not authorized** |
| Rights and notices clearance | **Open**; release blocker |
| U-01 distributable neural methods | **Open**; release blocker for a store build that must satisfy U-01 |
| API 26/27 export readback | **Open**; documented T-11 limit, operator decision required |
| PNG export vs PRD FR-12 | **Open**; current UI offers JPEG, image ZIP and PDF only |
| Store screenshots | **Partial draft**; five current-build screenshots captured, album/editor/export captures blocked by repeated guest ADB readiness failures |
| Feature graphic | **Not produced**; required by Play and therefore a store-listing blocker |
| Physical-device performance/fidelity/accessibility | **Not verified**; U-07 makes emulator evidence sufficient for feature validation, not for these release-quality claims |
| Independent release-boundary review | **PASS WITH LIMITATIONS**; no Critical/Important open in the final tree; lead must squash the local commits before any push |

## Release blockers

1. **Rights and notices are not cleared.** The current release has no complete 0.18.0 notice bundle, no in-app AGPL/source notice, an unresolved ONNX Runtime native-notice correspondence, an independently unverified Tesseract/NDK/CameraX native inventory, and open MakeACopy/Sheet-port and FairScan provenance checks. See [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).
2. **The release does not ship distributable neural methods under U-01.** The AAB contains the provider runtime and import paths but no model bytes; a fresh release install cannot offer the accepted DocQuad, UVDoc or GCDRNet methods until a user supplies a model, and no rights-cleared model distribution has been approved.
3. **The supported OS range is narrower than the manifest claims for export.** T-11 refused PDF readback on API 26/27; `minSdk` remains 26. Either narrow distribution explicitly or add tested API 26/27 export support.
4. **PNG export is absent.** The current UI and accepted T-11 evidence cover JPEG, image ZIP and PDF; PRD FR-12 names JPEG and PNG. Do not advertise PNG; the operator must accept the reduced format set or authorize a feature slice.

The first two are release blockers because they concern rights and an explicit product amendment. The last two are scope decisions the operator must resolve before publication; they are recorded rather than hidden. No application change was made for any of them.

## Validation performed

- Offline, strict-verification Gradle build of `:app:bundleRelease` and `:app:assembleRelease` from the exact candidate; both exited 0. `lintVitalRelease` completed without a fatal error.
- AAB ZIP inventory: 633 entries, 226,826,598 compressed bytes, 468,486,940 uncompressed bytes; base module 213,030,198 compressed bytes; 124 traineddata files (344,846,851 bytes); 9 native `arm64-v8a` libraries (44,282,048 bytes); 8 OCR notice files (989,721 bytes); no model bytes.
- Merged release manifest: package `app.pristinepage`, version 0.18.0/code 37, minSdk 26, targetSdk 36; only `CAMERA`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` and the app-private dynamic-receiver permission; no network permission.
- Unsigned APK: `aapt2` badging/permissions, `apksigner` unsigned result and `zipalign -c -P 16 4` success; 16 KiB alignment verified.
- Five current-build screenshots on one exclusively claimed LDPlayer API 28 guest with the retained 0.18.0-debug APK (`d7972f76…`); the guest was shut down, released and retired with the exact index/name absence checks. Screenshot capture is a partial draft, not a visual or store-quality acceptance.
- No feature acceptance suite was re-run; feature claims use the owning task evidence in [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md). No physical device, production key, Play Console action, upload, publication or dependency/model acquisition occurred.

## Evidence and retention

The committed receipts are under [`receipts/`](receipts/). The raw AAB/APK and the LDPlayer screenshot run are in ignored `.local-evidence/` in the build worktree; the AAB is retained for operator review, and the guest disk was removed after a saved retirement receipt. The current candidate, exact hashes and the unsigned state are sufficient to reproduce the inspection, but a byte-identical AAB rebuild is not claimed.

## Recommended next step

The operator should first resolve the rights/notices package and decide the U-01 neural distribution path, then resolve the API 26/27 and PNG scope decisions. After those decisions, a separate authorization should cover production signing, Play Console account/listing work, privacy-policy hosting, store upload and publication. None of those actions is authorized by this package.
