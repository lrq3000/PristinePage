package app.pristinepage.data.library

import android.content.Context
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Private backup receipts do not need Room, originals or the file provider, even on cold startup. */
class AndroidLibraryBackupHistory(context: Context) {
    private val app = context.applicationContext

    /** Read-only admission before taking a new persistent grant. The writer still has to acquire the lane and recheck. */
    suspend fun preflightNew(operationId: String, issuedAt: LibraryActivation) = withLane { files ->
        requireSelection(files, issuedAt)
        LocalLibraryBackupAttempts(files).requireNew(operationId)
        requireSelection(files, issuedAt)
    }

    suspend fun inspect(operationId: String, issuedAt: LibraryActivation): LibraryFolderExportState = withLane { files ->
        requireSelection(files, issuedAt)
        val attempt = LocalLibraryBackupAttempts(files) { coroutineContext.ensureActive() }.find(operationId)
        if (attempt == null) {
            requireSelection(files, issuedAt)
            return@withLane LibraryFolderExportState.NotStarted
        }
        val journal = openJournal(files, attempt) { coroutineContext.ensureActive() }
        val observed = journal.reopen(operationId)
        if (observed != null && !backupReceiptOwner(issuedAt, null)(observed.intent)) {
            throw IOException("The backup belongs to another library or activation")
        }
        requireSelection(files, issuedAt)
        observed.backupState()
    }

    /** Enumerate at most the ordinary active quota. An unresolved row is not confirmation of a finished provider write. */
    suspend fun discoverActive(issuedAt: LibraryActivation): LibraryBackupDiscovery = withLane { files ->
        val origin = historyOrigin(files, issuedAt)
        val active = LocalLibraryBackupAttempts(files) { coroutineContext.ensureActive() }.discoverActive(issuedAt, origin)
        if (historyOrigin(files, issuedAt) != origin) throw IOException("The default library backup history changed")
        active
    }

    suspend fun acknowledge(receipt: LibraryFolderExportReceipt, issuedAt: LibraryActivation): Unit = withLane { files ->
        val origin = historyOrigin(files, issuedAt)
        val attempt = LocalLibraryBackupAttempts(files) { coroutineContext.ensureActive() }.find(receipt.operationId)
            ?: throw IOException("This backup has no retained receipt")
        val journal = openJournal(files, attempt) { coroutineContext.ensureActive() }
        val observed = journal.reopen(receipt.operationId) ?: throw IOException("This backup has no retained receipt")
        if (!backupReceiptOwner(issuedAt, origin)(observed.intent) || observed.intent.backupReceipt() != receipt) {
            throw IOException("The observed backup receipt does not match the requested acknowledgment")
        }
        if (historyOrigin(files, issuedAt) != origin) throw IOException("The default library backup history changed")
        journal.acknowledge(observed.intent)
        if (historyOrigin(files, issuedAt) != origin) throw IOException("The default library backup history changed")
    }

    /** Explicit private housekeeping after acknowledgment; leaves the external folder and all replay evidence untouched. */
    suspend fun archiveAcknowledged(operationId: String, issuedAt: LibraryActivation): Boolean = withLane { files ->
        val origin = historyOrigin(files, issuedAt)
        val archived = LocalLibraryBackupAttempts(files) { coroutineContext.ensureActive() }.archiveAcknowledged(operationId, issuedAt, origin)
        if (historyOrigin(files, issuedAt) != origin) throw IOException("The default library backup history changed")
        archived
    }

    /** Settings can deliver completed Selected receipts across a later cutover without reopening either folder. */
    suspend fun discoverForSettings(active: LibraryActivation): LibraryBackupDiscovery = withLane { files ->
        val owners = settingsOwners(files, active)
        LocalLibraryBackupAttempts(files) { coroutineContext.ensureActive() }.discoverWithOwners(owners::admits)
            .also { owners.requireCurrent() }
    }

    /** Only the exact current presentation can inspect delivery for its just-issued chooser. */
    suspend fun inspectForSettings(operationId: String, active: LibraryActivation): LibraryFolderExportState = withLane { files ->
        val owners = settingsOwners(files, active)
        val checkpoint = { coroutineContext.ensureActive() }
        val attempt = LocalLibraryBackupAttempts(files, checkpoint = checkpoint).find(operationId)
        val observed = attempt?.let { openJournal(files, it, checkpoint).reopen(operationId) }
        if (observed != null && (observed.intent.issuedAt != active || !owners.admits(observed.intent))) {
            throw IOException("The backup belongs to another library or activation")
        }
        owners.requireCurrent()
        if (attempt == null) LibraryFolderExportState.NotStarted else observed.backupState()
    }

    suspend fun acknowledgeForSettings(active: LibraryActivation, receipt: LibraryFolderExportReceipt) =
        withSettingsWrite(active) { files, owners, checkpoint ->
            val attempt = LocalLibraryBackupAttempts(files, checkpoint = checkpoint).find(receipt.operationId)
                ?: throw IOException("This backup has no retained receipt")
            val journal = openJournal(files, attempt, checkpoint)
            val observed = journal.reopen(receipt.operationId) ?: throw IOException("This backup has no retained receipt")
            fun requireOwner() {
                owners.requireCurrent()
                if (!owners.admits(observed.intent) || observed.intent.backupReceipt() != receipt) {
                    throw IOException("The observed backup receipt does not match the requested acknowledgment")
                }
            }
            requireOwner()
            journal.acknowledge(observed.intent, { path, _ -> androidPrivateLibraryNode(path) }, ::requireOwner)
            requireOwner()
        }

