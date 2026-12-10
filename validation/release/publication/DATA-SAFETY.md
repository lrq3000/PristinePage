# Data safety and privacy package

This package separates what the exact release artifact verifies from what the operator must confirm in Play Console. The recommended Data safety answer is **no collection and no sharing**, because the app processes content on-device and any transfer to another app is a user-initiated action. The operator must confirm that interpretation against the current Play form and the app's share behavior.

## Verified from the release artifact

| Question | Answer | Evidence |
| --- | --- | --- |
| Does the app request `INTERNET` or `ACCESS_NETWORK_STATE`? | **No** | Merged manifest and `aapt2` permissions; [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) |
| Does the app contain a network API or remote SDK? | **No app-level network path found** | Source search for `java.net`, OkHttp, `HttpURLConnection`, sockets and telemetry; no network permission means the app cannot open a network socket as the app UID |
| Does the app start ONNX Runtime telemetry? | **No** | The AAR's `INTERNET`, `ACCESS_NETWORK_STATE` and `TelemetryInitializer` are removed in [`image-android/src/main/AndroidManifest.xml`](../../../image-android/src/main/AndroidManifest.xml); provider paths call `setTelemetry(false)` before session creation |
| Does the app require an account or login? | **No** | No account, auth, billing or remote-config dependency |
| Does the app show ads or use an advertising ID? | **No** | No ad SDK, no `AD_ID` permission, no Play Services Ads dependency |
| Does the app collect crash logs or analytics? | **No** | No crash-upload/analytics SDK or network permission; diagnostics are local and opt-in |
| Where are photos and documents processed? | **On the device** | Local decode, render, OCR and export; no network transmission path |
| Where is the library stored? | **App-private storage**, unless the user selects a local library folder under the explicit portability feature | [`SECURITY_PRIVACY.md`](../../../docs/specs/SECURITY_PRIVACY.md), storage receipts |
| Does the app automatically back up app data? | **No** | `allowBackup="false"`, `fullBackupContent` and `dataExtractionRules` exclude every domain; see [`TARGET-API-AND-DECLARATIONS.md`](TARGET-API-AND-DECLARATIONS.md) |
| Does the app use the camera? | **Yes, only when the user chooses Take photo** | `CAMERA` runtime permission; import remains available on refusal |
| Does the app read the photo library or external storage broadly? | **No** | System picker/SAF only; no `READ_MEDIA_*`, `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE` |
| Is OCR text stored? | **Yes, privately, for the saved page and local search** | OCR result and FTS projection; no upload or external transfer |
| Are exported files written only where the user chooses? | **Yes** | `ACTION_CREATE_DOCUMENT` / SAF destination; private verified artifact retained until publication succeeds |
| Can the app recall a share? | **No** | A recipient may copy or upload; the app can stop future reads/revoke grants but cannot erase another app's copy |

## Draft Data safety form answers

| Form section | Recommended answer | Basis / operator action |
| --- | --- | --- |
| Data collection and security: does the app collect or share required user data types? | **No** | All content is processed on-device; no network permission. Operator must confirm against the current form. |
| Is all collected user data encrypted in transit? | **Not applicable** | No collection or transmission by the app. Do not claim encryption-in-transit for a transfer the app does not perform. |
| Do you provide a way for users to request deletion? | **No account-based deletion**; users delete albums/pages in the app and can uninstall/clear app data | There is no server account. The privacy policy explains local deletion. Play may ask a follow-up; answer truthfully. |
| Data types collected | **None** | No off-device transmission. Photos/files are accessed only at the user's selection and processed locally. |
| Data types shared | **None** under the user-initiated-action exception | The app can hand a user-chosen file to another app through the Android share sheet. Play's sharing definition excludes transfers based on a specific user-initiated action where the user reasonably expects the transfer. The operator must confirm this exception applies to the exact share flow; if Play treats it as sharing, declare "Files and docs" and/or "Photos" as shared for app functionality, user-initiated, and update the privacy policy. |
| Data types accessed but not collected | Photos, files and documents, camera input | On-device access is not collection under Play's definition. Do not declare them as collected. |
| Data purposes | App functionality only (local) | No analytics, advertising, personalization, developer communications or account management. |
| Data deletion | User-controlled local deletion; uninstall/clear data removes app-private data | Exported files and copies held by other apps are outside the app's control. |
| Security practices | No account; app-private storage; no network permission; backup excluded | No independent security review, MASA or encryption-at-rest claim is made. |

## Local-only and offline behavior

The app's production manifest has no network permission. ONNX Runtime's network declarations and startup telemetry provider are removed in every variant, and its session setup disables telemetry. Android's system picker or document provider may itself be cloud-backed; the app reads only the bytes the user selects at that moment, then owns a private copy. A user-selected library folder can be on a provider the user controls; that is the explicit portability feature, not a hidden backup. A recipient app may upload a shared file; the app cannot prevent that.

