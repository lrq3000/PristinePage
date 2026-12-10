# Release identity and artifact record

This record describes the exact signed, model-inclusive publication candidate built for T-12 after the release private-store fix. It is a local build/inspection record and an internal-testing input, not a Play Console upload or a published release.

## Candidate and build

| Item | Value |
| --- | --- |
| Source identity for the application artifact | the private release source; AAB SHA-256 `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b` (exact local commit in the private evidence note) |
| Branch / worktree | `feat/release-models-signing` / the isolated `release-models-signing` worktree |
| Public base | `b8bcc94c4d40b4dbb4aecce655a13f42fde0352a` (`origin/main`) |
| Version name / code | `0.18.0` / `37` |
| Application ID | `app.pristinepage` |
| Namespace | `app.pristinepage` |
| Compile SDK | 37 |
| Target SDK | 36 |
| Minimum SDK | 26 |
| Build Tools | 36.0.0 |
| AGP / Gradle / Kotlin / KSP | 9.1.1 / 9.3.1 / 2.3.21 / 2.3.14 |
| JDK | Android Studio JBR 21 |
| Build tasks | `:app:bundleRelease`, `:app:assembleRelease` |
| Build result | `BUILD SUCCESSFUL`; strict offline dependency verification; 4 workers |

Exact command shape, with `ANDROID_USER_HOME` set to a process-local ignored directory and `ANDROID_SDK_HOME` unset:

```text
gradlew.bat --offline --no-daemon --console=plain --max-workers=4 --dependency-verification=strict \
  -PpristinepagePublication=true \
  -PpristinepageSigningProperties=<operator-secret-dir>/signing.properties \
  -PpristinepagePublicationModelsDir=<verified-model-dir> \
  :app:bundleRelease :app:assembleRelease
```

The verified model directory contained exactly the four files listed below. The publication task re-hashes every file on every build and fails closed on absence, length or digest mismatch. The app was not modified between the build and this record; later documentation, receipt and androidTest-comment changes are test-only or documentation-only and do not change the release artifact bytes. The release-targeted `PrivateSourceScopeTest` test APK was built separately for evidence and is not part of the release artifact.

## Artifact hashes and sizes

| Artifact | Retained path | Bytes | SHA-256 |
| --- | --- | ---: | --- |
| Signed release AAB | `dist/release-models-signing-publication/app-release.aab` | 289,373,190 | `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b` |
| Signed release APK | `dist/release-models-signing-publication/app-release.apk` | 303,553,941 | `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658` |
| Release-targeted test APK (evidence only) | `dist/release-models-signing-publication/app-release-androidTest.apk` | 859,448 | `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1` |

The AAB is the upload-shaped artifact; the APK is the local verification/install shape. Both were signed with the same publication upload key. Raw artifacts are retained outside Git in `dist/release-models-signing-publication/`; the committed receipts identify them by hash and size. The AAB and APK are the authoritative signed artifacts; the test APK is a disposable proof input.

The previous default-release exclusion check produced `app-release-unsigned.apk`, 241,366,134 bytes, SHA-256 `e32969b285f430c64a4e49469f7567f25302c98c95bfcf92c0bd0bd9cc523bbc`; `apksigner` reports `DOES NOT VERIFY` (no signing config) and the APK contains no `assets/models/`, `.onnx` or `.ort` entry. That check and the debug APK check (255,419,256 bytes, SHA-256 `26ccc4a1a2555b2e7e00be9a6755029c5e4aff2413e94b482abcbbd47c4e0de2`) were captured for the earlier package and were not rerun for the private release source; the private release source change is in data-library Kotlin code and tests and does not touch publication model staging. Treat those two hashes as historical shape checks, not as hashes of the fixed candidate. Receipt: [`receipts/default-release-model-free.txt`](receipts/default-release-model-free.txt).

AAB inventory: 727 entries; 289,232,074 compressed bytes; 536,562,607 uncompressed bytes; base module 275,362,812 compressed bytes and 499,913,179 uncompressed bytes. APK inventory: 719 entries; 303,362,317 compressed bytes; 500,214,865 uncompressed bytes. Full entry lists and per-entry SHA-256 values are in [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv) and [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv).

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

