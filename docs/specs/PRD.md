# Product requirements — PristinePage

Version 1.0, 2026-11-14. This is the central product entrypoint. [TODO.md](TODO.md) is the task-state authority; [REQUIREMENTS_TRACEABILITY.md](REQUIREMENTS_TRACEABILITY.md) maps requirements to implementation and acceptance. [SPEC_PACKAGE_VALIDATION.md](SPEC_PACKAGE_VALIDATION.md) concerns this documentation, not app implementation status.

## Active implementation authority and branding

**Carnet is the approved Android presentation on the Carnet continuation.** Use the [Carnet design](../design/carnet/README.md) and unchanged [Atelier interaction contract](ATELIER.md). The [current operational boundaries](OPERATIONAL_PLAN.md) define the sanitized base and supersede historical checkout references below. The visual change does not change package identity, data-integrity rules or the remaining product acceptance gates.

The operator approved [P-01](OPERATIONAL_PLAN.md) and launched local implementation on 2026-11-14. The confirmed visible app name is **PristinePage**; the exact future store title selected through the subsequent branding form is **PristinePage: Doc & Photo Scan**, 30 characters. Earlier40-character and34-character title requests are superseded. Paperlight is the historical specification/working-path label, not the user-facing app name. The selected title meets Google's length constraint, not a claim of complete listing/trademark approval. [Google Play metadata policy, inspected 2026-11-14](https://support.google.com/googleplay/android-developer/answer/9898842?hl=en). Other-store requirements and rights remain unverified; no listing publication is authorized.

The canonical application and live `docs/specs` authority is `X:\local-workspace` on `main` under the approved main transition in [OPERATIONAL_PLAN.md](OPERATIONAL_PLAN.md). The former integration branch `feat/paperlight-v1` and its worktree are retained history, not a second authority. The original 24-file v1.0 package at `X:\local-workspace\new-scan-app-specs` remains unchanged. Reuse [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md); read [validation/progress.md](../../validation/progress.md) for current execution/restart evidence and [the incident register](common-mistakes-and-frequently-used-commands.md) before work.

P-01 authorizes local source/test/record changes, new isolated worktrees and verified local commits, but retains separate dependency-acquisition, signing, device, real-asset, external-publication/sharing and conversation-memory gates. Later exact P-02/P-02A/S-01/P-04/I-01 approvals are recorded in OPERATIONAL_PLAN, not inferred from launch. API26+/arm64 remains the baseline; U-03 changes internal identity to `app.pristinepage`, development application ID `app.pristinepage.debug`. No complete-scanner acceptance gate is inferred from the bootstrap.

### User amendment U-01 — neural processing is mandatory

On 2026-11-14, after approving P-02's foundation dependency bill, the operator clarified that several genuinely implemented neural methods are central to the requested app, alongside non-neural methods, covering learned geometric correction and appearance/illumination/color restoration for document and photograph scanning. This current explicit requirement supersedes the original v1.0 permission to finish the app with all neural models deferred. Classical import→edit→save→export still comes first; a registry, disabled cards, model loading alone or classical substitutes under neural names cannot satisfy this amended completion condition. Detection alone is not learned curved-page correction.

The exact selected providers/count, rights-cleared assets/runtime, their output contracts and device/quality acceptance are to be specified in an approved neural implementation/acquisition amendment before dependent operations. Existing technical parity, mask, provenance, resource, offline and content-fidelity gates remain binding; this requirement does not authorize downloads outside P-02, unlicensed assets, spending or unsupported quality claims. Original optional-model text below and in linked v1.0 domain documents is historical on this one scope point and must not be used to omit all neural implementations. Under the 8 December 2026 application below, the bounded debug provider capability is accepted for feature validation on the existing LDPlayer evidence; release provider selection, rights-cleared assets/runtime, output contracts, quality and T-12 publication remain separate gates. Independent approved foundation work continues.

Branding decision U-02: after the34-character replacement request, the operator explicitly selected `PristinePage: Doc & Photo Scan` on the branding form, retaining `PristinePage` spelling and a30-character future title. No listing was edited, and no package/workspace rename or publication was authorized.

### User amendment U-03 — internal identity matches PristinePage

On2026-11-15, the operator questioned the legacy internal Paperlight name, confirmed canonical spelling PristinePage (not PrestigePage), and explicitly approved [I-01](../../validation/bootstrap/identity-amendment.md). Kotlin/Android identity and Gradle group become `app.pristinepage`; debug/test packages are `app.pristinepage.debug` / `app.pristinepage.debug.test`, with corresponding data/image library namespaces and source directories. This supersedes D-13's earlier namespace retention, not U-02's visible name/title. Code-path prefixes in retained v1 documents/accepted implementation plan map to app/pristinepage; algorithms/interfaces/task order remain unchanged. Preserve immutable source/root/accepted-plan bytes, approved repository/cache locations and historical APK/review identities. Same development key and LDPlayer-only target rules apply to the new named packages through I-01; no data migration, physical-phone use or publication is authorized. Changed artifacts require new checks/review before installation or acceptance.

