package app.pristinepage.library

import android.content.Context
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.pristinepage.ApplicationServices
import app.pristinepage.R
import app.pristinepage.data.library.AndroidLibraryStartup
import app.pristinepage.data.library.AndroidLibraryStartup.DefaultCopyStatus
import app.pristinepage.data.library.AndroidLibraryStartup.DefaultRetirementReview
import app.pristinepage.data.library.AndroidLibraryStartup.SelectedMoveStatus
import app.pristinepage.data.library.DefaultFolderImportPreview
import app.pristinepage.data.library.DefaultImportStatus
import app.pristinepage.data.library.EmptyLibraryAttemptCheck
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryImportRefusal
import app.pristinepage.data.library.LibraryProviderBusy
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.library.LibraryStorageViewModel.ImportNotice
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One foreground selection and one confirmation. A picker result alone never changes the active pointer. */
internal class LibraryStorageViewModel(context: Context, private val services: ApplicationServices,
    private val onDefaultMoveSettled: (LibraryActivation) -> Unit,
) : ViewModel() {
    private val app = context.applicationContext
    enum class Action { CHANGE, RECONNECT, IMPORT }
    data class Picker(val gate: LibraryBackupConfirmation, val ticket: LibraryBackupConfirmation.Ticket, val action: Action)
    sealed interface Prepared {
        data class ChangeFolder(val preview: AndroidLibraryStartup.FolderPreview) : Prepared
        data class ImportFolder(val preview: AndroidLibraryStartup.SelectedImportPreview) : Prepared
        data class DefaultImportFolder(val preview: DefaultFolderImportPreview) : Prepared
        data class MoveFolder(val preview: AndroidLibraryStartup.SelectedMovePreview) : Prepared
        data class DefaultMoveToPopulated(val preview: AndroidLibraryStartup.DefaultPopulatedMovePreview) : Prepared
        data class MoveToEmpty(val preview: AndroidLibraryStartup.FolderPreview.Empty) : Prepared
    }
    class Review(val issuing: LibraryActivation, val active: String?, val picked: String, val prepared: Prepared,
        private val grant: LibraryFolderGrantHandoff.PreviewGrant) : AutoCloseable {
        fun asMove(preview: AndroidLibraryStartup.SelectedMovePreview) =
            Review(issuing, active, picked, Prepared.MoveFolder(preview), grant)

        fun asDefaultPopulatedMove(preview: AndroidLibraryStartup.DefaultPopulatedMovePreview) =
            Review(issuing, active, picked, Prepared.DefaultMoveToPopulated(preview), grant)
        fun asMoveToEmpty(preview: AndroidLibraryStartup.FolderPreview.Empty) =
            Review(issuing, active, picked, Prepared.MoveToEmpty(preview), grant)
        fun retainGrant() = grant.retain()
        fun dispose() = grant.dispose()
        override fun close() = grant.close()
    }
    /** A null successor still fences the old presentation; reload must resolve the durable outcome. */
    data class Change(val old: LibraryActivation, val current: LibraryActivation?)
    data class PendingDefaultImport(val issuedAt: LibraryActivation, val operation: String)
    class KeepDefaultReview(val issuedAt: LibraryActivation, val operation: String)
    sealed interface SetupAttemptNotice {
        data class Checked(val result: EmptyLibraryAttemptCheck) : SetupAttemptNotice
        data object Unavailable : SetupAttemptNotice
    }

    sealed interface ImportNotice {
        data class Refused(val reason: LibraryImportRefusal.Reason) : ImportNotice
        data object BackupUnverified : ImportNotice
        enum class Unavailable : ImportNotice { BUSY, ACTIVATION_CHANGED, RECONNECT_REQUIRED, SOURCE_ACCESS, PREPARATION }
    }

    data class State(val location: AndroidLibraryStartup.Location? = null, val picker: Picker? = null,
        val review: Review? = null, val returnReview: Boolean = false, val busy: Boolean = false, val error: Boolean = false,
        val change: Change? = null, val moveStatus: SelectedMoveStatus = SelectedMoveStatus.Unavailable,
        val pendingDefaultImport: PendingDefaultImport? = null, val defaultImportStatus: DefaultImportStatus = DefaultImportStatus.Unavailable,
        val locationRefreshFailed: Boolean = false, val keepDefaultReview: KeepDefaultReview? = null,
        val retirementReview: DefaultRetirementReview? = null, val retirementNotice: Int? = null,
        val importNotice: ImportNotice? = null,
        val setupAttemptNotice: SetupAttemptNotice? = null,
    ) {
        val defaultImportUnconfirmed: Boolean get() = pendingDefaultImport != null

        fun withNewLocation(replacement: AndroidLibraryStartup.Location?): State =
            copy(location = replacement, importNotice = null, setupAttemptNotice = null)

        fun canPickFolder(reconnect: Boolean) = reconnect || moveStatus == SelectedMoveStatus.Clear

        fun canCheckSetupAttempts(issuedAt: LibraryActivation): Boolean =
            location?.activation == issuedAt && !busy && picker == null && review == null && !returnReview &&
                keepDefaultReview == null && retirementReview == null && change == null

        fun eligibleToKeepDefault(issuedAt: LibraryActivation, operation: String): Boolean =
            location?.activation == issuedAt && location.folderLabel == null && !locationRefreshFailed &&
                moveStatus.defaultMoveToKeep() == operation && !busy && review == null && picker == null && !returnReview

        fun canConfirmKeepDefault(reopened: KeepDefaultReview): Boolean =
            keepDefaultReview === reopened && eligibleToKeepDefault(reopened.issuedAt, reopened.operation)

        fun canReturnToDefault(): Boolean =
            location?.folderLabel != null && location.defaultCopy in setOf(DefaultCopyStatus.Retained, DefaultCopyStatus.Reviewable) &&
                !locationRefreshFailed && moveStatus == SelectedMoveStatus.Clear && !busy && review == null &&
                picker == null && retirementReview == null

        fun canReviewDefaultRetirement(issuedAt: LibraryActivation): Boolean {
            val selected = location ?: return false
            return canReturnToDefault() && selected.activation == issuedAt && selected.defaultCopy == DefaultCopyStatus.Reviewable &&
                selected.selectedRecipeWritable && !selected.needsReconnect && !returnReview
        }

        fun canConfirmDefaultRetirement(rendered: DefaultRetirementReview): Boolean =
            retirementReview === rendered && copy(retirementReview = null).canReviewDefaultRetirement(rendered.issuedAt)
    }
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            refreshStorageLocation(current, services::selectedMoveStatus, services::defaultImportStatus, services::existingStorageLocation)
        }
    }

    fun checkDefaultImportStatus() {
        viewModelScope.launch { refreshDefaultImportStatus(current, services::defaultImportStatus) }
    }

    fun checkEarlierSetupAttempts(issuedAt: LibraryActivation) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            checkEarlierSetupAttempts(current, issuedAt, services::checkEarlierSetupAttempts)
        }
    }

    fun pick(action: Action) {
        val state = current.value
        val location = state.location ?: return
        if (state.busy || state.review != null || state.picker != null || state.retirementReview != null) return
        if (!state.canPickFolder(reconnect = action == Action.RECONNECT)) return
        val gate = LibraryBackupConfirmation()
        if (action == Action.IMPORT && !state.permitsImport(location)) return
        current.value = state.copy(picker = Picker(gate, checkNotNull(gate.confirm(location.activation)), action), error = false,
            importNotice = null, setupAttemptNotice = null)
    }

    fun pickerUnavailable(picker: Picker) {
        if (current.value.picker !== picker) return
        picker.gate.cancel(picker.ticket)
        current.value = current.value.copy(picker = null, error = true)
    }

    suspend fun mayLaunch(picker: Picker): Boolean {
        if (current.value.picker !== picker || !picker.gate.awaitsLaunch(picker.ticket)) return false
        val verified = try { services.storageLocation().activation }
        catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        if (current.value.picker !== picker || !picker.gate.awaitsLaunch(picker.ticket)) return false
        if (verified == picker.ticket.issuedAt) return true
        pickerUnavailable(picker)
        refresh()
        return false
    }

    fun accept(delivery: LibraryBackupPickerRegistration.Delivery) {
        val picker = current.value.picker
        if (picker?.ticket !== delivery.ticket || !delivery.isPending()) { delivery.cancel(); return }
        val picked = delivery.selection as? LibraryFolderPickerContract.Picked
        current.value = current.value.copy(picker = null, busy = picked != null, error = picked == null &&
            delivery.selection != LibraryFolderPickerContract.Canceled)
        if (picked == null) { delivery.cancel(); return }
        viewModelScope.launch {
            var grant: LibraryFolderGrantHandoff.PreviewGrant? = null
            val replacingPointer = AtomicBoolean()
            try {
                val location = services.storageLocation()
                if (!delivery.consume(location.activation)) return@launch
                if (picker.action == Action.IMPORT) {
                    prepareLibraryImport(location, picked.uri.toString(), currentActivation = { current.value.location?.activation }, acquire = {
                        LibraryFolderGrantHandoff(app).previewGrant(picked, writable = false)
                    }, inspect = { acquired ->
                        val destination = checkNotNull(AndroidLibraryTreeReadLabel.forUri(acquired.tree))
                        val preview = if (location.folderLabel == null) {
                            Prepared.DefaultImportFolder(services.inspectDefaultFolderImport(location.activation, acquired.tree))
                        } else Prepared.ImportFolder(services.inspectSelectedImport(location.activation, acquired.tree))
                        destination to preview
                    }, showReview = { (destination, preview), acquired ->
                        current.value = current.value.copy(review = Review(location.activation, location.folderLabel, destination, preview, acquired))
                    }, showNotice = { notice ->
                        current.value = current.value.copy(importNotice = notice)
                    })
                    return@launch
                }
                val destination = checkNotNull(AndroidLibraryTreeReadLabel.forUri(picked.uri))
                // Register the provisional grant inside IO before dispatch can lose its cleanup owner.
                val reconnectPolicy = if (picker.action == Action.RECONNECT) {
                    selectedReconnectGrantPolicy { services.selectedMoveStatus(location.activation) }
                } else null
                withContext(Dispatchers.IO) {
                    grant = LibraryFolderGrantHandoff(app).previewGrant(picked, writable = picker.action != Action.IMPORT,
                        retainedOnly = reconnectPolicy?.retainedOnly == true)
                }
                val acquired = checkNotNull(grant)
                if (picker.action == Action.RECONNECT) {
                    services.reconnectLibrary(location.activation, acquired.tree, acquired.alreadyHeldRequestedModes,
                        allowSuccessor = checkNotNull(reconnectPolicy).allowSuccessor, beforePointerReplace = {
                        // An uncertain pointer swap may already rely on the reintroduced exact grant.
                        acquired.retain()
                        replacingPointer.set(true)
                    }) { observed ->
                        acquired.retain()
                        current.value = current.value.withNewLocation(observed).copy(change = Change(location.activation, observed.activation),
                            moveStatus = SelectedMoveStatus.Unavailable)
                    }
                } else {
                    val preview = Prepared.ChangeFolder(services.inspectLibraryFolder(location.activation, acquired.tree))
                    current.value = current.value.copy(review = Review(location.activation, location.folderLabel, destination, preview, acquired))
                    grant = null
                }
            } catch (canceled: CancellationException) {
                if (replacingPointer.get()) reportUnconfirmedCutover(picker.ticket.issuedAt)
                throw canceled
            }
            catch (_: Exception) {
                if (replacingPointer.get()) reportUnconfirmedCutover(picker.ticket.issuedAt)
                else current.value = current.value.copy(error = true)
            }
            finally {
                try {
                    withContext(NonCancellable + Dispatchers.IO) {
                        try { grant?.close() }
                        catch (_: Exception) { /* Do not retry uncertain grant cleanup. */ }
                    }
                } finally {
                    delivery.cancel()
                    current.value = current.value.copy(busy = false)
                }
            }
        }
    }

    private fun reportUnconfirmedCutover(issuing: LibraryActivation) {
        // Do not wait for a best-effort readback to invalidate the old graph. Its ordinary reopen checks the exact durable selection.
        current.value = current.value.withNewLocation(null).copy(error = true, change = Change(issuing, current = null),
            moveStatus = SelectedMoveStatus.Unavailable)
    }

    private fun reportUnconfirmedDefaultImport(preview: DefaultFolderImportPreview) {
        // No switch was requested. Refresh this same library instead of reporting that a different root may be active.
        current.value = current.value.copy(error = false, pendingDefaultImport = PendingDefaultImport(preview.issuedAt, preview.operationId),
            change = Change(preview.issuedAt, current = preview.issuedAt), defaultImportStatus = DefaultImportStatus.Unavailable)
    }

    fun cancelReview(rendered: Review? = current.value.review) {
        val review = rendered?.takeIf { current.value.review === it } ?: return
        current.value = current.value.copy(review = null, busy = true)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { withContext(NonCancellable + Dispatchers.IO) { review.close() } }
            catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { current.value = current.value.copy(error = true) }
            finally { current.value = current.value.copy(busy = false) }
        }
    }

    fun confirm(review: Review) {
        if (current.value.review !== review) return
        current.value = current.value.copy(review = null, busy = true, error = false)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val cutoverMayHaveWritten = AtomicBoolean()
            val importMayHaveWritten = AtomicBoolean()
            val defaultImport = (review.prepared as? Prepared.DefaultImportFolder)?.preview
            try {
                fun publish(observed: AndroidLibraryStartup.Location, next: LibraryActivation) {
                    current.value = current.value.withNewLocation(observed).copy(change = Change(review.issuing, next),
                        moveStatus = SelectedMoveStatus.Unavailable, defaultImportStatus = DefaultImportStatus.Unavailable)
                }
                val next = when (val prepared = review.prepared) {
                    // A simple folder switch retains its grant at pointer replacement; a Move retains it before its first provider mutation.
                    is Prepared.ChangeFolder -> services.selectLibraryFolder(review.issuing, prepared.preview, review::retainGrant)
                    is Prepared.ImportFolder -> {
                        services.importIntoSelected(prepared.preview, beforeProviderMutation = { cutoverMayHaveWritten.set(true) }) {
                            publish(it, it.activation)
                        }
                        return@launch
                    }
                    is Prepared.DefaultImportFolder -> services.importIntoDefaultFolder(prepared.preview) { importMayHaveWritten.set(true) }
                    is Prepared.MoveFolder -> services.confirmSelectedMove(prepared.preview) {
                        review.retainGrant()
                        cutoverMayHaveWritten.set(true)
                    }
                    is Prepared.DefaultMoveToPopulated -> {
                        services.confirmDefaultPopulatedMove(prepared.preview, retainDestination = {
                            review.retainGrant()
                            cutoverMayHaveWritten.set(true)
                        }) { publish(it, it.activation) }
                        return@launch
                    }
                    is Prepared.MoveToEmpty -> {
                        services.confirmEmptyMove(review.issuing, prepared.preview, retainDestination = {
                            review.retainGrant()
                            cutoverMayHaveWritten.set(true)
                        }) { publish(it, it.activation) }
                        return@launch
                    }
                }
                val observed = services.storageLocation()
                if ((cutoverMayHaveWritten.get() || defaultImport != null) && (observed.activation != next || observed.needsReconnect)) {
                    throw IOException("The changed library could not be confirmed for this presentation")
                }
                publish(observed, next)
            } catch (canceled: CancellationException) {
                if (cutoverMayHaveWritten.get()) reportUnconfirmedCutover(review.issuing)
                else if (importMayHaveWritten.get()) reportUnconfirmedDefaultImport(checkNotNull(defaultImport))
                throw canceled
            }
            catch (_: Exception) {
                if (cutoverMayHaveWritten.get()) {
                    reportUnconfirmedCutover(review.issuing)
                    return@launch
                }
                if (importMayHaveWritten.get()) {
                    reportUnconfirmedDefaultImport(checkNotNull(defaultImport))
                    return@launch
                }
                val observed = try { services.storageLocation() } catch (canceled: CancellationException) { throw canceled }
                catch (_: Exception) { null }
                val latest = current.value
                current.value = (if (observed != null) latest.withNewLocation(observed) else latest).copy(error = true,
                    change = observed?.activation?.takeUnless { it == review.issuing }?.let { Change(review.issuing, it) },
                    moveStatus = SelectedMoveStatus.Unavailable)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    try { review.close() } catch (_: Exception) { /* Preserve all pre-existing grants. */ }
                }
                current.value = current.value.copy(busy = false)
            }
        }
    }

    fun reviewMove(review: Review) {
        val state = current.value
        if (state.review !== review) return
        val target = (review.prepared as? Prepared.ChangeFolder)?.preview ?: return
        if (!state.canReviewMove(review)) return
        if (target is AndroidLibraryStartup.FolderPreview.Empty) {
            current.value = state.copy(review = review.asMoveToEmpty(target), error = false)
            return
        }
        current.value = state.copy(review = null, busy = true, error = false)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var transferred = false
            try {
                val existing = (target as AndroidLibraryStartup.FolderPreview.Existing).token
                val next = if (review.active == null) review.asDefaultPopulatedMove(services.inspectDefaultPopulatedMove(existing))
                    else review.asMove(services.inspectSelectedMove(existing))
                currentCoroutineContext().ensureActive()
                current.value = current.value.copy(review = next)
                transferred = true
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { current.value = current.value.copy(error = true, moveStatus = SelectedMoveStatus.Unavailable) }
            finally {
                if (!transferred) withContext(NonCancellable + Dispatchers.IO) {
                    try { review.close() } catch (_: Exception) { /* Do not retry an uncertain permission release. */ }
                }
                current.value = current.value.copy(busy = false)
            }
        }
    }

    fun recoverMove(issuedAt: LibraryActivation, operation: String) {
        val state = current.value
        val location = state.location ?: return
        val recovery = state.moveStatus as? SelectedMoveStatus.Recoverable ?: return
        if (location.activation != issuedAt || recovery.operation != operation || location.needsReconnect ||
            state.busy || state.review != null || state.picker != null || state.returnReview) return
        current.value = state.copy(busy = true, error = false)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val activation = services.recoverSelectedMove(issuedAt, operation)
                    ?: throw IOException("The confirmed Move is no longer recoverable")
                val observed = services.storageLocation()
                if (observed.activation != activation || observed.needsReconnect) {
                    throw IOException("The recovered library could not be confirmed for this presentation")
                }
                current.value = current.value.withNewLocation(observed).copy(change = Change(location.activation, activation),
                    moveStatus = SelectedMoveStatus.Unavailable)
            } catch (canceled: CancellationException) {
                reportUnconfirmedCutover(location.activation)
                throw canceled
            } catch (_: Exception) {
                reportUnconfirmedCutover(location.activation)
            } finally { current.value = current.value.copy(busy = false) }
        }
    }

    fun reviewKeepDefault(issuedAt: LibraryActivation, operation: String) {
        val state = current.value
        if (state.keepDefaultReview == null && state.eligibleToKeepDefault(issuedAt, operation)) {
            current.value = state.copy(keepDefaultReview = KeepDefaultReview(issuedAt, operation))
        }
    }

    fun dismissKeepDefault(review: KeepDefaultReview) {
        val state = current.value
        if (state.keepDefaultReview === review) current.value = state.copy(keepDefaultReview = null)
    }

    fun keepDefaultAfterMove(review: KeepDefaultReview) {
        val state = current.value
        if (!state.canConfirmKeepDefault(review)) return
        current.value = state.copy(busy = true, error = false, keepDefaultReview = null)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                services.keepDefaultAfterMove(review.issuedAt, review.operation)
                onDefaultMoveSettled(review.issuedAt)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                current.value = current.value.copy(error = true)
            } finally {
                current.value = current.value.copy(busy = false, moveStatus = SelectedMoveStatus.Unavailable)
            }
        }
    }

    fun acknowledge(change: Change) {
        if (current.value.change == change) current.value = current.value.copy(change = null)
    }

    fun reviewDefault() {
        val state = current.value
        if (state.canReturnToDefault()) {
            current.value = state.copy(returnReview = true)
        }
    }

    fun cancelDefaultReview() { current.value = current.value.copy(returnReview = false) }

    fun returnToDefault() {
        val state = current.value
        val before = state.location ?: return
        if (!state.returnReview || !state.canReturnToDefault()) return
        current.value = state.copy(returnReview = false, busy = true, error = false)
        viewModelScope.launch {
            try {
                val next = services.returnToDefaultLibrary(before.activation)
                val observed = services.storageLocation()
                current.value = current.value.withNewLocation(observed).copy(change = Change(before.activation, next),
                    moveStatus = SelectedMoveStatus.Unavailable, defaultImportStatus = DefaultImportStatus.Unavailable)
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { current.value = current.value.copy(error = true) }
            finally { current.value = current.value.copy(busy = false) }
        }
    }

    fun reviewDefaultRetirement(issuedAt: LibraryActivation) {
        val before = current.value
        if (!before.canReviewDefaultRetirement(issuedAt)) return
        current.value = before.copy(busy = true, retirementNotice = null)
        viewModelScope.launch {
            try {
                val review = services.prepareDefaultRetirement(issuedAt)
                val active = current.value
                if (active.copy(busy = false).canReviewDefaultRetirement(issuedAt)) {
                    current.value = active.copy(retirementReview = review)
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                current.value = current.value.copy(retirementNotice = R.string.library_default_copy_kept)
            } finally {
                current.value = current.value.copy(busy = false)
            }
        }
    }

    fun dismissDefaultRetirement(review: DefaultRetirementReview) {
        val state = current.value
        if (state.retirementReview === review) current.value = state.copy(retirementReview = null)
    }

    fun confirmDefaultRetirement(review: DefaultRetirementReview) {
        val before = current.value
        if (!before.canConfirmDefaultRetirement(review)) return
        current.value = before.copy(busy = true, retirementReview = null, retirementNotice = null)
        viewModelScope.launch {
            try {
                services.retireDefaultOriginal(review)
                val location = services.existingStorageLocation()
                if (location.activation == review.issuedAt) current.value = current.value.withNewLocation(location)
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                current.value = current.value.copy(retirementNotice = R.string.library_default_cleanup_unconfirmed)
            } finally {
                current.value = current.value.copy(busy = false)
            }
        }
    }

    override fun onCleared() {
        current.value.picker?.let { it.gate.cancel(it.ticket) }
        current.value.review?.dispose()
    }
}

private fun LibraryStorageViewModel.State.canReviewMove(review: LibraryStorageViewModel.Review): Boolean =
    !busy && moveStatus == SelectedMoveStatus.Clear && location?.let { location ->
        location.activation == review.issuing && !location.needsReconnect &&
            when ((review.prepared as? LibraryStorageViewModel.Prepared.ChangeFolder)?.preview) {
                is AndroidLibraryStartup.FolderPreview.Empty, is AndroidLibraryStartup.FolderPreview.Existing -> if (location.folderLabel == null) {
                    !defaultImportUnconfirmed && defaultImportStatus.permitsAnotherImport
                } else location.selectedRecipeWritable
                null -> false
            }
    } == true

private fun LibraryStorageViewModel.State.permitsImport(location: AndroidLibraryStartup.Location): Boolean =
    !location.needsReconnect && (location.folderLabel != null || (!defaultImportUnconfirmed && defaultImportStatus.permitsAnotherImport))

private typealias ReadDefaultImport = suspend (LibraryActivation, String?) -> DefaultImportStatus

/** A refused Import cannot transfer its grant or expose a confirmation. Publish the notice after the cleanup attempt returns. */
internal suspend fun <Grant : AutoCloseable, Preview> prepareLibraryImport(
    location: AndroidLibraryStartup.Location, source: String, currentActivation: () -> LibraryActivation?,
    acquire: () -> Grant, inspect: suspend (Grant) -> Preview,
    showReview: (Preview, Grant) -> Unit, showNotice: (ImportNotice) -> Unit,
) {
    var pending: Grant? = null
    val notice = try {
        location.requireDistinctImportSource(source)
        // Register cleanup before dispatch can cancel delivery of the grant owner.
        withContext(Dispatchers.IO) { pending = acquire() }
        val grant = checkNotNull(pending)
        val preview = inspect(grant)
        currentCoroutineContext().ensureActive()
        // Check the presented activation before handing off ownership, with no suspension before publishing the review.
        if (currentActivation() != location.activation) return
        showReview(preview, grant)
        pending = null
        return
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (refusal: LibraryImportRefusal) {
        ImportNotice.Refused(refusal.reason)
    } catch (_: LibraryProviderBusy) {
        ImportNotice.Unavailable.BUSY
    } catch (failure: RepositoryFailure) {
        when (failure.error.safeMessageKey) {
            "library_busy" -> ImportNotice.Unavailable.BUSY
            "library_activation_changed" -> ImportNotice.Unavailable.ACTIVATION_CHANGED
            "library_reconnect_required" -> ImportNotice.Unavailable.RECONNECT_REQUIRED
            else -> ImportNotice.Unavailable.PREPARATION
        }
    } catch (_: Exception) {
        if (pending == null) ImportNotice.Unavailable.SOURCE_ACCESS else ImportNotice.BackupUnverified
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            try { pending?.close() }
            catch (_: Exception) { /* Do not retry an uncertain release. */ }
        }
    }
    currentCoroutineContext().ensureActive()
    if (currentActivation() == location.activation) showNotice(notice)
}

internal suspend fun checkEarlierSetupAttempts(current: MutableStateFlow<LibraryStorageViewModel.State>, issuedAt: LibraryActivation,
    check: suspend (LibraryActivation) -> EmptyLibraryAttemptCheck,
) {
    val before = current.value
    if (!before.canCheckSetupAttempts(issuedAt)) return
    val checking = before.copy(busy = true, setupAttemptNotice = null)
    current.value = checking
    try {
        val notice = try { LibraryStorageViewModel.SetupAttemptNotice.Checked(check(issuedAt)) }
        catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) { LibraryStorageViewModel.SetupAttemptNotice.Unavailable }
        currentCoroutineContext().ensureActive()
        if (current.value === checking) current.value = checking.copy(busy = false, setupAttemptNotice = notice)
    } finally {
        if (current.value === checking) current.value = checking.copy(busy = false)
    }
}

