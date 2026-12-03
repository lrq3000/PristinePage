# T-03 Default inventory fixture follow-up

Base `f60600b6`; [CI run 47151486240](https://github.com/lrq3000/PristinePage/actions/runs/47151486240), self-targeted `data-debug-androidTest.apk` SHA-256 `a1eca467d5d4cb2c750c3aeb384773589216d098a3fa35a38e43a28adf2a349c`. The pre-fix API 28 receipt is the RED for three cases. Its `*-committed-stage-proof-instrumentation.txt` and `*-committed-stage-proof-logcat.txt` remain local; they report one pass and four setup failures.

| `DefaultStoreInventoryIntegrationTest` method | Disposition |
|---|---|
| `stageProofRefusesChangedReceiptSealAndReadyProjections` | Fixture path comparison at original line 698; Room had opened. |
| `payloadDescriptorsRequireOneLinkAtOpenAndReadbackAndRefuseReplacementAtEitherName` | Same fixture path comparison; the payload checks had not started. |
| `stageProofRefusesAnAliasedStageAndAnAtelierOwnedCommit` | Same fixture path comparison; the alias and draft-ownership checks had not started. |
| `stageProofRebindsTheCurrentBatchAndTerminalProducer` | `private_store_open_failed` at original `PrivateImportStore.kt:487`, before line 698. The initiating exception is unobserved. |
| `committedIngestDuplicateIsProvedButRetainedAcrossReopenRecoveryAndReplay` | Passed on the historical APK; retain as the positive control. |

Both fixture paths come from the same isolated context. `getDatabasePath` resolves a leaf under the temporary cache fixture; the assertion compared its `File.canonicalPath` (`/data/data/...`) with the SQLite-reported open spelling (`/data/user/0/...`). [Android 9 init](https://android.googlesource.com/platform/system/core/+/android-9.0.0_r1/rootdir/init.rc) links `/data/user/0` to `/data/data`; [`SQLiteOpenHelper`](https://android.googlesource.com/platform/frameworks/base/+/android-9.0.0_r1/core/java/android/database/sqlite/SQLiteOpenHelper.java) supplies the context's database file and [`SQLiteDatabase.getPath()`](https://android.googlesource.com/platform/frameworks/base/+/android-9.0.0_r1/core/java/android/database/sqlite/SQLiteDatabase.java) returns its configured path. The corrected fixture passes its real root to the proof body and requires the exact database name, real regular files and physical identity of both the fixture parent directory and the database. A parent alias can pass; an unrelated same-byte database or an outside hard link cannot. The committed-stage proof bodies and production open path are unchanged.

**Separate open failure.** The log within the rebinding test contains the mapped error and no initiating throwable or framework SQLite diagnostic. `openStore` discards the cause of an ordinary `Exception`; a direct `NoClassDefFoundError` would be rethrown, and the `LiveData` diagnostics were logged during the earlier passing test. A focused Windows JVM probe compiled the actual `DefaultSourceScope` and supplied a recycled directory key with a different marker key. It reproduced `IOException("The Default source marker changed")` with real file channels; same-marker reopen and a fresh directory key passed. `AndroidDefaultSourceScope` keys its process-lifetime pool on the directory device/inode, and the fixture deletes each temporary tree while keeping the process alive. This makes inode reuse a plausible separate setup cause. The guest receipt has no directory/marker identity trace, so the probe establishes neither that reuse occurred nor that the production store is defective.

**Host RED/GREEN.** With the exact Kotlin fixture assertion compiled by cached Kotlin 2.3.21 and a Windows directory junction substituting for the Android parent symlink, the former comparison failed for an existing same-file alias. The corrected assertion passed that alias and rejected both a separate same-byte file and a hard link outside the fixture parent. The persisted Android regression uses a real parent symlink. All eight existing `DefaultSourceScopeTest` JVM cases and all eight cases from `python -B -m unittest discover -s validation/storage -p test_default_store_inventory.py` passed. Host scratch teardown was checked. The Android test class was not built or run in this follow-up.

## Exact next Android checks

Two admissions remain: (1) a bounded diagnostic on the already installed original APK with a scoped Java debugger on the instrumentation process, and (2) a separately built, verified and authorized data-only successor for GREEN. In either admission use the shared allocator, reverify the released API 28 guest and serial, preserve the ordinary app and data, verify installed test APK hash and self-target runner, and verify shutdown/release. The original, unchanged APK cannot run the new fixture assertion.

Use the same five-method batch in one process for the diagnostic, because isolating the rebinding case could hide directory-key reuse across cases. In PowerShell, `$adb` is the approved ADB executable and `$serial` the newly verified LDPlayer serial:

```powershell
$class = 'app.pristinepage.data.DefaultStoreInventoryIntegrationTest'
$cases = @(
  'committedIngestDuplicateIsProvedButRetainedAcrossReopenRecoveryAndReplay',
  'stageProofRefusesAnAliasedStageAndAnAtelierOwnedCommit',
  'stageProofRebindsTheCurrentBatchAndTerminalProducer',
  'stageProofRefusesChangedReceiptSealAndReadyProjections',
  'payloadDescriptorsRequireOneLinkAtOpenAndReadbackAndRefuseReplacementAtEitherName'
)
$filter = ($cases | ForEach-Object { "$class#$_" }) -join ','
$runner = 'app.pristinepage.debug.test/androidx.test.runner.AndroidJUnitRunner'
# Original APK diagnosis: attach to the verified waiting instrumentation PID.
& $adb -s $serial shell am instrument -w -r -e debug true -e class $filter $runner
# Corrected successor only: run the proof cases and the new path witness.
& $adb -s $serial shell am instrument -w -r -e class "$filter,$class#fixtureDatabaseAllowsParentAliasButRefusesDifferentCatalogOrLocation" $runner
```

In the diagnostic, break in `PrivateImportStore.openStore` at the catch before cleanup/mapping (original line 483) and record the initiating exception's class, message and stack. If it is the marker-change refusal, correlate both consecutive fixtures' directory keys and marker keys before teardown through `AndroidDefaultSourceScope`/`DefaultSourceScope.enter`. An unchanged retry that passes cannot identify the original cause. For GREEN, require all six expected runner cases to finish without failure or skip; the four previously blocked proof bodies must run, including the late-change checkpoints and the existing exact row/file preservation checks. Keep the four committed-stage results and the fourth failure's classification open until there is native evidence.