### User amendment U-04 — cumulative album batch editing is mandatory

On2026-11-15, the operator requested album-style multi-selection editing: rotate all or selected pages90° repeatedly, change selection between commands and use one Done to save each page's independently accumulated turns, including pages no longer selected. Apply supported appearance/color/shadow methods/settings to subsets without copying whole recipes or unrelated geometry. The operator selected current album/document scope and explicitly approved recording the [batch design](BATCH_EDITING.md), including previews, Undo/Redo, Cancel, immutable originals, field-scoped edits and an all-or-nothing recipe save. New P0 FR-17 supplements T-02/T-03/T-09/T-10 and validation; individual-page rotation alone does not satisfy it. Cross-album batches and batch crop/control-point copying are excluded. Preserve accepted-plan bytes; this amendment supplies the additional acceptance contract. The original approval recorded design/requirements/tests, not a working feature or acquisition/device grant. Under the 8 December 2026 application below, the implemented batch journeys are accepted for feature validation on the existing LDPlayer evidence; the cold readback and accessible album journey remain documented limits, and no acquisition or publication authority is granted.

## Purpose and users

### User amendment U-06 — offline background OCR and Home search

The operator requested automatic, local OCR of saved scan pages and a search box at the top of Home spanning recognized text, album titles, creation/modification dates and supported scan/image metadata. This explicitly adds OCR and library search; it does not add searchable PDF, uploads or document transmission. See [Background OCR and search](OCR_SEARCH.md) for retry, privacy, diagnostics and acceptance boundaries. The historical exclusion below remains applicable to all other unapproved scope.

### 8 December 2026 acceptance application for live amendments U-01–U-06

The 8 December 2026 operator amendment applies one acceptance rule to every live amendment: acceptance is per task and per bounded scope; a dependency is sequencing, not a gate; a task is accepted for its own common journeys with documented limits instead of reopening the whole task; LDPlayer/emulator evidence is sufficient for feature validation; no physical device or all-device matrix is required; and safety, privacy, data integrity, rights, production signing and publication remain separate gates. Reuse existing evidence; do not add redundant suites or validation rounds. Task acceptance is not whole-requirement, release-quality or publication acceptance.

| Amendment | Acceptance application |
|---|---|
| U-01 — neural processing | The genuine debug neural methods are accepted for feature validation on the existing LDPlayer evidence: DocQuad detection, UVDoc curved correction and GCDRNet appearance, with the DocQuad + Neural medium editor case and the provider records. Detection alone still does not satisfy learned curved-page correction. Release rights/notices/redistribution, raw parity, provider quality, representative-page fidelity and physical performance remain separate. |
| U-02 — store title | The approved title remains `PristinePage: Doc & Photo Scan`. The listing and publication work is T-12 and remains unauthorized; this amendment does not gate feature validation. |
| U-03 — internal identity | Identity, package and signer acceptance use the existing emulator evidence and retained exact artifacts. No physical-device run is required. Historical artifact identities remain historical. |
| U-04 — cumulative album batch editing | Cumulative batch editing is accepted for feature validation on the T-10 batch journeys, including changing-selection cumulative rotations, subset appearance/strength, one Done, saved Undo and the 1.8x native journey. The exact post-relaunch cold readback and the accessible album journey remain documented limits. T-03 portability is not a gate. |
| U-05 — continuous execution | Execution continues task by task. A dependency or another open task is sequencing, not an acceptance gate. Each task closes on its own common journeys and documented limits; no task waits for an all-device matrix. |
| U-06 — offline OCR and Home search | OCR and Home search are accepted for feature validation on the existing LDPlayer evidence, including automatic recognition, exact Home page hits, language controls, saved-edit invalidation and cold Files import. Release OCR quality, representative-page accuracy, performance, process-death recovery and diagnostic containment remain separate. |
| Library portability amendment | The merged 0.9.0 baseline and the merged level-6 `0.10.3` common-journey acceptance are accepted for their agreed scope with the documented limits. The `feat/library-portability` branch is merged at `77fad900` (parents `73351482` and `318c43ec`), and `main` is `bb41618f` with the Kotlin-receiver guard exception. The branch's feature and test content was already on main through `fd872521`; the tree delta is the three incident notes and the guard exception. The unresolved Selected acquisition batch remains outside the merge. It is not a gate for T-10 or any other task. See the [library portability recap](../../validation/storage/library-portability-recap.md). |

