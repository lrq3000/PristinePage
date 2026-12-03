package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One detached read-only review; using it requires the original Default graph fence and exact source selection. */
class DefaultFolderImportPreview internal constructor(
    val issuedAt: LibraryActivation,
    val hasAlbums: Boolean,
    internal val operation: String,
    internal val incoming: AndroidLibraryTreeRead.PairInput,
    internal val baseline: RoomLibrarySavedCatalog.Snapshot,
    internal val candidate: LibraryCatalogMerge.Candidate,
    internal val ocrReview: DefaultImportOcrReview? = null,
) {
    val operationId: String get() = operation
    private val available = AtomicBoolean(true)
    internal fun claim() = available.compareAndSet(true, false)
}

/** Copies into the current private store without choosing, closing or replacing that store. The live writer proves every reused original again. */
internal class RoomDefaultFolderImport(context: Context, private val database: PristineDatabase, private val root: File,
    private val scratch: File, private val history: RoomDefaultImportHistory,
) {
    private val app = context.applicationContext
    private val startup = AndroidLibraryStartup(app)
    private val reader = AndroidLibraryTreeRead(app, scratch)
    private val rooms = RoomDefaultLibraryImport(app, database)

    suspend fun prepare(issuedAt: LibraryActivation, source: Uri): DefaultFolderImportPreview = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        fun current() {
            checkpoint()
            requireDefault(issuedAt)
        }
        current()
        val operation = UUID.randomUUID().toString()
        val baseline = RoomLibrarySavedCatalog(database).capture()
        val sourcePreview = reader.usePortableSource(AndroidLibraryTreeRead.PairInput(source), ::current) { input, incoming, open ->
            val plan = LibraryCatalogMerge.plan(operation, baseline, incoming, checkpoint)
            DefaultFolderImportPreview(issuedAt, baseline.albums.isNotEmpty(), operation, input, baseline, plan).also {
                compareMatches(it, incoming, ::current, checkpoint, open)
            }
        }
        current()
        val ocrReview = rooms.prepareOcr(baseline, sourcePreview.candidate)
        val preview = DefaultFolderImportPreview(
            issuedAt, sourcePreview.hasAlbums, operation, sourcePreview.incoming, baseline, ocrReview.candidate, ocrReview,
        )
        withStage(preview, ::current) { file, binding, requireStage ->
            rooms.requireFreshFileAdmission(binding, baseline, preview.candidate, file, preview.ocrReview, requireStage)
            validateOriginals(preview, binding.candidate.byteCount, requireStage)
        }
        current()
        preview
    }

    /** No replay on failure: the one-use review is consumed before filesystem intent, and completed or unresolved disk state cannot renew it. */
    suspend fun confirm(preview: DefaultFolderImportPreview, sourceScope: DefaultSourceScope? = null, beforeIntent: () -> Unit): Unit = withContext(Dispatchers.IO) {
        val files = app.filesDir.toPath().toRealPath()
        val checkpoint = { coroutineContext.ensureActive() }
        withSelectedLibraryWriteLane(files) { lease ->
            if (sourceScope == null) confirmInLane(preview, beforeIntent, files, lease, checkpoint) {}
            else sourceScope.read { loan -> confirmInLane(preview, beforeIntent, files, lease, checkpoint, loan::requireCurrent) }
        }
    }

    private suspend fun confirmInLane(
        preview: DefaultFolderImportPreview, beforeIntent: () -> Unit, files: Path,
        lease: SelectedLibraryWriteLease, checkpoint: () -> Unit, requireSource: () -> Unit,
    ) {
        var privateKey: String? = null
        fun current() {
            checkpoint()
            lease.requireCurrent(files)
            requireDefault(preview.issuedAt)
            privateKey?.let {
                if (localLibraryRootKey(root.toPath()) != it) throw IOException("The Default import store changed")
            }
        }
        current()
        startup.requireNoDefaultMoveOnIo(files, preview.issuedAt, ::current)
        if (!preview.claim()) throw IOException("The confirmed library import was already used")
        val origin = startup.observeDefaultImportOrigin(files, preview.issuedAt)
        // Settings' detached status may predate this confirmation. Recheck under the writer lane without forcing for every historical read.
        val capacity = history.requireNewAttemptOnIo(preview.issuedAt, preview.operation, origin, checkpoint) {
            checkpoint()
            lease.requireCurrent(files)
            if (startup.observeDefaultImportOrigin(files, preview.issuedAt) != origin) throw IOException("The Default library history owner changed")
        }
        current()
        withStage(preview, ::current) { stage, binding, requireStage ->
            capacity.requireCandidate(binding.candidate.byteCount)
            rooms.requireFreshFileAdmission(binding, preview.baseline, preview.candidate, stage, preview.ocrReview, requireStage)
            val originals = validateOriginals(preview, binding.candidate.byteCount, requireStage)
            val compared = reader.usePortableSource(preview.incoming, requireStage) { source, incoming, open ->
                requireSource()
                if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) {
                    requireStage()
                    if (root.toPath().parent != files) throw IOException("Unavailable Default storage")
                    Files.createDirectory(root.toPath())
                    if (!PlatformDirectorySync.sync(files.toFile())) throw IOException("Default storage durability is unavailable")
                }
                privateKey = localLibraryRootKey(canonicalLibraryDirectory(root, files))
                val proof = compareMatches(preview, incoming, requireStage, checkpoint, open)
                val sourceKey = selectedMergeRootKey(source.tree, checkNotNull(source.root))
                LocalDefaultImportPayloads(root).copy(binding, sourceKey, originals, requireStage, open, beforeIntent = {
                    beforeIntent()
                    LocalLibraryDirectory(root).retainDefaultImportCatalog(binding.operationId, stage.toPath(), requireStage)
                })
                proof
            }
            // Provider scope closes before Room writes. A refused close or lost source grant withholds the commit.
            fun requireCommitAuthority() {
                requireStage()
                if (!reader.hasPortableSourceReadAccess(preview.incoming.tree)) throw IOException("The source library read grant changed")
            }
            requireSource()
            if (!rooms.commit(binding, preview.baseline, preview.candidate, stage, compared, preview.ocrReview, ::requireCommitAuthority)) {
                throw IOException("The private library import was already completed")
            }
        }
    }

    private fun requireDefault(issuedAt: LibraryActivation) {
        if (startup.recordedDefaultActivationOnIo() != issuedAt) throw IOException("The active library changed")
    }

    private fun compareMatches(preview: DefaultFolderImportPreview, incoming: RoomLibrarySavedCatalog.Snapshot,
        requireCurrent: () -> Unit, checkpoint: () -> Unit, openIncoming: (ObjectId) -> InputStream,
    ): DefaultImportMatchProof {
        val plan = preview.candidate
        val max = AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES
        val needsMatches = plan.requiredMatches.isNotEmpty()
        // The Files loan also supplies missing originals. Pre-admit both workloads together before the first paired read.
        val copyBytes = if (!needsMatches) 0L else LibraryBackupRead.admitOriginals(
            plan.catalog.originals.filter { it.sourceBlobId in plan.incomingBlobByCandidate }
                .map { ObjectId(it.byteSha256, it.byteCount) }, max, checkpoint,
        ).sumOf { it.byteCount }
        requireCurrent()
        val directory = if (needsMatches) LocalLibraryDirectory(root) else null
        val key = directory?.let { localLibraryRootKey(it.rootPath) }
        fun requireRoot() {
            requireCurrent()
            if (directory != null && localLibraryRootKey(directory.rootPath) != key) throw IOException("The matched private library root changed")
        }
        return DefaultImportMatchProof.verify(plan, preview.baseline.originals, incoming.originals, max - copyBytes, checkpoint,
            openDefault = { locator ->
                requireRoot()
                directory?.openPrivateOriginal(locator) ?: throw IOException("A matched private original is missing")
            },
            openIncoming = openIncoming,
        ).also { requireRoot() }
    }

    private fun validateOriginals(preview: DefaultFolderImportPreview, candidateBytes: Long, checkpoint: () -> Unit): Map<String, ObjectId> {
        val originalFiles = SourceFiles(root)
        val incoming = preview.candidate.incomingBlobByCandidate
        val retained = preview.baseline.originals.mapTo(HashSet()) { it.sourceBlobId }
        val originals = LinkedHashMap<String, ObjectId>()
        var localBudget = AndroidLibraryTreeRead.MAX_TREE_ORIGINAL_BYTES
        for (blob in preview.candidate.catalog.originals) {
            checkpoint()
            val id = ObjectId(blob.byteSha256, blob.byteCount)
            if (blob.sourceBlobId in retained) {
                if (id.byteCount > localBudget) throw IOException("The retained original verification exceeds the import budget")
                localBudget -= id.byteCount
                originalFiles.verifyOriginal(blob.sourceBlobId, id.byteCount, id.sha256, checkpoint)
            } else if (blob.sourceBlobId in incoming) originals[blob.sourceBlobId] = id
        }
        if (originals.keys != incoming.keys) throw IOException("The import original identities changed")
        if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) {
            if (app.filesDir.usableSpace < LocalDefaultImportPayloads.requiredSpace(originals, candidateBytes, checkpoint)) {
                throw IOException("Not enough private space for the library import")
            }
        } else LocalDefaultImportPayloads(root).checkCapacityAndVacancy(originals, candidateBytes, checkpoint)
        return originals
    }

    private suspend fun <T> withStage(preview: DefaultFolderImportPreview, current: () -> Unit,
        consume: suspend (File, DefaultLibraryImportBinding, () -> Unit) -> T,
    ): T {
        val files = app.filesDir.toPath().toRealPath()
        val parent = canonicalLibraryDirectory(scratch, files)
        val minimum = 3 * RoomLibraryCatalogReader.MAX_PORTABLE_BYTES
        if (parent.toFile().usableSpace < minimum) throw IOException("Not enough private space for the import stage")
        Files.newDirectoryStream(parent, "library-default-import-stage-*").use {
            if (it.asSequence().take(4).count() >= 4) throw IOException("Retained library import stages need attention")
        }
        val attempt: Path = Files.createTempDirectory(parent, "library-default-import-stage-")
        val original = localLibraryRootKey(attempt)
        val path = attempt.resolve("candidate.sqlite")
        val stage = path.toFile()
        var node: Pair<Long, Long>? = null
        fun requireAttempt() {
            if (localLibraryRootKey(attempt) != original) throw IOException("The private import stage directory changed")
        }
        return AutoCloseable {
            requireAttempt()
            if (node != null) {
                if (androidPrivateLibraryNode(path) != node || Files.exists(attempt.resolve("candidate.sqlite-wal"), NOFOLLOW_LINKS)) {
                    throw IOException("The closed import stage changed")
                }
                Files.newDirectoryStream(attempt).use {
                    if (it.asSequence().take(2).toList() != listOf(path)) throw IOException("The import stage needs attention")
                }
                Files.delete(path)
            }
            Files.delete(attempt)
        }.use {
            current()
            RoomLibraryCatalogStage(app).write(preview.candidate.catalog, stage) { node = androidPrivateLibraryNode(path) }
            fun requireStage() {
                current()
                requireAttempt()
                if (node == null || androidPrivateLibraryNode(path) != node) throw IOException("The private import candidate changed")
            }
            requireStage()
            val binding = DefaultLibraryImportBinding(preview.operation, preview.issuedAt, checkNotNull(preview.incoming.expected),
                fingerprintClosedLibraryCatalog(stage, ::requireStage))
            consume(stage, binding, ::requireStage)
        }
    }
}
