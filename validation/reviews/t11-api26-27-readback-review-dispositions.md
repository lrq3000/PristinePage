# API 26/27 readback review dispositions

Date: 2026-12-10. Reviewer: independent general-context subagent, read-only fresh context. Candidate commits: `adf2e571`, `748ccdd4`, `922c019a`; reviewed tip `567581c3`. Verdict: **PASS WITH LIMITATIONS** (0 Critical, 2 Important, several Minor). The reviewer's wording was PASS with the two Important items attached as conditions; both conditions are resolved below.

## Important findings

### I-1 Portable identity accepted a cross-codec observation

Finding: `PortableSourcePixels.policy()` compared only the suffix after the codec prefix, so a legacy-recorded source could satisfy a strict `ImageDecoder` observation on API 28+ when both suffixes were empty, while `SourceDecodePolicy.requireReproducible` and `SourceDecoder` refused exactly that combination. Latent because only an instrumented test calls `provePortableBinding`.

Disposition: fixed by returning the codec-qualified policy (`codec + suffix`) from `PortableSourcePixels.policy`. Added `portablePixelsRejectACrossCodecIdentityEvenWhenPixelsMatch`, which asserts a legacy-recorded source cannot satisfy a strict observation even with matching pixels, while same-codec build movement remains pixel-verified. `LegacySourceDecodePolicyTest` and `CommittedSourceDecodeTest` pass.

### I-2 Legacy non-portability wording and missing source control

Finding: the comment claimed an API 28 re-decode that does not exist, the receipt did not state that every source imported on API 26/27 is refused on API 28+, and no instrumented legacy source control existed for orientation, alpha or declared color.

Disposition: corrected the `SourceDecodePolicy` comment and the receipt/handoff limits. Ran `OrientationDecodeTest` on API 26 and API 27: `OK (8 tests)` on each, covering straight-alpha white composition, EXIF orientation 1..8 exactly once, invalid/truncated refusal, declared non-sRGB ColorSpace refusal, byte identity, permit accounting, low-bit grayscale/palette PNG, and the camera-JPEG trailer case. The two strict `ImageDecoder`-only controls are annotated `@SdkSuppress(minSdkVersion = 28)`: the compound camera-JPEG projection identity and the container-valid/corrupt-compressed-pixel refusal. The evidence logs are `api26-OrientationDecodeTest.log` and `api27-OrientationDecodeTest.log` in this receipt's directory.

## Residual Minor findings

- The unprojected legacy branch hashes the encoded file twice per import.
- Profiled/HDR refusal uses `UNSUPPORTED_FORMAT` while the reproducibility gate uses `UNSUPPORTED_VERSION` for the same `source_conversion_unavailable` key.
- `Bitmap.hasGainmap()` remains in the API 26-loaded verifier behind the API 34 guard; the strict codec objects hold the other API 28+ types.
- The API 26 floor is repeated in the format list and encoder gate rather than derived from one constant.
- `moveExclusive` with a null `fileKey` can link and verify before failing its identity requirement; Android ext4/f2fs and Windows NTFS return a non-null key, so this is latent.
- The 300 s PDF chip wait can turn a real regression into a slow failure.
- No fallback test covers a target appearing during the link-refusal rename; the exclusive lease and absence check are the current argument.

None is Critical or Important for this scoped slice; they remain hardening items.

## Remaining limits

- API 26/27 `BitmapFactory` cannot reject a container-valid PNG whose compressed stream is corrupt; the strict `ImageDecoder` control is API 28+ only. The legacy import still validates the container, CRCs, dimensions and declared color, and admits only unprofiled SDR input, but this compressed-stream adversarial case is not proven on 26/27.
- The system `ACTION_CREATE_DOCUMENT` Save-as picker did not appear on either AVD; no API 26/27 Save-as/share claim follows.
- No release, publication, signing, physical-device, thermal, OEM or performance acceptance.
