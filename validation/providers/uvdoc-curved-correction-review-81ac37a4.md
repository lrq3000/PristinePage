# Independent source review: UVDoc correction 81ac37a4

Candidate: `81ac37a4b9d13fbaa0440694e8d5ca28f5c1e979` (parent `df89ef05f2e0f8fcfde51cf41905ff7c9f4c5cf1`), branch `feat/uvdoc-curved-correction`, cumulative base `e5bcef8a`. Worktree clean. Delta `df89ef05..81ac37a4`: 23 files, 464 insertions, 139 deletions. Source review only; no build, device, signing, push or merge.

**Verdict: 0 Critical / 0 Important / 6 Minor. Persistence boundary accepted. Provider boundary accepted. Exact commit accepted for both source boundaries with the Minor findings below.**

## Accepted checks

- The verified model lease is acquired before the source decode; missing or corrupt weights refuse with `UNAVAILABLE` and zero source loads or decodes, including under an exhausted ledger. One acquisition per successful render; the lease is held through decode and inference and closed on every exit.
- On-action staging and available-headroom checks include the decode estimate, bounded input and retained output; 128 MiB, 192 MiB, oversized encoding and reserved-headroom cases are covered.
- Both production save and batch admissions are exercised with the model installed and removed, with revision readback and unchanged history.
- The 12 MP bounded render, native v1 large-crop resource limit and Python offset-crop parity are present. The offset crop uses a nonzero origin above 712 and fixed independent hashes.
- No model bytes in Git or the default APK; no Internet permission; ORT remains debug-only; failure keys are safe; classical geometry and DocQuad remain independent.
- The source contains exactly 88 `@Test` definitions across 13 suites; three coordinator tests require no private inputs. The zero-skip and both-variant-compiled results are reported run/build evidence, not source-only facts.

## Minor findings

- **M1:** `NeuralPageDetection.kt:39-48`, `NeuralFrameAction.kt:98-107`: the availability check includes decode, input and retained stages but not the existing appearance stage or parser reservation. Label the action note as geometry-only or include the appearance charge.
- **M2:** `DefaultRenderCoordinator.kt:87-90,93-145`: the preflight lease is held through the appearance stage although the UVDoc renderer no longer needs the asset after inference. Release it after the learned `GeometryRaster` is produced.
- **M3:** `UvDocCoordinatorTest.kt:81-139`: the always-on 12 MP witness checks size/status/budget, not the exact full-page corrected bytes; exact bytes remain in the optional real-model parity test.
- **M4:** `UvDocCpuParityTest.kt:27-29`, `UvDocPersistenceTest.kt:17,27`: the 88-test zero-skip claim depends on both private inputs; record the exact environment/command and treat the private-input tests as qualification evidence.
- **M5:** `UvDocPersistenceTest.kt:65`: the test deletes the single file in the models directory; use the exact `ModelAssetStore` target path and assert directory contents.
- **M6:** `UvDocRenderer.kt:50`: an internal lease/spec mismatch throws `IllegalArgumentException` instead of a typed provider failure. Replace with `uvDocFailure(PROVIDER_UNAVAILABLE, "uvdoc_asset_identity_mismatch")`.

## Acceptance and limits

The persistence and provider boundaries are accepted for this exact commit. The six Minor findings are non-blocking and are recorded for follow-up; production source changes require a new exact-commit review. Android JNI execution, device memory and latency, representative-page fidelity, process-death behavior, export acceptance, signing and physical-device performance remain unverified. The T08 UVDoc device scope is required before any device run.
