# Play Console listing package

This is the listing draft for the approved title. It uses only claims supported by the owning task evidence in [`EVIDENCE-MAP.md`](EVIDENCE-MAP.md). It is not a submitted listing.

## Identity and store fields

| Field | Draft value | Status |
| --- | --- | --- |
| App title | `PristinePage: Doc & Photo Scan` | Approved U-02; 30 characters |
| Short description | `Offline document scanner: fix pages, find text, export PDF or JPEG.` | 67 characters; within the 80-character limit |
| Full description | See below | 1,764 characters; within the 4,000-character limit |
| Default language | English (United States) | App UI is English; OCR languages are recognition languages, not UI localizations |
| Category | Productivity | Recommended; operator confirms |
| Tags | Document scanner, OCR, PDF, offline | Draft |
| Developer name | `[OPERATOR / DEVELOPER NAME]` | Operator-only |
| Contact email | `[OPERATOR CONTACT EMAIL]` | Operator-only |
| Website | `[OPERATOR WEBSITE OR NONE]` | Operator-only |
| Privacy policy URL | `[OPERATOR-HOSTED PRIVACY POLICY URL]` | Operator-only; the draft is [`PRIVACY-POLICY.md`](PRIVACY-POLICY.md) |
| App access | No account or login; no restricted content | Verified from the app's no-account design |
| Ads | No ads | No ad SDK and no network permission |
| In-app purchases | None | No billing dependency |
| Content rating | Everyone / PEGI 3 draft | IARC questionnaire still required; see [`CONTENT-RATING.md`](CONTENT-RATING.md) |
| Target audience | 13+ draft | Operator confirms; do not select child-directed unless the Families policy is adopted |
| News app | No | Not a news product |
| COVID-19 contact tracing | No | Not applicable |
| Government app | No | Not applicable |
| Financial features | No | Not applicable |
| Health features | No | Not applicable |

## Short description

```text
Offline document scanner: fix pages, find text, export PDF or JPEG.
```

## Full description

```text
PristinePage turns photos of receipts, printed pages, book pages and everyday documents into clean, readable scans — entirely on your device.

SCAN AND CORRECT
• Take a photo or import JPEG and PNG images with Android's system picker.
• Adjust the frame by hand, correct perspective, or use the manual curve tool for bowed pages.
• Compare the result with the original at any time. Your source photo is never overwritten.

CHOOSE THE LOOK
• No enhancement, Paper white, Natural lightness, Grayscale and Black & white.
• Check the result before you save; the original and your last accepted edit remain available.

ORGANIZE YOUR SCANS
• Keep documents in a local library with albums and page thumbnails.
• Reorder, rotate, duplicate, move or remove pages.
• Select several pages and apply rotation or a correction to the selection in one batch.

FIND TEXT OFFLINE
• Built-in text recognition runs after you save a page.
• Choose from more than 20 bundled languages, including English, French, Japanese and Simplified Chinese.
• Text recognition is intended for printed text; handwriting recognition is not a supported feature.
• Search recognized text, album titles and dates from Home.

EXPORT AND SHARE
• Create an image-only PDF, a JPEG, or a ZIP of page images.
• Save to a folder you choose or share with another app. You decide the destination.

PRIVATE BY DESIGN
• No account, no ads, no analytics and no uploads.
• PristinePage asks for camera access only when you take a photo; imports use Android's system picker.
• Automatic backup of app data is turned off. Keep your own exported copies.

PristinePage is a document and photo scanning tool, not a forensic or archival guarantee. Results depend on the source image, lighting and the settings you choose.
```

## Claim-to-evidence map for listing copy