The merged release manifest is preserved at [`receipts/merged-release-manifest.xml`](receipts/merged-release-manifest.xml), SHA-256 `bac0bbcd21c39a91bbb63adfa5f24b284b0bf6d815ca2c6cba235abd04952e6e`. It is byte-identical to the previous publication manifest; the private release source fix changes data-library code and tests only. `aapt2` badging and permission dumps are in [`receipts/aapt2-badging.txt`](receipts/aapt2-badging.txt) and [`receipts/aapt2-permissions.txt`](receipts/aapt2-permissions.txt).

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
| App notice bundle | 87 | 808,780 | `assets/notices/`; AGPL text, source offer, model notices and 73 dependency texts |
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
| Installed package | `app.pristinepage`, version 0.18.0 / code 37, primary ABI `arm64-v8a` |
| Installed base APK | `/data/app/app.pristinepage-CeUFYIB4Q0_H1nFiJI_Nog==/base.apk`, 303,553,941 bytes, SHA-256 `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658` — current on-device hash/size in [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt), matching the retained signed APK |
| Launch | `am start -W` returned `Status: ok`, `Activity: app.pristinepage/.MainActivity`, total 797 ms |
| Release runtime result | **PASS for the previously blocked private-library path**: the library opened with no `private_store_open_failed`/`library-failed`; synthetic import, save, reopen, UVDoc and DocQuad neural gates, GC illumination selection and export all ran in the release package |
| Neural methods | UVDoc: “Selected: Neural curved correction (UVDoc)” and the recipe survived reopen. DocQuad: “Detect page (neural)” returned four corners and the accepted frame. GC: the Correction card exposed Medium and “Neural illumination selected at Medium strength.”; the GC evidence is the UI/provider-availability gate only. The persisted album recipe after the later save is UVDoc; no persisted-GC-fidelity claim. |
| Export | JPEG `pristinepage_2026-12-10_00-57-41_1.jpg`, 34,665 bytes, SHA-256 `784c74b7f3c468f6399b6bbdc0b7bff1f24a2ef216454efe5e340b37fd42fc21`, 640×480; UI “The destination copy was saved and verified.” |
| Release-targeted `PrivateSourceScopeTest` | `OK (1 test)`, Time 0,151, in the `app.pristinepage` process; `run-as app.pristinepage id` → `package not debuggable`; test APK 859,448 bytes / SHA-256 `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1`; receipt [`receipts/release-private-scope-test.txt`](receipts/release-private-scope-test.txt) |
| Network | No `INTERNET` or `ACCESS_NETWORK_STATE` in the installed package's requested permissions or `aapt2` dump |
| Host tests | `:data:testDebugUnitTest` policy test `tests=2 failures=0 errors=0 skipped=0`; `:app:compileDebugAndroidTestKotlin` succeeded; no full unit/lint suite was rerun for the private release source |
| Lint | Not rerun for the private release source; the previous package lint result is historical and is not claimed for this commit |

The exact device journey, raw-capture names, UI dumps and logcat references are in [`receipts/device-evidence.txt`](receipts/device-evidence.txt). The raw captures are in the private release evidence store (outside Git). The release-targeted test APK and its source receipt are retained with this record; the test-harness build changes were local to the proof build and were reverted after the test. At operator direction, the LDPlayer guest remains running under its existing allocation claim; the operator will release the host-wide allocation lock and retire index 1 after the export worker's API 26/27 AVD retry finishes. Retirement is an open cleanup item, not a release-proof blocker.

## Release defects and limits

