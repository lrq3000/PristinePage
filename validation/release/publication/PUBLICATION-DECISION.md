# Publication decision record

## Decision

**Publication is not authorized.** The T-12 package is prepared for operator review, but no production key was created, no Play Console account or listing was changed, no privacy policy was hosted, no store upload occurred and nothing was published. The release AAB and APK are unsigned local artifacts.

## Candidate

| Item | Value |
| --- | --- |
| Candidate commit | `f1a8943ab3888982e58f52dfa3e69c2d54a9e648` |
| Version | 0.18.0 / code 37 |
| Application ID | `app.pristinepage` |
| Release AAB | 226,964,260 bytes; SHA-256 `2541858ad858226c02c9805e4814563b35880fd130036c8709f3c016921d3391`; unsigned |
| Release APK | 241,117,009 bytes; SHA-256 `1eaf80af263c66039bacaf883ed6081e0b3e2238436ed8499132b128912b149c`; unsigned, 16 KiB aligned |
| Package | [`README.md`](README.md) and the records in this directory |

## Required operator-only actions

None of the following has been performed. Each is outside this task's authorization.

| ID | Action | Why it is operator-only | Prerequisites |
| --- | --- | --- | --- |
| OP-01 | Decide and record the rights/notices clearance and the application distribution/corresponding-source offer | Legal/rights decision; the current 0.18.0 notice bundle is incomplete | [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) reviewed; AGPL source offer prepared |
| OP-02 | Decide the U-01 neural distribution path (bundle rights-cleared models, support local model import as the distribution model, or defer publication) | Product and model-rights decision; no model bytes are in the AAB | Rights-cleared assets/runtime and quality/device evidence |
| OP-03 | Decide API 26/27 support and the PNG-export scope | Product/acceptance decision; T-11 documented the API 26/27 limit and the UI has no PNG export | Accept the reduced scope or authorize a feature slice |
| OP-04 | Create the production upload key and enroll in Play App Signing | Signing authority and secret custody; no key exists | [`SIGNING-READINESS.md`](SIGNING-READINESS.md) reviewed |
| OP-05 | Sign the exact AAB with the upload key and verify the certificate | Production signing is not authorized | OP-04 |
| OP-06 | Create/open the Play Console app record and complete App content (privacy policy, ads, access, content rating, target audience, data safety, declarations) | Account and legal declarations | OP-01, OP-03, privacy policy hosted |
| OP-07 | Host the privacy policy at a public URL and put the URL in the listing and Data safety form | External publication and legal review | Final [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) |
| OP-08 | Approve the store listing, screenshots, icon, feature graphic and contact/website fields | Brand, marketing and legal review | Final assets; [`STORE-LISTING.md`](STORE-LISTING.md) |
| OP-09 | Upload the signed AAB to the internal testing track | Store upload is not authorized | OP-04 to OP-08 |
| OP-10 | Run closed/open testing as applicable and review Play Console vitals/pre-launch reports | External testers and account actions | OP-09 |
| OP-11 | Promote to production and choose the staged rollout | Publication is not authorized | OP-10; all release blockers dispositioned |
| OP-12 | Confirm trademark/name clearance and store-listing rights | Legal decision; this package does not clear the PristinePage mark | Legal review |

## Conditions for a future publication authorization

A future authorization should identify the exact candidate, signed AAB hash, Play Console app ID, track, rollout percentage and the operator's disposition of OP-01 to OP-12. At minimum:

1. Rights/notices clearance and a 0.18.0 notice/source offer are recorded.
2. The U-01 model-distribution decision is recorded with rights-cleared assets or an explicit accepted scope.
3. API 26/27 and PNG scope decisions are recorded; the listing does not overclaim.
4. A production upload key exists outside the repository; the signed AAB certificate matches the Play enrollment.
5. The privacy policy is hosted and matches the Data safety answers.
6. The store listing and assets are approved.
7. The signed artifact is tested on the internal track before closed/production.

## What was intentionally not done

- No production/upload key generation, keystore, Play service account or signing secret.
- No Play Console app creation, listing edit, App Signing enrollment, track upload or publication.
- No privacy-policy hosting.
- No dependency, model, toolchain or SDK acquisition.
- No application/build/schema/dependency change to make the AAB; no production code change at all.
- No physical-device operation, store upload, push, merge or publication.
- No claim that the draft privacy policy, data-safety answers, content rating or listing are legally approved.

## Recommended next step

The operator should review this package and decide OP-01 to OP-03 first. Those decisions determine whether the next action is a rights/notice remediation slice, a neural-distribution slice, a scope change, or a fresh release candidate. Production signing and Play Console work should follow only after those decisions and a separate explicit authorization.