| Listing claim | Owning evidence | State |
| --- | --- | --- |
| Take a photo | [T-05 camera witness](../../ui/t05-camera-witness-receipt.md); U-07 emulator sufficiency | Feature-validated on a synthetic camera scene; physical camera/flash not verified |
| Import JPEG/PNG through the system picker | [T-04 import/reopen](../../decode/t04-import-library-ui-receipt.md), [T-04 decoder](../../decode/t04-receipt.md) | Common import accepted; API 26/27, ICC/non-sRGB and native WebP remain limits |
| Manual frame, perspective and curve correction | [T-06 manual render](../../geometry/t06-manual-render-receipt.md), [T-06 curve admission](../../geometry/atelier-curve-admission.md) | Common classical geometry and curve admission accepted; representative-page fidelity is separate |
| Source photo is not overwritten | [T-03 export freeze](../../storage/t03-export-freeze-receipt.md), [T-04 decoder/reopen](../../decode/t04-receipt.md), [T-11 frozen export](../../ui/t11-pdf-share-receipt.md) | Accepted for common journeys |
| No enhancement, Paper white, Natural lightness, Grayscale, Black & white | [T-07 ordered consumer](../../appearance/t07-ordered-consumer-receipt.md), [T-07 runtime](../../appearance/t07-ordered-runtime-receipt.md) | Common classical appearance accepted; LocalMax and broader visual acceptance remain limits |
| Compare result and original | [T-09 editor receipt](../../editor/t09-consuming-editor-receipt.md), [T-06 manual render](../../geometry/t06-manual-render-receipt.md) | Common comparison exists; full accessibility/visual acceptance is separate |
| Local library, albums and thumbnails | [T-10 page commands](../../ui/t10-page-commands-receipt.md), [T-04 import/reopen](../../decode/t04-import-library-ui-receipt.md), [T-03 store recovery](../../storage/t03-store-recovery-receipt.md) | Accepted for the implemented journeys |
| Reorder, rotate, duplicate, move, remove pages | [T-10 page commands](../../ui/t10-page-commands-receipt.md) | Closed 9 December 2026 on a synthetic four-page album |
| Batch selection with rotation/correction and one Done | [U-04/FR-17 persistence](../../storage/u04-fr17-persistence-fix-receipt.md) | Accepted for feature validation; exact cold readback and accessible album journey documented |
| Offline OCR after save | [OCR qualification](../../providers/ocr-tesseract-qualification.md), [OCR text publication](../../storage/ocr-text-publication-receipt.md), [OCR contract](../../../docs/specs/OCR_SEARCH.md) | Accepted for feature validation; release OCR quality/performance remain separate |
| More than 20 bundled languages | 124 `tessdata_fast` 4.1.0 files in the AAB; [OCR standard build](../../providers/ocr-standard-build.md) | Language availability verified; per-language accuracy is not claimed |
| Search text, album titles and dates | [OCR qualification](../../providers/ocr-tesseract-qualification.md), [OCR text publication](../../storage/ocr-text-publication-receipt.md), [OCR contract](../../../docs/specs/OCR_SEARCH.md) | Accepted for feature validation; process-death recovery remains a limit |
| Image-only PDF / JPEG / ZIP | [T-11 PDF/share](../../ui/t11-pdf-share-receipt.md), [selected export](../../ui/t11-selected-export-receipt.md) | Accepted for feature validation; API 26/27 and real third-party destinations are limits |
| Share with another app | [T-11 PDF/share](../../ui/t11-pdf-share-receipt.md), [external destinations](../../ui/t11-external-destinations-receipt.md) | App FileProvider/share path accepted; real third-party destination behavior is unverified |
| No account, ads, analytics or uploads | Merged manifest and APK inventory in [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md); no network permission | Verified from the exact release artifact |
| Camera-only runtime permission | Manifest and badging receipts | Verified; normal WorkManager permissions are not runtime prompts |
| Automatic backup of app data is off | `allowBackup=false` and both exclusion rule files; see [`TARGET-API-AND-DECLARATIONS.md`](TARGET-API-AND-DECLARATIONS.md) | Manifest verified; actual cloud/device-transfer behavior on OEM devices is not tested |

## Deliberately excluded claims

The listing must not claim any of the following without a new evidence slice:

- "AI", "neural", "automatic book dewarping", or any named DocQuad/UVDoc/GCDRNet capability as a store claim. The model-inclusive AAB does bundle the four models, and the corrected API 28 release package now opens its private library and exercises UVDoc, DocQuad and the GC illumination UI gate; that proof is one synthetic page on one emulator, not representative quality or a distribution-scope decision. Do not advertise named neural capabilities or quality/performance claims until the remaining distribution and fidelity gates are recorded.
- Searchable PDF, a PDF text layer, or PDF text extraction.
- PNG export. The current UI and T-11 evidence cover JPEG, image ZIP and PDF only.
- A specific OCR accuracy, speed, language count beyond "more than 20 bundled languages", or a claim that every bundled pack recognizes well.
- Automatic document detection or automatic curved-page correction as a guaranteed result. Manual controls exist; automatic quality on real pages is not established.
- Cloud sync, online account, backup/restore, cross-device transfer or "your data never leaves the device" as an absolute claim about a user-selected share recipient. The app itself has no network permission; a recipient app or provider can copy or upload what the user shares.
- Forensic, archival, legal-admissibility, authentication or "original document" truth claims.
- Physical-device performance, thermal, battery, camera-hardware or all-device compatibility.
- Google Play editorial badges, rankings, awards or "best" claims.

## Localization and asset inventory

| Asset | Status | Notes |
| --- | --- | --- |
| App title | Drafted | 30 characters, approved title |
| Short description | Drafted | 67 characters |
| Full description | Drafted | 1,764 characters |
| App icon, 512×512 PNG | Produced at [`store/icon-512.png`](store/icon-512.png) | 32-bit RGBA, full-bleed pine tile; rendered from the approved vector master `docs/design/brand/pristinepage-icon-v1.svg`; Play applies its own mask |
| Adaptive launcher icon | In the AAB | Project-authored vector foreground and pine background; legacy/round resources present |
| Feature graphic, 1024×500 | **Not produced — required by Play** | Store-listing blocker; a draft layout has not been approved. The required format is JPEG or 24-bit PNG (no alpha), 1024×500. Do not substitute an unapproved layout. |
| Phone screenshots | Five draft captures at [`store/screenshots/`](store/screenshots/) | 1280×720 landscape; see status below |
| 7-inch tablet screenshots | Not produced | App supports large screens, but no tablet-specific visual evidence was captured |
| 10-inch tablet screenshots | Not produced | Same limit |
| Promotional video | None | Not produced |
| Store listing translations | None | English only; the app UI is English. OCR languages are not store-listing localizations |

