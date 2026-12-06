# GCDRNet illumination design: bounded GC-only provider proposal

Status: **design proposal, not an accepted provider**. This document determines whether the privately acquired GCDRNet GC graph can support a bounded, document-fidelity-preserving neural illumination/appearance correction, and if so defines the provider semantics and a bounded acceptance plan. It does not add a registry entry, activate a UI, persist a recipe, change the default APK, acquire a dependency, or authorize release. The accepted candidate profile and coordinator disposition remain in [gcdrnet-appearance-candidate.md](gcdrnet-appearance-candidate.md) and the [T08-GCDRNET-QUAL-01 ledger](../../docs/specs/OPERATIONAL_PLAN.md#t08-gcdrnet-qual-01---private-gcdrnet-appearance-candidate-qualification).

## 1. Fidelity requirement and proposed coordinator threshold

The PRD's NFR-01 requires that a result not erase test strokes, neutralize protected colored content, fold geometry or lose margins merely to improve a cleanliness score; quality acceptance is case-based and measurable. The photometric contract adds: inspect clipping before and after each stage, stroke survival/width, new halos, chroma changes and margin content, not mere global brightness. These documents state no numeric pass bar. The following is therefore a **coordinator decision proposed on 6 December 2026, not an accepted threshold**:

| Gate | Proposed threshold | Rationale |
|---|---|---|
| New content clipping | 0% of faint/text/color pixels with any channel newly at 0 or 255 (source-clipped pixels excluded) | NFR-01 rejects erased strokes and neutralized content; clipping is the direct measurable failure. |
| Faint-stroke contrast | Retention ≥0.60 on every faint page; mean ≥0.75 | Preserves faint pencil/print; 40% loss is the maximum tolerated for a “fidelity-preserving” claim. |
| Text contrast | Retention ≥0.80 on every text page | Prevents legibility loss from global lift or local flattening. |
| OCR | When source Tesseract similarity ≥0.80, output must be within 0.05 of source; when source is below 0.80, output must not be worse | Desktop Tesseract is a legibility proxy, not the bundled Android engine; it must not regress. |
| Colored content | Mean ΔE76 ≤3.0 and maximum ≤8.0 over the authored color mask; no new color clipping | Preserves stamps, highlights and colored ink rather than neutralizing them. |
| Highlight lift | Mean ≤12 levels and p95 ≤18 on already-bright paper (Y8 ≥220) | Limits the global whitening seen in full GC+DR. |
| Shadow lift | Mean ≥20 levels on pages with a broad soft shadow | The correction must be useful, not a no-op. |
| Halo/artifact | Halo score ≤10 levels and no visible new halo/ringing | Hard shadow boundaries are a known coarse-field risk. |
| Paper clipping | ≤2% of already-bright paper channels newly at 255 | Full whitening is an aesthetic choice, not fidelity. |
| Visual review | No visible stroke loss, color neutralization, new hard edges or texture collapse | NFR-01 is case-based; metrics do not replace visual review. |

The thresholds are measurable and deliberately conservative. Real-page acceptance must use the same gates plus representative permission-cleared pages; synthetic pages diagnose failures and do not replace that set.

## 2. Authored-page method

`run_gcdrnet_design_study.py` generated six deterministic pages with PIL/Pillow's bundled default font: white paper with faint pencil and faint print; dark ink on cream; saturated color patches and colored text; a vertical shadow gradient; low-contrast text and faint lines; and a large soft radial shadow. The pages contain known faint, text, color, shadow and bright-paper masks. No user data is used.

The GC graph ran on the existing desktop ONNX Runtime 1.26.0 CPU oracle at the native padded size; the page long edges are at most 360, so the specified `workingLongEdge=512` is non-binding. The GC-only product field uses `minDivisor=1/255`, `maxGain=3`, identity field lifting, `candidate=roundByte(input*gain)`, and the shared binary64 strength/protection blend. Automatic protection is:

- highlight protection `p_h = clamp((Y8−195)/45, 0, 1)`;
- local-detail protection from the 5×5 Y8 range, `p_d = clamp((range−12)/28, 0, 1)`;
- chroma protection `p_c = clamp(((max(R,G,B)−min(R,G,B))−20)/60, 0, 1)`;
- `p = max(p_h,p_d,p_c)`; the user protection mask, when present, composes as `p_eff = max(p_user,p)`; `a=strength*(1−p_eff)`; one blend.

The comparison modes are no correction, an independent arithmetic port of the shipped `paper_gain_v1` at strength 1.0 and 0.5, full GC+DR, low-opacity GC+DR mixes at 0.25/0.5, GC-only at 0.25/0.5/0.75 without protection, and GC-only at 0.25/0.5/0.75 with automatic protection. The exact report is `desktop-design-study.json` (SHA-256 `bb13538243086dd029ec2b8f86e90ba7dce853995852db96f29208447cf15583`); the 36 page images and their manifest have SHA-256 `d5b4848fa7da028d495d7fd3cee55d8cb7d2c826def069ec425929ff89aa6559`.

## 3. Results

### Protected GC-only modes

The table reports the worst value across the six pages for the hard gates and the shadow-lift range. All three protected modes had zero newly clipped content, zero white/black clipping, zero color ΔE (because saturated content is protected), and no OCR regression.

| Strength | Faint retention min | Text retention min | Highlight lift max | Shadow lift | Halo max | Verdict |
|---:|---:|---:|---:|---:|---:|---|
| 0.25 | 0.897 | 0.988 | 1.88 | 24.35–25.73 | 2.03 | passes proposed gates |
| 0.50 | 0.774 | 0.970 | 3.34 | 48.77–51.38 | 2.17 | passes proposed gates; recommended default |
| 0.75 | 0.669 | 0.955 | 4.69 | 72.64–76.64 | 2.57 | passes proposed gates; lowest faint/text margin |

Recommended mode, strength 0.50 with automatic protection, per page:

| Page | Content/white clip | Faint retention | Text retention | Shadow lift | Highlight lift | Color ΔE | Halo | OCR (source→output) |
|---|---|---:|---:|---:|---:|---:|---:|---|
| white-faint-pencil | 0 / 0 | 0.797 | 1.000 | — | 0.00 | 0.00 | 0.00 | 1.000→1.000 |
| cream-dark-ink | 0 / 0 | — | 1.000 | — | 3.34 | 0.00 | 0.00 | 0.684→0.684 |
| colored-content | 0 / 0 | — | 1.000 | — | 0.00 | 0.00 | 0.00 | 0.690→0.690 |
| shadow-gradient | 0 / 0 | 1.052 | 1.002 | 48.77 | 2.38 | 0.00 | 0.00 | 0.000→1.000 |
| low-contrast-text | 0 / 0 | 0.774 | 0.970 | — | 0.00 | 0.00 | 0.00 | 0.667→0.667 |
| large-soft-shadow | 0 / 0 | 1.002 | 1.001 | 51.38 | 0.70 | 0.00 | 2.17 | 0.710→1.000 |

The 0.50 and 0.75 outputs visibly reduced the large soft shadow while preserving the text, “faint 2026” mark and red stamp; the shadow-gradient output preserved its dark and faint text and did not create a visible halo. The low-contrast page preserved the text and faint lines. The colored page preserved the patches because the chroma protection is active.

### Rejected full-output and unprotected modes

| Mode | Observed failure |
|---|---|
| Full GC+DR | White clipping 83.6–95.3%; new content clipping 0.15–10.1%; faint retention 0.050–0.387 on the white-faint, low-contrast and large-soft pages; color ΔE 17.5–23.3. Not viable. |
| GC-only at 0.75 without protection | Faint retention 0.601–0.674 and text retention 0.815–0.863 on the low-contrast/white pages; it also lacks highlight/chroma protection. Protection is mandatory for the proposed envelope. |
| GC+DR mix 0.5 | Faint retention 0.530–0.684 on the white-faint, low-contrast and large-soft pages; color ΔE 9.07–11.52; content clipping is zero but faint content is not preserved. |
| Classical `paper_gain_v1` 1.0 | White paper clipping 3.0–8.5% on cream/colored/large pages; color ΔE 6.76–7.93; highlight lift 14.0–17.7. It is an aesthetic white-paper path, not a fidelity-preserving correction. |
| Classical `paper_gain_v1` 0.5 | Color ΔE 3.44–4.07 on cream/large pages; shadow lift 36.2–44.7. It is a cheaper comparator and remains a valid user choice; it does not meet the proposed color gate on all pages. |

The OCR source baselines were not always readable: the shadow-gradient source scored 0.0 and the low-contrast source 0.667. The protected modes did not regress either; they raised the shadow-gradient OCR to 1.0 and kept the low-contrast result at 0.667. Tesseract is the installed desktop engine, not the bundled Android Tesseract4Android; this is a documented legibility proxy.

## 4. Go/no-go

**GO for a bounded provider design, conditional on representative real-page and Android evidence.** The protected GC-only field at 0.25–0.75 passes the proposed authored-page gates, with 0.50 recommended as the default. It is a mild-to-moderate illumination/appearance correction, not a hard-shadow remover and not a full GC+DR restoration.

**NO-GO for full GC+DR and for unprotected high-strength GC-only.** Full GC+DR clips most of the paper, erases faint content and shifts color; unprotected high strength loses text/faint margin. Neither may be presented as a document-fidelity option.

Safe envelope: GC-only field, automatic highlight/local-detail/chroma protection, strength 0.25–0.75 (default 0.50), opt-in and default off, no DR, no external detail/denoise stacking, no hard-shadow promise. If representative real pages fail any hard gate, the path becomes no-go; the existing classical methods remain the fallback.

## 5. Provider-ready design

| Field | Proposed value |
|---|---|
| Provider ID | `gcdr_gc_sdcb` |
| Role | `APPEARANCE_FIELD` |
| Variant/profile | `gcdr_gc_mobile_protected_v1`, contract version 1 |
| Asset | GC graph only, 5,958,076 bytes, SHA-256 `403e576a9bdee9bb2c19de9933cd6476046264b87b5f700fac4805d7b2767dc3` |
| Runtime | ONNX Runtime Android 1.32.0, CPU only, FP32, one intra-op and one inter-op thread, telemetry disabled |
| Input | Post-geometry RGB8 appearance raster; explicit BGR swap; top/left replicate padding to a multiple of 32; working long edge 512 with half-pixel bilinear and shared roundByte; no fixed 512 claim at full size |
| Field | GC sigmoid shading; crop padding; half-pixel lift to the input size; `gain=clamp(1/max(S,1/255),1,3)`; `candidate=roundByte(input*gain)` |
| Protection | Automatic `max(highlight, local-detail, chroma)` as defined above; user mask composes as `max`; one binary64 strength/protection blend |
| Strength | 0.25 / 0.50 / 0.75; default 0.50; opt-in and default off |
| Output | Absolute corrected RGB candidate; no DR, no residual addition, no second warp |
| Integrated stages | GC field only; no detail, denoise, binary or DR stacking |
| Sizing | Any admitted W,H ≥2; padded multiple32; working long edge ≤512; full-size field lift; no silent downscale on resource failure |
| Protection mask | Supported through the composition above; page masks remain separate |
| Default behavior | Off; no provider card selected; no model load on ordinary startup |
| Offline | No network; asset loaded only from the private hash-verified store |

The profile identity includes the auto-protection constants and all field parameters, so changing a threshold or the gain cap creates a new variant and profile hash. The provider descriptor must declare supported dimensions, mask composition, thread requirements, memory estimate, precision, integrated stages and disabled reason codes. No descriptor is registered by this document.

### Recipe and persistence impact

`ProviderAppearanceV1` already carries `providerId`, `contractVersion`, `assetSha256`, `variantId`, `profileSha256` and `strength`. The proposed provider uses those fields with `strength` 0.25–0.75 and `profileSha256` covering the auto-protection constants. Existing saved recipes are unaffected because the variant is new and opt-in. No database migration is expected if the current provider-appearance recipe encoding is already deployed; if the recipe does not yet persist a provider strength, an additive recipe-version change is required and must be reviewed at the persistence boundary. A saved result must retain the exact profile/asset hash; changing the profile or asset invalidates the cache/result identity, never silently rewrites an existing revision.

### UI activation plan (not implemented)

Add an opt-in **Neural illumination** card in Correction, after the classical Looks, with a one-line description: “Mild local illumination correction; preserves fine marks and color; not a hard-shadow remover.” The card is default off. When the model is installed, offer Light/Medium/Strong (0.25/0.50/0.75), with Medium as the default; show model availability, required storage and a disabled reason when absent. Use the ordinary Original/Result comparison and live preview path; do not substitute a classical output under the neural label. Model import remains the Files picker into the private no-backup store; no network. Batch application follows the U-04 recipe semantics and must not copy unrelated geometry.

## 6. Bounded acceptance plan

1. **Authored regression:** the six pages here plus the earlier five; all modes at 0.25/0.50/0.75 protected; thresholds in section 1; OCR proxy; classical comparator. Retain the report and page hashes.
2. **Representative permission-cleared real pages:** faint pencil and faint print, dark ink on cream, colored stamps/highlights, low-contrast text, hard and soft shadows, embedded photos and dark fills. Run No enhancement, classical `paper_gain_v1`/`natural_l_v1` where available, and the protected neural field at 0.25/0.50/0.75 on the same raster. Apply the same hard gates and visual review; a single unexplained stroke loss or color neutralization is a failure.
3. **Android parity and resources:** exact ORT 1.32.0 AAR; source-to-export graph parity; CPU-only; cold/warm timing; peak memory; model store verification; cancellation; provider-unavailable and resource-limit refusal; no network. The earlier GC+DR device result does not substitute for GC-only device memory/latency.
4. **Provider and persistence:** descriptor/profile hash, asset identity, recipe save/reopen, no silent substitution, cache invalidation on profile/asset change; batch U-04 and export/provenance review.
5. **Independent reviews:** provider contract and numerical boundary; persistence/export boundary; UI/fidelity boundary. No provider activation or release approval follows from this design alone.

Stop conditions: any representative-page hard gate failure; a device memory/latency refusal that cannot be bounded honestly; unresolved rights/notices; or a profile/asset hash mismatch. In those cases the path is no-go and the existing classical methods remain.

## 7. Residual gaps

The six authored pages are synthetic and may favor the protection rule; no representative real page, hard-shadow page, physical device, thermal run or GC-only Android memory measurement exists. The OCR result is a desktop Tesseract proxy, not the bundled Android engine. The upstream weight-authority residual and the ONNX Runtime native notice correspondence remain open. The profile is a design proposal; no registry entry, UI activation, persistence change, model redistribution, APK publication or provider acceptance is authorized.
