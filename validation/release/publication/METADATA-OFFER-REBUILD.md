# 0.19.0 corresponding-source metadata rebuild

Status: **integrated local signed rebuild prepared; publication remains unauthorized and the candidate is not upload-ready.** This record covers the metadata-only rebuild that replaces the packaged source-offer template, now integrated with the release publication-asset gate. It does not claim legal clearance, an independent release-boundary verdict, a Play Console upload or a published release.

## Source offer and commit offset

| Item | Value |
| --- | --- |
| Public source named by the packaged offer | `9b2f598fd2550eb44d105da1a4498b1d448b52f2` |
| Metadata build commit | `e99ad9468ec94def8e6a6416a4af8801bb288aba` |
| Offset | exactly one commit; the metadata commit changes only `app/src/main/assets/notices/SOURCE-OFFER.txt` |
| Public repository | `https://github.com/lrq3000/PristinePage` |
| Version | `0.19.0` / Android version code `38` |
| Packaged offer | `assets/notices/SOURCE-OFFER.txt`, 1,516 bytes, SHA-256 `26825b021b217fc1fda253a61e1fa4aa91a529f5b939c45ac24f2021a28a06f8` |

The offer names the final public source commit and states that the signed artifact was built from the immediately following metadata-only commit, whose sole difference is the packaged offer itself. The rebuilt artifact therefore has a disclosed one-commit offset between the named source and its build commit. If the release owner requires the offer to name the exact build commit instead, the owner must publish that commit, substitute it, and rebuild again; this record does not make that decision.

## Rebuilt artifacts

| Artifact | Retained path | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Signed release AAB | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab` | 289,372,947 | `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` |
| Signed release APK | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk` | 303,553,679 | `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89` |

Both archives were built from `e99ad946` with the same four hash-pinned models, the retained OCR stage and the existing publication upload key. The AAB is the upload-shaped artifact; the APK is the local verification/install shape. The later CI/docs/pin commits do not change the packaged application bytes; the only `app/` change is the gate's build-script verification task.

## Verification performed

- The packaged offer is byte-identical in source, AAB (`base/assets/notices/SOURCE-OFFER.txt`) and APK (`assets/notices/SOURCE-OFFER.txt`).
- One upload signer, `CN=PristinePage Upload, O=PristinePage`, certificate SHA-256 `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1`; AAB `jar verified`; APK v2 and v3 verified, one signer.
- Exactly four model files, 67,062,252 bytes, with the same pinned hashes as the accepted 0.19.0 build.
- 87 app notice files; no unexpected notice or model-like entry.
- No `INTERNET` or `ACCESS_NETWORK_STATE` permission in the APK manifest or permission dump.
- `zipalign -c -P 16 -v 4`: `Verification successful`.
- The implemented publication-asset gate is exercised against the integrated canonical manifest: source 87 notices; AAB and APK 4 models and 87 notices. The canonical `required-publication-assets.json` pins the substituted offer at 1,516 bytes and `26825b02...`.
- Entry-level comparison with the accepted `9b2f598f` pair: 723 AAB entries and 715 APK entries are unchanged; only the offer and the signature metadata differ.

## Clean-install API 28 proof

The exact signed APK (303,553,679 bytes, SHA-256 `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89`) was installed clean after uninstalling the prior package on LDPlayer guest `agent-pristinepage-batch-94ebea5ddec3` (index 1, `emulator-5556`, API 28). The installed base matched the retained APK. The private library opened; a synthetic page was imported, saved and reopened across a process restart; GC Neural medium persisted; the album JPEG was saved as a verified 640x480 destination copy (54,783 bytes, SHA-256 `a1161610fbe2475bbb7a1c55d4dba11830388c112ac35093b267d6a1f2aea984`); UVDoc persisted across a restart; and DocQuad four-corner detection was accepted and saved on page 3. The app-only log contained 0 private-store failures, 0 save-resource failures, 0 fatal exceptions and 5 neural runtime sessions. The guest was stopped and released, with its disk retained.

