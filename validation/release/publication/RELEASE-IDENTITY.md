# Release identity and artifact record

This record describes the exact signed, model-inclusive 0.19.0 publication candidate built for T-12. It is a local build/inspection record and an internal-testing input, not a Play Console upload or a published release. **This file records the accepted `9b2f598f` build. The integrated candidate's current artifact is the substituted-offer rebuild from `e99ad946`; its identity is in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md). In this `9b2f598f` build, the packaged corresponding-source offer was still a template, so this pre-substitution artifact is not upload-ready.**

## Candidate and build

| Item | Value |
| --- | --- |
| Source commit for the application artifact | `9b2f598fd2550eb44d105da1a4498b1d448b52f2` (sanitized `main`) |
| Branch / worktree | `integration/release-models-signing-clean` / the clean `release-integration` worktree |
| Public base | `9b2f598fd2550eb44d105da1a4498b1d448b52f2` (`main`) |
| Version name / code | `0.19.0` / `38` |
| Application ID | `app.pristinepage` |
| Namespace | `app.pristinepage` |
| Compile SDK | 37 |
| Target SDK | 36 |
| Minimum SDK | 26 |
| Build Tools | 36.0.0 |
| AGP / Gradle / Kotlin / KSP | 9.1.1 / 9.3.1 / 2.3.21 / 2.3.14 |
| JDK | Android Studio JBR 21 |
| Build tasks | `:app:bundleRelease`, `:app:assembleRelease` |
| Build result | `BUILD SUCCESSFUL in 11m 21s`; 139 tasks; strict offline dependency verification; 4 workers |

Exact command shape, with `ANDROID_USER_HOME` set to a process-local ignored directory and `ANDROID_SDK_HOME` unset:

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=4 --dependency-verification=strict \
  -PpristinepagePublication=true \
  -PpristinepageSigningProperties=<operator-secret-dir>/signing.properties \
  -PpristinepagePublicationModelsDir=<verified-model-dir> \
  :app:bundleRelease :app:assembleRelease
```

The verified model directory contained exactly the four files listed below. The publication task re-hashes every file on every build and fails closed on absence, length or digest mismatch. The app was not modified between the build and this record. The integrated CI/docs/pin commits add a notice verifier and a build-script dependency; they do not change the packaged application bytes of the `e99ad946` artifact. No new release-targeted test APK was built for 0.19.0; the prior 0.18.0 test APK is historical.

## Artifact hashes and sizes

| Artifact | Retained path | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Signed release AAB | `dist/release-publication-9b2f598f/app-release.aab` | 289,373,105 | `6178337f3711300c0501d7837a4b3db79a86b14570ddfbe73b3fce17a334bb9d` |
| Signed release APK | `dist/release-publication-9b2f598f/app-release.apk` | 303,553,841 | `0ff755b449f81e71431fd5fc98cf3ef40183624d9fea96bd507416dbff7b018f` |

The AAB is the upload-shaped artifact; the APK is the local verification/install shape. Both were signed with the same publication upload key. Raw artifacts are retained outside Git in `dist/release-publication-9b2f598f/`; the committed receipts identify them by hash and size. AAB/APK and evidence are also recorded in the ignored `.local-evidence/release-0.19.0/` store.

### Integrated substituted-offer rebuild

The integrated candidate's current artifact is the metadata-only rebuild from `e99ad946` (one commit above `9b2f598f`; the only difference is the packaged offer). Its exact identity is:

| Artifact | Retained path | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Rebuilt AAB | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.aab` | 289,372,947 | `601ef25f5079011981c1c910133cc3a9b7194a5b4957720557e7ced357274d68` |
| Rebuilt APK | `dist/release-publication-9b2f598f-offer-e99ad946/app-release.apk` | 303,553,679 | `c435300f78a07d23464583a257ce5ad6fca81f629e29fae3269a30cc661cab89` |

The rebuilt offer is 1,516 bytes / `26825b021b217fc1fda253a61e1fa4aa91a529f5b939c45ac24f2021a28a06f8`, byte-identical in source, AAB and APK. It names public source `9b2f598f`, repository `https://github.com/lrq3000/PristinePage`, version 0.19.0/38 and discloses the one-commit metadata offset. The full rebuild proof and open gates are in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) and [`receipts/offer-rebuild/`](receipts/offer-rebuild/). The `9b2f598f` pair above remains the accepted pre-substitution build.

