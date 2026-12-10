# Play Console internal-testing checklist

This is the operator checklist for uploading the exact signed model-inclusive AAB to the Play Console internal testing track. It does not authorize the upload, a closed/open test or any production rollout. Upload and publication remain separate operator actions.

## Exact artifact

| Item | Value |
| --- | --- |
| Package | `app.pristinepage` |
| Version name / code | `0.19.0` / `38` |
| Source identity for the artifact | metadata build commit `e99ad9468ec94def8e6a6416a4af8801bb288aba` (one commit above public source `9b2f598f`; the only difference is the packaged `SOURCE-OFFER.txt`); AAB SHA-256 `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` |
| Candidate | the clean integrated `integration/release-0.19.0-publication-clean` history recorded in [`README.md`](README.md) and [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md); do not push the unsanitized draft branches |
| AAB path (retained artifact) | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab` |
| AAB bytes / SHA-256 | 289,372,947 / `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` (the hash is the upload identity) |
| Local signed APK | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk`, 303,553,679 bytes / `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89` (inspection and emulator verification only; do not upload an APK) |
| Release-targeted test APK (evidence only) | **Not built for 0.19.0.** The prior 0.18.0 test APK `7caae0c7…` is historical and is not evidence for this artifact. |
| Upload certificate SHA-256 | `DA:24:83:57:62:B5:EF:53:8A:E8:C5:06:4E:2C:9F:83:25:3E:7D:03:7F:DF:54:37:EB:E8:39:91:AD:2D:90:E1` |
| Upload key alias | `pristinepage-upload` |
| Signing model | Play App Signing: this is the upload key; Google holds the app signing key |

The AAB and APK are local artifacts. They are not in Git, `.local-evidence`, a public URL or any store track. Keep the AAB and the matching receipt together.

## Before upload

1. **Keep the offer synchronized with the final published commit.** The packaged `assets/notices/SOURCE-OFFER.txt` now names public source `9b2f598f` and discloses the metadata-only build commit `e99ad946`. Before upload, publish the exact build commit (or publish a final commit, substitute it and rebuild), publish the updated `RELEASE-IDENTITY.md` record so the offer pointer resolves, then re-verify the four models/notices/signature, regenerate receipts and obtain a fresh release-boundary review. Do not upload a byte stream whose offer no longer matches the published source.
2. Confirm the rebuilt AAB hash `601ef25f…` and the upload certificate fingerprint in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) match the file about to be uploaded. Do not upload a rebuilt byte stream under the old receipt.
3. Confirm version code `38` is unused in the Play Console for `app.pristinepage`. If the binary changes, use a higher code and a new receipt; never reuse a version code for different bytes.
4. Confirm the operator has an offline recovery copy of the upload keystore and password. The workstation copy is not a backup.
5. Confirm the four models are present in the rebuilt AAB and the upload certificate is the publication key, not the debug key. The fresh release-boundary review records the checks.
6. Read the release-package evidence and remaining limits below before promising testers the neural methods. The API 28 private-store defect is closed; API 26/27 export and the GC persisted-recipe limit remain open.

## Play Console steps

1. **Create the app record.** Use the exact package `app.pristinepage` and the approved title `PristinePage: Doc & Photo Scan` (30 characters). Do not create a second package or rename the application ID.
2. **Enroll in Play App Signing.** For a new app, use the normal Play Console enrollment path. Google generates/protects the app signing key. Record the app signing certificate SHA-256 shown by Play Console; it is distinct from the upload certificate above.
3. **Upload the AAB to Internal testing.** Create an internal-testing release, upload the exact AAB, add release notes and save. Do not promote to closed, open or production.
4. **Add testers.** Create an internal tester list (email addresses or a Google Group), add the testers to the internal-testing track and send the opt-in link. Internal testing is the smallest trusted group; no public link.
5. **Complete App content.**
   - **Privacy policy:** host the finalized [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) at a public HTTPS URL and enter that URL in the listing and Data safety form. Hosting is an operator action and is not done by this package.
   - **Ads:** No.
   - **App access:** No login or account. Provide any reviewer instructions needed to reach the main screen; the app opens without credentials.
   - **Content rating:** Complete the IARC questionnaire using [`CONTENT-RATING.md`](CONTENT-RATING.md): utility/productivity, 13+ target audience, no ads, no purchases, no online interaction, user-directed share sheet only, no unrestricted web access.
   - **Target audience:** 13+ unless the operator deliberately chooses a child-directed scope; do not select Families/child-directed unless that decision is recorded.
   - **Data safety:** Use [`DATA-SAFETY.md`](DATA-SAFETY.md): no collection, no app-initiated sharing, on-device processing, camera only when the user chooses it, backup disabled, user-controlled export/share. Confirm Play's user-initiated-share exclusion for the system share sheet; if Play treats it as sharing, declare files/photos as shared for app functionality and update the privacy policy.
   - **Government/financial/health/news declarations:** No, unless the operator's content changes the answer.
   - **Advertising ID:** No.
