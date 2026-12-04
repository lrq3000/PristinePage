# U-04 / FR-17 — batch persistence corrections

The isolated implementation used the reviewed `fd8725214b99c4b46e85becdf0141e7ce343f871` (0.10.3, Android code 28) as its exact baseline. The independent report was read in the review worktree; it was not rewritten. `main` advanced separately during this assignment; the worker did not update its reviewed baseline.

## Finding-to-regression map

1. **Title bytes:** Done and recipe Undo use the same revision-only conditional update as single-page save and roll back if it affects zero rows. The two transaction regressions in [`BatchRecipeTest`](../../data/src/test/kotlin/app/pristinepage/data/BatchRecipeTest.kt) failed because the old full-row path committed despite the simulated conditional refusal; both pass with all prior history/ownership intact. [`RoomRepositoryIntegrationTest#batchDoneAndSavedUndoPreserveExactRenamedTitleBytes`](../../data/src/androidTest/kotlin/app/pristinepage/data/RoomRepositoryIntegrationTest.kt) creates a doubled leading U+FEFF by the supported rename, asserts raw UTF-8 hex immediately after Done and Undo and after Room reopen, and checks both page revisions and the album revision. Android binding behavior was not executed in this worker.
2. **Removed draft member:** before inspecting a page, the repository checks the captured album revision inside that same membership snapshot; the final transaction still checks it. `removalBeforeBatchPreflightReportsTheNewAlbumRevision` and `removalBetweenPagePreflightsReportsTheNewAlbumRevision` were RED with `INVALID_INPUT/page_not_active` instead of `Conflict(2)` after an actual repository removal. Both are GREEN. Same-revision duplicate, foreign, and validly removed rows still reject as invalid input. `removedBatchMemberConflictsWithoutCreatingBatchHistoryOnRoom` is the Android storage witness. [`BatchEditViewModelTest#removedPageRetainsBothDraftsAndRequiresExplicitAlbumReadback`](../../app/src/test/kotlin/app/pristinepage/editor/BatchEditViewModelTest.kt) is the owner control: keep both drafts, fence repeat Done, and have Check album report changed membership without a mutation. It passed before and after the repository correction with a supplied conflict.
3. **Previous confirmed Undo:** Cancel and four turns followed by net-no-op Done were RED because the first token disappeared. Both now preserve it, and one press restores both first-batch pages at new revisions; another press does not call the repository. An additional RED showed that entering via the pre-save overview during refresh also lost the confirmed token. That case is GREEN. The token is retained only for the same album and activation, displayed only at its exact confirmed revision, and the callback captures that exact token.
4. **Undelivered result:** three owner regressions were RED: cancellation before or after a Done write left startup marked complete, and cancellation after saved Undo did not withdraw the token or give an unconfirmed notice. The owner now marks uncertainty and synchronously invalidates the issuing activation's startup pass before propagating cancellation. The tests verify explicit readback, no repeated mutation or success hint, and a fresh same-process startup pass. The Room tests `canceledDoneAfterRoomCommitReopensWithEveryEditedPageAndOneUndo`, `canceledSavedUndoAfterRoomCommitReopensWithRestoredPagesAndConsumedToken`, and `cancellationBeforeEitherRecipeMutationLeavesRoomRowsUnchanged` inject at the real transaction boundary and check persisted outcomes. [`ApplicationCompositionTest#canceledBatchDeliveryReconcilesCommittedDoneAndUndoInTheSameProcess`](../../app/src/androidTest/kotlin/app/pristinepage/ApplicationCompositionTest.kt) wraps real Default-library mutations, withholds delivery, and checks real accepted rows and the retained owner's notification behavior. This is a deterministic coroutine fault, not OS process death.

## Verification commands and results

Gradle ran from the worker on Windows with the already extracted Gradle 9.3.1, JBR 21.0.8, installed SDK 37.0, the existing writable Gradle home and the retained read-only Gradle dependency cache. `ANDROID_USER_HOME` and Gradle scratch were worker-local; `ANDROID_SDK_HOME` was unset. The standard r28c OCR stage was copied from retained local inputs and the worker's copy passed `python -B validation/providers/prepare_ocr_local_app.py validation/raw/providers/ocr-app-standard-r28c`. No dependencies were acquired. `gradle.bat` below is the extracted pinned executable; the ignored `validation/raw/u04-fr17-fixes/run-gradle.ps1` records its full path, local environment and storage guards.

