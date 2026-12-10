# Debug release automation

The stdlib-only `build_source_release.py` assembles an AGPL-3.0 Corresponding Source TAR from an exact Git ref and a reviewed input bundle. It reads raw Git blobs, authenticates the pinned materials and 124-pack OCR receipt, and writes a sorted, normalized PAX TAR with a deterministic gzip header and an internal `CONTENTS.tsv`. The output directory also contains `SOURCE-INPUTS.zip`, `SOURCE-DELIVERY.md`, `source-manifest.json`, `RUNTIME-SOURCE-COVERAGE.json` and `SHA256SUMS`. The manifest identifies the exact APK, Git commit/tree and canonical JSON SHA-256 of the input lock. Output is verified in a fresh sibling directory before promotion. Use a new destination for every build.

## Inputs and local commands

[`source_inputs.lock.json`](source_inputs.lock.json) pins byte lengths and SHA-256 for the public [v0.10.2-source assets](https://github.com/lrq3000/PristinePage/releases/tag/v0.10.2-source). It also pins file counts and SHA-256 of sorted `path<TAB>bytes<TAB>sha256<LF>` rows for the historical Git tree, Tesseract4Android, pack inventory and its `pins.tsv`, candidate AAR, publisher inputs, dependency sources, notices and provenance. The archive is a durable source of reusable materials; no cache or private file is required. The source assembly opens no Maven or Gradle repositories. Review changes to Gradle build inputs and record individual fingerprint overrides in `current.dependency_inputs` (use `null` for a reviewed removal). If the dependency sources or the packaged inputs change, independently review and pin a new bundle. Only the numeric app version name/code are ignored for the version-catalog comparison. Preserve the historical profile for the golden test. Nested upstream archives are carried as opaque pinned attachments.

Use Python 3.12+ from the project root. Supply an existing directory of exact asset bytes with `--bundle` or fetch the reviewed public assets to a fresh directory:

```sh
python -B validation/release/build_source_release.py fetch --output ./dist/inputs
python -B validation/release/build_source_release.py build --ref "$TAG" --version "$VERSION" --apk "$APK" --bundle ./dist/inputs --output ./dist/source --dry-run
python -B validation/release/build_source_release.py build --ref "$TAG" --version "$VERSION" --apk "$APK" --bundle ./dist/inputs --output ./dist/source
python -B validation/release/build_source_release.py verify --output ./dist/source --apk "$APK"
```

Create `dist/` first. `TAG`, `VERSION` and `APK` identify a new release candidate. `--dry-run` reads and validates the input bundle and selected Git blobs without writing an output. For later verification, use the tool and input lock from the release's Git ref. For assembling an Android debug APK, create the ignored `.local-signing/` directory and use a local development-only key; the hosted workflow uses:

```sh
keytool -genkeypair -noprompt -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 3650 -alias androiddebugkey -storepass android -keypass android -dname 'CN=PristinePage CI Debug' -keystore .local-signing/debug.keystore
```

The ephemeral certificate varies between builds, so APKs from separate runs do not upgrade each other and cannot be substituted during publication recovery.

## Golden 0.10.2 reproduction

The golden test reconstructs the TAR from its member bytes and Git at `5c73452b8a3df8b1269ccb12a01ec175922ff9b2`. The historical tracked delivery guide was deliberately excluded from that TAR and is a separate pinned asset. The unchanged historical manifest, guide and coverage remain exact; source `SHA256SUMS` is regenerated in its original two-entry order. The TAR must be 359,727,174 bytes and SHA-256 `68e0ba55fd57a1bbbf6d844a600bd1a53ecc060e6d723e683ea719fb31d541b4`. The emitter uses Deflate level 4, PAX, epoch metadata and no directory records. The exact hash has been reproduced with Python 3.13 and zlib 1.3.1; byte equality remains the verification on each other toolchain.

Run `python -B -m unittest discover -s validation/release -v` for fixtures, workflow YAML checks and publication state tests. Workflow tests use Ruby's bundled Psych parser or an already installed PyYAML. To include the golden replay, set `PRISTINEPAGE_GOLDEN_BUNDLE` to a directory with all six pinned assets (a retained exact set, or download with `fetch --kind golden`). Tests stage and discard outputs in their own scratch; the historical release is ineligible for the publication workflow.

## CI, publication and open gates

- Ubuntu runs host/Android JVM tests, lint, and APK/test APK packaging with the checked-in wrapper and JDK 21. Windows runs only the [native OCR AAR builder](../providers/build_ocr_diagnostic_runtime.py), producing its AAR, checksum and compiler/linker evidence. The Android workflow uses the previously pinned candidate AAR from the bundle. PR evidence is retained for seven days. The source tooling job uses only small local fixtures.
- CI and release use the hosted SDK's launcher under `ANDROID_HOME/cmdline-tools/latest/bin`. Each install step checks that launcher and passes the same SDK root explicitly, so a missing command-line-tools layout produces a setup error without relying on `PATH`.
- Release accepts an existing `vMAJOR.MINOR.PATCH` or `vMAJOR.MINOR.PATCH-debug` tag on `main` that agrees with the app version. Use one binary tag per version. Ubuntu builds the exact debug APK first; then builds the source release from the same commit, bound to that APK's SHA-256. A protected `release` environment gates both publication jobs. The workflow verifies and publishes `vMAJOR.MINOR.PATCH-source` first, then rechecks its public assets before adding the APK, `LICENSES.zip`, binary `SHA256SUMS` and a prominent Corresponding Source link to the binary release.
- Existing assets are compared by size and SHA-256 before any upload. Identical assets are skipped; unexpected or mismatching assets stop the run. Rerun failed publication jobs against the same run's original artifacts. If they have expired or a newer build produced different bytes, stop and reconcile with the lead. The workflows never upload the retained input bundle or either signing key; `source-release` carries only newly assembled release assets between jobs.
- Hosted execution and independent pipeline/artifact review remain open. Strict Gradle verification includes the [publisher SHA-256 for the Linux classifier of AAPT2](https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/9.1.1-14792394/aapt2-9.1.1-14792394-linux.jar.sha256) for the existing AGP version. The first cold Ubuntu run still has to verify the downloaded JAR and reveal any other missing host-specific metadata. Confirm the protected environment and tag rules, hosted toolchain, exact release/download checks, redistribution notices and final artifact admission before authorizing publication. Device and production/store acceptance remain separate.

## Publication model and notice gate

[`publication/required-publication-assets.json`](publication/required-publication-assets.json) pins the four publication models and every required app notice file by byte length and SHA-256. [`verify_publication_assets.py`](verify_publication_assets.py) has two modes: `source` verifies `app/src/main/assets/notices` against the pinned notice inventory, and `artifact` verifies the exact models and notices inside a retained AAB (`base/assets/...`) or APK (`assets/...`). Both modes fail closed on a missing file, an unexpected extra file, a wrong length or a wrong digest.

The Gradle publication task `verifyPublicationNotices` runs `source` and `mergeReleaseAssets` depends on it, extending the model-staging fail-closed behavior to the notice bundle. CI runs the focused `test_verify_publication_assets.py` suite and the source check in the `source-release-tooling` job. CI cannot build the signed publication artifact without the private model store and signing material, so the exact `artifact` check is run after each local signed publication build and its result is retained with the release receipts.

Regenerate the manifest only after a reviewed notice or model identity change; the manifest is a release pin, not a generated cache.
