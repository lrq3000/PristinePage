# Release private-store descriptor-ancestry fix

## Failure

The non-debuggable `app.pristinepage` release package launches on the tested LDPlayer API 28 guest but the library open fails:

```text
W/PristinePage: library-failed STORAGE_FAILED private_store_open_failed retryable=true
java.io.IOException: Library folder descriptor ancestry is unavailable
  at AndroidLibraryDescriptorAncestry.observe
  at AndroidDefaultSourceScope.<init>
  at PrivateImportStore.openStore (PrivateImportStore.kt:499)
```

The debug package (`app.pristinepage.debug`) opens the same library normally. The release private store never opens, so release import, save/reopen and provider journeys are unavailable.

## Root cause

`AndroidDefaultSourceScope` opens `Context.filesDir` and calls the strict `AndroidLibraryDescriptorAncestry.observe`. `observe` performs `fstat`, validates the directory/inode/link identity, and then unconditionally calls `mountId`, which reads `/proc/self/fdinfo/<fd>` and requires a `mnt_id` line. The only external read in `observe` is that `fdinfo` file; `fstat` on a successfully opened app-private directory is otherwise unremarkable. On the tested API 28 image the non-debuggable release process cannot read its `fdinfo` mount evidence, while the debuggable debug process can. `descriptorIo` maps the resulting failure to the generic ancestry IOException, which `PrivateImportStore` maps to `private_store_open_failed`.

Static manifest comparison of the retained artifacts:

| Build | Package | `debuggable` |
| --- | --- | --- |
| Signed release APK | `app.pristinepage` | absent (false) |
| Debug APK | `app.pristinepage.debug` | true |

The release and debug Kotlin source is the same; the relevant release/debug difference is the non-debuggable process's inability to provide the `fdinfo` mount ID.

## Why the mount ID is unnecessary for this root

`AndroidDefaultSourceScope` is rooted only at the OS-owned app-private `Context.filesDir`. An ordinary app cannot create a bind mount or replace an ancestor in that directory; it can only create, rename and remove children through normal filesystem permissions. The property needed here is that the held descriptor still names the same directory inode and that the store/marker are direct children reached with no-follow opens. Device+inode identity, directory type, link count, no-follow open, direct-child checks and the marker's regular-file/extent/single-link checks still enforce that property.

Mount IDs remain mandatory for user-selected and provider-supplied trees and for cross-root ancestry, where a same-device bind mount or alias is a real threat. Those strict paths are unchanged: `admit`, `withDerivedAnchor`, `requireDirectChild`, `requireNamedDirectory`, `requireRegularFileOnMount`, the inventory topology, empty-folder checks and library tree reads continue to call strict `observe`.

## Failing test first

Added `data/src/test/kotlin/app/pristinepage/data/library/PrivateStoreAncestryPolicyTest.kt`.

- `defaultPrivateScopeDoesNotDependOnProcFdInfoMountIds` asserts that `AndroidDefaultSourceScope` uses the private observation and does not call the strict mount-ID helpers.
- `externalAndSelectedAncestryStillRequiresMountIds` asserts that the strict observation and helpers remain available for external/provider trees.

RED result before the fix:

```text
PrivateStoreAncestryPolicyTest > defaultPrivateScopeDoesNotDependOnProcFdInfoMountIds FAILED
2 tests completed, 1 failed
:data:testDebugUnitTest FAILED
```

The companion instrumentation regression `data/src/androidTest/kotlin/app/pristinepage/data/PrivateSourceScopeTest.kt` opens the real app-private `filesDir` scope and requires its marker check. It is the device gate for the next step; it was not run in this storage-limited turn.

## Fix

