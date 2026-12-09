# Store asset status and screenshot provenance

## Current assets

| Asset | File | Dimensions / format | Bytes | SHA-256 | Status |
| --- | --- | --- | ---: | --- | --- |
| App icon | [`icon-512.png`](icon-512.png) | 512×512 RGBA PNG | 10,567 | `9d6fa2c12a7d291907eed75ba01716e2755bb1a73adad1cccacd528dbd72ca4f` | Produced from the approved master; operator/brand sign-off still required |
| Phone screenshot | [`screenshots/phone-home.png`](screenshots/phone-home.png) | 1280×720 RGB PNG | 38,533 | `b87f3e7878203ebbc340e942755d9f1f15f020631357436148830159b63972d3` | Draft |
| Phone screenshot | [`screenshots/phone-settings.png`](screenshots/phone-settings.png) | 1280×720 RGB PNG | 31,870 | `390c25394d7758cf9b944f30abfb2c4464d048de7ba803d4159205b513aded81` | Draft |
| Phone screenshot | [`screenshots/phone-ocr-settings.png`](screenshots/phone-ocr-settings.png) | 1280×720 RGB PNG | 60,515 | `8f5c1a61464d9ba786e9f5c82d4a13211f9b93098c335352cb565faa00de9e3f` | Draft |
| Phone screenshot | [`screenshots/phone-camera.png`](screenshots/phone-camera.png) | 1280×720 RGB PNG | 25,213 | `73f303b2ac2551db227bf9dbff16f7abb46204c34dd7962443adb57c6760b4e1` | Draft; virtual camera scene |
| Phone screenshot | [`screenshots/phone-camera-imported.png`](screenshots/phone-camera-imported.png) | 1280×720 RGB PNG | 26,457 | `a12e8a988304b838b5ad4c6ed24e4f534a724ad8a17a6ae1c33dc75cdf8efcd7` | Draft; one imported synthetic receipt |
| Feature graphic | Not produced | Required 1024×500 JPEG or 24-bit PNG | 0 | — | **Store-listing blocker** |

Play's current requirements inspected on 9 December 2026: icon 32-bit PNG with alpha, 512×512, at most 1,024 KB; feature graphic JPEG or 24-bit PNG (no alpha), 1024×500; phone screenshots 2–8 PNG/JPEG, each side 320–3,840 px, at most 8 MB, 16:9 or 9:16. The icon and five screenshots meet the format/dimension envelope; the feature graphic is missing. The screenshots were re-encoded from the raw RGBA captures to 24-bit RGB PNG (alpha dropped; every pixel was opaque) to match the published no-alpha requirement. The raw captures remain in ignored evidence.

## Capture provenance

| Field | Value |
| --- | --- |
| App APK | Retained 0.18.0-debug APK `d7972f76f76dccec1f803c9c9eb46f0398063aaf67b97b242fe2499b94429ec7`, 255,338,466 bytes |
| Source candidate | `f1a8943ab3888982e58f52dfa3e69c2d54a9e648`; the retained app/test pair is from the T-11 external-destination build whose production source is identical to the current candidate |
| Guest | One exclusively claimed agent-created LDPlayer 9 API 28 guest, `agent-pristinepage-t12-018ccbbe3fbc`, index 2, serial `emulator-5558` |
| Guest retirement | `ldconsole remove --index 2` exit 0; `vms/leidian2` absent; guest disk 2,789,448,476 bytes; measured free-space increase 2,788,589,568 bytes; sanitized receipt at [`../receipts/screenshot-guest-receipt.md`](../receipts/screenshot-guest-receipt.md) |
| Fixture | `validation/providers/android-ocr-probe-assets/ocr-probe/smoke/eng-receipt.png`, 15,303 bytes, SHA-256 `b9d50b9c3a1bedfad777b9a4b6dc938ee87b6f17f83a2f39f32242058459ff4a`; repo-authored synthetic receipt, not a real document |
| Capture method | `adb exec-out screencap -p` after real UI navigation on the exact debug build; no mock, composited screenshot or demo album |
| Raw run | Ignored `.local-evidence/t12-screenshots/` in the build worktree (screenshots, UI dumps, allocator transcript) |
| Current status | Partial draft; not a store-quality or visual acceptance |

## Why the set is partial

The first successful run captured Home, Settings index, OCR settings, the camera surface and a camera surface with one imported synthetic receipt. The album grid, page editor, correction carousel and export sheet were not captured because the same owned guest's later boot/ADB readiness failed twice after successful boots, and the guest was retired at the storage checkpoint rather than repeatedly re-provisioned. No feature acceptance was re-run or claimed from screenshots.

The return condition is one clean API 28 boot with the same retained debug APK and a populated synthetic album. A future run should capture:

1. Home with a populated album and thumbnails.
2. Album page grid.
3. Page editor with Correction.
4. Export sheet (PDF/JPEG/ZIP).
5. Home search or OCR text result.

The current five can be used as working drafts while those are captured. Do not describe them as final store art.

## Content and policy notes

- The camera screenshot shows the guest's synthetic pale-green virtual scene, not a real photograph; it is acceptable as a functional draft but not as a representative camera-quality claim.
- The imported receipt thumbnail is a repo-authored synthetic fixture with no personal data.
- The screenshots show the English UI and the real current Carnet presentation; no text overlays, badges, rankings, prices or call-to-action were added.
- Do not add device frames, fingers, notification overlays or store badges.
- The final screenshot set should be captured from a signed release candidate only if the release runtime is otherwise unchanged; debug-only surfaces or providers must not appear.
