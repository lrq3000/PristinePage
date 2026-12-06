# Independent source review: UVDoc correction df89ef05

Candidate: `df89ef05f2e0f8fcfde51cf41905ff7c9f4c5cf1` (parent `7b5ec659cd84b3f3a5f263ed071d27e51b10d3ff`), branch `feat/uvdoc-curved-correction`, cumulative base `e5bcef8a`. Worktree clean. Delta `7b5ec659..df89ef05`: 22 files, 420 insertions, 117 deletions. Cumulative `e5bcef8a..df89ef05`: 31 files, 907 insertions, 83 deletions. Source review only; no tests, build, device, signing, push or merge.

**Verdict: 0 Critical / 1 Important / 6 Minor. Persistence boundary accepted. Provider boundary not accepted.**

## Important

### I1. Asset integrity is checked only after the full source decode

- `docs/specs/MODEL_PROVIDERS.md:96` requires the complete recipe and installed-profile preflight, including asset integrity, before decode or inference allocation.
- `DefaultRenderCoordinator.kt:97` decodes the authenticated full source before geometry; `DefaultRenderCoordinator.kt:218` calls `requireLearnedGeometry`, which checks support and renderer presence but not the asset store; `GeometryEngine.kt:161` therefore admits the learned recipe without an installed-asset check.
- `UvDocRenderer.kt:38` acquires and hashes the asset only after the source decode and input-tensor allocation. `UvDocCpuParityTest.kt:89` asserts `decodes == 2`; the replay after asset removal decodes the full 4000x3000 source before returning `UNAVAILABLE`.
- On a 12 MP page the decode reservation is 173,064,576 bytes. If the decode itself exceeds the configured budget, the coordinator returns `RESOURCE_LIMIT` before reaching the provider, so the user sees the wrong reason and the state conflicts with the separate availability label. There is no data loss or silent substitution.
- Smallest correction: add a pre-decode `requireAvailable(recipe, checkpoint)` on the learned provider that checks the recipe asset identity and `store.status(spec) == VERIFIED`, or acquire a preflight lease and pass it into the renderer. Call it from `DefaultRenderCoordinator.preflight` before `decoder.decode`. Update the removal replay to refuse before decode. A preflight lease is the stronger version and avoids a second full digest.

## Minor

- **M1:** `NeuralPageDetection.kt:39-43`, `DefaultRenderCoordinator.kt:97`, `ImageAllocationBudget.kt:39`: `curvedPreviewFits` checks only `GeometryEngine.ordinaryCharge` against capacity, excluding the authenticated full decode and `usedBytes`. On a 128 MiB memory class the 12 MP geometry charge 133,558,784 bytes fits, but the 173,064,576-byte source decode can fail first with `RESOURCE_LIMIT`. Include a conservative decode estimate or `capacity - usedBytes` in the action admission and use the size-note result for smaller memory classes.
- **M2:** `UvDocPersistenceTest.kt:16`, `BatchEditViewModelTest.kt:186`, `NeuralPageDetection.kt:31`, `ApplicationServices.kt:122`: the tests use custom admission lambdas; the production `NeuralPageDetection.recipeAdmission()` and `ApplicationServices.batchRecipeAdmission()` are not directly exercised. Add host cases using the production admissions and assert both the refusal and the accepted saved revision.
- **M3:** `UvDocRenderer.kt:68-69`, `Contracts.kt:45`: crop-sized `inputSize` and variant/profile are present, but variant/profile are only `StageRecord.warningCodes` strings; `ProviderIdentity` has no typed fields. Extend `ProviderIdentity`/`StageRecord` with typed `variantId`/`profileSha256`, or document the warning-code encoding as the canonical provenance for this stage.
- **M4:** `UvDocRendererTest.kt:39-43`, `RecipeRevisionTest.kt`: backward v1 native identity/`workingSize` is tested, but a v1 native large-crop end-to-end render is not. Add a host case that renders a v1 native large crop and asserts the expected native output or explicit `RESOURCE_LIMIT` refusal, with the identity unchanged.
- **M5:** `UvDocCpuParityTest.kt:32-33`, `uvdoc-curved-correction.md:21-23`: the 71-test count and 1,140,624/2,359,296 counts are exact in source, but the parity test is optional through `assumeNotNull`, and zero skips plus both compilations are run claims. Record the exact environment/command and keep a deterministic non-optional 12 MP coordinator witness.
- **M6:** `UvDocRendererTest.kt:33-59`, `UvDocCpuParityTest.kt:50-56`: the nonzero crop-y test uses a 4x4 crop below the 712 bound, so the resampler path with a nonzero crop origin is not covered. Add a crop with nonzero `x` and `y` and a long edge above 712, compared against the independent Python oracle.

## Previous findings

- Previous I1 (native 512 cliff) is closed for the 192 MiB target: the 712-edge profile, source release and 12 MP coordinator witness pass source inspection.
- M1 asset rehash on every edit: fixed.
- M2 batch admission: fixed; production wiring covered only indirectly (new M2).
- M3 real admitting/rejecting persistence: fixed for the tested admission; production lambda wiring is new M2.
- M4 crop-sized input and variant/profile: substantially fixed; typed provenance remains M3.
- M5 session comment/cache: fixed.
- M6 corrupted-model repair: fixed for UVDoc; DocQuad unchanged intentionally.
- M7 crop-y, odd scale, decode cancellation, wrong hash: fixed, with the nonzero-origin-above-712 gap as new M6.
- M8 renderer asset-hash equality: fixed.

## Evidence limits

- Reported 71 host tests and 1,140,624 float / 2,359,296 byte parity are supported by source counts but were not independently run. The parity test remains optional by construction.
- Desktop ORT 1.26.0 versus Android 1.32.0 JNI is not Android execution evidence.
- The private model bytes and graph node behavior were not present in the repository for independent re-verification.
- No device, latency, memory, fidelity or export acceptance is established. The T08 UVDoc device scope remains required before any installation or device run.
