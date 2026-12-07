# GCDRNet illumination design: bounded GC-only provider proposal

Status: **design proposal, not an accepted provider**. This document determines whether the privately acquired GCDRNet GC graph can support a bounded, document-fidelity-preserving neural illumination/appearance correction, and if so defines the provider semantics and a bounded acceptance plan. It does not add a registry entry, activate a UI, persist a recipe, change the default APK, acquire a dependency, or authorize release. The accepted candidate profile and coordinator disposition remain in [gcdrnet-appearance-candidate.md](gcdrnet-appearance-candidate.md) and the [T08-GCDRNET-QUAL-01 ledger](../../docs/specs/OPERATIONAL_PLAN.md#t08-gcdrnet-qual-01---private-gcdrnet-appearance-candidate-qualification).

## Candidate integration status, 7 December 2026

The operator subsequently requested candidate integration in the debug app. The historical design-only statements above and in later sections remain true of that design checkpoint; they are not a claim that the candidate is accepted. The debug candidate now has the protected GC composition, the private ORT runtime, the opt-in editor panel, recipe save/reopen, batch presets, named-JPEG freeze/pin provenance and host/device witnesses. The release application still has no provider factory, no registry activation and no authority to distribute the model. Provider acceptance, representative real-page fidelity, physical-device performance, the measured 64 MiB reserve, desktop GC-only parity and rights clearance remain open gates.

## 1. Fidelity requirement and proposed coordinator threshold

The PRD's NFR-01 requires that a result not erase test strokes, neutralize protected colored content, fold geometry or lose margins merely to improve a cleanliness score; quality acceptance is case-based and measurable. The photometric contract adds: inspect clipping before and after each stage, stroke survival/width, new halos, chroma changes and margin content, not mere global brightness. These documents state no numeric pass bar. The following is therefore a **coordinator decision proposed on 6 December 2026, not an accepted threshold**:

| Gate | Proposed threshold | Rationale |
|---|---|---|
| New content clipping | 0% of faint/text/color pixels with any channel newly at 0 or 255 (source-clipped pixels excluded) | NFR-01 rejects erased strokes and neutralized content; clipping is the direct measurable failure. |
| Faint-stroke contrast | Retention ≥0.60 on every faint page; mean ≥0.75 | Preserves faint pencil/print; 40% loss is the maximum tolerated for a “fidelity-preserving” claim. |
| Text contrast | Retention ≥0.80 on every text page | Prevents legibility loss from global lift or local flattening. |
| OCR | Desktop Tesseract proxy: when source similarity ≥0.80, output must be within 0.05 of source; when source is below 0.80, output must not be worse; if the engine is absent the proxy gate is **not evaluated**, not passed | The bundled Android engine is Tesseract4Android; desktop Tesseract is a legibility proxy, not parity. |
| Colored content | Mean ΔE76 ≤3.0 and maximum ≤8.0 over the authored color mask; no new color clipping | Preserves stamps, pastels, highlights and colored ink rather than neutralizing them. |
| Highlight lift | Mean ≤12 levels and p95 ≤18 on already-bright paper (Y8 ≥220) | Limits the global whitening seen in full GC+DR. |
| Shadow lift | Shadowed-paper mean ≥20 levels at the default strength 0.50; ≥15 at 0.25; 0.75 is not offered | The correction must be useful, not a no-op. The metric excludes protected ink/color pixels, which are not the correction target. |
| Text-edge halo | One protected glyph-edge pixel is permitted; beyond 1 px, mean lift excess ≤2 levels and halo width ≤1 px; no visible box | A blurred protection mask created a visible dark box around text in the first draft; the edge and the space beyond it are measured separately. |
| Radial ring | ≤2 levels of non-monotonic radial profile on the radial shadow page, and no visible ring | The earlier boundary-only halo score missed a real ring; the full radial profile is now reported. |
| Paper clipping | ≤2% of already-bright paper pixels (Y8 ≥220) with a channel newly at 0 or 255, source-clipped pixels excluded; only 255 occurs in this study | Full whitening is an aesthetic choice, not fidelity. |
| Visual review | No visible stroke loss, color neutralization, new hard edges, text-adjacent box, ring or texture collapse | NFR-01 is case-based; metrics do not replace visual review. |

The thresholds are measurable and deliberately conservative. Real-page acceptance must use the same gates plus representative permission-cleared pages; synthetic pages diagnose failures and do not replace that set.

## 2. Authored-page method

`run_gcdrnet_design_study.py` generated eight deterministic pages with PIL/Pillow's bundled default font:

1. white paper with faint pencil and faint print;
2. dark ink on cream;
3. saturated color patches and colored text on flat paper;
4. shadowed color: a pastel patch, a muted red stamp and a saturated red stamp under a vertical shadow;
5. a vertical shadow gradient with dark and faint text;
6. low-contrast text and faint lines;
7. a large soft radial shadow with text, a faint mark and a red stamp;
8. a 960×720 page with text, a faint line, a muted stamp and a saturated stamp under a vertical shadow, which exercises the 512-pixel working raster.

The pages contain known faint, text, color, shadow and bright-paper masks. No user data is used. The GC graph ran on the existing desktop ONNX Runtime 1.26.0 CPU oracle; this is the already accepted candidate-qualification substitute, not provider acceptance.

The GC-only product field follows the specified `gcdr_gc_mobile_v1` composition: `workingLongEdge=512`, `minDivisor=1/255`, `maxGain=3`, half-pixel bilinear field resize, `fieldSmoothing=NONE`, top/left replicate padding, `candidate=roundByte(input*gain)`, and one strength/protection blend. For pages whose long edge is at most 512 the working and full rasters are identical; for the 960×720 page the working raster is 512×384, the field is lifted to 960×720 and the candidate is composed at full size. The Python half-pixel resize is a numerical proxy; the exact Kotlin adapter bytes remain an acceptance gate.

Automatic protection is computed on the full-resolution source before the blend:

- highlight protection `p_h = clamp((Y8−195)/45, 0, 1)`;
- per-pixel edge protection from the central-difference gradient, `p_e = clamp((|∇Y8|−4)/20, 0, 1)`;
- ink protection from a 15×15 edge-replicated maximum-filter paper estimate, `p_i = clamp((paper−Y8−35)/25, 0, 1)`;
- true-black protection `p_k = clamp((20−Y8)/20, 0, 1)`;
- chroma protection `p_c = clamp(((max(R,G,B)−min(R,G,B))−8)/8, 0, 1)`;
- `p = max(p_h,p_e,p_i,p_k,p_c)`, with **no blur**; the user protection mask, when present, composes as `p_eff = max(p_user,p)`; `a=strength*(1−p_eff)`; one binary64 blend.

The first draft used a 5×5 local-range term and a 20/60 chroma ramp. The independent review found a visible text-adjacent dark box at 0.50/0.75 and a boundary-only halo metric that could not see it. The revised profile removes the range term, does not blur the protection field, protects the ink relative to local paper instead of by an absolute near-black threshold, and uses the 8/8 chroma ramp so shadowed pastels are not left unprotected. The 0.75 mode remains studied but is outside the offered envelope because the large-soft radial profile reverses by 3.8 levels and the vertical gradient by 6.1 levels at that strength.

The comparison modes are no correction, an independent arithmetic port of the shipped `paper_gain_v1` at strength 1.0 and 0.5, full GC+DR and low-opacity GC+DR mixes on the seven pages whose raster is at most 512, GC-only at 0.25/0.50/0.75 without protection, and GC-only at 0.25/0.50/0.75 with automatic protection. The large page reports GC-only field modes; the Python proxy's `compose` call still evaluates the publisher GC+DR pair and discards the DR output, so no DR mode is reported there.

The exact report is `desktop-design-study.json` (SHA-256 `606a7ac26f4dd09d144a1df38a032517d726149460d1ddfcb6dc6755ba41676a`). `design-pages-manifest.json` (SHA-256 `821f9df6ffded7b639004c9dbd9a036424b4dd23cf88b560fb2ef9afb481ae02`) records all 55 retained page images and their individual hashes. The frozen profile is [gcdrnet_gc_protected_profile_v1.json](gcdrnet_gc_protected_profile_v1.json); its canonical JSON SHA-256 is `123ec9c3cd4cd725ec459d6d4455fd57135f50f5371d2f07123035dbf77ca9a5`. The canonical form is sorted-key UTF-8 JSON with separators `,` and `:` and no trailing newline. The adapter computes the protection terms and gain in float32 and performs the single strength/protection blend in binary64; the study uses float64 as a numerical proxy and acceptance must match the adapter within 1 LSB.

## 3. Results

### Protected GC-only modes

Worst values across the eight pages, with the default-mode shadow range:

| Strength | Faint min / mean | Text min | Color mean max / max | Highlight max | Shadowed-paper lift | Halo width / excess max | Radial dip (large-soft) | Clipping | Verdict |
|---:|---:|---:|---:|---:|---:|---:|---:|---|---|
| 0.25 | 0.895 / 1.015 | 0.942 | 0.20 / 1.94 | 1.18 | 19.07–26.59 | 1 / 0.49 | 0.0 | 0 | passes proposed gates; light mode |
| 0.50 | 0.774 / 1.022 | 0.883 | 0.41 / 3.91 | 2.43 | 38.08–53.25 | 1 / 0.81 | 0.0 | 0 | passes proposed gates; recommended default |
| 0.75 | 0.669 / 1.046 | 0.825 | 0.60 / 5.71 | 3.63 | 56.68–79.32 | 1 / 1.08 | 3.8 | 0 | numeric clipping/color gates pass, but the radial ring fails; not offered |

The 0.25 mode's 19.07 minimum is the shadowed-color page and is above the light-mode bar of 15; the default 0.50 is 38.08 or higher. The highlight p95 maximum is 6 levels at 0.50 (3 at 0.25, 10 at 0.75), inside the 18-level gate. The 0.75 mode is excluded because the radial ring on `large-soft-shadow` is 3.8 levels and the `shadow-gradient` profile reverses by 6.1 levels, even though its clipping and color metrics pass.

Recommended mode, strength 0.50 with automatic protection, per page:

| Page | Content / white / black clip | Faint retention | Text retention | Shadowed-paper lift | Highlight lift | Color ΔE mean / max | Edge / excess / width | Radial | OCR (source→output) |
|---|---|---:|---:|---:|---:|---:|---|---:|---|
| white-faint-pencil | 0 / 0 / 0 | 0.790 | 0.967 | — | 0.00 | — | 0 / 0 / 0 | — | 1.000→1.000 |
| cream-dark-ink | 0 / 0 / 0 | — | 1.000 | — | 0.00 | 0.00 / 0.00 | 0 / 0 / 0 | — | 0.684→0.684 |
| colored-content | 0 / 0 / 0 | — | 1.000 | — | 0.00 | 0.00 / 0.00 | 0 / 0 / 0 | — | 0.690→0.690 |
| shadowed-color | 0 / 0 / 0 | 1.003 | 1.023 | 38.08 | 2.43 | 0.41 / 3.91 | 18.43 / 0.67 / 1 | 2.2† | 1.000→1.000 |
| shadow-gradient | 0 / 0 / 0 | 1.304 | 1.066 | 53.25 | 2.38 | — | 25.30 / 0.81 / 1 | 0.4† | 0.000→1.000 |
| low-contrast-text | 0 / 0 / 0 | 0.774 | 0.883 | — | 0.00 | — | 0 / 0 / 0 | — | 0.667→0.667 |
| large-soft-shadow | 0 / 0 / 0 | 0.956 | 1.011 | 52.38 | 0.73 | 0.00 / 0.00 | 4.21 / 0.71 / 1 | 0.0 | 0.710→1.000 |
| large-page-shadow | 0 / 0 / 0 | 1.306 | 1.020 | 41.66 | 2.32 | 0.00 / 0.00 | 24.73 / 0.51 / 1 | 0.0 | 1.000→1.000 |

† The page has a vertical shadow, not a radial one; the radial number is a profile proxy, not the radial-ring gate. The hard radial gate applies to `large-soft-shadow`. The flat cream page is a preservation case, not an illumination case: its paper chroma is 33, so the 8/8 chroma ramp protects it fully and the protected output is unchanged; its zero highlight and color figures are expected.

The text-edge column is the mean lift at the first protected ring; it is expected to be below the far-paper lift because that ring is the glyph edge. The halo gate is the **excess beyond one pixel** and the width: at 0.50 the worst excess is 0.81 levels and the width is one pixel. The old profile's 5-pixel ring was 47.71 levels versus 71.12 far on `shadow-gradient`; the revised profile's first ring is 25.30 versus 71.24 far, with a 0.81-level excess beyond it. The visible box is gone; a one-pixel dark edge is the glyph boundary, not a halo.

Visual inspection of the retained 0.50 pages: the `shadow-gradient` text is clean with no dark box; `large-soft-shadow` retains a monotonic residual center (the deep shadow is reduced, not removed); `shadowed-color` preserves the pastel, muted and saturated stamps, although the pastel shows faint horizontal row banding (reviewer measurement 5.45 levels at 5×, faint at 1:1) that the color gate does not cover; the 960×720 page preserves text, faint line and stamps through the 512×384 working resize. The 0.75 `large-soft-shadow` page has a measurable 3.8-level ring; it is not offered.

### Rejected full-output and unprotected modes

| Mode | Observed failure |
|---|---|
| Full GC+DR | White clipping 79.1–95.3%; new content clipping 0.15–10.1%; faint retention 0.050–0.387 on the white-faint, low-contrast, shadowed-color and large-soft pages; color ΔE 17.5–23.3 mean and up to 75.3 max. Not viable. |
| GC+DR mix 0.5 | Faint retention 0.530–0.684 on the white-faint, low-contrast, shadowed-color and large-soft pages; color ΔE 9.07–11.52 mean. Not viable as a fidelity-preserving mode. |
| GC+DR mix 0.25 | Faint retention 0.758–0.849; color ΔE 5.18–5.74 mean on cream/colored/shadowed-color/large pages; it remains above the proposed color gate and does not establish fidelity. |
| GC-only at 0.75 without protection | Faint retention 0.601–0.674 and text retention 0.815–0.863 on the low-contrast/white pages; it also lacks highlight/chroma protection. Protection is mandatory. |
| Protected GC-only 0.75 | Radial reversal 3.8 levels on the radial page and 6.1 on the vertical gradient; not offered until a ring-free profile exists. |
| Classical `paper_gain_v1` 1.0 | White paper clipping 3.02–8.53% on cream/colored/large pages; color ΔE 2.90 (colored mean), 6.76 (cream), 7.93 (large) with a 9.25 maximum on colored; highlight lift up to 17.67. It is an aesthetic white-paper path, not a fidelity-preserving correction. The earlier “6.76–7.93” range was incomplete. |
| Classical `paper_gain_v1` 0.5 | Color ΔE 1.57/3.44/4.07 on colored/cream/large; shadow lift 36.2–44.7. It is a cheaper comparator and remains a valid user choice; it does not meet the proposed color gate on all pages. |

The OCR source baselines were not always readable: the shadow-gradient source scored 0.0 and the low-contrast source 0.667. The protected modes did not regress either; they raised the shadow-gradient OCR to 1.0 and kept the low-contrast result at 0.667. The 960×720 page scored 1.0 at source and output. The installed desktop engine is Tesseract 5.3.3 (Pillow 12.1.1, NumPy 2.4.2, desktop ONNX Runtime 1.26.0); the environment, path and versions are recorded in the private report. The private summary records `ocr_evaluated` and `ocr_status`, so an absent engine reads as `unavailable`, not as a pass. The bundled Android engine is Tesseract4Android 4.9.0 and is not substituted here.

## 4. Go/no-go

**GO for a bounded provider design, conditional on representative real-page and Android evidence.** The protected GC-only field at 0.25–0.50 passes the proposed authored-page gates, with 0.50 recommended as the default. It is a moderate illumination/appearance correction at 0.50, not a hard-shadow remover and not a full GC+DR restoration. The 0.25 mode is a light correction.

**NO-GO for full GC+DR, for unprotected high-strength GC-only, and for the 0.75 protected mode in the offered envelope.** Full GC+DR clips most of the paper, erases faint content and shifts color; unprotected high strength loses text/faint margin; 0.75 produces a measurable radial ring.

Safe envelope: GC-only field, automatic per-pixel highlight/edge/ink/black/chroma protection, strength 0.25–0.50 (default 0.50), opt-in and default off, no DR, no external detail/denoise stacking, no hard-shadow promise. The 0.75 strength is studied but not selectable. If representative real pages fail any hard gate, the path becomes no-go; the existing classical methods remain the fallback.

## 5. Provider-ready design

| Field | Proposed value |
|---|---|
| Provider ID | `gcdr_gc` |
| Role | `APPEARANCE_FIELD` |
| Variant/profile | `gcdr_gc_mobile_protected_v1`, contract version 1, based on the specified `gcdr_gc_mobile_v1` field composition |
| Profile hash | `123ec9c3cd4cd725ec459d6d4455fd57135f50f5371d2f07123035dbf77ca9a5` over the canonical [profile JSON](gcdrnet_gc_protected_profile_v1.json) |
| Asset | GC graph only, 5,958,076 bytes, SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3` |
| Runtime | ONNX Runtime Android 1.32.0, CPU only, FP32, one intra-op and one inter-op thread, telemetry disabled |
| Input | Post-geometry RGB8 appearance raster; explicit BGR swap for the graph; top/left replicate padding to a multiple of 32; working long edge 512 with half-pixel bilinear and shared roundByte; no fixed 512 claim at full size |
| Field | GC sigmoid shading S, cropped back from padding, half-pixel lifted to the input size; the provider returns the field, not a finished image |
| Composition | Adapter computes `gain=clamp(1/max(S,1/255),1,3)`, `candidate=roundByte(input*gain)`, then one strength/protection blend |
| Protection | Automatic `max(highlight, edge, ink, black, chroma)` as defined above; no blur; user mask composes as `max`; one binary64 blend |
| Protection capability | `POST_APPEARANCE_BLEND`; the automatic mask is provider-owned, not the user `protectionMaskId` |
| Strength | 0.25 / 0.50 offered; default 0.50; 0.75 studied but not offered; opt-in and default off |
| Output | Field S only; the adapter owns the absolute candidate and the single blend; no DR, no residual addition, no second warp |
| Integrated stages | GC field only; no detail, denoise, binary or DR stacking |
| Sizing | Any admitted W,H ≥2; `s=min(1,512/max(W,H))`, `Ww=max(1,floor(W*s))`, `Hw=max(1,floor(H*s))`; padded multiple 32; full-size field lift; no silent downscale on resource failure |
| Admission | `workspaceBytes ≈ 25*W*H + 64 MiB` planning bound for the non-streaming path and `admissionPolicyId=gcdr_gc_protected_25bpp_64m_v1`; 25 B/px covers the main source, three-channel float32 field, candidate, output and protection buffers; scratch and graph allocations sit in the separate 64 MiB reserve; 20 B/px applies only if the field/gain is streamed; the 64 MiB reserve is **not measured** and must be replaced by `workspaceBoundOrMeasurement` before acceptance; reject with `RESOURCE_LIMIT` above the heap/budget |
| Default behavior | Off; no provider card selected; no model load on ordinary startup |
| Offline | No network; asset loaded only from the private hash-verified store |

The profile identity includes the auto-protection constants and all field parameters, so changing a threshold, the gain cap or the working raster creates a new variant and profile hash. The provider descriptor must declare supported dimensions, mask composition, thread requirements, memory estimate, precision, integrated stages and disabled reason codes. No descriptor is registered by this document. The 25 B/px term is a planning formula for a non-streaming three-channel float32 field, not a measured peak; 20 B/px would require a streamed field/gain implementation. The 25 B/px figure excludes a full-size float32 gain (12 B/px): the adapter must compute gain per pixel or stream it, otherwise the planning bound is 37 B/px. The Python proxy materializes gain and is therefore not the admission oracle. The device acceptance step must record the actual high-water mark.

The rejected GC+DR bridge identity `gcdr_gcdr_sdcb_v1` is deliberately not reused: it is the publisher-composition GC+DR path, not this GC-only field. The new provider is `gcdr_gc` with variant `gcdr_gc_mobile_protected_v1`.

### Recipe and persistence impact

`ProviderAppearanceV1` already carries `providerId`, `contractVersion`, `assetSha256`, `variantId`, `profileSha256` and `strength` at [Recipes.kt:108](../../core/src/main/kotlin/app/pristinepage/core/recipe/Recipes.kt); the line is the persisted schema, not a new field. The proposed provider uses those fields with `strength` 0.25–0.50 and the profile hash above. Existing saved recipes are unaffected because the variant is new and opt-in; no database migration is required for the new variant. A saved result must retain the exact profile/asset hash; changing the profile or asset invalidates the cache/result identity, never silently rewrites an existing revision.

The current provider-appearance path is deliberately refused until the asset-pinning and freeze gates exist: `AppearanceEngine.kt:153` returns `PROVIDER_UNAVAILABLE` for a provider appearance under `FAIL`, `RoomDocumentRepository.kt:657` rejects provider appearance persistence with `provider_asset_pinning_not_ready`, and `RoomExportSnapshots.kt:300` rejects provider appearance freeze with `export_provider_freeze_unavailable`. Those gates remain in force. The automatic protection is not the user `protectionMaskId`; the coordinator still refuses durable user masks at `DefaultRenderCoordinator.kt:223`, and the provider-owned mask must not be confused with that unimplemented user path.

### UI activation plan (not implemented)

Add an opt-in **Neural illumination** card in Correction, after the classical Looks, with a one-line description: “Bounded local illumination correction; preserves fine marks and color; not a hard-shadow remover.” The card is default off. When the model is installed, offer Light/Medium (0.25/0.50), with Medium as the default; Strong (0.75) is not offered. Show model availability, required storage and a disabled reason when absent. Use the ordinary Original/Result comparison and live preview path; do not substitute a classical output under the neural label. Model import remains the Files picker into the private no-backup store; no network. Batch application follows the U-04 recipe semantics and must not copy unrelated geometry.

## 6. Bounded acceptance plan

1. **Authored regression:** the eight pages here plus the earlier five; all modes at 0.25/0.50/0.75 protected and unprotected; thresholds in section 1; OCR proxy; classical comparator. Retain the report and page hashes. The 0.75 mode is studied for diagnosis but is not offered.
2. **Representative permission-cleared real pages:** faint pencil and faint print, dark ink on cream, colored stamps/highlights, pastels, low-contrast text, hard and soft shadows, embedded photos and dark fills. Run No enhancement, classical `paper_gain_v1`/`natural_l_v1` where available, and the protected neural field at 0.25/0.50 on the same raster. Apply the same hard gates and visual review; a single unexplained stroke loss, color neutralization, text-adjacent box or ring is a failure.
3. **Android parity and resources:** exact ORT 1.32.0 AAR; **desktop ONNX Runtime 1.32 with the exact package and hash, or a documented renewal of the coordinator's 1.26.0 waiver**; **the publisher C# golden or an explicit documented waiver**; source-to-export graph parity; CPU-only; cold/warm timing; measured peak memory; model store verification; cancellation; provider-unavailable and resource-limit refusal; no network. The earlier GC+DR device result does not substitute for GC-only device memory/latency.
4. **GC-only field fixtures:** GC-01, GC-02, GC-03 and GC-05 from the provider contract, including the 1000×500 → 512×256 working-raster case; a page above 512 long edge; exact-byte field/gain/candidate outputs; one-blend proof; field-versus-gain interpolation; float32 adapter versus the float64 study proxy within 1 LSB; protection threshold, border, max-filter and chroma fixtures.
5. **Provider and persistence:** descriptor/profile hash, asset identity, recipe save/reopen, no silent substitution, cache invalidation on profile/asset change; the existing `PROVIDER_UNAVAILABLE` gates; batch U-04 and export/provenance review.
6. **Independent reviews:** provider contract and numerical boundary; persistence/export boundary; UI/fidelity boundary. No provider activation or release approval follows from this design alone.

Stop conditions: any representative-page hard gate failure; a text-adjacent box wider than one pixel or a halo excess above 2 levels; a radial ring above 2 levels or any visible ring; a device memory/latency refusal that cannot be bounded honestly; unresolved rights/notices; missing ORT 1.32 or publisher-golden evidence without a documented waiver; or a profile/asset hash mismatch. In those cases the path is no-go and the existing classical methods remain.

## 7. Residual gaps

U-01 remains open: this is one appearance candidate, not an accepted working neural method, and it does not close the requirement for multiple genuinely working neural geometry and appearance methods. The eight authored pages are synthetic and may favour the protection rule; no representative real page, hard-shadow page, physical device, thermal run or GC-only Android memory measurement exists. The 0.75 mode is excluded, so the offered envelope is 0.25–0.50. The desktop oracle is ONNX Runtime 1.26.0; a desktop 1.32 exact-package run and the publisher C# golden remain open. The OCR result is a desktop Tesseract proxy, not the bundled Android engine. The 960×720 mobile path uses a Python half-pixel proxy, not the exact Kotlin adapter, and its compose call evaluates the DR pair only to discard it. The 25 B/px admission bound is a planning formula, and the 64 MiB reserve is unmeasured. Flat-patch row banding on the shadowed pastel is a known minor artifact not covered by the color gate; the flat cream page is a preservation case. The upstream weight-authority residual and the ONNX Runtime native notice correspondence remain open. The profile is a design proposal; no registry entry, UI activation, persistence change, model redistribution, APK publication or provider acceptance is authorized.
