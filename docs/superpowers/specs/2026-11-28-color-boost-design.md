# Color Boost Look

T-07 follow-up from public `main` `909219b`: add an opt-in **Color Boost** card for making colored marks stand out in the page editor. Depend on the existing recipe codec, ordered appearance renderer, memory budget, and Looks carousel. Preserve the original, geometry, existing Looks and their defaults. This is a local feature candidate, not a release or a claim of proprietary filter compatibility.

## Approaches

Use a standalone card so its effect can be compared with Paper white and Document color on the same original. Stacking it after a paper correction would change two things at once; replacing Document color would remove its separate paper-tint correction. Neither alternative is part of this change.

## Behavior

- Add `color_boost_v1` with strength default `1.0`, the same bounds and single blend as the other classical recipes. For encoded RGB8, compute `gray = (38R + 75G + 15B) / 128` by integer truncation, and the full-strength candidate for each channel `c` as `clamp(max(0, 3c − gray) / 2, 0, 255)` by integer truncation. This is a standalone implementation of the scalar behavior: neutral pixels remain byte-exact; some saturated inputs clip and colored paper may become more vivid.
- Use the existing description-only card pattern and real selected-page preview. Appending the card preserves existing card navigation order. Selecting it replaces the current appearance and clears binary conversion; it does not add whitening, denoise or sharpening. Compatible finishing already selected by the user is retained. A saved recipe can be reopened and reselected without resetting its strength.
- Reuse the renderer for preview and subsequent renders, preserving stage provenance, mask blending, cancellation and budget checks. Keep batch selection UI unchanged; a saved Color Boost recipe retains its kind and remains editable through the existing shared strength control. No new dependency, asset, schema migration, or alternate render path.

## Verification

First add failing tests for the new card, recipe round trip and renderer: neutral grays, unequal RGB with channel-order-sensitive expected values, clipping, off/partial/full protection, and cancellation or budget release. Then add the recipe, processor, dispatch, card and labels in one vertical slice. Run the focused strict-offline checks, the affected JVM suites, and obtain independent pipeline review. A device or representative-page comparison is separate evidence; neither is implied by host checks.
