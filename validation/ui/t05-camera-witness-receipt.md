# T-05 synthetic-camera witness - device receipt

Date: 2026-12-09. Candidate: `feat/t05-camera-witness` at `49a814d7bdce5279116e0a32db5c10e1cb645c74`, based on `main` `3db9e97d169cda9706c4b13565831102adeb498b` (0.17.0, code 35). The application also contains the camera color-space correction at `36b279bf`; the test-only witness commits follow it.

## Artifacts

| Role | Bytes | SHA-256 |
| --- | ---: | --- |
| Debug application | 255,173,252 | `8b61646a700ba66e100e9a87e97d3671e3772b54f97013b9c2beec426164064f` |
| Debug Android test | 6,590,598 | `9d3f7b140c33ec1b2483e18521768ad582d9f9b1cb62c7dc8f9a16e57d5e846e` |

Both were copied to the local digest-addressed store before any later rebuild. The runner re-read each installed `base.apk` hash, required the exact instrumentation registration, cleared app data, granted CAMERA, and after the run revoked the grant, cleared the app and retained the permission dump.

## Target

One exclusively claimed agent-created LDPlayer 9 guest, `agent-pristinepage-t05-d6c31d85cdd7`, index 2, serial `emulator-5558`, Android 9 / API 28, arm64-v8a. The allocator recorded the claim and released it after both original processes exited.

## Synthetic-only input

- The guest definition (`leidian.vbox`, 3,369 bytes, SHA-256 `3769b5760650049d95c20729ccf2dde2c6a1c33e80d63a85a70a9aee9ad2b28d`) has no Webcam, VideoCapture, hostwebcam or USBDevice entry; no host camera is attached to the VM.
- The guest enumerates two normal built-in camera devices and no EXTERNAL device.
- The viewfinder screenshot before the shutter shows the app's camera screen and a uniform pale-green preview; the committed still is the same uniform pale-green 640×480 frame with OPPO/PGEM10 EXIF and ColorSpace 65535 (uncalibrated), not a real photograph. The captured JPEG, the camera-stage copy and the receipt digest agree: `b3baf22ce72220138e735eec62e551aafa8e0acd452b5778e8c0e38faba1913b`.

## Results

| Case | Command | Result |
| --- | --- | --- |
| Camera capture to saved page | `app.pristinepage.CaptureEntryJourneyTest#livePreviewCapturesAndSavesOnePage` | `OK (1 test)` |

The test required the streaming preview and an enabled shutter, pressed the real shutter, required exactly one committed draft page, recorded the page/source identities and the exact JPEG SHA-256, saved through the wizard with the first rendered preview loaded, and reopened the committed page through the album grid with the same page and source. Instrumentation results: `captureFirstPreview=rendered`, `captureReopen=page 04bc9184…`, `captureReopenSource=5da04eb2…`, `captureSha256=b3baf22c…`, 640×480.

## Defect found and fixed

The first witness runs produced a valid JPEG that the ingest refused as `UNSUPPORTED_FORMAT`. The camera declares EXIF `ColorSpace = 65535` (uncalibrated); the bounded TIFF reader accepted only sRGB before the strict codec check. The decoder now accepts sRGB and uncalibrated declarations on the JPEG path while still requiring an ARGB_8888 sRGB decode and refusing non-sRGB ICC profiles. The host regression failed with `source_profile_unsupported` before the change and passes now; the full `image-android` unit suite is 339 tests with no failures and one known `UvDocCpuParityTest` skip.

## Limits

The witness uses the emulator's synthetic camera only. It does not establish flash/illumination (there is no physical light), physical camera behavior, performance, TalkBack or large-font camera controls, API 26/27 behavior, representative-page fidelity, or release and publication gates. The camera finalizes JPEG metadata after `ImageCapture` reports the file, so an external observer can copy an earlier EXIF segment with identical scan data; the committed source digest is the identity authority. No real photograph, webcam, phone or network was used.