```powershell
# Initial standard-cache baseline attempt — exit 1 during JVM test dependency resolution.
gradle.bat --offline --no-daemon --console=plain --max-workers=3 --dependency-verification=strict :data:testDebugUnitTest --tests '*BatchRecipeTest' :data:compileDebugAndroidTestKotlin

# Read-only cache attached, before behavior fixes — exit 1 for the standard JVM tasks; production and data Android test Kotlin compiled.
gradle.bat --offline --no-daemon --console=plain --max-workers=3 --dependency-verification=strict --continue :data:compileDebugKotlin :data:compileDebugAndroidTestKotlin :data:testDebugUnitTest --tests '*BatchRecipeTest' :app:compileDebugKotlin :app:testDebugUnitTest --tests '*BatchEditViewModelTest'

# Corrected candidate, including lint/assemble attempts — exit 1 for missing offline inputs; data Android test Kotlin compiled.
gradle.bat --offline --no-daemon --console=plain --max-workers=3 --dependency-verification=strict --continue :data:compileDebugAndroidTestKotlin :data:assembleDebug :app:compileDebugAndroidTestKotlin :app:lintDebug :data:lintDebug :app:compileDebugKotlin :data:testDebugUnitTest --tests '*BatchRecipeTest' --tests '*DocumentCancellationTest' :app:testDebugUnitTest --tests '*BatchEditSessionTest' --tests '*BatchEditViewModelTest'

# Final exact source — exit 0 in 22 s; app compiler and runtime classes JAR executed, data Android test output up-to-date from the preceding compile.
gradle.bat --offline --no-daemon --console=plain --max-workers=3 --dependency-verification=strict --continue :data:compileDebugAndroidTestKotlin :app:compileDebugKotlin :app:bundleDebugClassesToRuntimeJar
```

The standard JVM tasks lacked locked `kotlin-test-junit:2.3.21` and `kotlinx-coroutines-test` (data `1.10.2`, app `1.11.0`). Lint and AAR assembly were blocked on `com.android.tools.lint:lint-gradle:32.1.1`; app Android test compilation stopped on `androidx.compose.ui:ui-test-junit4:1.10.6`. The application runtime classes JAR is not an assembled APK. No debug signing or APK packaging requiring signing was attempted.

The local fallback directly invokes cached Kotlin 2.3.21 and JUnit 4.13.2 against the Gradle-compiled production modules. In temporary copies only, it aliases `runTest` to `runBlocking` for the legacy `BatchRecipeTest`, `DocumentCancellationTest` and `BatchEditSessionTest`; none uses virtual time. The new owner suite runs unchanged. An initial direct app run also lacked the generated `R.jar`; adding the actual resource JAR removed those harness failures before counting RED. These results cover the named cases, not the normal Gradle JVM graph or a whole-project suite.

```powershell
python -B validation/raw/u04-fr17-fixes/run-focused-host.py red data              # 22 total, 4 intended failures
python -B validation/raw/u04-fr17-fixes/run-focused-host.py red-r-class app       # 25 total, 5 intended failures
python -B validation/raw/u04-fr17-fixes/run-focused-host.py green data            # 22 passed
python -B validation/raw/u04-fr17-fixes/run-focused-host.py green app             # 25 passed before the older-overview regression
python -B validation/raw/u04-fr17-fixes/run-focused-host.py red-prior-overview app # 26 total, 1 intended failure
python -B validation/raw/u04-fr17-fixes/run-focused-host.py final app              # 26 passed
python -B validation/raw/u04-fr17-fixes/run-focused-host.py final-pinned app-android # exit 0, direct compile of ApplicationCompositionTest
# Working directory: validation/storage
python -B -m unittest -q test_document_catalog_bounds test_editable_page_bounds  # 21 passed
```

The final host evidence is **48 focused JVM cases and 21 SQLite cases passed**. Five added data instrumentation methods and the app composition method are present in compiled classes (`javap`); zero Android tests ran. Logs, command files and before/after growth reports are retained locally under `validation/raw/u04-fr17-fixes/`. The scoped footprint after the final Gradle run was 486,681,305 logical bytes, including the verified OCR stage and warm outputs. Preflight/postflight passed each batch, with 8 GiB minimum after each; final Gradle run went from 13,864,325,120 to 13,855,866,880 free bytes. No files remained in the four Gradle invocation scratch roots after exit; small independent direct-compiler outputs and transcripts were retained for evidence. No APK copy or active worker process remained at handoff.

## Handoff

- Independent re-review: check the per-page preflight snapshot and final CAS symmetry, the two conditional row counts and rollback, exact album/activation/revision presentation plus no-write exits, and invalidation/notice behavior before cancellation propagates. Check the real-commit injection against the named durable row assertions.
- Native verifier: on the exact authorized integrated build, execute the five added Room test methods, the app composition cancellation test and the normal FR-17 album journey. Include actual **Check album** after removal, and use the album's saved Undo after a second batch exits by both Cancel and net-no-op Done. Preserve current-build build and runtime evidence separately.
- Remaining: standard Gradle JVM/lint/assembly and full app instrumentation compilation need their exact approved cached inputs. Native UI, process death, accessibility, physical performance, U-01 neural behavior and release acceptance remain open. No schema, dependency, version or signing configuration changed.