The icon is 512×512 RGBA, 10,567 bytes, SHA-256 `9d6fa2c12a7d291907eed75ba01716e2755bb1a73adad1cccacd528dbd72ca4f` (see the asset hash table below). It uses the approved pine `#24463A` tile and ivory `#F3F5DE` mark. The feature graphic is deliberately not invented here: the brand direction requires the approved mark, spacing and palette, and no feature-graphic layout has been approved. Play requires a feature graphic, so its absence is a store-listing blocker.

## Screenshot status

Five screenshots that predate the model-inclusive publication build were captured on one exclusively claimed LDPlayer API 28 guest with the retained 0.18.0-debug APK `d7972f76…`:

| File | Surface | Status |
| --- | --- | --- |
| [`store/screenshots/phone-home.png`](store/screenshots/phone-home.png) | Home / My scans, empty library | Draft; shows the real current UI |
| [`store/screenshots/phone-settings.png`](store/screenshots/phone-settings.png) | Settings index | Draft |
| [`store/screenshots/phone-ocr-settings.png`](store/screenshots/phone-ocr-settings.png) | Text recognition settings | Draft; shows the on-device OCR statement |
| [`store/screenshots/phone-camera.png`](store/screenshots/phone-camera.png) | Camera / Take photo | Draft; virtual camera scene, not a real photograph |
| [`store/screenshots/phone-camera-imported.png`](store/screenshots/phone-camera-imported.png) | Camera with one imported synthetic receipt | Draft; shows the import count and thumbnail |

All five are 1280×720 landscape (16:9), which is within Play's screenshot dimension/aspect envelope, but they are not a final marketing set. They predate the model-inclusive publication build and must be recaptured from that exact UI before submission. The album grid, page editor, correction carousel and export sheet were not captured: the owned guest's boot/ADB readiness failed on two later attempts after a successful import, and the guest was retired at the storage checkpoint. The exact return condition is one clean API 28 boot with the same retained debug APK and a populated synthetic album; no feature acceptance is re-run for screenshots.

Recommended final set before submission: Home with a populated album, album grid, page editor with Correction, export sheet, and OCR/search result. Capture in portrait if the store presentation requires it; the current landscape captures are valid but less conventional for a phone utility.

## Asset hashes

| Asset | Bytes | SHA-256 |
| --- | ---: | --- |
| `icon-512.png` | 10,567 | `9d6fa2c12a7d291907eed75ba01716e2755bb1a73adad1cccacd528dbd72ca4f` |

The committed screenshot hashes are in [`store/README.md`](store/README.md); the raw RGBA captures and the allocator run remain in ignored `.local-evidence/t12-screenshots/`. The icon hash is the exact committed file; it must be rechecked if the icon is re-rendered.

## Play asset requirements checked

The current Play preview-asset requirements inspected on 9 December 2026 are:

- **App icon:** 32-bit PNG with alpha, 512×512, maximum 1,024 KB.
- **Feature graphic:** JPEG or 24-bit PNG (no alpha), 1024×500; required to publish a store listing.
- **Phone screenshots:** 2–8 PNG/JPEG files, each side 320–3,840 px, maximum 8 MB, 24-bit PNG (no alpha) or JPEG, 16:9 landscape or 9:16 portrait.

The produced icon meets the icon format and size. The five screenshots meet the phone screenshot count, format, dimension and aspect requirements as draft assets. The feature graphic is missing and is a store-listing blocker, not a release-build defect. Source: [Play preview assets, inspected 2026-12-09](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en).

## Store-listing blockers

1. **Feature graphic absent.** Play requires a 1024×500 JPEG or 24-bit PNG. The operator/brand owner must approve and supply one before the listing can be published.
2. **Final screenshot set not approved.** The five pre-model-inclusive draft captures are landscape phone screenshots; an album/editor/export set and any tablet screenshots remain to be captured or approved.
3. **Contact/website/privacy-policy fields are placeholders.** The operator must supply them.
4. **The title/name trademark and any store-listing rights are not cleared.** See [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md).

## Operator edits before submission

1. Replace every `[OPERATOR …]` field with the operator's current legal/contact details.
2. Host the privacy policy and put its public URL in the listing and Data safety form.
3. Confirm the category, target audience and content-rating path in Play Console.
4. Replace or approve the draft screenshots and decide whether a feature graphic is produced.
5. Resolve the rights/notices and U-01 model-distribution blockers in [`README.md`](README.md) before any production track.