private suspend fun readDefaultImportStatus(before: LibraryStorageViewModel.State, location: AndroidLibraryStartup.Location,
    read: ReadDefaultImport,
): DefaultImportStatus {
    if (location.folderLabel != null || location.needsReconnect) return DefaultImportStatus.Unavailable
    val operation = before.pendingDefaultImport?.takeIf { it.issuedAt == location.activation }?.operation
    return try { read(location.activation, operation) }
    catch (canceled: CancellationException) { throw canceled }
    catch (_: Exception) { DefaultImportStatus.Unavailable }
}

private fun LibraryStorageViewModel.State.withDefaultImportStatus(location: AndroidLibraryStartup.Location,
    status: DefaultImportStatus,
): LibraryStorageViewModel.State {
    val confirmed = (status as? DefaultImportStatus.Retained)?.confirmedOperation
    return copy(defaultImportStatus = status, pendingDefaultImport = pendingDefaultImport?.takeUnless {
        it.issuedAt == location.activation && it.operation == confirmed
    })
}

/** The explicit status action uses the existing presentation only; it cannot run ordinary library startup. */
internal suspend fun refreshDefaultImportStatus(current: MutableStateFlow<LibraryStorageViewModel.State>, read: ReadDefaultImport) {
    val before = current.value
    val location = before.location ?: return
    if (before.busy || before.picker != null || before.review != null || before.returnReview || location.folderLabel != null) return
    val status = readDefaultImportStatus(before, location, read)
    currentCoroutineContext().ensureActive()
    if (current.value === before) current.value = before.withDefaultImportStatus(location, status)
}