The publication AAB bundles the DocQuad, UVDoc, GC-Net and DR-Net graphs inside the app. They are processed locally and are not transmitted by the app; the app still has no `INTERNET` permission. A user can also import a local model file through the app's neural import action; that file is processed locally and is not transmitted. The default and debug builds remain model-free; the bundled-model path is enabled only by the explicit publication Gradle property.

## Permissions and declarations

| Manifest item | Data-safety relevance |
| --- | --- |
| `CAMERA` | Camera capture only; optional route. The permission is the only dangerous runtime permission. |
| `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` | Library-inherited WorkManager/AndroidX support; no user data collection. The boot rescheduling receiver is disabled in this build. |
| `app.pristinepage.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Signature-level local broadcast protection; no user data. |
| No `INTERNET`/`ACCESS_NETWORK_STATE` | The app cannot transmit user data to the developer or a third party as the app. |
| No storage/media broad permissions | Imports use Android's picker/SAF grants; exports use the user's chosen destination. |
| No `POST_NOTIFICATIONS` | No app-defined notification permission request; WorkManager may use system scheduling without it. |
| No `AD_ID` | No advertising identifier access. |

## Backup and restore behavior

`android:allowBackup="false"`, `android:fullBackupContent="@xml/backup_rules"` and `android:dataExtractionRules="@xml/data_extraction_rules"` are present in the merged release manifest. The legacy and API 31+ rule families exclude `root`, `file`, `database`, `sharedpref`, `external` and the corresponding `device_*` domains under both cloud backup and device transfer. No `BackupAgent`, key-value backup, account sync or cross-platform-transfer opt-in is implemented.

This is a manifest/policy verification, not a completed backup/restore experiment. The project's SEC-03 control still requires actual cloud-backup/restore and device-transfer attempts on supported API bands, including OEM variation. Those runs were not performed for T-12; the claim is limited to "the manifest disables backup and excludes all listed domains", not "no OEM can ever transfer data". The privacy policy must tell users that uninstall, app-data clearing, device loss or hardware failure can lose the private library because automatic backup is off, and that explicit PDF/JPEG/ZIP exports are the portability route.

## Retention and deletion

- **Library originals, previews, recipes, OCR text and metadata:** retained in app-private storage until the user removes/deletes the album/page or clears app data/uninstalls.
- **Undo/history:** retained under the existing bounded edit policy; permanent deletion is distinct from reversible removal.
- **Private finished exports:** retained independently of the source album so a failed or partial external save can be retried; the user can delete them.
- **Share copies:** a temporary private share copy with a 24-hour read window and an explicit Stop sharing action; revocation limits future reads and cannot recall copies already made by a recipient.
- **External files:** created only at the user's chosen destination; the app does not delete the provider's originals or unrelated files.
- **Server-side data:** none; there is no account or backend.

The app does not promise secure flash erasure from unlinking, cache eviction or grant revocation. A user-request deletion means local app-owned data; exported copies and other apps' copies remain outside the app.

## Third-party components and data practices

| Component | Data practice | Status |
| --- | --- | --- |
| ONNX Runtime Android 1.32.0 | Telemetry disabled; network permissions removed; four model graphs bundled | Runtime and models included; native notice correspondence and model terms deferred to legal review |
| Tesseract4Android / Tesseract / Leptonica / JPEG / PNG | Local OCR only; no network or analytics path | Notices packaged; independent rights inventory open |
| AndroidX / Compose / Room / WorkManager / CameraX / SimpleStorage / EJML | Local framework/runtime; WorkManager stores opaque job IDs only | Dependency notice inventory exists; final APK notice correspondence open |
| Google Play Services / Firebase / ads / analytics | Not included | No Play Services, Firebase, ad or analytics dependency |

## Operator-only inputs

1. Confirm that the Play Data safety form's "sharing" definition treats the app's user-initiated share sheet as excluded; if not, declare the relevant file/photo types as shared for app functionality and update the privacy policy.
2. Provide the public privacy-policy URL and developer contact details.
3. Confirm whether the app's target audience is 13+ or another group, and complete the corresponding content-rating and Families decisions.
4. Confirm the local deletion description and whether an account-deletion URL is required (the app has no account, so the expected answer is not applicable).
5. Recheck the current Play Data safety wording and form at submission; this draft is based on the help page inspected on 9 December 2026.

## Consistency checklist

- The privacy policy must match these answers: no collection, no app-initiated sharing, local processing, camera-only runtime permission, backup off, user-controlled export/share and local deletion.
- The store listing must not claim "no data leaves the device" without the recipient/provider caveat.
- The content-rating questionnaire must not claim an ad-free app if an ad SDK is later added; the current artifact has none.
- If additional model bytes or a new network-capable dependency are added, this entire package must be re-reviewed before publication. The four bundled models are already covered by this revision.
