# Independent release-boundary review record

## Previous unsigned package review (historical)

Two review rounds were performed for the earlier unsigned 0.18.0 package by a fresh general subagent in a read-only role. The reviewer did not modify the package, run a build, emulator, signing, upload or network operation. The first verdict was **NEEDS FIXES** (0 Critical, 2 Important, 8 Minor); the focused re-review was **PASS WITH LIMITATIONS** and the Important findings were closed. That review covered the unsigned AAB `2541858a…d3391` and APK `1eaf80af…149c` only. It does not cover the signed model-inclusive candidate below and is retained as history.

## Previous model-inclusive signed candidate review (9 December 2026, historical)

This section covers the earlier package artifacts. It does not cover the corrected private release source artifact; that review is below.

A fresh general subagent was used again for a read-only release-boundary review of the signed, model-inclusive candidate. It inspected the retained artifacts in `dist/release-models-signing-earlier-package/`, the committed receipts, the publication build/config, the runtime provisioning path and the publication records. It did not modify the repository, rebuild, sign, use a device or access the network.

### Verdict

**PASS WITH LIMITATIONS - after correction.** No Critical finding. Six Important findings and seven Minor findings were raised against the first model-inclusive package; the focused re-review raised one further documentation Important (I-7) and three further Minor findings (M-8 to M-10). All Critical/Important findings were corrected, and a final documentation inconsistency about which APK was installed was corrected in the last pass; no Critical or Important remains open. The reviewed rebuilt artifact is AAB 289,372,729 bytes / `d1a902713887a007336cadb2d4a986027ec44fd9d9409351c001521141d40f0f` and APK 303,553,942 bytes / `85c95834cb14b6dae5edfde55de47b04922cfe271408379e2a4de4f001b44ac8`. The remaining limitations are recorded below. Publication remains unauthorized.

### Boundary results

| Boundary | Result | Evidence |
| --- | --- | --- |
| Model bundling | **PASS** | Exactly four entries under `assets/models` with the pinned sizes/SHA-256; total 67,062,252 bytes; no other `.onnx`/`.ort`; debug APK model-free; publication build fails closed on a missing/changed model; runtime provisioning rejects bad bytes and does not report READY for absent/invalid assets |
| Notices and license labels | **PASS with deferred legal review** | 87 app-notice files and 8 OCR-notice files; AGPL/source offer, ONNX Runtime MIT, Tesseract/tessdata Apache-2.0, OCR/native notices, AndroidX/CameraX, Paddle UVDoc Apache-2.0, Sdcb GC/DR MIT and MakeACopy/Sheet/FairScan provenance are covered; no legal clearance claimed |
| Signing and secrets | **PASS** | One signer, `CN=PristinePage Upload`, certificate SHA-256 `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1`, RSA 4096; no debug signer; v1/v2/v3 present (v1 not required at minSdk 26); AAB `jarsigner` verified; no tracked key/password/real workstation secret path |
| Internal-track checklist | **PASS with open operator/store blockers** | Exact AAB path/hash, upload fingerprint, Play steps, testers, data-safety/content-rating reuse, privacy-policy hosting, 200 MB/500 MB notes, API 28 limitation, source-offer rebuild sequence and store-asset blockers are recorded |

### Findings and disposition