    suspend fun archiveForSettings(operationId: String, active: LibraryActivation): Boolean =
        withSettingsWrite(active) { files, owners, checkpoint ->
            LocalLibraryBackupAttempts(files, checkpoint = checkpoint).archiveWithOwner(operationId) {
                owners.requireCurrent()
                owners.admits(it)
            }
        }

    /** Match the lock order of Selected publication when clearing or archiving private scratch. Discovery takes no writer lease. */
    private suspend fun <T> withSettingsWrite(active: LibraryActivation, block: (Path, LocalLibraryBackupOwners, () -> Unit) -> T): T =
        withContext(Dispatchers.IO) {
            val files = app.filesDir.toPath().toRealPath()
            withSelectedLibraryWriteLane(files) { lease ->
                withLane { backupFiles ->
                    if (files != backupFiles) throw IOException("The private backup owner changed")
                    fun checkpoint() {
                        coroutineContext.ensureActive()
                        lease.requireCurrent(files)
                    }
                    checkpoint()
                    val owners = settingsOwners(files, active)
                    block(files, owners, ::checkpoint).also { owners.requireCurrent(); checkpoint() }
                }
            }
        }

    private fun settingsOwners(files: Path, active: LibraryActivation) = LocalLibraryBackupOwners(
        LocalLibrarySettingsBootstrap(files.toFile()).openExisting() ?: throw IOException("The active library selection is unavailable"),
        active,
    )

    private fun historyOrigin(files: Path, issuedAt: LibraryActivation): LibraryActivation? =
        withDefaultSelection(files, issuedAt) { authority, selected -> authority.verifiedDefaultOrigin(selected) }

    internal fun requireSelection(files: Path, issuedAt: LibraryActivation) =
        withDefaultSelection(files, issuedAt) { _, _ -> }

    private fun <T> withDefaultSelection(files: Path, issuedAt: LibraryActivation,
        read: (LocalSelectedLibraryAuthority, LocalSelectedLibraryAuthority.Selected.Default) -> T,
    ): T {
        val authority = LocalLibrarySettingsBootstrap(files.toFile()).openExisting()
            ?: throw IOException("The default library selection is unavailable")
        val selected = authority.read() as? LocalSelectedLibraryAuthority.Selected.Default
            ?: throw IOException("The default library selection is unavailable")
        val identity = selected.selection.identity
        if (identity.libraryId != issuedAt.libraryId || identity.activation != issuedAt.number) {
            throw IOException("The backup no longer belongs to the selected default library")
        }
        return read(authority, selected)
    }

    private fun openJournal(files: Path, attempt: Path, checkpoint: () -> Unit): LocalLibraryFolderExportJournal =
        LocalLibraryFolderExportJournal(canonicalLibraryDirectory(attempt.toFile(), files).toFile(), checkpoint = checkpoint)

    internal suspend fun <T> withLane(block: suspend CoroutineScope.(Path) -> T): T = withContext(Dispatchers.IO) {
        if (!exportLane.tryLock()) throw IOException("A library export operation is already in progress")
        try {
            coroutineContext.ensureActive()
            block(app.filesDir.canonicalFile.toPath())
        } finally { exportLane.unlock() }
    }

    private companion object {
        val exportLane = Mutex()
    }
}

internal fun LibraryFolderExportRecords.Intent.backupReceipt() =
    LibraryFolderExportReceipt(operationId, backupName, generation.libraryId, generation.id)

/** A Default origin authenticates only an older Default receipt, never a Selected receipt or the exact current Default. */
internal class LocalLibraryBackupOwners(private val authority: LocalSelectedLibraryAuthority, private val active: LibraryActivation) {
    private val current = authority.read()?.takeIf {
        it.selection.identity == ActiveLibraryFence.Identity(active.libraryId, active.number)
    } ?: throw IOException("The backup no longer belongs to the active presentation")

    fun requireCurrent() {
        if (authority.read() != current) throw IOException("The library backup history changed")
    }

    fun admits(intent: LibraryFolderExportRecords.Intent): Boolean {
        requireCurrent()
        if (intent.selectedSource != null) {
            if (authority.admitsSelectedBackupIssuer(current, intent)) return true
            throw IOException("The retained Selected backup owner could not be verified")
        }
        if (current !is LocalSelectedLibraryAuthority.Selected.Default) {
            // These attempts still consume shared quota. Count them anonymously until Default is explicitly selected.
            throw IOException("Earlier Default backups can only be verified in Default app storage")
        }
        if (intent.issuedAt.libraryId != active.libraryId || intent.issuedAt.number > active.number) return false
        return intent.issuedAt == active || backupReceiptOwner(active, authority.verifiedDefaultOrigin(current))(intent)
    }
}
