# Privacy policy — draft

**Status: operator-editable draft, not legal advice and not published.** Replace every bracketed field, choose the governing jurisdiction, and have the final text reviewed before hosting. The policy must match the app's actual behavior and the Play Data safety answers in [`DATA-SAFETY.md`](DATA-SAFETY.md).

**Effective date:** `[EFFECTIVE DATE]`

**Controller:** `[OPERATOR LEGAL NAME]`, `[OPERATOR ADDRESS]`, contact `[OPERATOR CONTACT EMAIL]`, website `[OPERATOR WEBSITE]`.

## 1. What PristinePage does

PristinePage is an on-device document and photo scanning application. It helps you capture or import images, correct page shape and appearance, organize scans in a local library, recognize text locally, and export or share files you choose. The app does not require an account.

## 2. Information the app processes

When you use the app, it processes:

- **Photos and documents you choose.** The app reads only the images you select through Android's system photo picker or document picker, or capture through the camera. It makes an app-private copy for editing and retention.
- **Scan content and derivatives.** The private library may contain originals, previews, thumbnails, crop and curve settings, correction recipes, execution records, page order, titles and recognized text.
- **Settings and local metadata.** The app stores preferences such as language choices, sort order, camera grid, OCR layout and library-folder selection.
- **Diagnostics you choose to view.** Local processing details and OCR diagnostics are shown on the device. The app does not upload them.

The app does not create an account, does not ask for your name, email, phone number, contacts, location, advertising identifier or payment information, and does not include advertising or analytics SDKs.

## 3. How the app uses the information

The app uses the processed content only to provide its features: display and edit scans, run local text recognition, search your local library, maintain history and produce exports. Processing happens on your device. The app has no `INTERNET` permission and does not transmit your content to the developer or a third-party server.

## 4. Permissions

- **Camera.** The app requests camera access only when you choose to take a photo. You can refuse or revoke it and still import from the system picker.
- **System picker and document access.** Android grants the app access only to the items or folder you select. The app does not request broad photo-library, all-files or external-storage access.
- **WorkManager/system scheduling.** The app uses Android's local work scheduling for saved-page text recognition and export jobs; this does not transmit your content.
- **Notifications.** The app does not request a notification permission in this release.

## 5. Storage and retention

Your library is stored in app-private storage unless you explicitly choose a local library folder through the app's library-storage feature. A user-selected folder may be readable by anyone with access to that folder and may be synchronized by the provider you choose.

The app retains your library, edits, recognized text and local metadata until you delete the relevant album/page, clear the app's data or uninstall the app. Private finished exports may be retained separately so a failed external save can be retried. Temporary share copies have a limited read window (currently up to 24 hours) and can be stopped from the app; stopping a share limits future reads but cannot recall copies another app already made.

The app does not provide secure erasure of flash storage. Unlinking a file or clearing a cache does not guarantee that forensic recovery is impossible.

## 6. Backup and device transfer

Automatic Android backup and device-to-device transfer of app data are disabled in the app manifest, and the app excludes all app-data domains from both backup rule families. As a result, your private library may be lost after uninstall, app-data clearing, device loss or hardware failure. Export the files you want to keep. The app does not operate a cloud backup or account-sync service.

## 7. Sharing and export

The app writes an exported PDF, JPEG or ZIP only to a destination you choose through Android's system document picker, or hands a verified file to an app you choose through Android's share sheet. Those destinations and recipients are outside the app's control. A recipient app or cloud provider may copy, retain or upload the file. The app cannot delete or recall those copies.

The app does not sell your data, does not use it for advertising, and does not disclose it to the developer or a third party except when you direct an export or share.

## 8. Security

The app uses app-private storage, bounded local processing, verified export artifacts and temporary read-only share grants. It does not claim encryption at rest beyond the protection provided by Android and the device's credential-protected storage. No method of storage or transmission is completely secure. Protect your device lock screen and review the destinations you choose.

## 9. Children

The app is a general-purpose document utility and is not directed to children. `[OPERATOR: confirm the target audience and whether any child-directed features or Families policy apply.]` The app does not knowingly collect personal information from children because it does not collect personal information off the device.

## 10. Your choices and deletion

You can delete scans and albums in the app, clear the app's data in Android settings, or uninstall the app. Deletion removes app-owned local data subject to the app's retention rules; it does not remove copies you exported, shared or stored in another app or folder you control. The app has no account or server-side profile to delete.

## 11. Changes

`[OPERATOR: describe how the policy will be updated, the effective date and how users will be notified.]` Material changes to the app's data practices require a new review of this policy and the Play Data safety answers.

## 12. Contact

Questions or requests: `[OPERATOR CONTACT EMAIL]`, `[OPERATOR POSTAL ADDRESS IF REQUIRED]`, `[OPERATOR WEBSITE]`.

## Operator review notes

- The text intentionally avoids claiming GDPR/CCPA compliance, certification, independent security review or encryption-at-rest guarantees; those require separate legal and technical review.
- If the operator adds a model-download feature, a Play Services dependency, analytics, crash reporting or any network permission, this policy and the Data safety answers must be revised before release.
- If the operator treats the user-initiated share sheet as "sharing" under Play's definition, update the sharing section and the Data safety form consistently. The current draft treats it as a user-directed transfer outside the app's collection.
- The AGPL-3.0 source-license notice and corresponding-source offer belong in the app/product notices, not this privacy policy; see [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).