| ID | Severity | Finding | Disposition |
| --- | --- | --- | --- |
| I-1 | Important | Review record described the earlier unsigned artifact hashes and claimed “no Important open” for the model-inclusive package | **Closed** — this section re-records the review against the exact signed candidate; the old hashes are retained only as history |
| I-2 | Important | Store listing said the AAB contains no model bytes | **Closed** — listing now states the four models are bundled but neural methods are not claimed because the release provider journey is blocked |
| I-3 | Important | Internal-track checklist omitted the API 28 release private-store failure and told testers to verify the neural methods | **Closed** — known-issue section and tester caveat added; release neural verification requires an actual release journey |
| I-4 | Important | AGPL source offer named only the base commit; checklist did not require a rebuild after substitution | **Closed** — source offer is explicitly a template; the checklist now requires publish → substitute → rebuild → re-verify → re-receipt → re-review before upload |
| I-5 | Important | Signing properties could produce a model-free upload-signed AAB without the publication flag | **Closed** — configuration now fails if signing properties are supplied without `-PpristinepagePublication=true`; the publication task remains the only model staging path |
| I-6 | Important | Internal-track listing step assumed a feature graphic and model-inclusive screenshots that do not exist | **Closed** — step 6 now marks the missing feature graphic and stale screenshots as store-listing blockers |
| I-7 | Important | The decision, rollout plan and review record still implied the rebuilt APK was the device-installed one | **Closed** — all three now state that `da30b79a…` was installed and `85c95834…` was host-verified only, with no release device/provider journey claimed for the rebuilt APK |
| M-1 | Minor | AAB hash/commit were only by reference in the checklist | **Closed** — inline commit, bytes and SHA-256 added |
| M-2 | Minor | “v1 false” was read as no v1 signature | **Closed** — records that v1 is present and verified at minSdk 21, but not required at minSdk 26 |
| M-3 | Minor | “Upstream MIT weights” overstated verification | **Closed** — notice index now distinguishes the package statement from independent verification |
| M-4 | Minor | “Complete shipped component inventory” conflicted with partial native notice status | **Closed** — evidence map now says “some native notice correspondence partial” |
| M-5 | Minor | Debug keystore password `android` was not labelled a public debug convention | **Closed** — comments added to the three module build files |
| M-6 | Minor | Receipt script did not reject model-like entries outside `assets/models` | **Closed** — script now asserts the global `.onnx`/`.ort` set equals the four intended paths |
| M-7 | Minor | Test comment said “four models” but imports three | **Closed** — comment corrected; DR-Net is inventory-only and not selected by the GC-only runtime |
| M-8 | Minor | Store listing still said “current-build captures” for the pre-model-inclusive screenshots | **Closed** — wording changed to “pre-model-inclusive draft captures” |
| M-9 | Minor | AAB/APK summary `artifact` fields still pointed at the removed build-output path | **Closed** — summaries now point at the retained `dist/` artifacts and keep `build_output` separately |
| M-10 | Minor | README said “committed receipts” while the final receipts were still working-tree changes | **Closed** — wording changed; the final receipts are committed with this record |

### Honest limitations

- The device install/launch evidence was captured on the preceding signed APK `da30b79a…` on the tested LDPlayer API 28 guest: no `INTERNET` permission, but its private library fails with `private_store_open_failed`. The rebuilt final APK `85c95834…` was host-verified for signature/model/notice inventory but was not reinstalled because the owned guest was retired and index 2 was claimed by another agent. No release import/save/reopen/provider journey is claimed for the rebuilt APK. The provider witness is the debug package with the focused instrumentation test; the release bundled-asset seeding path is not device-verified.
- The packaged source offer is a template naming the public base commit. The exact final public commit must be substituted and the AAB rebuilt/re-reviewed before upload.
- Legal review is deferred; the notice bundle is not legal clearance.
- The feature graphic and refreshed model-inclusive screenshots are not produced; the listing cannot be submitted as-is.
- No Play Console app record, App Signing enrollment, upload or publication was performed.
- The 200 MB dialog / 500 MB base-module limits were inspected on 9 December 2026 and were not re-fetched under the reviewer's no-network constraint.
- No physical-device performance, thermal, OEM or representative-page fidelity claim is made.

## Corrected artifact review (10 December 2026)

A fresh general subagent performed a read-only release-boundary review of the corrected signed artifact from the private release source. It inspected the retained artifacts, the publication package, the ancestry fix and tests, the raw `.local-evidence` capture and the receipt generator. It did not modify the worktree, rebuild, sign, install, use an emulator/device, push, upload or access the network.

### Initial verdict

