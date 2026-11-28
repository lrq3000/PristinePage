# Color Boost — T-07 / COLOR-BOOST-01

Candidate: `feat/color-boost`, based on public `main` `909219b`. The [design](../../docs/superpowers/specs/2026-11-28-color-boost-design.md) and [photometric contract](../../docs/specs/PHOTOMETRIC_ALGORITHMS.md#47-optional-color_boost_v1) describe the requested stage, including what it does not do.

## Host checkpoints

The strict-offline focused RED produced four intended failures: two for an unregistered recipe and two for a missing editor card. With the option implemented, the full host command `:core:test :test-fixtures:test :data:testDebugUnitTest :image-android:testDebugUnitTest :app:testDebugUnitTest` ran 2,258 tests. Core, fixtures, image and app all passed; data reported one failure in `LocalSelectedLibraryAuthorityTest.grantRetentionPrecedesTheSinglePointerReplacementEvenIfTheResultCannotBeAcknowledged`, from JUnit temporary-folder teardown rather than the pointer assertions. The storage implementation and its tests were not changed. No dependency, packaged asset or schema change was needed.

After strengthening the editor witness, the strict-offline `:app:testDebugUnitTest` rerun passed all 323 tests, and `:data:testDebugUnitTest --tests '*LocalSelectedLibraryAuthorityTest'` passed all 26 cases, including the exact earlier failure, under a fresh temporary root. The full data suite was not repeated. No matching Gradle writer remained, and the storage growth check reported no budget violation. The earlier failed teardown directory and remaining ignored runner scratch were retained, not reused or removed; no test folder leaked in the final rerun.

## Independent review

Read-only review of the complete candidate found no Critical or Important production defect. It found that the old literal pixels could not distinguish the specified gray coefficients or truncation from two plausible alternatives. The editor witness now uses `(182, 100, 70) → (213, 90, 45)`; ordinary luma or rounded gray would instead yield `(212, 89, 44)`.

Deferred coverage: the cancellation test proves reservation release, not checkpoint timing between multiple rows. The editor test covers the default recipe through a round trip, not every nondefault strength/finishing combination. The existing page info label may describe an exact-off stage as applied; the renderer's `EXACT_IDENTITY` record remains correct. The batch card catalog is intentionally unchanged.

No APK was assembled, signed or installed. Device preview, real storage reopen and representative-page quality are not established by these checks.
