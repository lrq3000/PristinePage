# Publication decision record

## Decision

**Publication is not authorized.** The 9 December 2026 decisions authorized a signed, model-inclusive internal-testing release package and an upload key. That package exists and is verified locally. No Play Console app record or App Signing enrollment was created, no privacy policy was hosted, no AAB was uploaded and nothing was published. The operator deferred independent legal review to the end and accepted the residual risk; the notice bundle is shipped, but no legal clearance is claimed.

## Candidate

| Item | Value |
| --- | --- |
| Source identity for the artifact | metadata build commit `e99ad9468ec94def8e6a6416a4af8801bb288aba` (one commit above public source `9b2f598f`); AAB SHA-256 `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` |
| Public base | `9b2f598fd2550eb44d105da1a4498b1d448b52f2` (`main`) |
| Version | 0.19.0 / code 38 |
| Application ID | `app.pristinepage` |
| Signed release AAB | 289,372,947 bytes; SHA-256 `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68`; `dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab` |
| Signed release APK | 303,553,679 bytes; SHA-256 `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89`; `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk` |
| Upload certificate SHA-256 | `DA:24:83:57:62:B5:EF:53:8A:E8:C5:06:4E:2C:9F:83:25:3E:7D:03:7F:DF:54:37:EB:E8:39:91:AD:2D:90:E1` |
| Bundled models | DocQuad 13,404,960; UVDoc 31,684,150; GC-Net 5,958,076; DR-Net 16,015,066 bytes - exact hashes in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) |
| Device | The rebuilt signed APK was installed clean on one LDPlayer API 28 guest: launch passed, no INTERNET permission, private library opened, synthetic import/save/reopen passed, GC Neural medium and UVDoc persisted across restarts, DocQuad four-corner detection was accepted and saved, and a JPEG export was saved and verified. No 0.19.0 release-targeted test APK was built; the prior 0.18.0 test evidence is historical. This is one synthetic page set on one emulator; the proof is functional only. |
| Package | [`README.md`](README.md), [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md), [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md), [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md) and the records in `receipts/` |

## What changed since the unsigned package

| Item | State |
| --- | --- |
| Model bundling | **Done** — four verified model files are packaged only in the publication build; default/debug builds remain model-free |
| Notices and provenance | **Done as a notice bundle** — AGPL text/source offer, ONNX Runtime, OCR, AndroidX/CameraX, DocQuad, UVDoc and GCDRNet notices and the MakeACopy/Sheet/FairScan provenance record are packaged; legal review deferred |
| Production upload key | **Done** — RSA 4096, 10000 days, alias `pristinepage-upload`, outside the repository and `.local-evidence`; password never printed |
| Signed AAB/APK | **Done locally** — one upload-key signer, no debug signer, v2/v3 APK signature |
| Release private-store fix | **Done and device-verified on API 28** - the rebuilt release package opened its private library and passed import/save/reopen, GC Neural medium, UVDoc, DocQuad and export; no 0.19.0 release-targeted test APK was built, so the prior 0.18.0 `PrivateSourceScopeTest` is historical |
| Internal-track checklist | **Done** — [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md) |
| Play Console app record / App Signing enrollment | **Not performed** |
| Store upload / publication | **Not performed and not authorized** |
| Privacy-policy hosting | **Not performed**; draft only |
| Legal review | **Deferred by the operator**; not a clearance |

## Required operator-only actions

None of the following has been performed by the worker.

| ID | Action | Why it is operator-only | Prerequisites |
| --- | --- | --- | --- |
| OP-01 | Complete or explicitly waive the deferred legal review of model and ported-code provenance, and approve the notice bundle | Legal/rights decision | [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) reviewed |
| OP-02 | Publish the exact final public corresponding-source commit (or publish the metadata build commit and accept the disclosed offset), then substitute/rebuild if needed, re-verify, re-receipt and re-review | Release/legal identity; changing a packaged asset changes the binary | Exact final public commit and accepted offset |
| OP-03 | Decide API 26/27 support and the PNG-export scope | Product/acceptance decision; T-11 documented the API 26/27 limit and the UI has no PNG export | Accept the reduced scope or authorize a feature slice |
| OP-04 | Create/open the Play Console app record and enroll in Play App Signing | Account and signing authority | Upload key already created |
| OP-05 | Record the app signing certificate SHA-256 after enrollment | Play Console action; it is distinct from the upload certificate | OP-04 |
| OP-06 | Complete App content (privacy policy URL, ads, access, content rating, target audience, data safety, declarations) | Account and legal declarations | OP-01, OP-03, privacy policy hosted |
| OP-07 | Host the privacy policy at a public URL and put the URL in the listing and Data safety form | External publication and legal review | Final [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) |
| OP-08 | Approve the store listing, screenshots, icon, feature graphic and contact/website fields | Brand, marketing and legal review | Final assets; [`STORE-LISTING.md`](STORE-LISTING.md) |
| OP-09 | Upload the signed AAB to the internal testing track | Store upload is not authorized | OP-04 to OP-08; exact AAB hash confirmed |
| OP-10 | Run the internal/closed/open testing plan as applicable and review Play Console vitals/pre-launch reports | External testers and account actions | OP-09 |
| OP-11 | Promote to production and choose the staged rollout | Publication is not authorized | OP-10; all release blockers dispositioned |
| OP-12 | Confirm trademark/name clearance and store-listing rights | Legal decision; this package does not clear the PristinePage mark | Legal review |

## Conditions for a future publication authorization

A future authorization should identify the exact candidate, signed AAB hash, Play Console app ID, track, rollout percentage and the operator's disposition of OP-01 to OP-12. At minimum:

1. The deferred legal review is dispositioned and the final corresponding-source commit is recorded.
2. The API 26/27 export and PNG scope decisions are recorded; the listing does not overclaim.
3. The upload key and Play App Signing enrollment are confirmed; the app signing certificate is recorded.
4. The privacy policy is hosted and matches the Data safety answers.
5. The store listing and assets are approved.
6. The exact signed AAB is tested on the internal track before closed/production.
7. The API 28 release private-library failure is fixed by the private release source and the rebuilt package opened its private library and completed the functional journey; no 0.19.0 release-targeted test APK was built. The remaining release-journey limits are the emulator-only proof and the stated fidelity/API scope.

## What was intentionally not done

- No Play Console app creation, listing edit, App Signing enrollment, track upload or publication.
- No privacy-policy hosting.
- No dependency, model, toolchain or SDK acquisition in this task; the four models were already acquired under T-08.
- No push, merge or tag.
- No physical-device operation.
- No claim that the draft privacy policy, data-safety answers, content rating, listing or notice bundle are legally approved.

## Recommended next step

The operator should review this package, disposition the deferred legal review and the API 26/27/PNG scope, host the privacy policy and create the Play Console app record. The exact signed AAB can then go to internal testing under [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md). Production remains blocked until the internal track and a fresh release-boundary review pass.