Turn ordinary photographs of receipts, printed pages, handwritten notes, colored documents and curved book pages into useful scan-like digital documents, while retaining faint marks, colored content and the original photograph. The user must be able to choose between faithful appearance and white-paper aesthetics rather than have information erased by an invisible enhancement decision.

Version 1 is a complete local scanner, not just an image-filter demonstrator. It must remain useful without any research model installed. Multiple strong algorithm alternatives are retained only when they fill distinct gaps; installation availability and device evidence govern what is selectable, not paper recency or attractive publisher examples.

## Accepted scope and design defaults

- Fully offline processing and bundled local examples; no account, telemetry endpoint, first-run model download or Play-services requirement.
- Native Kotlin/Compose app, CameraX, Room, coroutine-based interactive processing, WorkManager for recoverable committed jobs where supported. Reuse established image primitives; optional runtime adapters are isolated.
- DESIGN minimum Android API 26; arm64-v8a required. Other ABIs are optional build variants after dependency/runtime checks. Pin a mutually compatible stable toolchain at bootstrap and record it; no unverified claim about the latest SDK or store policy is made here.
- DESIGN initial target class: physical mid-range arm64 devices with 4–6 GB RAM. Preview long edge 1024 pixels, card long edge 224 pixels, at most one expensive neural session active. These are validation starting points, not measured device guarantees.
- Local document library, multiple independently editable pages, source-preserving revisions, image-only PDF, JPEG and PNG export, and Android sharing.
- Algorithm descriptions and geometric correction are first-class implementation specifications, not placeholder menu entries. All mandatory classical algorithms have full equations and deterministic tests. Learned providers are optional, separately licensed and release-gated.

## Functional requirements

| ID | Requirement and acceptance intent |
|---|---|
| FR-01 | Camera capture supports permission refusal/revocation, orientation, flash control when available, manual shutter and a usable crop suggestion or manual fallback. Live auto-capture is not required. |
| FR-02 | Import one or more permitted JPEG/PNG/WebP photos through system pickers; validate actual content, decode limits and orientation; copy permitted source bytes into app-owned durable storage. Unsupported/corrupt/HDR inputs produce an actionable error. PDF import is deferred. |
| FR-03 | A document contains ordered pages; add, remove, duplicate, rotate and reorder pages with Undo where still reversible. Source sharing across duplicated pages uses explicit reference counting. |
| FR-04 | Supply editable labeled four-corner crop, full-frame reset, magnifier and perspective rectification. Detection failure never pretends the full frame was detected. |
| FR-05 | Offer a fully specified manual curved-page correction and optional learned dewarp providers. Validate inverse maps, retain content and make fallback visible; perspective alone is not curved-page flattening. |
| FR-06 | Ship No enhancement, conservative white-paper gain, natural lightness, and explicit grayscale/binary recipes, with strength, documented constraints and unchanged-original comparison. |
| FR-07 | Support the provider registry and at least one optional appearance/dewarp evaluation path; no specific neural model is mandatory to ship version 1 unless rights, asset, numerical, device and quality gates pass. A disabled provider has a reason. |
| FR-08 | Optional bounded luminance sharpening and noise suppression apply once in a fixed order; off is exact identity for the respective stage. |
| FR-09 | Touch-friendly same-document carousel compares selectable recipes under the same geometry, supports synchronized inspection and input/result comparison, and never substitutes another method's output under a failed card. |
| FR-10 | Persist typed versioned recipes and execution provenance; editor Undo/Redo changes recipes, not source pixels. Stale/canceled jobs cannot overwrite newer selections. |
| FR-11 | Durable local library supports creation, rename, reopen and explicitly confirmed deletion. Process death and storage failures do not leave committed metadata pointing to missing source files. |
| FR-12 | Export a user-confirmed immutable document snapshot as image-only multi-page PDF or per-page JPEG/PNG, preserving order, aspect and explicit resolution/compression settings. Final output is verified before successful publication. |
| FR-13 | Share finished app-owned exports through content URIs with temporary grants; revoke/expire grants and retention deliberately. Never expose arbitrary private file paths. |
| FR-14 | Structured errors distinguish invalid input, unavailable provider, invalid map, processing failure, cancellation, permission loss, storage failure and resource limit; original and last accepted recipe remain retrievable. |
| FR-15 | Accessible navigation, selected-state descriptions, at least 48dp targets, large-font layouts and non-gesture alternatives for crop/curve adjustments and comparison. |
| FR-16 | Cold-start capture/import, every shipped algorithm, examples, saved documents and export work in airplane mode with only installed assets. |
| FR-17 | Within the open album/document, select all or any pages, accumulate per-page90° rotations across changing selections and apply supported appearance/color/shadow methods/settings to subsets in one draft session. Done atomically saves all effectively edited pages, not only the final selection; preserve unrelated edits/originals, previews, mixed values, Undo/Redo and Cancel. BATCH_EDITING defines exact selection/recipe/conflict semantics and required tests. |

