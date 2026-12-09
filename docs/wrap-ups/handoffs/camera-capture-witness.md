# Camera capture witness - handoff

Date: 2026-12-09. Branch: `feat/t05-camera-witness`. Base: `main` `3db9e97d169cda9706c4b13565831102adeb498b` (0.17.0, code 35). Candidate: `49a814d7bdce5279116e0a32db5c10e1cb645c74`. Application APK 255,173,252 bytes, SHA-256 `8b61646a700ba66e100e9a87e97d3671e3772b54f97013b9c2beec426164064f`; test APK 6,590,598 bytes, SHA-256 `9d3f7b140c33ec1b2483e18521768ad582d9f9b1cb62c7dc8f9a16e57d5e846e`.

## Scope and verdict

**T-05's only open row is closed for feature validation on one LDPlayer API 28 guest.** The real camera entry streamed its preview, the shutter committed exactly one page from the emulator's synthetic camera, the first wizard preview rendered, the page saved into an album, and the committed page reopened through the album grid with the same page and source identities. The camera input is positively synthetic: the VM definition has no webcam or USB passthrough, the guest enumerates two built-in cameras only, and both the viewfinder and the still show the same uniform pale-green virtual scene.

This is not release acceptance. It does not establish flash/illumination, physical camera behavior, performance, TalkBack or large-font camera controls, API 26/27, representative-page fidelity, or signing, rights and publication.

Receipt: [t05-camera-witness-receipt.md](../../../validation/ui/t05-camera-witness-receipt.md). Raw transcripts, screenshots, the captured JPEG, the VM definition and shutdown evidence are retained in the project's local evidence store, not in Git.

## Journeys and failure matrix

| ID | Start -> action | Expected outcome and invariants | Evidence | Status |
| --- | --- | --- | --- | --- |
| C1 | Home -> new scan with CAMERA granted | CameraX opens the built-in camera and the preview streams; shutter enabled | Viewfinder screenshot; streaming state required by the test | Device pass |
| C2 | Shutter | Exactly one committed draft page from the camera JPEG | Page/source IDs; 640×480; SHA-256 `b3baf22c…` | Device pass |
| C3 | Review -> Finish importing | Wizard step 0 with the first rendered preview | `editor-preview` present; `captureFirstPreview=rendered` | Device pass |
| C4 | Skip frame -> Next -> Save | Album contains the same page and source | Durable album and editable-page identity | Device pass |
| C5 | Album grid -> page tile | Editor reopens the same page and source with a rendered preview | `captureReopen=page 04bc9184…`; same source `5da04eb2…` | Device pass |
| C6 | Evidence | No webcam passthrough; built-in camera count; synthetic scene; committed bytes match the camera stage | VM definition SHA-256 `3769b576…`; two normal cameras; viewfinder and still match; stage and committed digests equal | Device pass |
| C7 | Permission and guest | CAMERA restored after the run; guest stopped and released | Permission dump; shutdown manifest | Device pass |

## Confirmed defects and open unknowns

Confirmed defect: the app refused its own valid camera still because the camera declares EXIF `ColorSpace = 65535` (uncalibrated) and the bounded TIFF reader accepted only sRGB. Fixed in `TiffOrientation` at `36b279bf`; the strict codec still requires sRGB pixels and refuses non-sRGB ICC profiles. The host regression failed before and passes after; the full `image-android` suite is 339 tests with one known skip.

Open unknowns, each with a return trigger:

- Flash/illumination: not verifiable on the synthetic camera; requires a flash-capable physical camera or an approved test surface. Cost: one physical-device run, explicitly outside this feature gate.
- Physical camera, performance, TalkBack and large-font controls: separate accessibility/performance gates; run one accessibility journey before accessibility acceptance. Cost: one device batch.
- API 26/27: not exercised; run the same witness on a permitted API 26/27 target if that compatibility claim is required.
- Camera metadata finalization: the emulator camera can rewrite the JPEG EXIF after `ImageCapture` reports the file. The committed source digest is the identity authority; an external observer copy may carry an earlier EXIF segment with identical scan data. Return only if a real camera is observed changing bytes after the callback; then freeze the handoff before inspection.

## Progress line

`L6 complete -> T-05 camera row closed / agreed target met | journeys working: synthetic camera preview, shutter, committed page, first rendered preview, save, reopen | issues found: uncalibrated EXIF color space refused its own camera still | fixed and verified: host regression, 339 image-android tests, exact device witness | unresolved: flash/physical/accessibility/API26-27 [deferred or separate gates] | evidence: one API 28 guest, exact APK hashes above; budget used: one device batch after environment recovery | next: T-11 PDF/sharing, decided by the lead`

## Version

The slice fixes camera compatibility with no schema or dependency change. The chronological SemVer recommendation is **0.17.1** with Android version code **36**.