6. **Complete the store listing.** Use [`STORE-LISTING.md`](STORE-LISTING.md). The title is `PristinePage: Doc & Photo Scan`. The icon exists. **The required feature graphic is not produced and the five screenshots predate the model-inclusive build; both are store-listing blockers. Do not upload the listing until they are produced or approved.** The model-inclusive build must be the one shown in the screenshots. The listing must not claim PNG export, API 26/27 PDF readback or neural methods until those features have their own release evidence.
7. **Review the pre-launch report.** Run the Play pre-launch report on the internal release. Treat it as a distribution/device check, not as a replacement for the owning feature evidence.
8. **Install from the internal track.** On a clean emulator/device at a release-supported API, install from the internal-testing opt-in link. Verify package, version, signature, launch and offline behavior. The tested API 28 release package opens its private library and runs the release import/save/reopen/UVDoc/DocQuad/export journey; still record any API-specific failure. Do not claim GC persisted-recipe fidelity, API 26/27 export or representative-page fidelity from that proof. Then install over the previous internal build to check update behavior. Record the results and any API-specific failure.
9. **Stop.** Do not promote to closed, open or production without a separate operator decision and a fresh release-boundary review.

## Release-package evidence and remaining limits

The rebuilt signed package installs and launches on the tested LDPlayer API 28 guest with no `INTERNET` permission and opens its private library without `private_store_open_failed`. On that release package, a synthetic page was imported, saved and reopened, GC Neural medium and UVDoc persisted across restarts, DocQuad four-corner detection was accepted and saved, and a JPEG was exported with a verified destination copy. No 0.19.0 release-targeted test APK was built; the prior `PrivateSourceScopeTest` evidence belongs to the historical 0.18.0 package and is not claimed here. The API 28 private-store defect recorded in the standard-neural-UI handoff is closed by the private release source; detail is in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) and [`receipts/offer-rebuild/device-proof.md`](receipts/offer-rebuild/device-proof.md).

This is not a general release-quality claim. The proof is one synthetic page set on one LDPlayer API 28 emulator. Do not claim GC persisted-recipe fidelity (the persisted album recipe after the later save is UVDoc), API 26/27 PDF readback, PNG export, representative-page fidelity, physical performance, thermal or OEM behavior. Testers on other supported APIs must record their own results and any API-specific failure.

## App-size note

The base module is above the 200 MB advisory threshold. Play may show a non-blocking large-app dialog to users on mobile data; the 200 MB figure is not a hard limit. The Play base-module limit is 500 MB, the per-feature-module limit is 500 MB, an install-time asset pack is limited to 1.5 GB, and modules plus install-time asset packs are limited to 4 GB cumulative. The exact Play-calculated download size is available only after upload. Do not add an asset pack or a downloader to avoid the dialog; the models are intentionally bundled and the app has no `INTERNET` permission.

## Tester setup

- Use a small trusted internal group; record the group name and member count in the release record.
- Give testers the exact opt-in link and the build version.
- Ask testers to exercise import/capture, save/reopen, OCR/search, batch edit, PDF/JPEG/ZIP export and share on the internal build. The API 28 release package now opens its private library and the neural detection, curved correction and illumination UI gates were exercised there; still record each tester's API-specific result and failure rather than assuming a silent pass. Do not ask testers to treat the GC selection as a persisted-GC-recipe or output-fidelity proof.
- Collect only synthetic or tester-approved content. Do not request personal documents.
- Record every finding with the AAB hash, device/API, reproduction steps and disposition.

## Separation from production

- Internal testing does not imply a production rollout.
- A closed-testing requirement for a new personal developer account may apply before production access; recheck the current Play Console requirement at submission.
- Production rollout, staged percentages and any halt/rollback decision require a separate authorization and the current [`TESTING-AND-ROLLOUT.md`](TESTING-AND-ROLLOUT.md) gates.
- Do not reuse version code 38 for a different binary; do not reuse this receipt after a rebuild.

## Open operator actions

| Action | State |
| --- | --- |
| Host the privacy policy at a public URL | Not performed |
| Create the Play Console app record | Not performed |
| Enroll in Play App Signing and record the app signing certificate | Not performed |
| Upload the AAB to internal testing | Not performed and not authorized |
| Recruit testers and run the internal track | Not performed and not authorized |
| Final corresponding-source commit substitution | Must be completed before upload |
| Independent legal review of the deferred model/ported-code questions | Deferred by the operator; not performed |
