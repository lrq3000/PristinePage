# Independent source review: UVDoc curved correction

Review target: `7b5ec659cd84b3f3a5f263ed071d27e51b10d3ff` (parent `8e11d97f191e273aeff6ed148e0bc8f30c587378`), branch `feat/uvdoc-curved-correction`. The worktree was clean; the reviewed diff was `e5bcef8a..7b5ec659`, 23 files. This is a source review only; it does not establish Android, device, latency, memory, export or quality acceptance.

**Verdict: 0 Critical / 1 Important / 8 Minor. Not accepted. The Important finding requires correction and a new exact commit for re-review.**

## Important

### I1. The only UI path submits the full native page, but the reservation makes typical pages unrenderable

- `app/src/main/kotlin/app/pristinepage/editor/EditorSession.kt:110-113` always builds `PaddleUvDoc.fullPage(it.source)`.
- `image-android/src/main/kotlin/app/pristinepage/image/provider/UvDocRenderer.kt:38,106-108` reserves `88 MiB + 96 bytes per native crop pixel`, plus `64 KiB + 6 bytes per output pixel`.
- `image-android/src/main/kotlin/app/pristinepage/image/decode/ImageAllocationBudget.kt:39` caps the application budget at `192 MiB`.
- `app/src/main/kotlin/app/pristinepage/editor/NeuralFrameAction.kt:89-95` enables the action for any source with both axes at least 2; there is no crop-dependent admission.
- A 12 MP crop needs roughly 1.15 GB of scratch plus 88 MiB fixed; a 2 MP crop needs roughly 184 MB plus 88 MiB; only about a 1 MP crop fits before the decoded source is counted. The action is offered for a normal phone page and fails at render with `RESOURCE_LIMIT`. Apply is blocked, so there is no data loss or silent substitution, but the advertised action is not usable for the common input.
- `validation/providers/uvdoc-curved-correction.md:23` discloses that large native crops may refuse; the UI does not.

Smallest correction:

1. Immediate stopgap: compute the exact crop and output peak in the availability path and disable the action with a truthful "too large for the available image budget" message. A service-level `admit(geometry, output)` using `UvDocRenderer.NATIVE_BYTES + variableScratch(crop) + retainedBytes(output)` against `budget.capacityBytes - budget.usedBytes` is sufficient.
2. Functional correction: define a bounded working-crop profile, cap the native crop before submission, and include that cap in `PaddleUvDoc.PROFILE`/`variantId` plus the parity fixture. This is a profile change and requires new host parity evidence.
3. If the operator explicitly accepts a small-page-only scope, reclassify this as a documented Minor and state the restriction in the UI, not only in the evidence document.

## Minor

- **M1:** `NeuralFrameAction.kt:77` keys `curvedAvailability()` on `geometry`, so every shape edit re-runs the 31 MB asset hash; `ModelAssetStore.kt:127-131,156-162` hashes under the store monitor with the default empty checkpoint. Remove `geometry` from the effect keys, cache the result, and pass a cancellation checkpoint into `status`/`acquire`.
- **M2:** `BatchEditViewModel.kt:153`, `ClassicalRecipeAdmission.kt:14`, `BatchEditSession.kt:49` use the default `uvDocAvailable = { false }`, so a UVDoc page cannot receive a batch look or rotation even when the model is installed. Pass the same application admission or surface a specific limitation instead of a generic unavailable error.
- **M3:** `RecipeRevisionTest.kt:14`, `RepositoryFixture.kt:145,169-172`, `ClassicalRecipeAdmissionTest.kt:21` bypass the production `ClassicalRecipeAdmission { true }` path. Add a host test using the real admitting branch and one using `{ false }` with `uvdoc_geometry_unavailable`.
- **M4:** `UvDocRenderer.kt:55-56` records only id, contract, asset hash, runtime and precision in the transient `ProviderIdentity`; it omits `variantId` and `profileSha256`, and the stage `inputSize` is the full source rather than the consumed crop. Use the crop size and add the profile fields or an explicit warning.
- **M5:** `DocQuadCpuRuntime.kt:41-52` says one native session spans both debug geometry models, but `withSession` creates a session per invocation. Reword or cache with an explicit owner and close lifecycle.
- **M6:** `ModelAssetStore.kt:72-74`, `NeuralPageDetection.kt:40-41`, `NeuralFrameAction.kt:85-96` report an installed but invalid asset as `UNAVAILABLE`; the UI offers no re-import and installation refuses to overwrite `INVALID`. Add a recoverable re-import/remove state.
- **M7:** `UvDocRendererTest.kt:33-59` uses `crop.y = 0` and an exact 4x4 to 2x2 half scale; cancellation is checked only after inference returns; the real-graph parity test is optional. Add nonzero crop-y, odd output scale, a cancellation checkpoint inside `decode`, and a wrong-hash store case.
- **M8:** `UvDocRenderer.kt:27-28` never asserts that `recipe.provider.assetSha256` equals `spec.sha256`; the unit fixture uses `sha256("hello")` with the pinned Paddle hash in the recipe and still renders. Require equality in the renderer and use the pinned hash in the fixture.

## Approved areas

The exact BGR/255 graph contract, internal H712/W488 resize, output decode, explicit output reconstruction, no second warp, no fabricated inverse map, identity/profile persistence, save/reopen, five identity rejections, asset-removal unavailability, no silent substitution, protection-mask and turn refusal, failure/cancellation/cleanup, additional opt-in UI action, preserved classical and DocQuad paths, no tracked model bytes, no Internet permission, debug-only ORT and safe error keys all passed the source review.

## Evidence limits

The reviewer did not rerun the 51 host cases, assemble or install an APK, run Android inference, or verify the private 31,684,150-byte model file and graph. Desktop parity used ORT 1.26.0 while Android uses 1.32.0. Device, latency, memory, fidelity and export acceptance remain open and require a separately recorded UVDoc device scope.
