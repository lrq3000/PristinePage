# GCDRNet Neural illumination — wrap-up handoff

## Scope and verdict

**Status: L6 stopped at a material scope decision; functional scope not passed.**

This is the opt-in Neural illumination debug candidate on the ordinary synthetic document journey. Provider acceptance and release gates remain separate and are not claimed. The candidate code base is `07d8cc4e`; the attempted ordinary-journey witness adds local test-only changes that are not yet accepted. No push or merge was performed.

The decisive observation is that a full-page 4000×3000 synthetic page cannot reach the ordinary 1024×768 Neural preview at the real application budget: source decode and resize complete, then `appearance_graph_v1` returns `RESOURCE_LIMIT` against a 201,326,592-byte budget. No OOM occurs, and the page remains saved. The ordinary functional target therefore needs a scope decision (lower preview/source resolution, a larger admitted budget, or an explicit 12 MP unsupported boundary) before it can be closed.

## Exact attempted artifact

| Item | Value |
|---|---|
| Candidate code tip | `07d8cc4e`; test-only ordinary-journey changes are local and not committed at the time of this record |
| App APK | 255,434,853 bytes, SHA-256 `d6816998aa90af38928a6476897aea01f7dd550c878535222d9274f591ca4cbd` |
| Test APK | 5,283,192 bytes, SHA-256 `b2dc55737e492bdbf4f735058400b18a7c6c43dec73f8c05426f5722673de01b` |
| Device | LDPlayer index 8, `agent-pristinepage-uvdoc-5864224bedf6`, `emulator-5570`, API 28 |
| Failed instrumentation | `.local-evidence/gcdrnet-device/gcdrnet-a43735c26c8a4943bf69e26e497e8bc7-instrumentation.txt` |
| Build-growth preflight | `.local-evidence/gcdrnet-device/build-growth-12mp-preflight.json`, SHA-256 `f6a4004b7638d11bac5e565e88817a5f25f740bdf6596c265533f94c0f4061be`; no violations |

## Level 6 journey/failure matrix

| ID / required scope | Start → action | Expected / invariants | Observed | Evidence | Status |
|---|---|---|---|---|---|
| J1a 12 MP import/open/save | Fresh real app graph → import 4000×3000 synthetic PNG → open page → Neural Light → save → reopen | Original unchanged; Light recipe persisted; 512×384 working size | Import, Light save, reopen and recipe equality passed; `workingSize(4000,3000) == 512×384` | Test failure stack reached the preview after these assertions; failed instrumentation | **Pass** |
| J1b 12 MP Light preview | Saved page → real renderer at 1024×768 PREVIEW | Neural preview succeeds; no OOM; source decode and 512 working raster exercised | `RESOURCE_LIMIT`; stages `source_decode_v1:OK`, `source_resize_half_pixel_v1:OK`, `appearance_graph_v1:FAILED_RESOURCE_LIMIT`; budget 201,326,592 bytes; no OOM | Same instrumentation | **Fail — safe refusal** |
| J1c 12 MP Medium preview/save/reopen | Continue journey | Medium recipe persisted and previewed | Not reached because Light preview stopped the test | None | **Not run** |
| J1d 12 MP named JPEG export | COMPACT export | Valid named JPEG with GC pin, source decode/COMPACT admission | Not reached; provider COMPACT admission for a 12 MP source is expected to be another budget-sensitive row | Prior small-page GC pin witness only | **Not run** |
| J2 12 MP two-page batch | Duplicate/share source → batch two pages Light/Medium | Atomic batch, both recipes persisted | Not reached after J1b; prior two-page small-page repository batch passed | Prior six-test result `gcdrnet-4fa204267d334da4b94ac43285e0f98f-result.json` | **Not run at 12 MP** |
| J3a canceled named export | Real Room export → cancel after freeze → retire | No artifact/source loss; pins retired; page usable | Attempt stopped at `export_pages_changed` because the test album title did not match the document title; cancellation was not reached | Failed instrumentation | **Blocked — test harness** |
| J3b batch rollback/Undo | Stale revision → valid batch → Undo | No partial writes; Undo restores recipes | Not reached after J3a | None | **Not run** |
| J3c remove/replace model → reopen | Delete private GC asset → reopen recipe → replace wrong → restore exact | Clean `PROVIDER_UNAVAILABLE`, recipe intact, usable after restore | Not reached after J3a | None | **Not run** |
| J4 12 MP presented-scale quality | Pull Light/Medium previews → measure faint/text retention, clipping, banding | Accepted synthetic thresholds; record losses | No previews produced because of J1b | None | **Not run** |
| Host combined renderer | Combined UV+GC host test | Exact stage selection | Not added in this bounded round; device combined render/export passed previously | Prior export review | **Untested host path** |
| Classical-geometry admission | Provider appearance with ordinary Perspective/Manual/Bezier geometry | Admission includes geometry charge | Not added; prior review called it an export-acceptance gap | Prior export review | **Untested** |

## Known defects

- **12 MP ordinary Neural preview refuses at the real 192 MiB budget.** User effect: a 4000×3000 page can be imported and a Neural recipe saved, but the ordinary 1024-edge preview cannot run; the UI receives a resource-limit refusal, not an OOM. Safe refusal is the correct behavior, but the promised 12 MP preview journey fails. Revisit when the lead chooses the supported envelope: lower preview/source resolution, a larger admitted budget, or an explicit unsupported 12 MP boundary. This is a material scope decision, not a release/provider acceptance claim.
- **The safe-failure test fixture uses the wrong album title.** `AlbumExportScope` used `GCDRNet safe failure` while the document title is `GCDRNet appearance persistence`, so the export refused `export_pages_changed` before cancellation. This is a test defect, not evidence of a product data-loss defect; fix the title and rerun before treating J3 as passed.
- **PSS delta in the older memory witness is clamped.** The result's `appearanceWorstPssDeltaBytes` is zero because samples were at or below the pre-run baseline; native-heap delta is a point sample, not a high-water mark. Full-page high-water memory remains untested.

## Untested paths

- 12 MP Medium preview, named JPEG export, and two-page batch after admission; 12 MP source decode/COMPACT export success.
- Safe-failure cancellation, pin retirement, batch rollback/Undo, and model removal/replacement at the ordinary scope.
- 12 MP presented-scale quality, faint-mark retention, banding and clipping.
- Dedicated host `FrozenPageRenderer` combined UV+GC test and classical-geometry provider admission precision.
- Representative real pages, exact desktop ONNX Runtime 1.32, publisher golden, rights/notices, physical-device performance, provider activation, production signing and release.

## Reviews

Prior provider, export and final-artifact reviews passed **candidate integration only** on `07d8cc4e`. The new ordinary-journey test changes are not reviewable as a passing candidate because J1b is a material blocker and the test harness J3a needs a fix. No new independent verdict is claimed for the uncommitted failed test code.

## Next observation

The lead should choose the 12 MP support boundary. The smallest check after that choice is one focused device run of the selected preview size on the same 4000×3000 synthetic page, recording status, PSS/VmHWM and budget. If the lead confirms 12 MP is unsupported, close that row as a safe refusal and run the J3a–J3c matrix with the corrected album title; if the lead chooses a lower presented preview, rerun J1c–J1d and J4 at that size. No new device work is authorized by this handoff alone.