/** A status refresh has no authority to replace a transition or a picker that began while it was suspended. */
internal suspend fun refreshStorageLocation(current: MutableStateFlow<LibraryStorageViewModel.State>,
    readMove: suspend (LibraryActivation) -> SelectedMoveStatus = { SelectedMoveStatus.Unavailable },
    readDefaultImport: ReadDefaultImport = { _, _ -> DefaultImportStatus.Unavailable },
    read: suspend () -> AndroidLibraryStartup.Location,
) {
    val before = current.value
    if (before.busy) return
    try {
        val observed = read()
        currentCoroutineContext().ensureActive()
        if (current.value !== before) return
        val status = try {
            readMove(observed.activation)
        } catch (canceled: CancellationException) { throw canceled }
        catch (_: Exception) { SelectedMoveStatus.Unavailable }
        val importStatus = readDefaultImportStatus(before, observed, readDefaultImport)
        currentCoroutineContext().ensureActive()
        if (current.value === before) {
            val next = before.withDefaultImportStatus(observed, importStatus)
                .copy(location = observed, moveStatus = status, locationRefreshFailed = false,
                    importNotice = before.importNotice.takeIf { before.location?.activation == observed.activation },
                    setupAttemptNotice = before.setupAttemptNotice.takeIf { before.location?.activation == observed.activation })
            current.value = if (next.keepDefaultReview?.let(next::canConfirmKeepDefault) == false) next.copy(keepDefaultReview = null) else next
        }
    } catch (canceled: CancellationException) { throw canceled }
    catch (_: Exception) {
        if (current.value === before) current.value = before.copy(locationRefreshFailed = true, moveStatus = SelectedMoveStatus.Unavailable,
            defaultImportStatus = DefaultImportStatus.Unavailable, keepDefaultReview = null)
    }
}

