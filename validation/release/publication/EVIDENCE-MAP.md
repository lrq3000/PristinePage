# Evidence map and coverage matrix

T-12 consumes the owning feature tasks' evidence. It does not re-run or replace feature acceptance. The table below links each publication claim to the task record that owns it and states the limit that remains.

## Task evidence

| Task | Accepted state used here | Evidence | What it supports | Limits carried into T-12 |
| --- | --- | --- | --- | --- |
| T-01 | Bounded bootstrap/launch | [`ldplayer-receipt.md`](../../bootstrap/ldplayer-receipt.md), [`t01-runtime-review.md`](../../reviews/t01-runtime-review.md) | Exact package identity, install/launch, offline build | No scanner/physical/quality acceptance |
| T-02 | Pure contracts and codecs | [`t02-receipt.md`](../../contracts/t02-receipt.md) | Recipe/schema/geometry foundations | No runtime or device acceptance |
| T-03 | Merged portability baseline and common store journeys | [`t03-export-freeze-receipt.md`](../../storage/t03-export-freeze-receipt.md), [`t03-store-recovery-receipt.md`](../../storage/t03-store-recovery-receipt.md), [`t03-export-snapshot-load-receipt.md`](../../storage/t03-export-snapshot-load-receipt.md) | Durable library, source ownership, freeze/recovery | Some mask/provider/recovery/GC/physical cases remain open |
| T-04 | Common picker import/decode | [`t04-receipt.md`](../../decode/t04-receipt.md), [`t04-import-library-ui-receipt.md`](../../decode/t04-import-library-ui-receipt.md) | Picker → private copy → edit/reopen | API 26/27, ICC/non-sRGB, native WebP and wider adversaries remain limits |
| T-05 | Camera capture | [`t05-camera-witness-receipt.md`](../../ui/t05-camera-witness-receipt.md) | Real camera path, one committed page, reopen | Synthetic camera scene; no physical camera, flash or thermal evidence |
| T-06 | Common classical geometry and curve admission | [`t06-manual-render-receipt.md`](../../geometry/t06-manual-render-receipt.md), [`atelier-curve-admission.md`](../../geometry/atelier-curve-admission.md), [`atelier-regional-edge-detection.md`](../../geometry/atelier-regional-edge-detection.md) | Manual/perspective/curve controls and admission | Representative-page fidelity, full pipeline, API 26 and physical performance open |
| T-07 | Common classical appearance | [`t07-ordered-consumer-receipt.md`](../../appearance/t07-ordered-consumer-receipt.md), [`t07-ordered-runtime-receipt.md`](../../appearance/t07-ordered-runtime-receipt.md) | No enhancement, paper/natural/gray/binary looks | LocalMax, generic coordinator/metrics/visual and representative-page fidelity open |
| T-08 | Bounded neural provider capability | [`docquad-android-debug.md`](../../providers/docquad-android-debug.md), [`ort-docquad-qualification.md`](../../providers/ort-docquad-qualification.md), [`gcdrnet-appearance-candidate.md`](../../providers/gcdrnet-appearance-candidate.md), [U-07 acceptance](../../../docs/specs/OPERATIONAL_PLAN.md) | DocQuad/UVDoc/GCDRNet paths in qualification | The publication build now bundles the four models; provider quality, raw parity and performance remain separate |
| T-09 | Common editor and comparison | [`t09-consuming-editor-receipt.md`](../../editor/t09-consuming-editor-receipt.md) | Open/edit/apply/reopen and comparisons | Full accessibility, visual and specific UX rows remain open |
| T-10 | Library and multi-page editing | [`t10-page-commands-receipt.md`](../../ui/t10-page-commands-receipt.md), [`u04-fr17-persistence-fix-receipt.md`](../../storage/u04-fr17-persistence-fix-receipt.md), T-04 catalog receipts | Albums, page grid, reorder/duplicate/move/remove, batch Done/cold readback | Accessible album journey and process-death-during-write limits documented |
| T-11 | PDF/JPEG/ZIP export and sharing | [`t11-pdf-share-receipt.md`](../../ui/t11-pdf-share-receipt.md), [`t11-selected-export-receipt.md`](../../ui/t11-selected-export-receipt.md), [`t11-external-destinations-receipt.md`](../../ui/t11-external-destinations-receipt.md) | Ordinary/selected PDF, JPEG/ZIP, Save as, FileProvider share, synthetic external destinations | API 26/27, real third-party destinations, short-write/revoked-grant, representative fidelity and performance remain limits |
| U-06 OCR/search | Accepted for feature validation | [`ocr-tesseract-qualification.md`](../../providers/ocr-tesseract-qualification.md), [`ocr-text-publication-receipt.md`](../../storage/ocr-text-publication-receipt.md), [`OCR_SEARCH.md`](../../../docs/specs/OCR_SEARCH.md) | Offline OCR, languages, Home text search | Release OCR quality, representative-page accuracy, performance, process-death recovery and diagnostics containment remain limits |
| T-12 | This publication package | This directory and [`receipts/`](receipts/) | Signed model-inclusive AAB/APK, manifest/assets, notices, listing draft, privacy/data safety, declarations, signing record, internal-track checklist, rollout, decision | Publication not authorized; deferred legal review, final public source commit, API 26/27 and PNG scope remain open |

