# Signing readiness and key separation

This record prepares the signing decision only. **No production or upload key was created, used or committed.** The release AAB and APK in this package are unsigned.

## Current signers

| Signer | Location | Use | Status |
| --- | --- | --- | --- |
| Local development | `.local-signing/debug.keystore` in the main clone (ignored), alias `androiddebugkey`, PKCS12 | Debug APK only, through the `localDevelopment` signing config | Ignored by Git; not a release signer |
| Release build | `app/build.gradle.kts` release block has `signingConfig = null` | Produces unsigned release artifacts | Correct for this task |
| Production/upload | None present | None | **Not created and not authorized** |

The development certificate is `CN=PristinePage Development, O=Local Development`, RSA 2048, SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee` (colon-free form of `7E:F5:52:D3:EA:B5:D9:3F:AC:15:B3:D2:DD:72:33:F1:B5:0A:17:0D:2B:AF:68:46:0B:12:F6:08:5F:8D:AD:EE`). It is a disposable local identity and must never be used for Play or any user-facing release.

The release APK's `apksigner` receipt is [`receipts/apk-signature.txt`](receipts/apk-signature.txt); it reports `DOES NOT VERIFY` with `Missing META-INF/MANIFEST.MF`, which is the unsigned state. The AAB receipt is [`receipts/aab-signature.txt`](receipts/aab-signature.txt).

## Play App Signing plan

Google Play App Signing separates the app signing key (held by Google) from the upload key (held by the operator):

1. The operator creates the Play Console app record and enrolls the app in Play App Signing. For a new app, this is the normal Play Console path; the app signing key is generated/protected by Google.
2. The operator creates **one upload keystore** outside the repository, for example under an operator-controlled secrets store or an ignored local directory. It must not be the development keystore and must not be committed.
3. The operator builds or signs the exact AAB with the upload key, records the upload certificate SHA-256, and uploads it to the internal testing track first. Google verifies the upload certificate against the enrolled upload key and re-signs the distributed APK set with the app signing key.
4. The operator retains the upload keystore, alias, store password and key password in an operator-controlled secret store with a tested recovery copy. Losing the upload key can be recovered through Play Console's upload-key reset process, subject to Google's current requirements; losing the app signing key is not an operator recovery path when Play App Signing holds it.
5. The operator records the app signing certificate SHA-256 shown in Play Console and the upload certificate SHA-256 in the internal release record. Those are public certificate fingerprints, not private keys.
6. Every later release must use the same upload key or an approved replacement. The release workflow's protected `release` environment is the existing model for secret injection; this task did not add Play credentials to it.

The exact Play Console labels and key-reset eligibility must be rechecked at submission; this package does not claim current Play policy beyond the separation model.

## Illustrative operator commands (not executed)

These commands are for the operator's own signing environment. They are intentionally not run by this task, and the placeholders must be replaced with operator-controlled values. Do not commit the keystore or passwords.

```text
keytool -genkeypair -noprompt -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 10000 \
  -alias pristinepage-upload -keystore <operator-secret-path>/pristinepage-upload.p12 \
  -dname "CN=PristinePage Upload, O=<operator>" -storepass <secret> -keypass <secret>

jarsigner -keystore <operator-secret-path>/pristinepage-upload.p12 \
  -storepass <secret> -sigalg SHA256withRSA -digestalg SHA-256 \
  app/build/outputs/bundle/release/app-release.aab pristinepage-upload

jarsigner -verify -verbose -certs app/build/outputs/bundle/release/app-release.aab
```

The AAB produced in this task is unsigned, so the signing command would create a new signed file or modify a copy; do not overwrite the retained unsigned artifact used by the receipts.

## Separation rules

- The development signer is debug-only and is not an upgrade identity. Debug and release packages have different application IDs (`app.pristinepage.debug` versus `app.pristinepage`), so they do not share an install/upgrade chain.
- No production key, keystore password, Play service-account JSON, API token or upload credential is present in the repository, the publication package or the AAB.
- `.local-signing/` is ignored by Git. The release build's `signingConfig = null` means a routine `assembleRelease` cannot silently pick up the development key.
- A signed AAB is not a publication. It still requires Play Console app content, listing, data safety, content rating, testing-track and production-release actions.
- Any future automation must read signing material from an operator-controlled secret store, never from a tracked file, and must verify the certificate fingerprint before upload.

## Blockers

| Item | State |
| --- | --- |
| Production/upload key creation | **Not authorized and not performed** |
| Play Console app record and App Signing enrollment | **Not authorized and not performed** |
| Signed upload AAB | **Not produced** |
| Key custody and recovery plan | **Operator action required** |
| Play Console upload and publication | **Not authorized and not performed** |

This record is ready for the operator to review the plan; it is not evidence that any signing action occurred.