private object AndroidLibraryTreeReadLabel {
    fun forUri(uri: android.net.Uri) = app.pristinepage.data.library.AndroidLibraryTreeRead.localTreeDocumentId(uri)?.substringAfter(':')
}

@Composable internal fun LibraryStoragePicker(owner: LibraryStorageViewModel, registry: ActivityResultRegistry, allowLaunch: Boolean) {
    val state by owner.state.collectAsStateWithLifecycle()
    val picker = state.picker
    var registration by remember(picker, registry) { mutableStateOf<LibraryBackupPickerRegistration?>(null) }
    DisposableEffect(picker, registry) {
        val binding = picker?.let { LibraryBackupPickerRegistration(registry, it.gate, it.ticket, owner::accept,
            writable = it.action != LibraryStorageViewModel.Action.IMPORT) }
        registration = binding
        onDispose { binding?.close() }
    }
    LaunchedEffect(picker, registration, allowLaunch) {
        val binding = registration
        if (allowLaunch && picker != null && binding != null && owner.mayLaunch(picker)) {
            try {
                if (!binding.launch(picker.ticket.issuedAt) && picker.gate.awaitsLaunch(picker.ticket)) owner.pickerUnavailable(picker)
            }
            catch (_: RuntimeException) { owner.pickerUnavailable(picker) }
        }
    }
}