- Added `AndroidLibraryDescriptorAncestry.observePrivate`, which performs the same `fstat` directory/inode/link validation and returns device+inode identity without reading `/proc/self/fdinfo`.
- Added `requireDirectChildPrivate`, `requireNamedDirectoryPrivate` and `requireRegularFileInPrivateDirectory`; they preserve no-follow opens, direct-child checks, regular-file type, extent and single-link rules without mount IDs.
- `AndroidDefaultSourceScope` now uses those private variants for its `filesDir` anchor, store directory and marker.
- Strict `observe`, `requireDirectChild`, `requireNamedDirectory`, `requireRegularFileOnMount`, `admit` and `withDerivedAnchor` are unchanged for external/provider and cross-root callers.
- No model, signing, notice, permission or `INTERNET` behavior changed.

## GREEN result

```text
:data:testDebugUnitTest --tests app.pristinepage.data.library.PrivateStoreAncestryPolicyTest
BUILD SUCCESSFUL
tests=2 failures=0 errors=0 skipped=0
```

## Release-package proof (2026-12-10)

The signed release was rebuilt from the private release source and installed on one exclusively claimed LDPlayer API 28 guest (`agent-pristinepage-batch-94ebea5ddec3`, index 1, serial `emulator-5556`). The current on-device installed base APK hash/size is in [`receipts/pull-installed-base.txt`](../release/publication/receipts/pull-installed-base.txt) and matches the retained artifact:

| Artifact | Bytes | SHA-256 |
| --- | ---: | --- |
| Signed AAB | 289,373,190 | `805dd165ad226ff29717eda21e36f7f36228307387290711831ad38c7d67601b` |
| Signed APK | 303,553,941 | `ee101d9a12a76b77caf9c8b9efb5d1c25cff1d08459eb4b660f1c87f5940e658` |

The release package launched (`Status: ok`, 797 ms), opened its private library without any `private_store_open_failed` or `library-failed` entry, imported a synthetic page, saved and reopened the album, selected and retained the UVDoc neural curved correction, exercised the DocQuad neural page detection (four corners returned and accepted), selected the GC neural illumination at Medium, and exported a JPEG whose destination copy was saved and verified. The full detail is in [`receipts/device-evidence.txt`](../release/publication/receipts/device-evidence.txt).

### Release-targeted PrivateSourceScopeTest

The data module's instrumentation test targets its own debuggable test application (`app.pristinepage.debug.test`), so it cannot reproduce the non-debuggable release process. A gated release-proof androidTest build compiled the same check in the app module and produced a test APK targeting `app.pristinepage`:

```text
app.pristinepage.PrivateSourceScopeTest:.
Time: 0,151
OK (1 test)
```

The test calls `ApplicationServices.imports()`, which opens `PrivateImportStore` and constructs `AndroidDefaultSourceScope(context.filesDir)` including the private marker check, then closes the graph. `run-as app.pristinepage id` reports `package not debuggable: app.pristinepage`, and the release package's flags are `HAS_CODE ALLOW_CLEAR_USER_DATA LARGE_HEAP` with no `DEBUGGABLE`. `PrivateSourceScopeTest` is therefore verified in the exact non-debuggable process that failed. Test APK: 859,448 bytes, SHA-256 `7caae0c7079d006e0754f44bdf76ed769128569e170f422b8f26b305dd6efdd1`; receipt [`receipts/release-private-scope-test.txt`](../release/publication/receipts/release-private-scope-test.txt).

### Remaining limits

1. The proof is one synthetic page set on one LDPlayer API 28 emulator; no physical-device, API 26/27, thermal, OEM or performance claim.
2. The GC illumination selection is a release-UI/provider gate. The persisted album recipe after the later save is UVDoc; separate GC inference-fidelity and persisted-GC-recipe evidence is not claimed.
3. No Play Console upload, app-signing enrollment or public distribution was performed.
4. The release-proof androidTest harness changes were local to the test build and are not part of the release artifact; the artifact remains built from the private release source.
5. The API 28 guest remains running under its existing allocation claim at operator direction; the operator will release the host-wide allocation lock and retire index 1 after the export worker's API 26/27 AVD retry finishes. Retirement is an open cleanup item, not a proof blocker.

Host policy test result remains `tests=2 failures=0 errors=0 skipped=0`. The fix does not change
model, signing, notice, permission or `INTERNET` behavior. No push, merge, tag, upload or version
bump was performed.