1. **No Play Console upload or app-signing enrollment.** The upload key exists locally; Google has not enrolled the app or issued an app signing certificate.
2. **Legal review is deferred.** The notices are packaged and the provenance record is present, but no independent legal clearance is claimed.
3. **API 26/27 export readback is refused.** T-11 records that PDF readback is refused on API 26/27 while `minSdk` is 26. The app therefore installs on API 26/27 but the export journey is not supported there. See [`validation/ui/t11-pdf-share-receipt.md`](../../ui/t11-pdf-share-receipt.md).
4. **PNG export is absent.** The UI offers JPEG, image ZIP and PDF; T-11 acceptance covers those formats. PRD FR-12 names JPEG and PNG. Do not advertise PNG.
5. **The camera feature is implicitly required for Play filtering** because of the `CAMERA` permission, despite `camera.any` being optional.
6. **No in-app About/licenses screen.** The notice bundle is packaged as assets; it is not presented by a UI surface.
7. **Physical performance, thermal, OEM, representative-page fidelity and release-quality claims are unperformed.** The device proof is one synthetic page set on one LDPlayer API 28 emulator.
8. **The GC illumination proof is a release-UI/provider gate, not a persisted-GC-recipe or output-fidelity measurement.** The persisted album recipe after the later save is UVDoc.
9. **`largeHeap="true"`** is declared for image processing. It is intentional and visible here; it is not a memory-safety proof or a performance measurement.
10. **The release-targeted test harness is local evidence.** The app's ordinary androidTest suite is debug-oriented; the release-process test APK was built with a gated proof property and temporary source-set hold, and is not part of the release artifact.
11. **Guest retirement is an open cleanup item.** The API 28 guest remains running under the existing allocation claim at operator direction; the operator will release the host-wide allocation lock and retire index 1 after the export worker's API 26/27 AVD retry finishes.

The previously recorded API 28 `private_store_open_failed` release defect is closed by the private release source and the release-process test above. The fix keeps strict mount-ID ancestry for user-selected/provider and cross-root paths; only the OS-owned app-private `filesDir` anchor and its direct children use the private observation without `/proc/self/fdinfo`.

## Receipts

- [`receipts/aab-summary.json`](receipts/aab-summary.json), [`receipts/aab-entries.tsv`](receipts/aab-entries.tsv), [`receipts/aab-models.tsv`](receipts/aab-models.tsv)
- [`receipts/apk-summary.json`](receipts/apk-summary.json), [`receipts/apk-entries.tsv`](receipts/apk-entries.tsv), [`receipts/apk-models.tsv`](receipts/apk-models.tsv)
- [`receipts/aab-native-libs.tsv`](receipts/aab-native-libs.tsv), [`receipts/aab-ocr-assets.tsv`](receipts/aab-ocr-assets.tsv), [`receipts/aab-app-notices.tsv`](receipts/aab-app-notices.tsv), [`receipts/aab-ocr-notices.tsv`](receipts/aab-ocr-notices.tsv)
- [`receipts/manifest-facts.tsv`](receipts/manifest-facts.tsv), [`receipts/permissions.txt`](receipts/permissions.txt), [`receipts/components.tsv`](receipts/components.tsv), [`receipts/features.txt`](receipts/features.txt)
- [`receipts/aapt2-badging.txt`](receipts/aapt2-badging.txt), [`receipts/aapt2-permissions.txt`](receipts/aapt2-permissions.txt), [`receipts/zipalign-16k.txt`](receipts/zipalign-16k.txt)
- [`receipts/device-evidence.txt`](receipts/device-evidence.txt), [`receipts/release-private-scope-test.txt`](receipts/release-private-scope-test.txt), [`receipts/release-private-scope-test.kt`](receipts/release-private-scope-test.kt), [`receipts/release-launch.txt`](receipts/release-launch.txt), [`receipts/installed-base-path.txt`](receipts/installed-base-path.txt), [`receipts/pull-installed-base.txt`](receipts/pull-installed-base.txt)
- [`receipts/release-logcat-excerpt.txt`](receipts/release-logcat-excerpt.txt), [`receipts/aab-signature.txt`](receipts/aab-signature.txt), [`receipts/apk-signature.txt`](receipts/apk-signature.txt), [`receipts/apksigner-verify.txt`](receipts/apksigner-verify.txt), [`receipts/apksigner-verify-minsdk21.txt`](receipts/apksigner-verify-minsdk21.txt), [`receipts/jarsigner-verify-aab.txt`](receipts/jarsigner-verify-aab.txt)