internal fun AndroidLibraryStartup.Location.requiresLibraryReconnect(refusedActivation: LibraryActivation?): Boolean =
    folderLabel != null && (needsReconnect || activation == refusedActivation)

internal fun LibraryImportRefusal.Reason.messageResource(): Int = when (this) {
    LibraryImportRefusal.Reason.ACTIVE_FOLDER -> R.string.library_import_active_folder
    LibraryImportRefusal.Reason.IDENTICAL_BACKUP -> R.string.library_import_identical_backup
}

internal fun ImportNotice.messageResource(): Int = when (this) {
    is ImportNotice.Refused -> reason.messageResource()
    ImportNotice.BackupUnverified -> R.string.library_import_backup_unverified
    ImportNotice.Unavailable.BUSY -> R.string.library_import_busy
    ImportNotice.Unavailable.ACTIVATION_CHANGED -> R.string.library_import_activation_changed
    ImportNotice.Unavailable.RECONNECT_REQUIRED -> R.string.library_import_reconnect_required
    ImportNotice.Unavailable.SOURCE_ACCESS -> R.string.library_import_access_unavailable
    ImportNotice.Unavailable.PREPARATION -> R.string.library_import_preparation_unavailable
}

private fun SelectedMoveStatus.defaultMoveToKeep(): String? = when (this) {
    is SelectedMoveStatus.DefaultRetained -> operation
    is SelectedMoveStatus.Recoverable -> operation.takeIf { canKeepDefault }
    else -> null
}

