package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.model.requireOpaqueId
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

/** One canonical app-private root, under the same cooperative writer/history lane for the entire operation. */
internal class LocalLibraryBackupAttempts(
    private val files: Path,
    private val sync: DirectorySync = PlatformDirectorySync,
    private val checkpoint: () -> Unit = {},
) {
    private val archive = files.resolve("library-backup-acknowledged")

    fun find(id: String): Path? {
        requireRoot()
        val name = name(id)
        val archiveDirectory = existingArchive()
        if (archiveDirectory != null) {
            forceParents()
            if (!directoryPresent(archiveDirectory)) throw IOException("The archived backup root changed")
        }
        val active = files.resolve(name).takeIf(::directoryPresent)
        val archived = archiveDirectory?.resolve(name)?.takeIf(::directoryPresent)
        if (active != null && archived != null) throw IOException("The private backup attempt has two locations")
        return active ?: archived
    }

    fun requireNew(id: String): Path {
        if (find(id) != null) throw IOException("This backup operation cannot be repeated")
        if (atLimit(files, "$ATTEMPT_PREFIX*", MAX_ACTIVE)) throw IOException("Retained library export attempts need attention")
        if (existingArchive() != null && atLimit(archive, "*", MAX_ACKNOWLEDGED)) {
            throw IOException("The retained backup history needs attention")
        }
        return files.resolve(name(id))
    }

    /** A backed-up library and its private receipt are separate. Admit older receipts only for a verified return to the same default store. */
    fun discoverActive(issuedAt: LibraryActivation, verifiedOrigin: LibraryActivation? = null): LibraryBackupDiscovery =
        discoverWithOwners(backupReceiptOwner(issuedAt, verifiedOrigin))

    fun discoverWithOwners(admits: (LibraryFolderExportRecords.Intent) -> Boolean): LibraryBackupDiscovery {
        requireRoot()
        val ids = try {
            Files.newDirectoryStream(files, "$ATTEMPT_PREFIX*").use { entries ->
                entries.asSequence().take(MAX_ACTIVE + 1).map { entry ->
                    checkpoint()
                    entry.fileName.toString().removePrefix(ATTEMPT_PREFIX)
                }.toList()
            }
        } catch (_: DirectoryIteratorException) { throw IOException("The retained backup attempts could not be read") }
        if (ids.size > MAX_ACTIVE) throw IOException("Retained library export attempts need attention")

        var unresolved = 0
        val receipts = buildList {
            for (id in ids.sorted()) {
                checkpoint()
                val leaf = try { name(id) }
                catch (_: IllegalArgumentException) { ++unresolved; continue }
                val condition = try {
                    val root = files.resolve(leaf)
                    if (!directoryPresent(root)) throw IOException("The active backup attempt could not be confirmed")
                    val journal = LocalLibraryFolderExportJournal(root.toFile(), sync, checkpoint)
                    val expected = journal.observeIntent(id)
                    if (expected != null && !admits(expected)) continue
                    if (find(id) != root) throw IOException("The active backup attempt could not be confirmed")
                    val observed = journal.reopen(id)
                    if (observed?.intent != expected || (observed != null && !admits(observed.intent))) {
                        throw IOException("The backup intent or owner changed during discovery")
                    }
                    observed.backupState()
                } catch (_: IOException) { LibraryFolderExportState.NeedsVerification }
                if (condition is LibraryFolderExportState.Confirmed) add(condition) else ++unresolved
            }
        }
        return LibraryBackupDiscovery(receipts, unresolved)
    }

    /** A refusal here is private retention only, not a failed or retryable backup. */
    fun archiveAcknowledged(id: String, issuedAt: LibraryActivation, verifiedOrigin: LibraryActivation? = null): Boolean =
        archiveWithOwner(id, backupReceiptOwner(issuedAt, verifiedOrigin))

    fun archiveWithOwner(id: String, admits: (LibraryFolderExportRecords.Intent) -> Boolean): Boolean {
        fun requireOwner(intent: LibraryFolderExportRecords.Intent) {
            if (!admits(intent)) throw IOException("The backup belongs to another library or activation")
        }
        val current = find(id) ?: return false
        val journal = LocalLibraryFolderExportJournal(current.toFile(), sync, checkpoint)
        val observed = journal.reopen(id) ?: return false
        requireOwner(observed.intent)
        if (observed.phase != LocalLibraryFolderExportJournal.Phase.ACKNOWLEDGED) return false
        if (current.parent == archive) {
            requireArchiveInventory(current, beforeReclamation = false, typedSelected = observed.intent.selectedSource != null)
            return true
        }
        requireArchiveInventory(current, beforeReclamation = true, typedSelected = observed.intent.selectedSource != null)
        if (existingArchive() == null) Files.createDirectory(archive)
        requireRoot()
        if (!directoryPresent(archive) || atLimit(archive, "*", MAX_ACKNOWLEDGED)) throw IOException("The retained backup history needs attention")
        forceParents()
        if (!journal.reclaimAcknowledgedCatalog(id, observed, ::requireOwner)) throw IOException("The backup acknowledgment is no longer available")
        val target = archive.resolve(name(id))
        checkpoint()
        if (journal.reopen(id) != observed) throw IOException("The private backup attempt changed before archival")
        // Recheck both inventories after the final reopen's durability barrier.
        requireArchiveInventory(current, beforeReclamation = false, typedSelected = observed.intent.selectedSource != null)
        if (!directoryPresent(archive) || atLimit(archive, "*", MAX_ACKNOWLEDGED)) throw IOException("The retained backup history needs attention")
        // The lane owns and rechecks both namespaces. Never copy/delete to simulate a move or overwrite a prior terminal fence.
        if (directoryPresent(target) || !directoryPresent(current)) throw IOException("The private backup attempt changed before archival")
        requireOwner(observed.intent)
        // The owner can perform private barriers. Check again for alien files or a newly occupied archive target.
        journal.requireUnchangedForArchive(observed)
        requireArchiveInventory(current, beforeReclamation = false, typedSelected = observed.intent.selectedSource != null, cancellable = false)
        if (!directoryPresent(archive) || atLimit(archive, "*", MAX_ACKNOWLEDGED) ||
            directoryPresent(target) || !directoryPresent(current)
        ) throw IOException("The private backup attempt changed before archival")
        Files.move(current, target, ATOMIC_MOVE)
        if (find(id) != target || LocalLibraryFolderExportJournal(target.toFile(), sync, checkpoint).reopen(id) != observed) {
            throw IOException("The archived backup acknowledgment could not be verified")
        }
        requireArchiveInventory(target, beforeReclamation = false, typedSelected = observed.intent.selectedSource != null)
        return true
    }

    private fun requireRoot() {
        if (!directoryPresent(files)) throw IOException("Private backup storage is unavailable")
    }

    private fun existingArchive(): Path? = archive.takeIf(::directoryPresent)

    private fun directoryPresent(path: Path): Boolean {
        val attrs = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
        catch (_: NoSuchFileException) { return false }
        if (!attrs.isDirectory || path.toRealPath() != path) throw IOException("A private backup path is not an owned directory")
        return true
    }

    private fun forceParents() {
        if (!sync.sync(archive.toFile()) || !sync.sync(files.toFile())) throw IOException("Private backup history durability is unavailable")
    }

    /** A completed operation may still have private spill from refused cleanup. Preserve it and its active slot; do not archive it by name. */
    private fun requireArchiveInventory(attempt: Path, beforeReclamation: Boolean, typedSelected: Boolean = false, cancellable: Boolean = true) {
        try {
            var count = 0
            Files.newDirectoryStream(attempt).use { entries ->
                for (entry in entries) {
                    if (cancellable) checkpoint()
                    if (++count > RoomLibrarySavedCatalog.MAX_PAGES + 10) throw IOException("The backup attempt exceeds private retention limits")
                    val attrs = Files.readAttributes(entry, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    val name = entry.fileName.toString()
                    val known = when {
                        name in catalogNames -> beforeReclamation && attrs.size() in 1..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES
                        SPEND_NAME.matches(name) -> attrs.size() in 1..512 &&
                            (!typedSelected || LocalLibraryMoveAuthorization.isCanonicalAndroidRecord(entry, name.removeSuffix(".spent")))
                        name in journalNames || name.startsWith(".pristinepage-") && name.endsWith(".part") ->
                            attrs.size() in 1..5_000 // Journal reopen separately proves each surviving hard-link stage.
                        else -> false
                    }
                    if (!attrs.isRegularFile || !known) throw IOException("The backup attempt retains unexplained private files")
                }
            }
        } catch (_: DirectoryIteratorException) { throw IOException("The retained backup attempt could not be read") }
    }

    private fun atLimit(path: Path, pattern: String, limit: Int): Boolean = try {
        Files.newDirectoryStream(path, pattern).use { it.asSequence().take(limit).count() == limit }
    } catch (_: DirectoryIteratorException) { throw IOException("The retained backup attempts could not be read") }

    private fun name(id: String): String {
        requireOpaqueId(id)
        return "$ATTEMPT_PREFIX$id"
    }

    private companion object {
        const val MAX_ACTIVE = 4
        const val MAX_ACKNOWLEDGED = 128
        const val ATTEMPT_PREFIX = "library-out-"
        val SPEND_NAME = Regex("[a-f0-9]{64}\\.spent")
        val catalogNames = setOf("catalog.sqlite", "export.catalog.owner")
        val journalNames = LocalLibraryDirectory.ExportRecord.entries.map { it.nameOnDisk }.toSet()
    }
}

/** This policy is for private history only; no write path accepts a historical issuing activation. */
internal fun backupReceiptOwner(current: LibraryActivation, verifiedOrigin: LibraryActivation?): (LibraryFolderExportRecords.Intent) -> Boolean {
    if (verifiedOrigin != null && (verifiedOrigin.number != 1L || verifiedOrigin.libraryId != current.libraryId || current.number <= 1L)) {
        throw IOException("The default library history is not bound to its verified origin")
    }
    return { intent ->
        val owner = intent.issuedAt
        intent.selectedSource == null && (owner == current || (verifiedOrigin != null && owner.libraryId == verifiedOrigin.libraryId &&
            owner.number in verifiedOrigin.number until current.number))
    }
}