**NEEDS FIXES** — three Important boundary-record findings and three Minor findings; no Critical finding. The signed artifact itself passed the identity, signature, model, permission, alignment and release-test checks. The Important findings were documentation/receipt defects, not artifact defects. The reviewer stated that after the minimal corrections and after this review was appended, the artifact could be treated as **PASS WITH LIMITATIONS**.

### Findings and dispositions

| ID | Severity | Finding | Disposition |
| --- | --- | --- | --- |
| I-1 | Important | The only retained installed-base pull receipt was the previous `NyKiLfUSsQsNhctgyq4TWA==` install (303,553,797 bytes), while `device-evidence.txt` and other records asserted the current `CeUFYIB4Q0_H1nFiJI_Nog==` install was byte-identical to the retained APK. The current installed base was not measured in a retained receipt. | **Corrected** — `receipts/pull-installed-base.txt` now records the current on-device `sha256sum` and `stat`: 303,553,941 bytes, SHA-256 `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658`, matching the retained APK. The docs cite that receipt. |
| I-2 | Important | `zipalign-16k.txt` and `apk-zipalign-16k.txt` contained an absolute local-clone path in the publishable receipt. | **Corrected** — both receipts were regenerated with the relative input `dist/release-models-signing-publication/app-release.apk`; the first line contains no absolute path. |
| I-3 | Important | Three places still described the API 28 private-library failure as a current blocker: `TESTING-AND-ROLLOUT.md`, `PUBLICATION-DECISION.md` condition 7 and the `PublicationModelRuntimeTest` source comment. | **Corrected** — the testing checklist marks the defect fixed/release-tested and removes it from current blockers; publication-decision condition 7 is satisfied by the private release source plus the release-targeted test; the test comment now says the release package opens the library and the debug test remains the debug-package witness. |
| M-1 | Minor | The GC sentences said “with ONNX Runtime session activity,” which could be read as GC-specific provider execution; the raw ORT lines are generic and are not timestamp-correlated with the GC selection. | **Corrected** — the GC sentences now state UI/provider-availability only; `release-logcat-excerpt.txt` labels the ORT lines generic and not a GC-specific inference witness. |
| M-2 | Minor | `SIGNING-READINESS.md` named the operator-local home-relative key directory. | **Corrected** — replaced with `<operator-secret-dir>/pristinepage-upload.p12`. |
| M-3 | Minor | The receipt generator could copy a local merged manifest that did not belong to an externally receipted AAB/APK. | **Corrected** — the generator now requires `PRISTINEPAGE_RELEASE_MANIFEST` for external artifacts, fails if the manifest is missing, verifies package `app.pristinepage`, and supports versionCode/versionName verification. Rerun with the explicit manifest; its hash remains `bac0bbcd21c39a91bbb63adfa5f24b284b0bf6d815ca2c6cba235abd04952e6e`. |

### Boundary results