AAB inventory: 727 entries; 289,231,989 compressed bytes; 536,562,222 uncompressed bytes; base module 275,362,736 compressed bytes and 499,912,794 uncompressed bytes. APK inventory: 719 entries; 303,362,217 compressed bytes; 500,214,480 uncompressed bytes. Full entry lists and per-entry SHA-256 values are in [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv) and [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv).

The APK's `META-INF/version-control-info.textproto` may report `NO_VALID_GIT_FOUND`; the artifact does not carry a valid VCS commit stamp. Release identity is established by the recorded source commit, build record and exact artifact hashes, not by an artifact self-report.

The Play Console size limits inspected on 9 December 2026 are 500 MB for a base module, 500 MB per feature module, 1.5 GB per asset pack and 4 GB cumulative for modules plus install-time asset packs. The base module is under the limit. Because the app is above 200 MB, Play may show a non-blocking large-app dialog to users on mobile data; the 200 MB figure is the advisory dialog threshold, not the base-module limit. The exact Play-calculated download size is available only after upload. [Play size-limit help, inspected 2026-12-09](https://support.google.com/googleplay/android-developer/answer/9859372?hl=en).

## Signing identity

| Item | Value |
| --- | --- |
| Signer | One signer, `CN=PristinePage Upload, O=PristinePage` |
| Key | RSA 4096 |
| Certificate SHA-256 | `da24835762b5ef538ae8c5064e2c9f83253e7d037fdf5437ebe83991ad2d90e1` |
| Certificate SHA-1 | `52e891cf374a9249ca47224234cdcd9c8b931d41` |
| Upload key alias | `pristinepage-upload` |
| Play App Signing | Upload key only; Google holds the app signing key after enrollment |
| Debug signer present | **No**; `apksigner` reports exactly one signer and the certificate is the upload key |

The AAB carries `META-INF/PRISTINE.SF`, `META-INF/PRISTINE.RSA` and `META-INF/MANIFEST.MF`; `jarsigner -verify` reports `jar verified`. The upload certificate is self-signed and has no timestamp; those are expected upload-key properties, not a debug-signer or corruption finding. `apksigner verify --print-certs` on the APK reports `Verifies`, v2 and v3 schemes true, v1 false at the APK's declared minSdk 26, and 1 signer. The v1 entries (`META-INF/CERT.SF`, `CERT.RSA`, `MANIFEST.MF`) are present and verify at minSdk 21. Receipts: [`receipts/apksigner-verify.txt`](receipts/apksigner-verify.txt), [`receipts/aab-signature.txt`](receipts/aab-signature.txt), [`receipts/apk-signature.txt`](receipts/apk-signature.txt), [`receipts/jarsigner-verify-aab.txt`](receipts/jarsigner-verify-aab.txt).

## Merged manifest and permissions

The merged release manifest is preserved at [`receipts/merged-release-manifest.xml`](receipts/merged-release-manifest.xml), SHA-256 `aec1ba7ca9861aeff3eabfc3d08bccf1ff6b1ffccf47c964227768054fd8deeb`. It declares package `app.pristinepage`, version 0.19.0 / code 38, minSdk 26 and targetSdk 36. `aapt2` badging and permission dumps are in [`receipts/aapt2-badging.txt`](receipts/aapt2-badging.txt) and [`receipts/aapt2-permissions.txt`](receipts/aapt2-permissions.txt).

Declared permissions:

| Permission | Type | Purpose |
| --- | --- | --- |
| `android.permission.CAMERA` | Dangerous/runtime | Take a photo; requested only for the camera route. Import remains usable on refusal. |
| `android.permission.WAKE_LOCK` | Normal | WorkManager/AndroidX runtime support; no app-specific wake-lock use is claimed. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Normal | Library-inherited from WorkManager; the boot rescheduling receiver is disabled in this build. |
| `android.permission.FOREGROUND_SERVICE` | Normal | WorkManager foreground-service support; no app-defined service or foreground-service type is declared. |
| `app.pristinepage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature, app-defined | AndroidX local-broadcast protection generated by the merged libraries. |

Confirmed absent: `INTERNET`, `ACCESS_NETWORK_STATE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `com.google.android.gms.permission.AD_ID`. The ONNX Runtime AAR's `INTERNET`, `ACCESS_NETWORK_STATE` and telemetry-initializer declarations are removed in [`image-android/src/main/AndroidManifest.xml`](../../../image-android/src/main/AndroidManifest.xml); the runtime calls `setTelemetry(false)` before session creation in the main provider paths.

The manifest declares `<uses-feature android:name="android.hardware.camera.any" android:required="false" />`, but `aapt2` reports an implied required feature `android.hardware.camera` because the app requests `CAMERA`. Play device filtering therefore treats a camera as required, even though import-only use is supported. This is a distribution-scope finding, not a runtime failure.

## Bundled assets and model bytes

| Asset group | Files | Bytes | Notes |
| --- | ---: | ---: | --- |
| DocQuad detector | 1 | 13,404,960 | `assets/models/docquadnet256_trained_opset17.ort`; SHA-256 `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a` |
| Paddle UVDoc | 1 | 31,684,150 | `assets/models/uvdoc-inference.onnx`; SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6` |
| GC-Net | 1 | 5,958,076 | `assets/models/gcdrnet_gcnet_sim.onnx`; SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3` |
| DR-Net | 1 | 16,015,066 | `assets/models/gcdrnet_drnet_sim.onnx`; SHA-256 `98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94` |
| OCR traineddata | 124 | 344,846,851 | `tessdata_fast` 4.1.0; no `osd.traineddata`, no combined-script packs |
| App notice bundle | 87 | 808,395 | `assets/notices/`; AGPL text, source offer, model notices and dependency texts |
| OCR notices | 8 | 989,721 | `assets/ocr-local/notices/` |
| Launcher/icon resources | — | — | Project-authored adaptive icon and monochrome/legacy resources |
| Editor look samples | 5 | 22,577 | 37,253 bytes in source before AAPT optimization; generated from the repo-authored synthetic `F03-smooth` fixture |

The exact model entries are asserted in [`receipts/aab-models.tsv`](receipts/aab-models.tsv) and [`receipts/apk-models.tsv`](receipts/apk-models.tsv). The model total is 67,062,252 bytes. The model bytes are present only under `assets/models/`; no other `.onnx` or `.ort` entry is packaged. The app-notice bundle is listed in [`receipts/aab-app-notices.tsv`](receipts/aab-app-notices.tsv) and [`receipts/apk-app-notices.tsv`](receipts/apk-app-notices.tsv).

The publication runtime seeds the private geometry and appearance stores from these assets before reporting provider availability. Absent assets (the default/debug composition) leave the ordinary `NEEDS_MODEL` state; present assets must match the exact pinned size and SHA-256 or installation fails. The host test `BundledModelProvisionerTest` covers install-once, absent no-op, corrupt rejection and repair of a damaged file.

## Native libraries

Only `arm64-v8a` is packaged; `ndk.abiFilters += "arm64-v8a"` in [`app/build.gradle.kts`](../../../app/build.gradle.kts). Nine native libraries total 44,282,048 uncompressed bytes. The full list and per-library hashes are in [`receipts/aab-native-libs.tsv`](receipts/aab-native-libs.tsv). The APK stores native libraries uncompressed (`extractNativeLibs="false"`), and `zipalign -c -P 16 -v 4` reports `Verification successful` in [`receipts/zipalign-16k.txt`](receipts/zipalign-16k.txt).

## Device evidence

| Item | Value |
| --- | --- |
| Guest | `agent-pristinepage-batch-94ebea5ddec3`, LDPlayer 9 index 1 |
| Serial / API / ABI | `emulator-5556` / 28 / `x86_64,x86,arm64-v8a,armeabi-v7a,armeabi` |
| ADB | Local-only per-instance debugging enabled for this owned guest (`basicSettings.adbDebug=1`) |
| Installed package | `app.pristinepage`, version 0.19.0 / code 38, primary ABI `arm64-v8a` |
| Installed base APK | `/data/app/app.pristinepage-FjmMDdY7Z96i5Z3E07U39w==/base.apk`, 303,553,841 bytes, SHA-256 `0ff755b449f81e71431fd5fc98cf3ef40183624d9fea96bd507416dbff7b018f`; current on-device hash/size in [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt), matching the retained signed APK |
| Install shape | Clean first install after uninstalling the prior 0.18.0 package; no app data was retained from the prior proof |
| Launch | First launch `Status: ok`, `TotalTime: 1823 ms`, `WaitTime: 1842 ms`; after force-stop/relaunch `TotalTime: 683 ms`, `WaitTime: 690 ms` |
| Release runtime result | **PASS for the private-library path**: the library opened with no `private_store_open_failed`/`library-failed`; synthetic import, save, process-restart reopen, GC, UVDoc, DocQuad and JPEG export ran in the release package |
| Neural methods | Page 1 persisted Neural medium (GC) and reopened with “Requested page preview: Neural medium”. Page 2 persisted “Selected: Neural curved correction (UVDoc)” after a process restart. Page 3 accepted and saved DocQuad four-corner detection. GC is the UI/provider gate; UVDoc is selection/persisted recipe; DocQuad is detection/frame. None is output-fidelity acceptance. |
| Export | JPEG `pristinepage_2026-12-10_03-33-00_1.jpg`, 111,361 bytes, SHA-256 `1e478bd822f81561df70818f258c698967fe3e4793b869a4e8364e41a489e4e9`, 640×480; UI “The destination copy was saved and verified.” |
| Logcat | App-only log 59,668 bytes: 0 `private_store_open_failed`, 0 `library-failed`, 0 `atelier-save RESOURCE_LIMIT`, 0 `FATAL EXCEPTION`, 5 `OrtSession_run` entries |
| Network | No `INTERNET` or `ACCESS_NETWORK_STATE` in the installed package's requested permissions or `aapt2` dump |
| Guest shutdown | Stopped and released after evidence; `isrunning=stop`; player 82636 and VM 95920 exited; guest disk grew from 5,621,837,820 bytes at this proof to 6,909,750,452 bytes after the rebuilt proof and is retained for operator cleanup; no `remove` performed |
| Host tests | Integrated focused release-asset tests 9/9; full `validation/release` suite 27 tests OK, 1 skipped; no full app unit/lint suite was rerun for 0.19.0, but the publication build ran `lintVitalRelease` successfully |

The exact device journey, raw-capture names, UI dumps and logcat references are in [`receipts/device-evidence.txt`](receipts/device-evidence.txt). The raw captures are in `.local-evidence/release-0.19.0/` (ignored). The 0.19.0 proof did not use a new release-targeted test APK; the prior 0.18.0 `PrivateSourceScopeTest` evidence is historical and is not claimed for this artifact.

## Source offer

The packaged `assets/notices/SOURCE-OFFER.txt` in the `9b2f598f` build is 1,860 bytes with SHA-256 `e1319c9ca12ceffb63eba95ea57b282bd796001ebec59a3f2719785d1c150184`, identical in source, AAB and APK. It names the public repository `https://github.com/lrq3000/PristinePage`, the historical branch `feat/release-models-signing` and public base `b8bcc94c4d40b4dbb4aecce655a13f42fde0352a`. It does **not** name the 0.19.0 artifact source `9b2f598f` or a final release tag. It is a template, not an upload-ready corresponding-source offer. The required substitution is the exact final public commit (or exact release patch series) in `SOURCE-OFFER.txt`, followed by a rebuild, re-sign, fresh hashes and receipts, and a fresh release-boundary review. Detail: [`receipts/source-offer-state.md`](receipts/source-offer-state.md).

The integrated candidate supersedes this offer section for the rebuilt artifact: `METADATA-OFFER-REBUILD.md` and `receipts/offer-rebuild/` record the `e99ad946` rebuild whose packaged offer is 1,516 bytes with SHA-256 `26825b021b217fc1fda253a61e1fa4aa91a529f5b939c45ac24f2021a28a06f8`. The historical `9b2f598f` copy remains exactly as described above.

## Release defects and limits

1. **No Play Console upload or app-signing enrollment.** The upload key exists locally; Google has not enrolled the app or issued an app signing certificate.
2. **Legal review is deferred.** The notices are packaged and the provenance record is present, but no independent legal clearance is claimed.
3. **The packaged source offer is a template in this `9b2f598f` build.** The integrated rebuilt artifact supersedes it; the final public-commit decision and fresh boundary review remain open for the integrated candidate.
4. **API 26/27 export readback is refused.** T-11 records that PDF readback is refused on API 26/27 while `minSdk` is 26. The app therefore installs on API 26/27 but the export journey is not supported there. See [`validation/ui/t11-pdf-share-receipt.md`](../../ui/t11-pdf-share-receipt.md).
5. **PNG export is absent.** The UI offers JPEG, image ZIP and PDF; T-11 acceptance covers those formats. PRD FR-12 names JPEG and PNG. Do not advertise PNG.
6. **The camera feature is implicitly required for Play filtering** because of the `CAMERA` permission, despite `camera.any` being optional.
7. **No in-app About/licenses screen.** The notice bundle is packaged as assets; it is not presented by a UI surface.
8. **Physical performance, thermal, OEM, representative-page fidelity and release-quality claims are unperformed.** The device proof is one synthetic page set on one LDPlayer API 28 emulator.
9. **The GC, UVDoc and DocQuad proofs are functional gates, not quality measurements.** GC is UI/provider plus persisted Neural medium; UVDoc is selection plus persisted recipe; DocQuad is four-corner detection and accepted/saved frame. The verified export is a single-page 640×480 JPEG.
10. **`largeHeap="true"`** is declared for image processing. It is intentional and visible here; it is not a memory-safety proof or a performance measurement.
11. **No new 0.19.0 release-targeted test APK.** The prior 0.18.0 test evidence is historical; the 0.19.0 proof is the clean-install device journey above.
12. **Guest storage is retained.** The guest is stopped and released; its current 6,909,750,452-byte disk remains for operator cleanup. No remove was performed.

The API 28 `private_store_open_failed` defect remains closed by the earlier release-private-store fix; the clean install opened the library on 0.19.0.

## Receipts

- [`receipts/aab-summary.json`](receipts/aab-summary.json), [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv), [`receipts/aab-models.tsv`](receipts/aab-models.tsv)
- [`receipts/apk-summary.json`](receipts/apk-summary.json), [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv), [`receipts/apk-models.tsv`](receipts/apk-models.tsv)
- [`receipts/aab-native-libs.tsv`](receipts/aab-native-libs.tsv), [`receipts/aab-ocr-assets.tsv`](receipts/aab-ocr-assets.tsv), [`receipts/aab-app-notices.tsv`](receipts/aab-app-notices.tsv), [`receipts/aab-ocr-notices.tsv`](receipts/aab-ocr-notices.tsv)
- [`receipts/manifest-facts.tsv`](receipts/manifest-facts.tsv), [`receipts/permissions.txt`](receipts/permissions.txt), [`receipts/components.tsv`](receipts/components.tsv), [`receipts/features.txt`](receipts/features.txt)
- [`receipts/aapt2-badging.txt`](receipts/aapt2-badging.txt), [`receipts/aapt2-permissions.txt`](receipts/aapt2-permissions.txt), [`receipts/zipalign-16k.txt`](receipts/zipalign-16k.txt)
- [`receipts/device-evidence.txt`](receipts/device-evidence.txt), [`receipts/source-offer-state.md`](receipts/source-offer-state.md), [`receipts/release-launch.txt`](receipts/release-launch.txt), [`receipts/installed-base-path.txt`](receipts/installed-base-path.txt), [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt)
- [`receipts/release-logcat-excerpt.txt`](receipts/release-logcat-excerpt.txt), [`receipts/aab-signature.txt`](receipts/aab-signature.txt), [`receipts/apk-signature.txt`](receipts/apk-signature.txt), [`receipts/apksigner-verify.txt`](receipts/apksigner-verify.txt), [`receipts/apksigner-verify-minsdk21.txt`](receipts/apksigner-verify-minsdk21.txt), [`receipts/jarsigner-verify-aab.txt`](receipts/jarsigner-verify-aab.txt)
