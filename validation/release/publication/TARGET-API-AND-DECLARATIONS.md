# Target API, permissions and declarations

This record ties the Play Console declarations to the exact merged release manifest and build files. It is a preparation record; the operator completes the current Play Console forms.

## Toolchain and SDK targets

| Setting | Value | Exact reference |
| --- | --- | --- |
| Application ID | `app.pristinepage` | [`app/build.gradle.kts`](../../../app/build.gradle.kts), line 112 |
| Namespace | `app.pristinepage` | [`app/build.gradle.kts`](../../../app/build.gradle.kts), line 108 |
| Version name | `0.19.0` | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 9 |
| Version code | `38` | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 10 |
| Minimum SDK | 26 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 5; applied at [`app/build.gradle.kts`](../../../app/build.gradle.kts), line 113 |
| Target SDK | 36 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 7; applied at line 114 |
| Compile SDK | 37 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 6; applied at line 109 |
| Build Tools | 36.0.0 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 8 |
| AGP | 9.1.1 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), line 2 |
| Kotlin / KSP | 2.3.21 / 2.3.14 | [`gradle/libs.versions.toml`](../../../gradle/libs.versions.toml), lines 3–4 |
| Gradle | 9.3.1 | [`gradle/wrapper/gradle-wrapper.properties`](../../../gradle/wrapper/gradle-wrapper.properties) |
| JVM target | 17 (compiled with JDK 21 toolchain) | [`app/build.gradle.kts`](../../../app/build.gradle.kts), lines 60–73 |
| Native ABI | `arm64-v8a` only | [`app/build.gradle.kts`](../../../app/build.gradle.kts), line 27 |

The APK's `aapt2` badging confirms `minSdkVersion:'26'`, `targetSdkVersion:'36'`, `compileSdkVersion='37'` and `native-code:'arm64-v8a'`; see [`receipts/apk-badging.txt`](receipts/apk-badging.txt).

**Target-API policy:** the operator must recheck Google Play's new-app and update target-API requirement at submission. This package records the built value (36) and does not claim that a future Play requirement is already satisfied.

## Permissions

The exact merged manifest is [`receipts/merged-release-manifest.xml`](receipts/merged-release-manifest.xml). Permissions are listed in [`receipts/permissions.txt`](receipts/permissions.txt).

| Permission | Protection | Why it is declared | Play declaration |
| --- | --- | --- | --- |
| `android.permission.CAMERA` | Dangerous | Camera capture route; import works without it | No special "photo and video permissions" declaration is required because no `READ_MEDIA_*` permission is requested. The camera permission is disclosed by the app's runtime request. |
| `android.permission.WAKE_LOCK` | Normal | WorkManager/AndroidX support | Normal permission; no separate declaration. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Normal | Library-inherited; the WorkManager alarm rescheduling receiver is disabled in this build | Normal permission; no separate declaration. |
| `android.permission.FOREGROUND_SERVICE` | Normal | WorkManager foreground-service support | No app-defined foreground service or foreground-service type is declared. If Play asks about foreground services, state that the app does not define one; the permission is library support. |
| `app.pristinepage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature | AndroidX local-broadcast protection | App-private; no Play declaration. |

Absent and must stay absent for this offline design: `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `com.google.android.gms.permission.AD_ID`.

The ONNX Runtime AAR's network and startup-telemetry declarations are removed in [`image-android/src/main/AndroidManifest.xml`](../../../image-android/src/main/AndroidManifest.xml), lines 5–8. The runtime disables telemetry in [`DocQuadCpuRuntime.kt`](../../../image-android/src/main/kotlin/app/pristinepage/image/provider/DocQuadCpuRuntime.kt) and [`GcdrNetAppearanceCpu.kt`](../../../image-android/src/main/kotlin/app/pristinepage/image/provider/GcdrNetAppearanceCpu.kt).

## Network declaration

| Check | Result |
| --- | --- |
| `INTERNET` in merged manifest | Absent |
| `ACCESS_NETWORK_STATE` in merged manifest | Absent |
| Network-security config | Not declared |
| `usesCleartextTraffic` | Absent; the app has no network permission anyway |
| WebView / remote content | None |
| Account, telemetry, crash upload, ads, billing | None |
| System picker provider | The picker/provider may itself be cloud-backed; the app reads only the selected bytes and makes a private copy. This is external provider behavior, not an app network capability. |
| User-directed share | A recipient app may transmit the shared file; the app cannot control that. |

## Components and exported surface

The full table is [`receipts/components.tsv`](receipts/components.tsv). Exported components are:

