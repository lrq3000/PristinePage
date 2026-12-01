package app.pristinepage.library

import app.pristinepage.R
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryStartup.DefaultCopyStatus
import app.pristinepage.data.library.AndroidLibraryStartup.SelectedMoveStatus
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.EmptyLibraryAttemptCheck
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryImportRefusal
import app.pristinepage.data.library.LibraryProviderBusy
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStorageRoutingTest {
    private val active = LibraryActivation("aaaaaaaa-aaaa-4aaa-8aaa-000000000001", 2)

    @Test fun exactActiveFilesResultIsRefusedBeforePreviewAccess() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FScans"
        val location = AndroidLibraryStartup.Location(active, "Scans", false, selectedTreeUri = tree)
        var previews = 0
        val refusal = assertThrows(LibraryImportRefusal::class.java) {
            location.requireDistinctImportSource(tree)
            previews++
        }
        assertEquals(LibraryImportRefusal.Reason.ACTIVE_FOLDER, refusal.reason)
        assertEquals(0, previews)
        location.requireDistinctImportSource(tree.replace("%2FScans", "%2FBackup"))
    }

    @Test fun importRefusalsWithholdReviewAndWriterAndReturnOnlyProvisionalGrantBeforeNotice() = runTest {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FScans"
        val alias = "content://com.android.externalstorage.documents/tree/home%3AScans"
        val backup = "content://com.android.externalstorage.documents/tree/home%3ABackup"
        val location = AndroidLibraryStartup.Location(active, "Scans", false, selectedTreeUri = tree)
        for ((source, reason) in listOf(tree to LibraryImportRefusal.Reason.ACTIVE_FOLDER,
            alias to LibraryImportRefusal.Reason.ACTIVE_FOLDER, backup to LibraryImportRefusal.Reason.IDENTICAL_BACKUP)) {
            val events = mutableListOf<String>()
            val grants = mutableSetOf(tree, "unrelated")
            var review: String? = null
            var writes = 0
            prepareLibraryImport(location, source, currentActivation = { active }, acquire = {
                events += "acquire"
                assertTrue(grants.add(source))
                AutoCloseable { events += "cleanup"; assertTrue(grants.remove(source)) }
            }, inspect = {
                events += "inspect"
                // The platform read supplies the typed physical-alias or exact-content verdict at this boundary.
                throw LibraryImportRefusal(reason)
            }, showReview = { result: String, _ -> review = result }, showNotice = {
                assertEquals(setOf(tree, "unrelated"), grants)
                events += "notice"
                assertEquals(LibraryStorageViewModel.ImportNotice.Refused(reason), it)
            })
            if (review != null) writes++
            assertEquals(null, review)
            assertEquals(0, writes)
            assertEquals(if (source == tree) listOf("notice") else listOf("acquire", "inspect", "cleanup", "notice"), events)
        }
    }

    @Test fun inaccessibleBackupClosesPreviewAndShowsABackupSpecificVerificationNotice() = runTest {
        val location = AndroidLibraryStartup.Location(active, null, false)
        val events = mutableListOf<String>()
        prepareLibraryImport(location, "backup", currentActivation = { active }, acquire = { AutoCloseable { events += "cleanup" } },
            inspect = { throw java.io.IOException("Backup original is unreadable") },
            showReview = { _: Unit, _ -> error("Unverified backup reached review") },
            showNotice = {
                assertEquals(listOf("cleanup"), events)
                assertEquals(LibraryStorageViewModel.ImportNotice.BackupUnverified, it)
                assertEquals(R.string.library_import_backup_unverified, it.messageResource())
                events += "notice"
            })
        assertEquals(listOf("cleanup", "notice"), events)
    }

    @Test fun importPreparationReportsTypedFailuresWithoutBlamingTheBackup() = runTest {
        val location = AndroidLibraryStartup.Location(active, "Scans", false)
        val failures = listOf(
            LibraryProviderBusy() to R.string.library_import_busy,
            RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "library_busy", null)) to
                R.string.library_import_busy,
            RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null)) to
                R.string.library_import_activation_changed,
            RepositoryFailure(OperationError(OperationErrorCode.PERMISSION_LOST, false, "library_reconnect_required", null)) to
                R.string.library_import_reconnect_required,
            RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "library_graph_close_unconfirmed", null)) to
                R.string.library_import_preparation_unavailable,
        )
        for ((failure, message) in failures) {
            val events = mutableListOf<String>()
            prepareLibraryImport(location, "backup", currentActivation = { active },
                acquire = { AutoCloseable { events += "close" } },
                inspect = { throw failure },
                showReview = { _: Unit, _ -> error("An import failure reached review") },
                showNotice = {
                    assertEquals(listOf("close"), events)
                    assertEquals(message, it.messageResource())
                    events += "notice"
                })
            assertEquals(listOf("close", "notice"), events)
        }
    }

    @Test fun failureToAcquirePreviewGrantDoesNotInspectOrBlameTheBackup() = runTest {
        val location = AndroidLibraryStartup.Location(active, "Scans", false)
        val notices = mutableListOf<Int>()
        prepareLibraryImport<AutoCloseable, Unit>(location, "backup", currentActivation = { active },
            acquire = { throw IOException("The platform did not persist the offered grant") },
            inspect = { error("A missing grant reached inspection") },
            showReview = { _, _ -> error("A missing grant reached review") },
            showNotice = { notices += it.messageResource() })
        assertEquals(listOf(R.string.library_import_access_unavailable), notices)
    }

    @Test fun anExceptionalPreviewReleaseStillDeliversTheRefusalAndFinishesItsClaim() = runTest {
        val location = AndroidLibraryStartup.Location(active, "Scans", false)
        val source = "backup"
        val claims = ProvisionalFolderGrants()
        val refusal = LibraryImportRefusal.Reason.IDENTICAL_BACKUP
        val baseline = setOf("active", "unrelated")
        for (releasedBeforeThrow in listOf(true, false)) {
            val persisted = baseline.toMutableSet()
            val events = mutableListOf<String>()
            prepareLibraryImport(location, source, currentActivation = { active }, acquire = {
                val claim = claims.claim(source)
                assertTrue(persisted.add(source))
                AutoCloseable {
                    events += "close"
                    claim.finish {
                        if (releasedBeforeThrow) assertTrue(persisted.remove(source))
                        throw IOException("The platform did not acknowledge the release")
                    }
                }
            }, inspect = { throw LibraryImportRefusal(refusal) },
                showReview = { _: Unit, _ -> error("A refused backup reached review") },
                showNotice = {
                    assertEquals(if (releasedBeforeThrow) baseline else baseline + source, persisted)
                    assertEquals(LibraryStorageViewModel.ImportNotice.Refused(refusal), it)
                    claims.claim(source).finish {}
                    events += "notice"
                })
            assertEquals(listOf("close", "notice"), events)
        }
    }

    @Test fun importDeliveryClosesAnObsoleteGrantWithoutPresentingItsReviewOrNotice() = runTest {
        val location = AndroidLibraryStartup.Location(active, "Scans", false)
        val successor = active.copy(number = active.number + 1)
        for (refused in listOf(false, true)) {
            var displayed = active
            var closed = 0
            prepareLibraryImport(location, "backup", currentActivation = { displayed },
                acquire = { AutoCloseable { closed++ } },
                inspect = {
                    displayed = successor
                    if (refused) throw LibraryImportRefusal(LibraryImportRefusal.Reason.IDENTICAL_BACKUP)
                    "verified preview"
                },
                showReview = { _, _ -> throw AssertionError("An obsolete import reached review") },
                showNotice = { throw AssertionError("An obsolete import reached the new location as a notice") })
            assertEquals(1, closed)
        }
    }

    @Test fun aCurrentVerifiedImportTransfersItsGrantToReview() = runTest {
        val location = AndroidLibraryStartup.Location(active, "Scans", false)
        var closed = 0
        val grant = AutoCloseable { closed++ }
        var reviewed: AutoCloseable? = null
        prepareLibraryImport(location, "backup", currentActivation = { active }, acquire = { grant },
            inspect = { "verified preview" }, showReview = { preview, owner ->
                assertEquals("verified preview", preview)
                reviewed = owner
            }, showNotice = { error("Verified backup was refused") })
        assertEquals(grant, reviewed)
        assertEquals(0, closed)
        checkNotNull(reviewed).close()
        assertEquals(1, closed)
    }

    @Test fun replacingTheLocationForCutoverClearsBothNoticesEvenAtTheSameActivation() {
        val location = AndroidLibraryStartup.Location(active, "Selected scans", false)
        val state = LibraryStorageViewModel.State(location = location,
            importNotice = LibraryStorageViewModel.ImportNotice.Refused(LibraryImportRefusal.Reason.ACTIVE_FOLDER),
            setupAttemptNotice = LibraryStorageViewModel.SetupAttemptNotice.Checked(EmptyLibraryAttemptCheck(1, 3)))
        for (next in listOf(location, location.copy(activation = active.copy(number = active.number + 1), folderLabel = null), null)) {
            val updated = state.withNewLocation(next)
            assertEquals(next, updated.location)
            assertEquals(null, updated.importNotice)
            assertEquals(null, updated.setupAttemptNotice)
        }
    }

    @Test fun identicalBackupHasItsOwnLibraryStorageImportNotice() {
        assertEquals(R.string.library_import_identical_backup, LibraryImportRefusal.Reason.IDENTICAL_BACKUP.messageResource())
    }

    @Test fun aSetupCheckReportsAllBlockedSlotsWithoutBlockingOpenExisting() = runTest {
        val location = AndroidLibraryStartup.Location(active, null, false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = location, moveStatus = SelectedMoveStatus.Clear))
        checkEarlierSetupAttempts(state, active) {
            assertEquals(active, it)
            assertTrue(state.value.busy)
            EmptyLibraryAttemptCheck(0, 4)
        }
        assertEquals(LibraryStorageViewModel.SetupAttemptNotice.Checked(EmptyLibraryAttemptCheck(0, 4)), state.value.setupAttemptNotice)
        assertFalse(state.value.busy)
        assertTrue(state.value.canPickFolder(reconnect = false))
        assertEquals(null, state.value.picker)
        assertEquals(null, state.value.change)
    }

    @Test fun aSetupCheckUsesTheIssuingActivationAndWithholdsAStaleResult() = runTest {
        val original = AndroidLibraryStartup.Location(active, null, false)
        val successor = original.copy(activation = active.copy(number = active.number + 1))
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = original))
        val held = CompletableDeferred<EmptyLibraryAttemptCheck>()
        checkEarlierSetupAttempts(state, successor.activation) { error("A stale action entered the service") }
        val check = launch(start = CoroutineStart.UNDISPATCHED) { checkEarlierSetupAttempts(state, active) { held.await() } }
        state.value = LibraryStorageViewModel.State(location = successor)
        held.complete(EmptyLibraryAttemptCheck(1, 3))
        check.join()
        assertEquals(successor, state.value.location)
        assertEquals(null, state.value.setupAttemptNotice)
    }

    @Test fun aFailedSetupCheckDoesNotReportAnEarlierRelease() = runTest {
        val earlier = LibraryStorageViewModel.SetupAttemptNotice.Checked(EmptyLibraryAttemptCheck(1, 3))
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = AndroidLibraryStartup.Location(active, null, false),
            setupAttemptNotice = earlier))
        checkEarlierSetupAttempts(state, active) { throw java.io.IOException("Private settlement could not be forced") }
        assertEquals(LibraryStorageViewModel.SetupAttemptNotice.Unavailable, state.value.setupAttemptNotice)
        assertFalse(state.value.busy)
    }

    @Test fun anExactRootOrTipRefusalRequiresReconnectEvenIfTheRecordedModesAreStillRetained() {
        val location = AndroidLibraryStartup.Location(active, "Synthetic folder", false)
        assertTrue(location.requiresLibraryReconnect(active))
        assertFalse(location.requiresLibraryReconnect(active.copy(number = 1)))
        assertFalse(location.requiresLibraryReconnect(null))
    }

    @Test fun missingRecordedAccessStillRequiresReconnectAndDoesNotApplyToDefault() {
        val folder = AndroidLibraryStartup.Location(active, "Synthetic folder", true)
        assertTrue(folder.requiresLibraryReconnect(null))
        assertFalse(AndroidLibraryStartup.Location(active, null, false).requiresLibraryReconnect(active))
    }

    @Test fun aLateSettingsReadCannotReplaceTheLocationOfANewerCutover() = runTest {
        val original = AndroidLibraryStartup.Location(active, null, false)
        val successor = AndroidLibraryStartup.Location(active.copy(number = 3), "Synthetic folder", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = original))
        val held = CompletableDeferred<AndroidLibraryStartup.Location>()
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { refreshStorageLocation(state) { held.await() } }
        state.value = state.value.copy(location = successor)
        held.complete(original)
        refresh.join()
        assertEquals(successor, state.value.location)
    }

    @Test fun aLateMoveStatusCannotSupplyRecoveryForAnotherActivation() = runTest {
        val old = AndroidLibraryStartup.Location(active, "First location", false)
        val next = AndroidLibraryStartup.Location(active.copy(number = 3), "Second location", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = old))
        val held = CompletableDeferred<SelectedMoveStatus>()
        val operation = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) {
            refreshStorageLocation(state, readMove = { issued ->
                assertEquals(old.activation, issued)
                held.await()
            }) { old }
        }
        state.value = state.value.copy(location = next, moveStatus = SelectedMoveStatus.Clear)
        held.complete(SelectedMoveStatus.Recoverable(operation))
        refresh.join()
        assertEquals(next, state.value.location)
        assertEquals(SelectedMoveStatus.Clear, state.value.moveStatus)
    }

    @Test fun failedMoveStatusReadNeverReusesAnEarlierClearResult() = runTest {
        val old = AndroidLibraryStartup.Location(active, "Selected location", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = old, moveStatus = SelectedMoveStatus.Clear))
        refreshStorageLocation(state, readMove = { throw java.io.IOException("Private Move status could not be established") }) { old }
        assertEquals(SelectedMoveStatus.Unavailable, state.value.moveStatus)
        assertEquals(old, state.value.location)
    }

    @Test fun unknownPrivateAttemptsAllowOnlyAnExactSameBindingReconnectWithRetainedAccess() = runTest {
        for (read: suspend () -> SelectedMoveStatus in listOf(
            suspend { throw java.io.IOException("An unexplained private stage exists") },
            suspend { SelectedMoveStatus.Unavailable },
        )) {
            val policy = selectedReconnectGrantPolicy(read)
            assertTrue(policy.retainedOnly)
            assertFalse(policy.allowSuccessor)
        }
        val import = selectedReconnectGrantPolicy { SelectedMoveStatus.ImportInterrupted }
        assertTrue(import.retainedOnly)
        assertTrue(import.allowSuccessor)
        assertFalse(selectedReconnectGrantPolicy { SelectedMoveStatus.Clear }.retainedOnly)
    }

    @Test fun defaultLocationShowsRecoverableEmptyDestinationMoveForItsOwnActivation() = runTest {
        val state = MutableStateFlow(LibraryStorageViewModel.State())
        val location = AndroidLibraryStartup.Location(active, null, false)
        var reads = 0
        val pending = SelectedMoveStatus.Recoverable("cccccccc-cccc-4ccc-8ccc-cccccccccccc")
        refreshStorageLocation(state, readMove = { issued ->
            assertEquals(active, issued)
            reads++
            pending
        }) { location }
        assertEquals(location, state.value.location)
        assertEquals(1, reads)
        assertEquals(pending, state.value.moveStatus)
    }

    @Test fun aDismissedDefaultMoveConfirmationCannotBeReusedByANewReviewOfTheSameMove() = runTest {
        val operation = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
        val original = LibraryStorageViewModel.KeepDefaultReview(active, operation)
        val replacement = LibraryStorageViewModel.KeepDefaultReview(active, operation)
        val location = AndroidLibraryStartup.Location(active, null, false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = location,
            moveStatus = SelectedMoveStatus.DefaultRetained(operation), keepDefaultReview = replacement))
        assertFalse(state.value.canConfirmKeepDefault(original))
        assertTrue(state.value.canConfirmKeepDefault(replacement))
        refreshStorageLocation(state, readMove = { SelectedMoveStatus.Clear }) { location }
        assertFalse(state.value.canConfirmKeepDefault(replacement))
        assertEquals(null, state.value.keepDefaultReview)
    }

    @Test fun onlyTheCurrentVerifiedSelectedLocationCanOfferRetirementReview() {
        val location = AndroidLibraryStartup.Location(active, "Selected scans", false,
            selectedRecipeWritable = true, defaultCopy = DefaultCopyStatus.Reviewable)
        val state = LibraryStorageViewModel.State(location = location, moveStatus = SelectedMoveStatus.Clear)
        assertTrue(state.canReviewDefaultRetirement(active))
        assertTrue(state.canReturnToDefault())
        assertFalse(state.canReviewDefaultRetirement(active.copy(number = active.number - 1)))
        assertFalse(state.copy(location = location.copy(needsReconnect = true)).canReviewDefaultRetirement(active))
        assertFalse(state.copy(moveStatus = SelectedMoveStatus.ImportInterrupted).canReviewDefaultRetirement(active))
    }

    @Test fun uncertainOrCompletedRetirementBlocksReturnAndNewCleanupConsent() {
        for (copy in listOf(DefaultCopyStatus.Unconfirmed, DefaultCopyStatus.Removed)) {
            val location = AndroidLibraryStartup.Location(active, "Selected scans", false,
                selectedRecipeWritable = true, defaultCopy = copy)
            val state = LibraryStorageViewModel.State(location = location, moveStatus = SelectedMoveStatus.Clear)
            assertFalse(state.canReturnToDefault())
            assertFalse(state.canReviewDefaultRetirement(active))
        }
    }

    @Test fun lateDefaultImportStatusCannotHideAnUnconfirmedCopyOrReplaceASwitchedLibrary() = runTest {
        val default = AndroidLibraryStartup.Location(active, null, false)
        val next = AndroidLibraryStartup.Location(active.copy(number = active.number + 1), "Another library", false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = default))
        val held = CompletableDeferred<DefaultImportStatus>()
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) {
            refreshStorageLocation(state, readDefaultImport = { issued, _ ->
                assertEquals(default.activation, issued)
                held.await()
            }) { default }
        }
        state.value = state.value.copy(location = next, defaultImportStatus = DefaultImportStatus.Unavailable,
            pendingDefaultImport = LibraryStorageViewModel.PendingDefaultImport(active, "aaaaaaaa-aaaa-4aaa-8aaa-000000000003"))
        held.complete(DefaultImportStatus.Clear)
        refresh.join()
        assertEquals(next, state.value.location)
        assertEquals(DefaultImportStatus.Unavailable, state.value.defaultImportStatus)
        assertTrue(state.value.defaultImportUnconfirmed)
    }

    @Test fun aFailedDefaultImportReadCannotReuseAnEarlierClearResult() = runTest {
        val location = AndroidLibraryStartup.Location(active, null, false)
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = location, defaultImportStatus = DefaultImportStatus.Clear))
        refreshStorageLocation(state, readDefaultImport = { _, _ -> throw java.io.IOException("Import receipt unavailable") }) { location }
        assertEquals(location, state.value.location)
        assertEquals(DefaultImportStatus.Unavailable, state.value.defaultImportStatus)
    }

    @Test fun aSuccessfulLocationRefreshClearsOnlyItsOwnEarlierFailure() = runTest {
        val location = AndroidLibraryStartup.Location(active, null, false)
        val pending = LibraryStorageViewModel.PendingDefaultImport(active, "aaaaaaaa-aaaa-4aaa-8aaa-000000000002")
        for (mutationError in listOf(false, true)) {
            val state = MutableStateFlow(LibraryStorageViewModel.State(error = mutationError, pendingDefaultImport = pending))
            refreshStorageLocation(state) { throw java.io.IOException("The first-use pointer is not ready") }
            assertTrue(state.value.locationRefreshFailed)
            refreshStorageLocation(state) { location }
            assertFalse(state.value.locationRefreshFailed)
            assertEquals(mutationError, state.value.error)
            assertEquals(pending, state.value.pendingDefaultImport)
            assertEquals(location, state.value.location)
        }
    }

    @Test fun retainedDefaultImportStatusAllowsNewConsentOnlyWithNoUnresolvedEvidence() {
        assertTrue(DefaultImportStatus.Clear.permitsAnotherImport)
        assertTrue(DefaultImportStatus.Retained(1, 0).permitsAnotherImport)
        assertFalse(DefaultImportStatus.Retained(1, 1).permitsAnotherImport)
        assertFalse(DefaultImportStatus.Unavailable.permitsAnotherImport)
    }

    @Test fun onlyAnExactPendingOperationReceiptCanResolveTheLiveWarning() = runTest {
        val location = AndroidLibraryStartup.Location(active, null, false)
        val pending = LibraryStorageViewModel.PendingDefaultImport(active, "aaaaaaaa-aaaa-4aaa-8aaa-000000000002")
        val state = MutableStateFlow(LibraryStorageViewModel.State(location = location, pendingDefaultImport = pending))
        refreshDefaultImportStatus(state) { issued, challenge ->
            assertEquals(active, issued)
            assertEquals(pending.operation, challenge)
            DefaultImportStatus.Retained(1, 0, "aaaaaaaa-aaaa-4aaa-8aaa-000000000003")
        }
        assertTrue(state.value.defaultImportUnconfirmed)
        refreshDefaultImportStatus(state) { _, _ -> DefaultImportStatus.Clear }
        assertTrue(state.value.defaultImportUnconfirmed)
        refreshDefaultImportStatus(state) { _, _ -> DefaultImportStatus.Retained(1, 0, pending.operation) }
        assertFalse(state.value.defaultImportUnconfirmed)
        assertEquals(location, state.value.location)
    }
}