| Question | Result |
| --- | --- |
| Exact artifact identity and internal consistency | AAB/APK/test hashes, sizes, signer certificate, merged manifest hash and model hashes match the documents. The installed-base receipt was corrected; the old earlier-package references and the artifact hashes `d1a902`, `85c958` and `da30b79a` are explicitly historical. |
| Fix behavior without weakening external/provider ancestry | Only `AndroidDefaultSourceScope` uses `observePrivate`, `requireDirectChildPrivate`, `requireNamedDirectoryPrivate` and `requireRegularFileInPrivateDirectory` for the OS-owned `filesDir` anchor and direct children; `observe`, `admit`, `withDerivedAnchor`, `requireDirectChild`, `requireNamedDirectory`, `requireRegularFileOnMount`, inventory topology, empty-folder checks and library tree reads remain strict and are still used by external/provider call sites. The release-targeted test passes. |
| Release-targeted test validity | Valid. Test APK package `app.pristinepage.test`, target `app.pristinepage`, runner `androidx.test.runner.AndroidJUnitRunner`, same upload certificate. Raw result `OK (1 test)`, Time 0,151. `dumpsys` flags `HAS_CODE ALLOW_CLEAR_USER_DATA LARGE_HEAP` with no `DEBUGGABLE`; `run-as app.pristinepage id` reports `package not debuggable`; no `private_store_open_failed`/`library-failed` in either captured logcat. The data module's own androidTest targets the debuggable test app and was not run against the release app; the documents state this correctly. |
| Device journey | Supported for launch, private-library open, synthetic import, save/reopen, UVDoc selection/persistence, DocQuad four-corner detection and accepted frame, JPEG export hash/dimensions and absence of INTERNET. GC is UI exposure and Medium selection only. |
| Publication blockers and limitations | No upload, deferred legal review, final public source commit, API 26/27 export, PNG, store assets and emulator-only proof are stated. The stale current-blocker text was corrected. |
| Secrets and private paths | No password, keystore bytes, private key, token or signing secret found. The absolute zipalign path was corrected; the home-relative key-directory template was replaced. `.local-evidence` is ignored. |
| Receipt generator | Summaries point at `dist/release-models-signing-publication` and `build_output` is null for external artifacts. Model set/hash/total checks are fail-closed. The manifest fallback was replaced by an explicit, verified input. |

### Exact artifact values verified

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| `app-release.aab` | 289,373,190 | `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b` |
| `app-release.apk` | 303,553,941 | `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658` |
| `app-release-androidTest.apk` | 859,448 | `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1` |
| Exported JPEG | 34,665 | `784c74b7f3c468f6399b6bbdc0b7bff1f24a2ef216454efe5e340b37fd42fc21` (640 × 480) |
| Upload certificate | — | `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1` (RSA 4096, `CN=PristinePage Upload, O=PristinePage`) |
| Merged release manifest | 7,622 | `bac0bbcd21c39a91bbb63adfa5f24b284b0bf6d815ca2c6cba235abd04952e6e` |

Model entries verified in both AAB and APK: DocQuad 13,404,960 / `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a`; UVDoc 31,684,150 / `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6`; GC-Net 5,958,076 / `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3`; DR-Net 16,015,066 / `98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94`.

Additional checks passed: AAB `jarsigner -verify` `jar verified` with one upload-key signer (SHA384withRSA, RSA 4096; `PRISTINE.SF`, `PRISTINE.RSA`, `MANIFEST.MF`); APK `apksigner verify` with v2/v3 true at minSdk 26 and v1 true at `--min-sdk-version 21`, one signer, no debug signer; `zipalign -c -P 16 -v 4` `Verification successful` with uncompressed native libraries; only `CAMERA`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` and `app.pristinepage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, no network permission; AAB 727 entries / 289,232,074 compressed / 536,562,607 uncompressed; APK 719 / 303,362,317 / 500,214,865; models 67,062,252; native libraries 9 / 44,282,048; OCR 124 / 344,846,851; app notices 87 / 808,780; OCR notices 8 / 989,721.

### Honest limitations

