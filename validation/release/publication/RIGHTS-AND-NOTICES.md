# Rights and notices inventory

This inventory covers the components actually present in the model-inclusive publication candidate. **No component is marked legally cleared.** The operator deferred the independent legal review of model and ported-code provenance to the end and accepted the residual risk on 9 December 2026. That deferral does not convert a declared license into clearance; the notice bundle and the claim-by-claim provenance record are still shipped and recorded here.

## Status legend

| Status | Meaning |
| --- | --- |
| **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** | The exact component and its notice/attribution text are packaged, but the operator-deferred independent legal review has not occurred |
| **NOTICES PARTIAL, LEGAL REVIEW DEFERRED** | Some notice correspondence (for example exact native linkage or upstream provenance) remains incomplete |
| **NOT DISTRIBUTED** | The component is not in the publication artifact; no redistribution obligation arises from this artifact |
| **CLEARED** | Not used for any component in this package |

## Shipped components

| Component | Exact shipped form | Size / identity | Declared license | Notice location | Status |
| --- | --- | --- | --- | --- | --- |
| PristinePage application code | `classes*.dex`, resources, app-owned assets | AAB `base/`; APK `classes*.dex` | AGPL-3.0 (`LICENSE`) | APK `assets/notices/LICENSE-AGPL-3.0.txt` and `SOURCE-OFFER.txt`; root [`LICENSE`](../../../LICENSE) and [`THIRD_PARTY_NOTICES.md`](../../../THIRD_PARTY_NOTICES.md) | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — the offer names `9b2f598f` and discloses the one-commit metadata build offset; the final public-commit decision remains open |
| ONNX Runtime Android 1.32.0 | `libonnxruntime.so`, `libonnxruntime4j_jni.so`, Java classes | 36,307,776 + 91,808 bytes; AAR 59,335,382 bytes, SHA-256 `8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628` | MIT declared by the POM | APK `assets/notices/ONNX-RUNTIME-NOTICE.txt`; [`licenses/dependencies/t08-ort-delta.md`](../../../licenses/dependencies/t08-ort-delta.md) | **NOTICES PARTIAL, LEGAL REVIEW DEFERRED** — the AAR carries no complete native notice set; the native linkage correspondence is not independently reconstructed |
| Tesseract4Android 4.9.0 r28c | `tesseract4android.aar`; native `libtesseract`, `libleptonica`, `libjpeg`, `libpngx` | AAR 7,888,282 bytes; SHA-256 `4e2dfe000f329d0023b3d2e7dadb5e1c2b0b54d48b6fe2ad67453407d074ee4f` | Apache-2.0 plus statically linked LLVM libc++/libc++abi/libunwind/compiler-rt and Bionic CRT notices | APK `assets/ocr-local/notices/tesseract4android.txt` and the packaged NDK/Clang notices; [`validation/providers/ocr-standard-build.md`](../../providers/ocr-standard-build.md) | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — the exact r28c rebuild/link inventory was not independently cleared |
| Tesseract OCR engine | `libtesseract.so` | 4,264,888 bytes; SHA-256 `b2c7c35fb0e0ad91c9357ee3131b7dcf933ef7c146c513e02d8910c3e6d018d8` | Apache-2.0 plus statically linked LLVM/Bionic runtime notices | APK `assets/ocr-local/notices/tesseract.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| Leptonica | `libleptonica.so` | 3,030,976 bytes; SHA-256 `6d6d1d6063df2f71ab1c97106c17ea403615911f548b66d972f8a43f51dcbde3` | BSD-2-Clause-style Leptonica notice | APK `assets/ocr-local/notices/leptonica.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| IJG JPEG | `libjpeg.so` | 305,216 bytes; SHA-256 `f8e9fbc6e6d3e26750e951611685fce67e654d26b9945b48c87ea65257aca97e` | IJG JPEG license | APK `assets/ocr-local/notices/ijg-jpeg.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| libpng | `libpngx.so` | 233,864 bytes; SHA-256 `157e23fde3e7d836d0486aad218148faae83526b1fa1cc2f6530ce96192072fb` | libpng license | APK `assets/ocr-local/notices/libpng.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| Tesseract `tessdata_fast` 4.1.0 language data | 124 `*.traineddata` assets | 344,846,851 bytes total; exact per-file pins in [`receipts/aab-ocr-assets.tsv`](receipts/aab-ocr-assets.tsv) | Apache-2.0 | APK `assets/ocr-local/notices/tessdata-fast.txt`; source commit `65727574dfcd264acbb0c3e07860e4e9e9b22185` in [`validation/providers/tessdata-fast-4.1.0-pins.tsv`](../../providers/tessdata-fast-4.1.0-pins.tsv) | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| Tesseract OSD data | **Not present** | 0 bytes | Approved asset is Apache-2.0 (10,562,727 bytes when added) | None in this candidate | **NOT DISTRIBUTED** |
| DocQuad detector model | `assets/models/docquadnet256_trained_opset17.ort` | 13,404,960 bytes; SHA-256 `f0f2f52d7d79ff02d346c8f9d0c9e903407366aeea1747cdcff160c401e3e72a` | Maintainer declares code and exported model Apache-2.0 | APK `assets/notices/DocQuad-NOTICE.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — publisher declaration is recorded; training-data and trademark rights were not independently established |
| Paddle UVDoc ONNX model | `assets/models/uvdoc-inference.onnx` | 31,684,150 bytes; SHA-256 `54cab30dc2cf347b4f3d6971c833b1c3d84f5ef17280f1f6d15796bff20e63d6` | Official model card declares Apache-2.0 | APK `assets/notices/Paddle-UVDoc-NOTICE.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — model-card declaration recorded; exact binary/source parity not claimed |
| Sdcb.SimdGcdrNet.Models 1.0.0 GC-Net | `assets/models/gcdrnet_gcnet_sim.onnx` | 5,958,076 bytes; SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3` | MIT package; upstream GCDRNet weights MIT per the package notice | APK `assets/notices/GCDRNet-THIRD-PARTY-NOTICES.txt` and `Sdcb.SimdGcdrNet.Models.nuspec.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — upstream weight terms are a publisher claim; the external checkpoint's own terms were not independently verified |
| Sdcb.SimdGcdrNet.Models 1.0.0 DR-Net | `assets/models/gcdrnet_drnet_sim.onnx` | 16,015,066 bytes; SHA-256 `98be60c14440ac7ea1a422de2e0b1edd9bb6b9a6060d57f22a96edaf19849b94` | MIT package; upstream GCDRNet weights MIT per the package notice | Same as GC-Net | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** |
| CameraX and AndroidX native libraries | `libimage_processing_util_jni.so`, `libsurface_util_jni.so`, `libandroidx.graphics.path.so` | 32,528 + 4,896 + 10,096 bytes | AndroidX Apache-2.0 plus statically linked libyuv (BSD-3), Bionic CRT and related native notices | APK `assets/notices/AndroidX-CameraX-NOTICE.txt`, `libyuv-BSD-3-Clause.txt`, `native-linkage-NOTICE.txt`; AndroidX `META-INF` texts | **NOTICES PARTIAL, LEGAL REVIEW DEFERRED** — native linkage provenance is summarized, not independently reconstructed |
| AndroidX / Compose / Room / WorkManager / Lifecycle / Activity / Kotlin / Coroutines / SimpleStorage / EJML | Java/Kotlin classes and resources in DEX | 584 locked components / 996 artifact records in the notice register | Predominantly Apache-2.0; SimpleStorage and EJML notices present | APK `assets/notices/dependency-texts/` (73 retained texts, 709,406 measured bytes; the packaged `NOTICE-INDEX.txt` still reports 709,723, which requires a rebuild to correct) and [`licenses/dependencies/`](../../../licenses/dependencies/) | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — the deduplicated text set is shipped; not every component has a component-specific authored notice |
| MakeACopy / earlier Sheet port / FairScan-derived classical code | Source-level implementation references; no third-party binary | See [`LICENSES_AND_SOURCES.md`](../../../docs/specs/LICENSES_AND_SOURCES.md#license-matrix) | MakeACopy Apache-2.0; FairScan GPL-3.0-or-later; the earlier Sheet chain is unresolved | APK `assets/notices/MakeACopy-Sheet-FairScan-PROVENANCE.txt`, `Apache-2.0.txt`, `GPL-3.0.txt` | **NOTICES PACKAGED, LEGAL REVIEW DEFERRED** — provenance is recorded, not independently cleared |
| Project-authored launcher/icon/sample assets | Adaptive icon, monochrome/legacy launcher resources, editor look samples | Project-owned | Project-owned | [`docs/design/brand/`](../../../docs/design/brand/), [`validation/editor/offline-correction-carousel-handoff.md`](../../editor/offline-correction-carousel-handoff.md) | **PROJECT-OWNED** — trademark clearance for the PristinePage name remains deferred legal review |
| Gradle / AGP / SDK / NDK build tools | Not shipped in the app | Build-time only | Gradle/AGP/SDK licenses | [`licenses/build-tools/`](../../../licenses/build-tools/) | **NOT DISTRIBUTED** |

The total model payload is 67,062,252 bytes (13,404,960 + 31,684,150 + 5,958,076 + 16,015,066). The publication Gradle path verifies those exact lengths and SHA-256 values before packaging and fails closed otherwise. Model bytes are not tracked in Git and are absent from the default and debug builds.

Five dependency-text files use a `sha256-<digest>.txt` name where the prefix is the upstream record digest, not necessarily the SHA-256 of the retained text. The retained bytes, the notice register and the pending rebuild review remain authoritative; do not use the filename as a content hash.

## Native notice correspondence

The 0.10.2 diagnostic-runtime record ([`validation/providers/ocr-diagnostic-runtime-0.10.2.md`](../../providers/ocr-diagnostic-runtime-0.10.2.md)) identifies static LLVM libc++, libc++abi, libunwind and compiler-rt code in `libtesseract.so`, static libyuv in CameraX's `libimage_processing_util_jni.so`, and Android Bionic CRT code in the packaged native libraries. The full NDK r28c and Clang notices are packaged with the OCR runtime. The exact publisher link inputs, selected archive members, immutable CameraX libyuv build revision, and comparison with the matching NDK distribution notices remain incomplete. The two ONNX Runtime native libraries were not covered by that historical seven-library audit.

## Application license and corresponding source

PristinePage's own code is licensed AGPL-3.0. The publication APK packages the AGPL text and a corresponding-source offer in `assets/notices/`. The rebuilt offer identifies the public repository, public source `9b2f598f`, version 0.19.0/38, and the metadata-only build commit `e99ad946` one commit above it; it discloses that the only difference is the packaged offer. The final public-commit/rebuild decision remains open. The AAB/APK do not contain the repository's `THIRD_PARTY_NOTICES.md` as a separate file, but the packaged notice bundle covers the shipped components. No in-app "About / licenses / source" screen exists; the notices are packaged assets, not a UI surface.

## Deferred legal review

The operator's 9 December 2026 decision defers independent legal review to the end and accepts the residual risk. The following remain open legal questions, recorded rather than cleared:

1. ONNX Runtime native notice correspondence and the exact native linkage inventory.
2. DocQuad training-data/trademark rights beyond the maintainer's Apache-2.0 declaration.
3. Paddle UVDoc model-card declaration versus the exact ONNX binary and original checkpoint.
4. GCDRNet external checkpoint weight terms beyond the Sdcb package's MIT statement.
5. The earlier Sheet provenance chain in MakeACopy's `Enhance` history and the scope of any FairScan-derived expression.
6. The final public-commit decision for the AGPL corresponding-source offer: publish `e99ad946` and accept the disclosed offset, or substitute a final commit and rebuild.
7. PristinePage trademark/name clearance and store-listing rights.

## What is not a rights claim

- A declared license in a POM, repository badge, model card or API response is not an independent verification of the exact shipped bytes.
- A public URL or a working download does not grant redistribution rights.
- A notice file is not a legal clearance.
- A screenshot or sample-card image generated from a synthetic fixture is not a license to redistribute an unrelated real photograph.
- This inventory is not legal advice. The operator must obtain the appropriate rights review before store distribution.
