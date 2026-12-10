# Signing readiness and key separation

The 9 December 2026 publication-preparation decision authorized creation of the production upload key under Play App Signing and a signed local release build. That work is complete. The key and its recovery record are outside the repository and outside `.local-evidence`; no password is present in Git, the build, or this record.

## Current signers

| Signer | Location | Use | Status |
| --- | --- | --- | --- |
| Local development | `.local-signing/debug.keystore` in the main clone (ignored), alias `androiddebugkey`, PKCS12 | Debug APK only, through the `localDevelopment` signing config | Ignored by Git; not a release signer |
| Publication upload | `<operator-secret-dir>/pristinepage-upload.p12` (operator-local, restricted ACL) | Signed release AAB and local release APK | Created; RSA 4096; alias `pristinepage-upload`; validity 10000 days |
| Play app signing | Held by Google after Play Console enrollment | Distribution signing | Not yet enrolled; operator action at upload |

The development certificate is `CN=PristinePage Development, O=Local Development`, RSA 2048, SHA-256 `7ef552d3eab5d93fac15b3d2dd7233f1b50a170d2baf68460b12f6085f8dadee`. It is a disposable local identity and must never be used for Play or any user-facing release.

## Publication upload key

| Item | Value |
| --- | --- |
| Keystore | `<operator-secret-dir>/pristinepage-upload.p12` (PKCS12) |
| Alias | `pristinepage-upload` |
| Key | RSA 4096, self-signed SHA384withRSA |
| Validity | 10000 days (created 9 December 2026; expires 26 April 2054) |
| Certificate SHA-256 | `DA:24:83:57:62:B5:EF:53:8A:E8:C5:06:4E:2C:9F:83:25:3E:7D:03:7F:DF:54:37:EB:E8:39:91:AD:2D:90:E1` |
| Password | Random, stored only in the restricted key directory's `password.txt`; never printed in this record |
| Recovery | `RECOVERY.md`, `key-metadata.json` and `certificate.txt` in the same restricted directory |

The directory ACL grants the current user, SYSTEM and Administrators only. The keystore and password must be copied to an offline operator-controlled secret store; this workstation copy is not a backup.

## Build configuration

Release signing is opt-in and secret-free in Git:

```text
-PpristinepageSigningProperties=<operator-local signing.properties>
```

The untracked properties file supplies `storeFile`, `storeType`, `storePassword`, `keyAlias` and `keyPassword`. `app/build.gradle.kts` reads it only when the property is supplied; a default build keeps `signingConfig = null` for release. A publication build (`-PpristinepagePublication=true`) fails closed if either the signing properties or the verified model directory is absent.

The release build uses the upload key only. Play App Signing re-signs the distributed APK set with the app signing key after enrollment. The upload certificate is not the distribution certificate.

## Verification commands

Run after the build, with the build-tools and JDK already installed:

```text
apksigner verify --print-certs dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk
jarsigner -verify -verbose -certs dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab
keytool -list -v -keystore <operator-secret-dir>/pristinepage-upload.p12 -alias pristinepage-upload
```

The exact local commands, artifact hashes, certificate digest and signer count are recorded in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md), [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) and [`receipts/`](receipts/). Passwords are supplied through `-storepass:env` or the untracked properties file, never on a logged command line.

## Separation rules

- The development signer is debug-only and is not an upgrade identity. Debug and release packages have different application IDs (`app.pristinepage.debug` versus `app.pristinepage`), so they do not share an install/upgrade chain.
- No production key, keystore password, Play service-account JSON, API token or upload credential is present in the repository, the publication package or the AAB.
- `.local-signing/` is ignored by Git. The release build's `signingConfig = null` default means a routine `assembleRelease` cannot silently pick up the development key.
- A signed AAB is not a publication. It still requires Play Console app content, listing, data safety, content rating, testing-track and production-release actions.
- Any future automation must read signing material from an operator-controlled secret store, never from a tracked file, and must verify the certificate fingerprint before upload.

## Blockers

| Item | State |
| --- | --- |
| Production/upload key creation | **Done** — upload key created outside the repository |
| Play Console app record and App Signing enrollment | **Not performed**; operator action at internal-track upload |
| Signed upload AAB | **Done locally** — the rebuilt upload-shaped AAB is 289,372,947 bytes / `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68`; the accepted pre-substitution `6178337f…` build is historical |
| Key custody and recovery plan | **Local restricted copy created**; offline operator backup still required |
| Play Console upload and publication | **Not performed and not authorized** |