## Nonfunctional requirements

| ID | Requirement and hard boundary |
|---|---|
| NFR-01 | Fidelity: do not accept erased test strokes, neutralized protected colored content, folded/overlapping geometry or unexplained margin loss merely to improve a cleanliness score. Quality acceptance is case-based and measurable. |
| NFR-02 | Bounded memory: checked dimensions and admission limits precede allocation; a resource failure returns a controlled error, not an unannounced low-resolution export or process-killing allocation attempt. |
| NFR-03 | Responsiveness: no decode/inference/export on the UI thread; generation-aware cancellation; classify measured slow options honestly. Proposed feedback target is 100ms, not an already measured result. |
| NFR-04 | Privacy: no document network transmission, no hidden backup/analytics, no sensitive pixels in logs/crash attachments. External sharing is an explicit user action. |
| NFR-05 | Durability: original-file ownership, database/file transaction recovery, recipe snapshots, job idempotence and interrupted-export state are tested across process death. |
| NFR-06 | Reproducibility: source bytes/pixel identity, color/orientation conversion, recipe version, geometry, asset hashes, backend/precision and output size identify a render. Preview approximations are labeled. |
| NFR-07 | Rights: code, weights, dependencies, training-data statements and sample-display rights are evaluated separately; restricted/unresolved assets are excluded from default release builds. |
| NFR-08 | Verification: unit, integration, physical-device, offline, accessibility and visual-quality evidence are retained and linked to exact builds; proposed or skipped checks cannot be reported as passed. |
| NFR-09 | Standalone neutral specification: no dependency on proprietary artifacts, prior conversations or another local directory; all necessary contracts are embedded and public sources attributed. |

## First release, optional experiments and exclusions

P0 release: FR-01–06 and FR-08–16, plus provider capability boundaries in FR-07. A missing neural model is allowed; a missing manual geometry or deterministic enhancement path is not. Multi-page PDF export is mandatory but must respect explicit tested admission limits. Add no model until a classical import→edit→save→export vertical slice works.

Live U-04 additionally makes FR-17 mandatory for P0; live U-01 supersedes the preceding historical all-models-optional completion wording. Neither amendment relaxes acquisition, rights, numerical, device or fidelity gates.

P1 gated experiments: DocQuad detection, UVDoc map-based dewarp, GCDRNet field/full appearance, DocRes task modes and coarse SyntheticDoc geometry. Keep a second candidate only for a useful measured trade-off. FSENet is a conditional slow research comparator, not promised handset functionality. [MODEL_PROVIDERS.md](MODEL_PROVIDERS.md) controls exact statuses and interfaces.

Out of scope: a searchable PDF text layer or OCR beyond U-06, cloud sync, PDF import, document authentication/forensic claims, text/content synthesis, seal/signature/watermark removal, moiré restoration, arbitrary occluded-fold recovery, stitching/book splitting, billing and app-store publication. These may be separate later PRDs; a “complete scanner” does not silently include them.

## Acceptance and user control

Functional acceptance is all P0 paths exercised, including refusal/failure branches. Algorithm arithmetic, source/exported-model parity, physical-device fit and subjective visual acceptance are separate gates. Synthetic fixtures diagnose failures; representative permission-cleared real pages are mandatory before visual acceptance. Pure white output is not a valid way to pass whitening metrics. Original and No enhancement are always available.

The distribution license, signing identity, final branding, final store target, real device models, quality tolerances learned from evaluation and optional model assets remain operator/release decisions. These do not excuse omitting deterministic default contracts or tests. Record decisions in [DECISIONS_AND_RISKS.md](DECISIONS_AND_RISKS.md); material product scope changes require review.

## Documentation construction and review contract

The operator approved this complete-app scope and a 24-file Markdown package with unusually detailed algorithm/geometry coverage. Documentation production uses local domain drafting, cross-file interface reconciliation, complete package review and comparative source/requirement checks. The technical archive and this parent session are indexed separately for task-scoped recall; memory is supporting context, not an implementation dependency or independent source validation. Documentation status is recorded separately from the future application task list.