| Component | Exported | Protection | App-defined? |
| --- | --- | --- | --- |
| `app.pristinepage.MainActivity` | Yes | Launcher intent filter | Yes |
| `androidx.work.impl.background.systemjob.SystemJobService` | Yes | `android.permission.BIND_JOB_SERVICE` | No; AndroidX WorkManager |
| `androidx.work.impl.diagnostics.DiagnosticsReceiver` | Yes | `android.permission.DUMP` | No; AndroidX WorkManager |
| `androidx.profileinstaller.ProfileInstallReceiver` | Yes | `android.permission.DUMP` | No; AndroidX Profile Installer |

No app-defined service, receiver or provider is exported. `CaptureStageProvider` is non-exported with no URI grants. `FinishedExportProvider` is non-exported, has `grantUriPermissions="true"`, and exposes only [`finished_exports_paths.xml`](../../../app/src/main/res/xml/finished_exports_paths.xml): `files-path name="finished_exports" path="shared-exports/"`. There is no root-path, external-path or writable grant.

The manifest declares `<uses-feature android:name="android.hardware.camera.any" android:required="false" />`, but `aapt2` reports an implied required `android.hardware.camera` from the `CAMERA` permission. Play device filtering will require a camera. If import-only devices without a camera should be supported, add an explicit `android.hardware.camera` `required="false"` declaration in a separately reviewed manifest change. No such change was made here.

## Backup and device transfer

| Setting | Value | Reference |
| --- | --- | --- |
| `android:allowBackup` | `false` | [`AndroidManifest.xml`](../../../app/src/main/AndroidManifest.xml), line 20 |
| `android:fullBackupContent` | `@xml/backup_rules` | Same line |
| `android:dataExtractionRules` | `@xml/data_extraction_rules` | Same line |
| Legacy exclusions | `root`, `file`, `database`, `sharedpref`, `external`, `device_root`, `device_file`, `device_database`, `device_sharedpref` | [`backup_rules.xml`](../../../app/src/main/res/xml/backup_rules.xml) |
| API 31+ exclusions | The same nine domains inside both `cloud-backup` and `device-transfer` | [`data_extraction_rules.xml`](../../../app/src/main/res/xml/data_extraction_rules.xml) |
| `BackupAgent` / key-value backup / account sync | None | Merged manifest and source |
| Cross-platform-transfer opt-in | None | Not implemented |

The manifest and rule files are verified. Actual cloud-backup/restore and device-transfer behavior was not exercised for T-12; the project's SEC-03 control remains open for supported API bands and OEM variation. Do not describe the manifest flag alone as a universal proof against every OEM transfer path.

## Package and native declarations

- `extractNativeLibs="false"` in the merged manifest; the APK stores native libraries uncompressed.
- `zipalign -c -P 16 -v 4` succeeds (16 KiB page alignment); see [`receipts/apk-zipalign-16k.txt`](receipts/apk-zipalign-16k.txt).
- Only `arm64-v8a` is packaged. 32-bit and x86_64 devices are not supported by this artifact.
- `android:debuggable` is absent in release.
- `android:largeHeap="true"` is intentional for image processing.
- No `android:networkSecurityConfig`, no `android:usesCleartextTraffic` and no exported deep-link/VIEW intake beyond the launcher.
- The app's theme is the platform `Theme.Material.NoActionBar` with Compose content; no launcher shortcut, widget or background service is app-defined.

## Play Console "App content" declarations

| Declaration | Draft answer | Basis |
| --- | --- | --- |
| Privacy policy | Required; URL operator-only | Draft at [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) |
| Ads | No | No ad SDK or network permission |
| App access | No account/login or restricted content | No auth/account |
| Content rating | Complete IARC questionnaire | [`CONTENT-RATING.md`](CONTENT-RATING.md) |
| Target audience | 13+ draft | Operator confirms |
| News app | No | Not a news product |
| COVID-19 contact tracing | No | Not applicable |
| Data safety | No collection; no app-initiated sharing | [`DATA-SAFETY.md`](DATA-SAFETY.md); operator confirms the share-sheet interpretation |
| Government app | No | Not applicable |
| Financial features | No | Not applicable |
| Health features | No | Not applicable |
| Photo and video permissions declaration | Not applicable | No `READ_MEDIA_*` request |
| All files access | Not applicable | No `MANAGE_EXTERNAL_STORAGE` |
| Foreground service declaration | No app-defined FGS | Only the library permission and WorkManager service are merged |
| Exact alarms | No | No exact-alarm API |
| Accessibility API | No | No accessibility service |

The operator should re-read each current Play Console question at submission; this table is a preparation aid, not a substitute for the live form.
