# Testing-track and rollout plan

This plan is for the operator's Play Console actions after the release blockers are resolved. It does not authorize a track upload or a production release. Feature acceptance is owned by T-01–T-11 and is not re-run here; the testing tracks check distribution, install/update, policy and release behavior.

## Track sequence

| Stage | Track | Purpose | Exit criteria |
| --- | --- | --- | --- |
| 0 | Local only | Exact AAB/APK inspection and operator review | This package reviewed; rights, signing and scope blockers dispositioned |
| 1 | Internal testing | Fast install/update and policy check with a small trusted group | Signed upload accepted; install/update on the internal track; no immediate crash/ANR; listing preview and data-safety form consistent |
| 2 | Closed testing (alpha) | Bounded external validation and Play review feedback | The closed-testing requirement that applies to the account is met; no release-blocking crash, data-loss or policy finding; store listing assets approved |
| 3 | Open testing (optional beta) | Wider optional testing if the operator wants it | No new release blocker; feedback triaged; rollout decision recorded |
| 4 | Production staged rollout | Percentage-based release | 5% → 20% → 50% → 100%, with halt criteria below |

A new personal Play developer account may be subject to a closed-testing requirement (tester count and duration) before production access. Recheck the current requirement in Play Console at submission; this plan does not assert a specific number or duration.

## Internal testing checklist

- [x] Bundle the four verified models for the publication build; keep default/debug builds model-free and fail closed on a missing or changed model.
- [x] Package the notice/attribution bundle and the AGPL corresponding-source offer; record the deferred legal review rather than claiming clearance.
- [x] Create the production upload key outside the repository; record the upload certificate SHA-256.
- [x] Sign the exact AAB/APK with the upload key; verify with `apksigner` and `jarsigner`; no debug signer.
- [x] Prepare [`INTERNAL-TRACK.md`](INTERNAL-TRACK.md) with the exact artifact, tester setup, data-safety/content-rating reuse, privacy-policy hosting and app-size note.
- [ ] Resolve or explicitly disposition the remaining release blockers in [`README.md`](README.md): the deferred legal review/final source commit, API 26/27 export and PNG scope. The API 28 release private-library defect is fixed by the private release source and release-tested; do not re-open it as a current blocker.
- [ ] Upload to internal testing with a new version code only if the binary changes; do not reuse version code 37 for a different binary.
- [ ] Complete App content: privacy policy URL, ads, app access, content rating, target audience, data safety, government/financial/health/news declarations.
- [ ] Verify the store listing preview: title, short/full description, icon, screenshots, category, contact details.
- [ ] Install from the internal track on a clean device/emulator and update over an older internal build. Confirm the application ID, version, signature and data behavior.
- [ ] Run the Play pre-launch report and review crashes, ANRs, accessibility and screenshot captures. Pre-launch devices are a distribution check, not a substitute for the owning feature evidence.
- [ ] Confirm the offline behavior: no network permission, import/edit/save/reopen/export/OCR work with only installed assets.
- [ ] Confirm backup is disabled and exported files are the user's portability route.

## Closed testing checklist

- [ ] Use a representative group of testers; do not target children.
- [ ] Exercise the ordinary journeys on the signed build: import/capture, correct, save/reopen, OCR/search, export PDF/JPEG/ZIP, share, delete album, cancel/interruption recovery.
- [ ] Exercise the known limits explicitly: API 26/27 export refusal (if still supported), PNG absence, real third-party share destinations, selected-folder commands, cold-process recovery.
- [ ] Review Play Console vitals for crashes/ANRs; no app telemetry is collected by the app, so use Play/system vitals and tester reports.
- [ ] Confirm the privacy policy, data safety answers and content rating still match the build.
- [ ] Record every finding with build hash, device/API, reproduction and disposition.

## Production rollout

| Step | Percentage | Duration / gate |
| --- | --- | --- |
| 1 | 5% | At least one full day or the operator's chosen observation window; no release-blocking crash/ANR or data-loss report |
| 2 | 20% | Same gate; review vitals and support reports |
| 3 | 50% | Same gate |
| 4 | 100% | Only after the prior steps show no release blocker |

The exact observation windows are operator decisions; do not claim a measured crash-free rate without Play Console data.

## Halt and rollback criteria

Halt the rollout and investigate if any of the following occurs:

- A crash or ANR attributable to the release on an ordinary journey.
- Data loss, source overwrite, wrong-document export, or a committed metadata/file mismatch.
- An unexpected network permission or transmission, or a backup/transfer path that exposes app data.
- A privacy-policy, data-safety or content-rating mismatch.
- A share/export that exposes a path outside the intended provider grant.
- A rights/notice challenge or a store-policy enforcement notice.

Rollback is a staged-rollout halt plus a fixed AAB with a higher version code. Play does not offer an instant universal un-publish; users who already installed the release retain it until they update or uninstall. Keep the previous AAB and its receipts. Do not reuse a version code for different bytes.

## Evidence and release-record fields

For every track action, record:

- Track, version name/code, AAB SHA-256, upload certificate SHA-256 and app signing certificate SHA-256.
- Play Console release status and rollout percentage.
- Pre-launch report ID and the reviewed devices/APIs.
- Tester group size and the closed-testing requirement status, if applicable.
- Every halt/rollback decision with the finding and the fix.

## Limits stated up front

- The corrected signed T-12 APK (`ee101d9a…`) was installed on one LDPlayer API 28 guest; no Play Console upload or track run occurred. It launched in 797 ms, opened its private library without `private_store_open_failed`, ran a synthetic import/save/reopen journey, exercised UVDoc and DocQuad and the GC illumination UI gate, and exported a JPEG with a verified destination copy. The release-targeted `PrivateSourceScopeTest` passed `OK (1 test)` in the non-debuggable `app.pristinepage` process. This is one synthetic page set on one emulator; it is not a physical-performance, thermal, OEM or representative-page claim, and the persisted album recipe is UVDoc rather than a persisted-GC-fidelity claim.
- Emulator/LDPlayer evidence is sufficient for feature validation under U-07, not for physical performance, thermal, OEM, representative-page fidelity or all-device compatibility.
- The app has no telemetry, so production monitoring relies on Play Console vitals, system crash reporting and user reports; do not claim an in-app analytics dashboard.
- The five draft screenshots are not a substitute for the final store asset review.