@Composable private fun StorageNotice(message: String) {
    Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable internal fun LibraryStorageSettings(owner: LibraryStorageViewModel, backup: LibraryBackupSession,
    active: LibraryActivation?,
    refusedActivation: LibraryActivation? = null,
) {
    val state by owner.state.collectAsStateWithLifecycle()
    val backupState by backup.state.collectAsStateWithLifecycle()
    val location = state.location
    // A persisted grant only proves its modes, not that the exact root or accepted generation still opens.
    val reconnect = location?.requiresLibraryReconnect(refusedActivation) == true || state.moveStatus == SelectedMoveStatus.ImportInterrupted
    val fallback = stringResource(R.string.library_selected_folder)
    val default = stringResource(R.string.library_default_location)
    val label = location?.folderLabel?.ifBlank { fallback } ?: default
    val controlsAvailable = location != null && location.activation == active && !state.busy && state.picker == null && state.review == null && !state.returnReview &&
        !backupState.busy && !backupState.reviewing && backupState.picker == null
    val retirementReview = state.retirementReview
    val selectable = controlsAvailable && retirementReview == null
    val clearForNewAction = state.moveStatus == SelectedMoveStatus.Clear
    val keepDefaultOperation = state.moveStatus.defaultMoveToKeep()?.takeIf { location?.folderLabel == null }
    LaunchedEffect(owner, active, state.busy) { if (!state.busy) owner.refresh() }
    val keepDefaultReview = state.keepDefaultReview
    LaunchedEffect(owner, keepDefaultReview, selectable) {
        if (!selectable && keepDefaultReview != null) owner.dismissKeepDefault(keepDefaultReview)
    }
    DisposableEffect(owner, keepDefaultReview) {
        onDispose { if (keepDefaultReview != null) owner.dismissKeepDefault(keepDefaultReview) }
    }
    LaunchedEffect(owner, retirementReview, controlsAvailable, reconnect) {
        if (retirementReview != null && (!controlsAvailable || reconnect || !state.canConfirmDefaultRetirement(retirementReview))) {
            owner.dismissDefaultRetirement(retirementReview)
        }
    }
    DisposableEffect(owner, retirementReview) {
        onDispose { if (retirementReview != null) owner.dismissDefaultRetirement(retirementReview) }
    }
    Column {
        if (location?.folderLabel != null) Text(label, style = MaterialTheme.typography.titleMedium)
        Button(onClick = { owner.pick(if (reconnect) LibraryStorageViewModel.Action.RECONNECT
            else LibraryStorageViewModel.Action.CHANGE) }, enabled = selectable && state.canPickFolder(reconnect),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("library-storage-folder")) {
            Text(stringResource(if (reconnect) R.string.library_reconnect else R.string.library_change_folder))
        }
        if (location != null) {
            TextButton(onClick = { owner.checkEarlierSetupAttempts(location.activation) },
                enabled = selectable && state.canCheckSetupAttempts(location.activation),
                modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-check-setup-attempts")) {
                Text(stringResource(R.string.library_check_setup_attempts))
            }
            Text(stringResource(R.string.library_setup_attempts_explanation))
        }
        when (val notice = state.setupAttemptNotice.takeIf { location?.activation == active }) {
            is LibraryStorageViewModel.SetupAttemptNotice.Checked -> {
                val count = stringResource(R.string.library_setup_attempts_checked, notice.result.released, notice.result.blocked)
                val settled = if (notice.result.settled > 0) stringResource(R.string.library_setup_attempts_settled) else null
                val allBlocked = if (notice.result.released == 0 && notice.result.blocked == 4) {
                    if (reconnect || !clearForNewAction) stringResource(R.string.library_setup_attempts_all_blocked)
                    else stringResource(R.string.library_setup_attempts_all_blocked_open_existing)
                } else null
                StorageNotice(listOfNotNull(count, settled, allBlocked).joinToString(" "))
            }
            LibraryStorageViewModel.SetupAttemptNotice.Unavailable -> StorageNotice(stringResource(R.string.library_setup_attempts_unavailable))
            null -> Unit
        }
        Button(onClick = { owner.pick(LibraryStorageViewModel.Action.IMPORT) },
            enabled = selectable && !reconnect && clearForNewAction && state.permitsImport(location),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("library-storage-import")) {
            Text(stringResource(R.string.library_import))
        }
        state.importNotice?.takeIf { location?.activation == active }?.let { StorageNotice(stringResource(it.messageResource())) }
        if (location?.folderLabel != null && location.defaultCopy in setOf(DefaultCopyStatus.Retained, DefaultCopyStatus.Reviewable)) {
            TextButton(onClick = owner::reviewDefault, enabled = selectable && state.canReturnToDefault(),
                modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-use-default")) {
                Text(stringResource(R.string.library_use_default))
            }
        }
        if (location != null) when (location.defaultCopy) {
            DefaultCopyStatus.Retained -> Unit
            DefaultCopyStatus.Reviewable -> TextButton(onClick = { owner.reviewDefaultRetirement(location.activation) },
                enabled = selectable && !reconnect && state.canReviewDefaultRetirement(location.activation),
                modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-review-retirement")) {
                Text(stringResource(R.string.library_default_copy_review))
            }
            DefaultCopyStatus.Unconfirmed -> Text(stringResource(R.string.library_default_cleanup_unconfirmed))
            DefaultCopyStatus.Removed -> Text(stringResource(R.string.library_default_original_removed))
        }
        state.retirementNotice?.let { notice ->
            if (notice != R.string.library_default_cleanup_unconfirmed || location?.defaultCopy != DefaultCopyStatus.Unconfirmed) {
                Text(stringResource(notice))
            }
        }
        if (location != null) {
            when (val move = state.moveStatus) {
                SelectedMoveStatus.Clear -> Unit
                is SelectedMoveStatus.Recoverable -> {
                    if (location.folderLabel == null) Text(stringResource(R.string.library_move_default_recovery_note))
                    Button(onClick = { owner.recoverMove(location.activation, move.operation) }, enabled = selectable && !reconnect,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("library-storage-move-recover")) {
                        Text(stringResource(R.string.library_move_recover))
                    }
                }
                SelectedMoveStatus.Incomplete -> Text(stringResource(R.string.library_move_incomplete))
                is SelectedMoveStatus.DefaultRetained -> Text(stringResource(R.string.library_move_incomplete))
                SelectedMoveStatus.ImportInterrupted -> Text(stringResource(R.string.library_selected_import_unconfirmed))
                SelectedMoveStatus.Unavailable -> TextButton(onClick = owner::refresh, enabled = selectable,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_check_move_status)) }
            }
            if (keepDefaultOperation != null) {
                TextButton(onClick = { owner.reviewKeepDefault(location.activation, keepDefaultOperation) }, enabled = selectable,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-move-keep-default")) {
                    Text(stringResource(R.string.library_move_keep_default))
                }
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (location != null && location.folderLabel == null && location.activation == active && !state.busy) {
            val status = state.defaultImportStatus
            val unresolved = state.defaultImportUnconfirmed || (status is DefaultImportStatus.Retained && status.unresolved > 0)
            if (unresolved) Text(stringResource(R.string.library_default_import_unconfirmed))
            else if (status is DefaultImportStatus.Retained && status.completed > 0) {
                Text(stringResource(R.string.library_default_import_completed), Modifier.testTag("library-storage-import-completed"))
            }
            if (unresolved || status == DefaultImportStatus.Unavailable) {
                TextButton(onClick = owner::checkDefaultImportStatus, enabled = selectable, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.library_check_import_status))
                }
            }
        }
        if (state.error || state.locationRefreshFailed) Text(stringResource(R.string.library_folder_unavailable))
        LibraryBackupSettings(backup, allowExport = location != null && location.activation == active && backupState.issuedAt == active && !reconnect &&
            clearForNewAction && !state.busy && state.picker == null && state.review == null && !state.returnReview && retirementReview == null,
            selectedSource = location?.folderLabel?.let { label })
    }
    if (keepDefaultReview != null && selectable && state.canConfirmKeepDefault(keepDefaultReview)) AlertDialog(
        onDismissRequest = { owner.dismissKeepDefault(keepDefaultReview) },
        title = { Text(stringResource(R.string.library_move_keep_default)) },
        text = { Text(stringResource(R.string.library_move_keep_default_confirm)) },
        confirmButton = {
            TextButton(onClick = {
                owner.keepDefaultAfterMove(keepDefaultReview)
            }) { Text(stringResource(R.string.library_move_keep_default)) }
        },
        dismissButton = {
            TextButton(onClick = { owner.dismissKeepDefault(keepDefaultReview) }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
    if (retirementReview != null && controlsAvailable && !reconnect && state.canConfirmDefaultRetirement(retirementReview)) key(retirementReview) { AlertDialog(
        onDismissRequest = { owner.dismissDefaultRetirement(retirementReview) },
        title = { Text(stringResource(R.string.library_default_original_remove)) },
        text = { Text(stringResource(R.string.library_default_original_confirm, label)) },
        confirmButton = {
            TextButton(onClick = { owner.confirmDefaultRetirement(retirementReview) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-confirm-retirement")) {
                Text(stringResource(R.string.library_default_original_remove))
            }
        },
        dismissButton = {
            TextButton(onClick = { owner.dismissDefaultRetirement(retirementReview) },
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(android.R.string.cancel)) }
        },
    ) }
    if (state.returnReview) AlertDialog(
        onDismissRequest = owner::cancelDefaultReview,
        title = { Text(stringResource(R.string.library_use_default)) },
        text = { Text(stringResource(R.string.library_open_folder_confirm, label, default)) },
        confirmButton = {
            TextButton(onClick = owner::returnToDefault, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_use_default)) }
        },
        dismissButton = {
            TextButton(onClick = owner::cancelDefaultReview, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_backup_cancel)) }
        },
    )
    val review = state.review
    if (review != null) {
        val importIntoPopulated = when (val prepared = review.prepared) {
            is LibraryStorageViewModel.Prepared.ImportFolder -> prepared.preview.hasAlbums
            is LibraryStorageViewModel.Prepared.DefaultImportFolder -> prepared.preview.hasAlbums
            else -> null
        }
        val isImport = importIntoPopulated != null
        val toEmpty = review.prepared is LibraryStorageViewModel.Prepared.MoveToEmpty
        val defaultToPopulated = review.prepared is LibraryStorageViewModel.Prepared.DefaultMoveToPopulated
        val isMove = toEmpty || defaultToPopulated || review.prepared is LibraryStorageViewModel.Prepared.MoveFolder
        val existing = (review.prepared as? LibraryStorageViewModel.Prepared.ChangeFolder)?.preview is AndroidLibraryStartup.FolderPreview.Existing
        val action = when {
            toEmpty -> R.string.library_move
            isMove -> R.string.library_move_and_merge
            importIntoPopulated == true -> R.string.library_copy_and_merge
            isImport -> R.string.library_copy
            existing -> R.string.library_open_folder
            else -> R.string.library_empty_start
        }
        val message = when {
            toEmpty -> R.string.library_move_to_empty_confirm
            defaultToPopulated -> R.string.library_move_from_default_confirm
            isMove -> R.string.library_move_confirm
            isImport -> R.string.library_copy_confirm
            existing -> R.string.library_open_folder_confirm
            else -> R.string.library_empty_folder_confirm
        }
        // Isolate semantic click nodes as well as capturing the review. A reused node must not inherit a newer confirmation.
        key(review) { AlertDialog(
            onDismissRequest = { owner.cancelReview(review) },
            title = { Text(stringResource(if (isImport) R.string.library_import else R.string.library_change_folder)) },
            text = {
                Column {
                    Text(stringResource(message, review.active?.ifBlank { fallback } ?: default, review.picked))
                    if (!reconnect && state.canReviewMove(review)) {
                        TextButton(onClick = { owner.reviewMove(review) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("library-storage-move-review")) {
                             Text(stringResource(if (existing) R.string.library_move_and_merge else R.string.library_move))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { owner.confirm(review) }, modifier = Modifier.heightIn(min = 48.dp)
                    .testTag(if (isMove) "library-storage-move-confirm" else "library-storage-open")) {
                    Text(stringResource(action))
                }
            },
            dismissButton = {
                TextButton(onClick = { owner.cancelReview(review) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.library_backup_cancel)) }
            },
        ) }
    }
}
