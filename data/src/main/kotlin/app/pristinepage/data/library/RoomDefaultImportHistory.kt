package app.pristinepage.data.library

import androidx.sqlite.db.SupportSQLiteDatabase
import app.pristinepage.data.model.requireOpaqueId
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class DefaultImportObservation { NotObserved, NeedsVerification, Completed }

/** Detached status only. It cannot resume an attempt or hand out a new confirmation. */
sealed interface DefaultImportStatus {
    data object Clear : DefaultImportStatus
    data object Unavailable : DefaultImportStatus
    data class Retained(val completed: Int, val unresolved: Int, val confirmedOperation: String? = null) : DefaultImportStatus

    val permitsAnotherImport: Boolean
        get() = this == Clear || (this is Retained && unresolved == 0)
}

/** Reports the historical copy result in the already-open Default graph. It does not open Files or settle an interrupted write. */
internal class RoomDefaultImportHistory(sql: SupportSQLiteDatabase, private val files: Path, private val root: File) {
    private val receipts = DefaultImportReceiptRead(sql)
    private data class Attempt(val observation: DefaultImportObservation, val completedAt: LibraryActivation? = null)

    suspend fun observe(operation: String, issuedAt: LibraryActivation, requireCurrent: () -> Unit): DefaultImportObservation {
        requireOpaqueId(operation)
        return withContext(Dispatchers.IO) {
            val checkpoint = { coroutineContext.ensureActive(); requireCurrent() }
            try {
                withRoot(checkpoint) { journal, requireRoot ->
                    observeAt(journal, operation, { it == issuedAt }, requireRoot, requireRoot) {}.observation
                }
            } catch (_: IOException) {
                checkpoint()
                DefaultImportObservation.NeedsVerification
            }
        }
    }

    suspend fun discover(issuedAt: LibraryActivation, requireCurrent: () -> Unit,
        requestedOperation: String? = null, verifiedOrigin: LibraryActivation? = null,
    ): DefaultImportStatus = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        discoverOnIo(issuedAt, requestedOperation, verifiedOrigin, checkpoint) { checkpoint(); requireCurrent() }
    }

    fun discoverOnIo(issuedAt: LibraryActivation, requestedOperation: String? = null, verifiedOrigin: LibraryActivation? = null,
        hashCheckpoint: () -> Unit,
        requireCurrent: () -> Unit,
    ): DefaultImportStatus {
        requestedOperation?.let(::requireOpaqueId)
        require(verifiedOrigin == null || verifiedOrigin.number == 1L && verifiedOrigin.libraryId == issuedAt.libraryId && issuedAt.number > 1L)
        fun sameDefault(issued: LibraryActivation): Boolean = issued == issuedAt ||
            (verifiedOrigin != null && issued.libraryId == verifiedOrigin.libraryId && issued.number in verifiedOrigin.number until issuedAt.number)
        requireCurrent()
        return try {
            withRoot(requireCurrent) { journal, requireRoot ->
                fun indexedIds(): Set<String> {
                    val ids = receipts.retainedReceiptIds(MAX_ATTEMPTS + 1, requireRoot)
                    if (ids.size > MAX_ATTEMPTS || ids.any(String::isEmpty) || ids.toSet().size != ids.size) unverifiable()
                    return ids.toSet()
                }
                fun classify(fileIds: Set<String>): DefaultImportStatus {
                    val receiptIds = indexedIds()
                    val all = (fileIds + receiptIds).sorted()
                    if (all.size > MAX_ATTEMPTS) unverifiable()
                    var remaining = MAX_READ_BYTES
                    var completed = 0
                    var confirmed: String? = null
                    for (operation in all) {
                        requireRoot()
                        val observed = try {
                            observeAt(journal, operation, ::sameDefault, requireRoot, hashCheckpoint) { bytes ->
                                if (bytes > remaining) unverifiable()
                                remaining -= bytes
                            }
                        } catch (_: IOException) {
                            requireRoot()
                            Attempt(DefaultImportObservation.NeedsVerification)
                        }
                        // Inventory under a vanished known ID is not a clean absence.
                        if (observed.observation == DefaultImportObservation.NotObserved) unverifiable()
                        if (observed.observation == DefaultImportObservation.Completed) {
                            completed++
                            if (requestedOperation == operation && observed.completedAt == issuedAt) confirmed = operation
                        }
                    }
                    if (indexedIds() != receiptIds) unverifiable()
                    return if (all.isEmpty()) DefaultImportStatus.Clear else DefaultImportStatus.Retained(completed, all.size - completed, confirmed)
                }
                journal?.withRetainedDefaultImportIds(MAX_ATTEMPTS, requireRoot, { path, _ -> androidPrivateLibraryNode(path) }, ::classify)
                    ?: classify(emptySet())
            }
        } catch (_: IOException) {
            requireCurrent()
            DefaultImportStatus.Unavailable
        }
    }

    private fun observeAt(journal: LocalLibraryDirectory?, operation: String, admits: (LibraryActivation) -> Boolean,
        requireRoot: () -> Unit, hashCheckpoint: () -> Unit, admitBytes: (Long) -> Unit,
    ): Attempt {
        fun outcome(intent: DefaultLibraryImportIntent?): Attempt = when {
            intent == null && !receipts.hasRetainedAttempt(operation) -> Attempt(DefaultImportObservation.NotObserved)
            intent != null && admits(intent.binding.issuedAt) && receipts.completed(intent.binding) ->
                Attempt(DefaultImportObservation.Completed, intent.binding.issuedAt)
            else -> Attempt(DefaultImportObservation.NeedsVerification)
        }
        return journal?.withObservedDefaultImport(
            operation, requireRoot, { path, _ -> androidPrivateLibraryNode(path) }, admitBytes, hashCheckpoint, ::outcome,
        ) ?: outcome(null)
    }

    private fun <T> withRoot(requireCurrent: () -> Unit, read: (LocalLibraryDirectory?, () -> Unit) -> T): T {
        requireCurrent()
        val parent = canonicalLibraryDirectory(checkNotNull(root.parentFile), files)
        val owner = androidPrivateLibraryNode(parent)
        val exact = parent.resolve(root.name)
        if (exact != root.absoluteFile.toPath()) unverifiable()
        val node = if (Files.notExists(exact, NOFOLLOW_LINKS)) null else {
            canonicalLibraryDirectory(root, files)
            androidPrivateLibraryNode(exact)
        }
        fun requireRoot() {
            requireCurrent()
            if (parent.toRealPath() != parent || androidPrivateLibraryNode(parent) != owner) unverifiable()
            if (node == null) {
                if (!Files.notExists(exact, NOFOLLOW_LINKS)) unverifiable()
            } else if (canonicalLibraryDirectory(root, files) != exact || androidPrivateLibraryNode(exact) != node) unverifiable()
        }
        requireRoot()
        return read(node?.let { LocalLibraryDirectory(root) }, ::requireRoot).also { requireRoot() }
    }

    private fun unverifiable(): Nothing = throw IOException("The retained Default import history could not be verified")

    private companion object {
        const val MAX_ATTEMPTS = 128
        const val MAX_READ_BYTES = 128L * 1024 * 1024
    }
}
