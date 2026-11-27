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

/** Reports the historical copy result in the already-open Default graph. It does not open Files or settle an interrupted write. */
internal class RoomDefaultImportHistory(sql: SupportSQLiteDatabase, private val files: Path, private val root: File) {
    private val receipts = DefaultImportReceiptRead(sql)

    suspend fun observe(operation: String, issuedAt: LibraryActivation, requireCurrent: () -> Unit): DefaultImportObservation =
        withContext(Dispatchers.IO) {
            requireOpaqueId(operation)
            val job = coroutineContext
            fun current() {
                job.ensureActive()
                requireCurrent()
            }
            current()
            fun withoutFileProof(): DefaultImportObservation =
                if (receipts.hasRetainedAttempt(operation)) DefaultImportObservation.NeedsVerification else DefaultImportObservation.NotObserved
            try {
                val parent = canonicalLibraryDirectory(checkNotNull(root.parentFile), files)
                val owner = androidPrivateLibraryNode(parent)
                val exactRoot = parent.resolve(root.name)
                if (exactRoot != root.absoluteFile.toPath()) throw IOException("The private Default storage could not be identified")
                fun requireParent() {
                    current()
                    if (parent.toRealPath() != parent || androidPrivateLibraryNode(parent) != owner) {
                        throw IOException("The private Default storage changed")
                    }
                }
                requireParent()
                if (Files.notExists(exactRoot, NOFOLLOW_LINKS)) {
                    val observed = withoutFileProof()
                    requireParent()
                    if (!Files.notExists(exactRoot, NOFOLLOW_LINKS)) throw IOException("The private Default storage appeared during readback")
                    return@withContext observed
                }
                val canonical = canonicalLibraryDirectory(root, files)
                LocalLibraryDirectory(canonical.toFile()).withObservedDefaultImport(
                    operation, ::requireParent, { path, _ -> androidPrivateLibraryNode(path) },
                ) { intent ->
                    when {
                        intent == null -> withoutFileProof()
                        intent.binding.issuedAt == issuedAt && receipts.completed(intent.binding) -> DefaultImportObservation.Completed
                        else -> DefaultImportObservation.NeedsVerification
                    }
                }
            } catch (_: IOException) {
                // Refuse mismatched or partial evidence; still propagate a lost caller/graph guard.
                current()
                DefaultImportObservation.NeedsVerification
            }
        }
}