## Coverage and gap matrix

| Requirement area | Release artifact claim | Owning task | Evidence | State | Limit |
| --- | --- | --- | --- | --- | --- |
| Installable release shape | AAB/APK built from the exact candidate | T-12 | This package's receipts | **Built and signed** | Upload key only; no Play Console upload; APK is local verification shape |
| Capture | Camera route works | T-05 | Camera receipt | **Feature-validated** | Synthetic scene; no physical camera |
| Import | JPEG/PNG picker → private copy | T-04 | Decoder/import receipts | **Accepted common journey** | API 26/27, ICC, native WebP |
| Geometry | Perspective/manual curve | T-06 | Manual/curve receipts | **Accepted common journey** | Representative fidelity and full pipeline |
| Appearance | Classical looks | T-07 | Ordered runtime receipt | **Accepted common journey** | LocalMax/visual/metrics |
| Library | Albums/pages/thumbnails | T-10/T-03 | T-10 and catalog receipts | **Accepted** | Accessible album journey |
| Page commands | Reorder/rotate/duplicate/move/remove | T-10 | Page-command receipt | **Accepted** | Selected-folder visibility, process death during write |
| Batch | Subset rotation/correction, one Done | U-04/T-10 | Persistence receipt | **Accepted** | Accessible album journey; cold readback closed |
| OCR | Offline text recognition and search | U-06 | OCR receipts | **Accepted for feature validation** | Quality, performance, process-death recovery |
| Export | Image-only PDF, JPEG, ZIP | T-11 | PDF/share/selected receipts | **Accepted** | No PNG; API 26/27 readback refusal; representative fidelity |
| Share | FileProvider/chooser path | T-11 | PDF/share and external receipts | **Accepted** | Real third-party destinations and grant/short-write branches |
| Offline | No network permission, local assets | T-12/T-01 | Manifest/APK receipts | **Verified from artifact** | No network trace was run; the manifest is the primary proof |
| Backup | Backup/transfer disabled by manifest | T-12/SEC-03 | Manifest and rule files | **Manifest verified** | Actual cloud/device-transfer behavior not tested |
| Permissions | CAMERA only runtime dangerous permission | T-12 | Merged manifest | **Verified** | Camera feature is implicitly required by Play filtering |
| Release AAB | Exact hash/size/inventory/signature | T-12 | AAB receipts | **Verified** | No Play Console upload |
| Signing | Upload-key signed AAB/APK; no debug signer | T-12 | Signature receipts | **Verified** | Play App Signing enrollment and app signing certificate not yet recorded |
| Release device install | Exact signed APK installs and launches; no INTERNET | T-12 | Rebuilt device receipt in [`METADATA-OFFER-REBUILD.md`](METADATA-OFFER-REBUILD.md) and [`receipts/offer-rebuild/device-proof.md`](receipts/offer-rebuild/device-proof.md) | **Verified on API 28 emulator** | One synthetic page set; no physical-performance or representative-page claim |
| Rights/notices | Shipped-component inventory; some native notice correspondence partial | T-12 | [`RIGHTS-AND-NOTICES.md`](RIGHTS-AND-NOTICES.md) | **Notices packaged; legal review deferred** | Operator accepted residual risk; not a legal clearance |
| Neural U-01 | Four models bundled and runtime-selectable | T-08/U-01 | AAB inventory, model provisioning test, device evidence | **Bundled; release API 28 UVDoc/DocQuad gates and GC UI gate verified** | GC persisted-recipe fidelity and quality/performance/representative-page claims remain separate |
| API 26/27 | Supported by minSdk | T-11 | PDF/share receipt | **Open** | Export readback refused |
| PNG export | PRD FR-12 names PNG | T-11 | Current UI/export strings | **Open** | No PNG path |
| Physical performance/fidelity | No claim | T-01–T-11 | U-07 | **Unperformed** | Release-quality result not claimed |
| Accessibility | No full claim | T-09/T-10 | Editor/UI receipts | **Partial** | Full TalkBack/large-font release evidence open |
| Store screenshots | Five draft captures | T-12 | [`store/screenshots/`](store/screenshots/) | **Partial** | Album/editor/export captures blocked by guest ADB readiness |

## How to read the state

- **Accepted / feature-validated** means the owning task's common journeys passed on the recorded emulator evidence with its documented limits. It does not mean whole-requirement, release-quality or publication acceptance.
- **Verified from artifact** means this package inspected the exact AAB/APK or merged manifest. It does not add a device or quality result.
- **Open** means a release decision or evidence is still required; it is not a hidden pass.
- **Unperformed** means no claim is made.

## Evidence hierarchy for a future re-review

If the candidate or any of the following changes, the affected evidence must be refreshed before the publication package is reused:

- application or test source in `app/`, `core/`, `data/`, `image-android/`;
- `app/build.gradle.kts`, `gradle/libs.versions.toml`, `settings.gradle.kts`, wrapper properties;
- any manifest, permission, backup rule or exported component;
- the OCR pack/catalog, PIN table, AAR or traineddata;
- any model/provider asset or runtime;
- the version name/code, package ID or signing identity;
- the privacy policy, data-safety answers, content rating, listing copy or screenshots.