The proof is one synthetic page set on one LDPlayer API 28 emulator. It is functional evidence, not a representative-page fidelity, physical-performance, thermal, OEM, API 26/27 export, PNG or release-quality claim.

## Receipts

- [`receipts/offer-rebuild/device-proof.md`](receipts/offer-rebuild/device-proof.md) — exact clean-install journey, installed hash, export and log counts.
- [`receipts/offer-rebuild/post-build-summary.json`](receipts/offer-rebuild/post-build-summary.json) — artifact hashes, offer identity, signer, alignment and the temporary-manifest gate results.
- [`receipts/offer-rebuild/proof-summary.json`](receipts/offer-rebuild/proof-summary.json) — machine-readable device, launch, export and negative-check record.
- [`receipts/offer-rebuild/aab-summary.json`](receipts/offer-rebuild/aab-summary.json) and [`receipts/offer-rebuild/apk-summary.json`](receipts/offer-rebuild/apk-summary.json) — archive inventories, model and notice totals.
- [`receipts/offer-rebuild/SOURCE-OFFER.source.txt`](receipts/offer-rebuild/SOURCE-OFFER.source.txt), [`.aab.txt`](receipts/offer-rebuild/SOURCE-OFFER.aab.txt) and [`.apk.txt`](receipts/offer-rebuild/SOURCE-OFFER.apk.txt) — byte-identical offer copies from source and both archives.
- [`receipts/offer-rebuild/SHA256SUMS`](receipts/offer-rebuild/SHA256SUMS) — verified hashes for this receipt set.
- [`receipts/offer-rebuild/canonical-source-check.txt`](receipts/offer-rebuild/canonical-source-check.txt), [`canonical-aab-check.txt`](receipts/offer-rebuild/canonical-aab-check.txt) and [`canonical-apk-check.txt`](receipts/offer-rebuild/canonical-apk-check.txt) — canonical pin gate results.
- [`receipts/offer-rebuild/canonical-focused-tests.txt`](receipts/offer-rebuild/canonical-focused-tests.txt) and [`canonical-full-tests.txt`](receipts/offer-rebuild/canonical-full-tests.txt) — 9 focused and 27 full tests (1 skipped).
- [`receipts/offer-rebuild/artifact-tree.json`](receipts/offer-rebuild/artifact-tree.json) — build-commit ancestry, offer identity and artifact/tree comparison.
- [`receipts/offer-rebuild/public-history-guard.txt`](receipts/offer-rebuild/public-history-guard.txt) — public-history guard exit 0 on the artifact/receipt tip.

Raw UI dumps, screenshots, full logcat and the exported JPEG remain in the ignored `.local-evidence/release-0.19.0-substituted/` store.

## Open gates

1. The canonical publication-asset manifest pins the substituted offer at 1,516 bytes and `26825b02...`; the source and artifact checks pass. Keep that pin synchronized if the offer or build commit changes.
2. The final public commit substitution decision remains with the release owner: this rebuild names `9b2f598f` and discloses the one-commit metadata offset; it does not name `e99ad946` or a release tag. The updated release record must be published so the packaged offer pointer resolves.
3. The focused independent re-review verdict is **PASS WITH LIMITATIONS**, with no Critical finding; the remaining Important offer-pointer publication condition is recorded in [`REVIEW.md`](REVIEW.md).
4. Legal review of model and ported-code provenance remains deferred; the packaged notices are not a clearance.
5. Play Console upload, App Signing enrollment, store assets, privacy-policy hosting, API 26/27 export and PNG scope remain separate gates.
6. Push only the clean `integration/release-0.19.0-publication-clean` ref (or the final renamed clean ref); the unsanitized draft and original CI/metadata branches must not be pushed.
7. No push, merge, tag, upload or version bump is included.