- The reviewer did not rebuild the artifact. Identity rests on the retained bytes, hashes, signature, model inventory and recorded build; the AAB has no valid VCS commit stamp.
- The device proof is one synthetic page set on one LDPlayer API 28 emulator. No physical-device, thermal, OEM, representative-page or general release-quality evidence.
- GC is UI/provider-availability only; it is not a persisted-GC-recipe or inference-fidelity measurement. The persisted recipe is UVDoc; generic ORT activity is not correlated with the GC selection.
- UVDoc evidence supports selection and persisted recipe state, not output fidelity. DocQuad supports four-corner detection and acceptance, not detection quality across pages.
- The successful save was a later run; the raw logcat contains an earlier `RESOURCE_LIMIT draft_render_failed` and a “No matching save was found” draft path before the successful album. The claim does not establish first-attempt or general save reliability.
- The host policy test is source-string based; it proves `AndroidDefaultSourceScope` no longer calls the strict helpers and the strict helpers remain, but does not dynamically exercise external/provider ancestry. Those call sites are code-reviewed, not dynamically witnessed in this release run.
- The exact `fdinfo` failure cause is inferred from the failing call path; no errno or SELinux denial is retained. The fix is validated behaviorally by the release private-store open and the release-targeted test.
- The release-targeted test APK is evidence only, not part of the release artifact; the ordinary androidTest suite remains debug-oriented.
- The source-offer asset is a template naming the public base commit. The exact final public corresponding-source commit must be published, substituted, rebuilt, re-receipted and re-reviewed before upload. The current AAB is not uploadable.
- API 26/27 export, PNG export, feature graphic and refreshed model-inclusive screenshots, legal review, Play App Signing enrollment, privacy-policy hosting and publication remain open.
- The API 28 guest remains running under the operator's allocation claim; retirement is an open cleanup item and its absence/retirement receipt is not in this package.
- The Play size limits were inspected on 9 December 2026 and were not re-fetched under the no-network constraint.
- The new receipt files `apksigner-verify-minsdk21.txt`, `release-private-scope-test.kt` and `release-private-scope-test.txt` must be committed with the documents, or their links will break.

### Corrections applied after the review

I-1: the current installed-base measurement is in `receipts/pull-installed-base.txt` and is cited by `RELEASE-IDENTITY.md`, `README.md`, `device-evidence.txt`, `release-private-scope-test.txt` and the storage receipt. I-2: both zipalign receipts were regenerated with the relative `dist/...` path. I-3: the three stale current-blocker statements were corrected. M-1: GC wording is now UI/provider-only and the ORT excerpt is labelled generic. M-2: the signing record uses `<operator-secret-dir>`. M-3: the receipt generator requires and verifies an explicit manifest and was rerun with it.

### Focused re-check — final verdict

**PASS WITH LIMITATIONS.** The same reviewer performed a read-only focused re-check and found no remaining Critical or Important finding. The six initial findings are closed in content: I-1 current installed-base measurement, I-2 relative zipalign paths, I-3 stale private-store blocker text, M-1 GC wording, M-2 sanitized signing path, and M-3 explicit/verified manifest input. The reviewer re-verified the exact AAB/APK/test/JPEG/installed-base hashes, the upload certificate, the merged manifest, the four model entries, the APK signature, the 16 KiB alignment and the absence of `INTERNET`/`ACCESS_NETWORK_STATE`.

The re-check raised two minor receipt-hygiene items, both corrected after the re-check: M-4, the “docs/receipts-only” wording now names the test-only androidTest comment change; M-5, the debug `PublicationModelRuntimeTest` receipt now has a “Debug-package capability witness; not release evidence” header. The receipt generator was also hardened to validate/copy the explicit manifest before writing the summaries, removing the re-check's summary-before-validation limitation. The remaining new limitation is that the explicit manifest is operator-supplied and not cryptographically bound to the AAB, although its package/version are checked and its hash matches the documented manifest; this is a receipt control, not independent build provenance.

The final release-boundary verdict is **PASS WITH LIMITATIONS**. Publication remains unauthorized; the honest limitations below remain.

## 0.19.0 substituted-offer integration review (10 December 2026)

A fresh general subagent performed two read-only rounds on the integrated 0.19.0 candidate: an initial boundary review and a focused re-review after corrections. It inspected the retained AAB/APK, the offer, the commit graph, the canonical pin and gate, the publication records and the ignored local evidence. It did not modify the repository or artifacts, rebuild, sign, install, use an emulator, push or access the network.

### Initial verdict and findings

The initial verdict was **FAIL for the publication package; PASS for the retained artifact integrity and the commit/byte-drift boundary**. No artifact-integrity defect was found. The blocking findings were:

