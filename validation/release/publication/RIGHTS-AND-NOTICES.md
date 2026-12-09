# Rights and notices inventory

This inventory covers the components actually present in the T-12 release candidate. **No component is marked legally cleared.** The task's rule is explicit: open rights clearance and open native notice correspondence are release blockers, not implied permissions. The application's own distribution license and the final store notice package remain operator/legal decisions.

## Status legend

| Status | Meaning |
| --- | --- |
| **NOT DISTRIBUTED** | The component is not in the AAB; no redistribution obligation arises from this artifact |
| **NOTICES PACKAGED, REVIEW OPEN** | Notice text is present in the artifact or repository, but the exact native/link inventory and redistribution correspondence are not independently cleared |
| **NOT CLEARED** | The rights or notice basis is unresolved; this is a release blocker |
| **CLEARED** | Not used for any component in this package |

## Shipped components

| Component | Exact shipped form | Size / identity | Declared license | Notice location | Status |
| --- | --- | --- | --- | --- | --- |
| PristinePage application code | `classes*.dex`, resources, app-owned assets | AAB `base/`; APK `classes*.dex` | AGPL-3.0 (`LICENSE`); classical algorithm provenance includes MakeACopy/earlier Sheet-port and FairScan questions | Root [`LICENSE`](../../../LICENSE), [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md), [`LICENSES_AND_SOURCES.md`](../../../docs/specs/LICENSES_AND_SOURCES.md#license-matrix); not packaged in the AAB | **NOT CLEARED — source/notice offer for 0.18.0 not produced or packaged; MakeACopy/Sheet-port and FairScan provenance/notice obligations remain open** |
| ONNX Runtime Android | `libonnxruntime.so`, `libonnxruntime4j_jni.so`, Java classes | 36,307,776 + 91,808 bytes; lib SHA-256 values in [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) | MIT declared by the POM | No complete native notice set in the AAR; [`licenses/dependencies/t08-ort-delta.md`](../../../licenses/dependencies/t08-ort-delta.md) records the unresolved state | **NOT CLEARED — native notice correspondence unresolved** |
| Tesseract4Android | `tesseract4android.aar`; native `libtesseract`, `libleptonica`, `libjpeg`, `libpngx` | AAR 7,888,282 bytes; SHA-256 `4e2dfe000f329d0023b3d2e7dadb5e1c2b0b54d48b6fe2ad67453407d074ee4f` | Apache-2.0 plus statically linked LLVM libc++/libc++abi/libunwind/compiler-rt and Bionic CRT notices inside the native library | `tesseract4android.txt` is packaged under `assets/ocr-local/notices/`; the exact r28c rebuild/link inventory is recorded in [`validation/providers/ocr-standard-build.md`](../../providers/ocr-standard-build.md) | **NOTICES PACKAGED, REVIEW OPEN** |
| Tesseract OCR engine | `libtesseract.so` | 4,264,888 bytes; SHA-256 in [`RELEASE-IDENTITY.md`](RELEASE-IDENTITY.md) | Apache-2.0 plus statically linked LLVM/Bionic runtime notices | `tesseract.txt` packaged under `assets/ocr-local/notices/` | **NOTICES PACKAGED, REVIEW OPEN** — independent native inventory not cleared |
| Leptonica | `libleptonica.so` | 3,030,976 bytes | BSD-2-Clause-style Leptonica notice | `leptonica.txt` packaged | **NOTICES PACKAGED, REVIEW OPEN** |
| IJG JPEG | `libjpeg.so` | 305,216 bytes | IJG JPEG license | `ijg-jpeg.txt` packaged | **NOTICES PACKAGED, REVIEW OPEN** — attribution present; exact linkage review open |
| libpng | `libpngx.so` | 233,864 bytes | libpng license | `libpng.txt` packaged | **NOTICES PACKAGED, REVIEW OPEN** |
| Tesseract `tessdata_fast` 4.1.0 language data | 124 `*.traineddata` assets | 344,846,851 bytes total; exact per-file pins in [`receipts/aab-ocr-assets.tsv`](receipts/aab-ocr-assets.tsv) | Apache-2.0 | `tessdata-fast.txt` packaged; source commit `65727574dfcd264acbb0c3e07860e4e9e9b22185` in [`validation/providers/tessdata-fast-4.1.0-pins.tsv`](../../providers/tessdata-fast-4.1.0-pins.tsv) | **NOTICES PACKAGED, REVIEW OPEN** — exact 124-file redistribution review not independently cleared |
| Tesseract OSD data | **Not present** | 0 bytes | Approved asset is Apache-2.0 (10,562,727 bytes when added) | None in this candidate | **NOT DISTRIBUTED** — the OSD file was separately approved for acquisition, but this release does not contain it and the batch UI reports OSD unavailable |
| DocQuad detector model | **Not present** | 0 bytes | Maintainer declares code and exported model Apache-2.0 | None in this candidate | **NOT DISTRIBUTED** — model rights/format not verified; the provider code is present but no model bytes are packaged |
| Paddle UVDoc ONNX model | **Not present** | 0 bytes | Official model card declares Apache-2.0 | None in this candidate | **NOT DISTRIBUTED** — exact weight/binary terms not verified |
| GCDRNet model | **Not present** | 0 bytes | MIT code/notice, external checkpoint terms unverified | None in this candidate | **NOT DISTRIBUTED** — model bytes not packaged |
| CameraX and AndroidX native libraries | `libimage_processing_util_jni.so`, `libsurface_util_jni.so`, `libandroidx.graphics.path.so` | 32,528 + 4,896 + 10,096 bytes | AndroidX Apache-2.0 plus statically linked libyuv (BSD-3), Bionic CRT and related native notices | Partial AndroidX license texts in APK `META-INF/androidx/...`; full correspondence not packaged | **NOTICES PARTIAL, REVIEW OPEN** — [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md) records incomplete CameraX/libyuv and Bionic/LLVM linkage provenance |
| AndroidX / Compose / Room / WorkManager / Lifecycle / Activity / Kotlin / Coroutines / SimpleStorage / EJML | Java/Kotlin classes and resources in DEX | Dependency graph; 584 locked components / 996 artifact records in the notice register | Predominantly Apache-2.0; SimpleStorage and EJML notices present; packaged APK `META-INF` includes `LICENSE-1DS`, `NOTICE.md` (Jakarta Dependency Injection) and selected AndroidX `LICENSE.txt` files | [`licenses/dependencies/`](../../../licenses/dependencies/); 69 unique embedded legal texts, 676,659 bytes; not all packaged | **NOTICES PARTIAL, REVIEW OPEN** — final APK-specific notice correspondence is open |
| Project-authored launcher/icon/sample assets | Adaptive icon, monochrome/legacy launcher resources, 5 editor look samples | 22,577 bytes packaged (37,253 source bytes before AAPT optimization); icon resources | Project-owned | [`docs/design/brand/`](../../../docs/design/brand/), [`validation/editor/offline-correction-carousel-handoff.md`](../../editor/offline-correction-carousel-handoff.md) | **PROJECT-OWNED; NO THIRD-PARTY IMAGE IDENTIFIED** — samples use the repo-authored synthetic `F03-smooth` fixture. Trademark clearance for the PristinePage name is separate and **NOT CLEARED** |
| Gradle / AGP / SDK / NDK build tools | Not shipped in the app | Build-time only | Gradle/AGP/SDK licenses | [`licenses/build-tools/`](../../../licenses/build-tools/) | **NOT DISTRIBUTED** — build tools are not app content |

The seven historically inspected OCR/CameraX libraries contain Android Bionic CRT code; the two ONNX Runtime libraries are not covered by that audit, and the static native linkage inventory is not complete for this candidate. The Tesseract/Leptonica/JPEG/libpng and CameraX rows above are therefore summaries of the declared upstream licenses, not a complete notice set.

## Native notice correspondence

The 0.10.2 diagnostic-runtime record ([`validation/providers/ocr-diagnostic-runtime-0.10.2.md`](../../providers/ocr-diagnostic-runtime-0.10.2.md)) identifies static LLVM libc++, libc++abi, libunwind and compiler-rt code in `libtesseract.so`, static libyuv in CameraX's `libimage_processing_util_jni.so`, and Android Bionic CRT code in the packaged native libraries. It maps texts in the historical 0.10.0 notice bundle, but the exact publisher link inputs, selected archive members, immutable CameraX libyuv build revision and comparison with the matching NDK distribution notices remain incomplete. Both the cited 0.10.0 native-linkage audit (`validation/release/0.10.0-debug/native-linkage-and-ocr-containment.md`) and the 0.10.0 notice bundle are absent from the current tree; `git cat-file -e HEAD:validation/release/0.10.0-debug/native-linkage-and-ocr-containment.md` fails, as does the corresponding `THIRD_PARTY_NOTICES.md` link. The current 0.18.0 AAB has no corresponding notice bundle.

## Application license and corresponding source

PristinePage's own code is licensed AGPL-3.0. Distribution of an APK/AAB to users must satisfy the AGPL's notice and corresponding-source obligations. The repository has a source-release process for GitHub tags ([`validation/release/README.md`](../README.md)), but this task did not create a 0.18.0 source release, tag or tag upload. The AAB does not contain `LICENSE`, `THIRD_PARTY_NOTICES.md` or an in-app "About / licenses / source" screen. A Play listing must not go to production until the operator has a reviewed source-offer and notice path for the exact 0.18.0 binary.

## Release blockers

1. **ONNX Runtime native notice correspondence is unresolved.** The AAR's MIT POM is not a complete native notice set; the exact native linkage and third-party texts are not cleared for redistribution.
2. **Tesseract/NDK/CameraX/Bionic native linkage inventory is not independently cleared.** The historical audit itself records incomplete publisher/link inputs.
3. **No 0.18.0 notice bundle or in-app notice/source screen is packaged.** The current `THIRD_PARTY_NOTICES.md` index points to an absent 0.10.0 bundle, and no 0.18.0 bundle exists.
4. **The general dependency notice correspondence is partial.** Some AndroidX/Dagger license texts are in APK `META-INF`; the 69-text repository notice set and the 584-component inventory are not proven to be packaged or presented for this APK.
5. **The PristinePage trademark/name and store listing rights are not cleared by this package.** The title and icon are the operator's chosen brand; trademark clearance was not performed.
6. **The application distribution license/corresponding-source offer is an operator decision.** AGPL-3.0 is the repository license; this package does not claim that a Play distribution automatically satisfies it.
7. **Classical-code provenance checks remain open for MakeACopy/earlier Sheet port and FairScan.** [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md#open-provenance-and-notice-checks) records the MakeACopy `Enhance` chain and [`LICENSES_AND_SOURCES.md`](../../../docs/specs/LICENSES_AND_SOURCES.md#license-matrix) records the MakeACopy Apache-2.0/Sheet-port question and FairScan GPL-3.0-or-later terms. No copied/adapted code is established by the references alone, but the operator must confirm the provenance/notice obligations before resolving the app-code row.

## What is not a rights claim

- A declared license in a POM, repository badge, model card or API response is not an independent verification of the exact shipped bytes.
- A public URL or a working download does not grant redistribution rights.
- A model that is absent from the AAB imposes no model-redistribution obligation in this artifact, but the provider code and import path remain in the app.
- A screenshot or sample-card image generated from a synthetic fixture is not a license to redistribute an unrelated real photograph.
- This inventory is not legal advice. The operator must obtain the appropriate rights review before store distribution.
