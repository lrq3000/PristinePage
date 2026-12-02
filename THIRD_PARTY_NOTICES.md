# PristinePage third-party notices

Copyright (C) 2026 Stephen Karl Larroque <LRQ3000>

The [GNU Affero General Public License, version 3](LICENSE) is the license for PristinePage's own code. On 2 December 2026, the copyright holder Stephen Karl Larroque `<LRQ3000>` (GitHub: [`lrq3000`](https://github.com/lrq3000)) confirmed they hold all rights to the PristinePage source code, including its contributions. Tesseract remains third-party software under Apache-2.0. All third-party components retain their respective copyrights, notices, and license terms.

## Release notice index

- [0.10.2 debug — diagnostic-patched OCR runtime](validation/providers/ocr-diagnostic-runtime-0.10.2.md) records the exact r28c link evidence, bundled `NOTICE.toolchain`, source patch and unresolved CameraX/Graphics Path provenance.
- [0.10.0 debug — digest-bound third-party notices](licenses/releases/0.10.0-debug/THIRD_PARTY_NOTICES.md), with the [runtime component inventory](licenses/releases/0.10.0-debug/runtime-components.tsv) and [notice bundle entry digests](licenses/releases/0.10.0-debug/notice-bundle-entries.sha256). The index preserves the Java and Kotlin runtime, Tesseract4Android, Tesseract, OCR language data, Leptonica, IJG JPEG, libpng, CameraX/libyuv, Android Bionic, and LLVM attributions for that APK. The complete notice materials must accompany any approved distribution.
- [Dependency and source notice register](licenses/README.md) records upstream terms and provenance outside the release-specific bundle.

This software is based in part on the work of the Independent JPEG Group.

## Open provenance and notice checks

The [0.10.0 debug linkage audit](validation/release/0.10.0-debug/native-linkage-and-ocr-containment.md#linkage-evidence-and-exact-notice-mapping) identifies static LLVM libc++, libc++abi, libunwind, and compiler-rt code in `libtesseract.so`, static libyuv in CameraX's `libimage_processing_util_jni.so`, and Android Bionic CRT code in all seven packaged native libraries. The corresponding texts are mapped in the release notice bundle. The exact publisher link inputs, selected archive members, immutable CameraX libyuv build revision, and comparison with the matching NDK distribution notices remain incomplete. The audit does not establish that a specific shipped component is incompatible with AGPL-3.0.

The [source and rights record](docs/specs/LICENSES_AND_SOURCES.md#license-matrix) flags MakeACopy's `Enhance` reference to an earlier Sheet port. If PristinePage copied or adapted code from that chain, verify the upstream rights, terms, required notices, and modification records before distribution. The references alone do not establish that code was copied or adapted.