- **C-1 Important/Critical-class record defect:** the operator upload records still named the 0.18.0/37 artifact and a nonexistent `dist/release-models-signing-publication` path.
- **C-2 public-history leakage:** an intermediate metadata commit contained the private allocator session ID `ses_da355…`; the tip also contained two `C:\git\...` receipt paths. The public-history guard did not cover those patterns.
- **I-1:** the packaged offer pointed at `RELEASE-IDENTITY.md`, which did not contain the rebuilt hashes at the named source/build commit.
- **I-2:** the documented merged-manifest hash did not match the cited receipt.
- **I-3:** the notice gate was consistency-only; a coordinated manifest-and-file deletion of a mandatory notice could pass.
- **I-4 to I-8:** rights, target-API, signing, rollout and internal-track records still carried 0.18.0 identity or an unproduced 0.19.0 test claim.

### Corrections applied

- The operator records were reconciled to the rebuilt 0.19.0/38 pair, the correct retained path and the rebuilt device proof; the 0.18.0 package and test evidence are explicitly historical.
- The candidate history was rebuilt from sanitized equivalents of the CI and metadata branches. The private session ID and the two absolute receipt paths are absent from every commit reachable from the clean candidate; the original dirty branch and original CI/metadata branches remain local and must not be pushed.
- The canonical pin now uses the 1,516-byte / `26825b02…` offer; the source, AAB and APK checks pass.
- `RELEASE-IDENTITY.md` now contains the rebuilt artifact hashes, and the offer-pointer publication condition is an explicit upload gate.
- The merged-manifest hash is corrected to `aec1ba7c…`.
- The notice gate now requires `SOURCE-OFFER.txt`, `LICENSE-AGPL-3.0.txt` and `NOTICE-INDEX.txt` and has a coordinated-deletion regression test.
- The documented test receipts now record 9 focused tests and 27 full tests (1 skipped), matching the clean candidate.

### Focused re-review verdict

**PASS WITH LIMITATIONS.** No Critical finding remains. The focused re-review confirmed the clean history, artifact hashes, offer identity, signature, four models, 87 notices, no network permission and 16 KiB alignment. It raised two Important receipt/process items, both corrected after the re-review: the committed canonical test receipts had the old 7/25 counts, and the push target/branch name was ambiguous. The clean candidate is `integration/release-0.19.0-publication-clean`; its current pin commit is `b9f571e60f9a9009a78603566bede3ad550bb9da`. The independent review covered the equivalent pre-rewrite candidate. After the review, the two top docs commits and the merge messages were rewritten to remove non-ancestor SHA citations; only `artifact-tree.json`, `REVIEW.md` and `SHA256SUMS` references changed, with no artifact or application-tree change. The public-history guard on the artifact/receipt tip `244fb71e338e2c682e7b090c809f39c01f34fdf4` exited 0; the final record-only commit was guard-checked separately before handoff.

The remaining Important release condition is **I-1**: the packaged offer's pointer to `RELEASE-IDENTITY.md` resolves only when the updated record is published. Publishing the updated record is part of the final public-commit decision; otherwise a rebuild with a corrected offer is required. This is an upload gate, not an artifact-integrity defect.

### Honest limitations

- The artifact was not rebuilt at the clean tip. `app/src` is identical between `e99ad946` and the tip, and the only `app/` difference is the CI gate task, so the retained bytes are consistent with the recorded build; the review is receipt-backed, not a tip rebuild.
- No remote state was inspected; `origin/main` is `9b2f598f` locally and `e99ad946` has no remote ref. The "public commit" claim rests on local refs.
- The signing keystore, Play Console, App Signing, legal review, privacy hosting and physical/representative performance evidence were not accessed.
- The packaged `NOTICE-INDEX.txt` byte total and five `sha256-<H>.txt` filenames have documented discrepancies that require an artifact rebuild to correct; the rights record discloses them.
- The unsanitized local refs still contain the earlier history. Only the clean candidate is safe to push, with an explicit refspec.
- Publication remains unauthorized; no upload, legal clearance or release-quality claim is made.
