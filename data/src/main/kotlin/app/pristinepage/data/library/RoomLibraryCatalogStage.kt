package app.pristinepage.data.library

import android.content.Context
import android.content.ContextWrapper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.room.Room
import androidx.room.RoomDatabase
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.data.files.openAndroidNoFollow
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.db.PortableV8Database
import app.pristinepage.data.db.RetainingRoomOpenHelper
import app.pristinepage.data.db.RecipeRevisionRow
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.repository.DocumentCatalog
import app.pristinepage.data.repository.EditablePages
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomDocumentCatalog
import app.pristinepage.data.repository.RoomDocumentRepository
import app.pristinepage.data.repository.RoomEditablePages
import app.pristinepage.data.repository.RoomMetadataAccess
import app.pristinepage.data.repository.RoomOcrSearch
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Fresh, bounded, closed catalog writer for an exclusively owned stage. Never opens the portable input with Room. */
internal class RoomLibraryCatalogStage(
    private val application: Context,
    private val requireRefusalCurrent: suspend () -> Unit = {},
    private val measureRenameCapacity: suspend () -> Long? = { null },
) {
    sealed interface CatalogEdit<out S : Any, out R : Any> {
        data class Refused<R : Any>(val result: R, val retireEmptyAttempt: Boolean = false) : CatalogEdit<Nothing, R>
        data class Ready<S : Any>(
            val result: S, val schema: Int, val snapshot: RoomLibrarySavedCatalog.Snapshot,
            val catalog: LibraryObjectTransfer.ObjectId,
            val acquisition: SelectedAcquisitionCopy? = null,
            val rename: RenameCapacityStage? = null,
        ) : CatalogEdit<S, Nothing>
    }

    class RenameCapacityStage(val document: DocumentId, private val descriptor: ParcelFileDescriptor,
        val discardBeforeIntent: suspend () -> Unit,
    ) : AutoCloseable {
        override fun close() = descriptor.close()
    }

    suspend fun write(snapshot: RoomLibrarySavedCatalog.Snapshot, file: File, acknowledgeClose: () -> Unit = {}): Int =
        withFreshStage(snapshot, file, acknowledgeClose) { _, schema -> schema }

    /** SQLite initializes an exclusively created empty file; the caller retains its original descriptor through closure. */
    suspend fun writeOwned(snapshot: RoomLibrarySavedCatalog.Snapshot, file: File, requireOwned: () -> Unit): Int =
        withFreshStage(snapshot, file, {}, requireOwned) { _, schema -> schema }

    suspend fun stageRecipeChange(
        baseline: RoomLibrarySavedCatalog.Snapshot, file: File, document: DocumentId, page: PageId,
        expectedRevision: Long, admission: RecipeAdmission, edit: (Recipe) -> Recipe,
    ): CatalogEdit<SaveRecipeResult.Saved, SaveRecipeResult> {
        val savedPage = baseline.albums.singleOrNull { it.row.documentId == document.value }
            ?.pages?.singleOrNull { it.row.pageId == page.value && it.row.state == "ACTIVE" }
            ?: throw IOException("The selected page does not belong to the requested album")
        if (savedPage.row.currentRecipeRevision != expectedRevision) {
            return CatalogEdit.Refused(SaveRecipeResult.Conflict(savedPage.row.currentRecipeRevision))
        }
        val recipe = edit(RecipeCodec.decode(savedPage.revisions.single { it.recipeRevision == expectedRevision }.canonicalRecipe))
        return stageRecipeEdit(baseline, file, document, page, expectedRevision, recipe, admission)
    }


    /** Apply the standard revision transaction only to a new app-owned catalog. The closed candidate conveys no publication authority. */
    suspend fun stageRecipeEdit(
        baseline: RoomLibrarySavedCatalog.Snapshot, file: File, document: DocumentId, page: PageId,
        expectedRevision: Long, recipe: Recipe, admission: RecipeAdmission, acknowledgeClose: () -> Unit = {},
    ): CatalogEdit<SaveRecipeResult.Saved, SaveRecipeResult> = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        checkpoint()
        // The edited page will have a new accepted revision. Do not seed its old result into the disposable candidate;
        // the predecessor still owns that exact OCR and no unrelated producer is removed or rebound.
        val working = RoomLibrarySavedCatalog.Snapshot(baseline.albums.map { album ->
            if (album.row.documentId != document.value) album else RoomLibrarySavedCatalog.Album(album.row, album.pages.map { entry ->
                if (entry.row.pageId != page.value || entry.savedOcr == null) entry
                else RoomLibrarySavedCatalog.Page(entry.row, entry.filename, entry.revisions, savedOcr = null)
            }, album.undo)
        }, baseline.sources, baseline.originals, baseline.days)
        val staged = withFreshStage(working, file, acknowledgeClose) { stage, schema ->
            val metadata = RoomMetadataAccess(stage)
            // Reject an ID from another album before the ordinary save transaction, which is keyed by page.
            RoomEditablePages(metadata, stage.catalog()).load(document, page)
            val result = RoomDocumentRepository(metadata, admission).saveRecipe(page, expectedRevision, recipe)
            Triple(result, schema, if (result is SaveRecipeResult.Saved) RoomLibrarySavedCatalog(stage).capture() else null)
        }
        checkpoint()
        val (saved, schema, snapshot) = staged
        if (saved !is SaveRecipeResult.Saved) return@withContext CatalogEdit.Refused(saved)
        val edited = checkNotNull(snapshot)
        val beforeRows = baseline.albums.associateBy { it.row.documentId }
        if (edited.albums.size != beforeRows.size || edited.albums.any { album ->
                val prior = beforeRows[album.row.documentId]?.row ?: return@any true
                val expected = if (prior.documentId != document.value) prior else
                    prior.copy(documentRevision = saved.documentRevision, updatedAt = album.row.updatedAt)
                album.row != expected
            }) throw IOException("The edited catalog changed unrelated album metadata")
        closedEdit(file, saved, schema, edited, checkpoint)
    }

    suspend fun stageRename(
        baseline: RoomLibrarySavedCatalog.Snapshot, file: File, document: DocumentId, expectedRevision: Long, title: String,
        clock: () -> Long = System::currentTimeMillis,
    ): CatalogEdit<DocumentMutationResult.Applied, DocumentMutationResult> {
        var undelivered: RenameCapacityStage? = null
        try {
            return stageRenameWithCapacity(baseline, file, document, expectedRevision, title, clock) { undelivered = it }
        } catch (failure: Throwable) {
            try { undelivered?.close() } catch (close: Exception) { if (close !== failure) failure.addSuppressed(close) }
            throw failure
        }
    }

    private suspend fun stageRenameWithCapacity(
        baseline: RoomLibrarySavedCatalog.Snapshot, file: File, document: DocumentId, expectedRevision: Long, title: String,
        clock: () -> Long, retain: (RenameCapacityStage) -> Unit,
    ): CatalogEdit<DocumentMutationResult.Applied, DocumentMutationResult> = withContext(Dispatchers.IO) {
        val checkpoint = { coroutineContext.ensureActive() }
        val previous = baseline.albums.singleOrNull { it.row.documentId == document.value }
        val expectedTitle = title.trim()
        if (previous != null && previous.row.documentRevision == expectedRevision && previous.row.title == expectedTitle) {
            requireRefusalCurrent()
            return@withContext CatalogEdit.Refused(DocumentMutationResult.Applied(expectedRevision, emptyList(), null), retireEmptyAttempt = true)
        }
        withReservedRenameCatalog(file) { fd, requireFile ->
            var updatedAt: Long? = null
            val (result, schema) = withFreshStage(baseline, file, acknowledgeClose = {}, requireOwned = requireFile) { stage, version ->
                val repository = RoomDocumentRepository(RoomMetadataAccess(stage), RecipeAdmission { _, _ -> null },
                    clock = { clock().also { updatedAt = it } })
                repository.renameDocument(document, expectedRevision, title) to version
            }
            checkpoint()
            requireFile()
            if (result !is DocumentMutationResult.Applied) {
                // Unexpected transaction failures may leave evidence useful for diagnosis; only definite command refusals retire the stage.
                if (result is DocumentMutationResult.Rejected && result.error.code !in setOf(
                        OperationErrorCode.INVALID_INPUT, OperationErrorCode.SOURCE_UNAVAILABLE, OperationErrorCode.RESOURCE_LIMIT,
                    )
                ) {
                    requireRefusalCurrent()
                    return@withReservedRenameCatalog CatalogEdit.Refused(result)
                }
                discardRefusedRename(file, requireFile, checkpoint)
                return@withReservedRenameCatalog CatalogEdit.Refused(result, retireEmptyAttempt = true)
            }
            val timestamp = updatedAt
            if (previous == null || previous.row.documentRevision != expectedRevision || expectedRevision == Long.MAX_VALUE ||
                result.documentRevision != expectedRevision + 1 || result.affectedPageIds.isNotEmpty() ||
                result.undoId != null || timestamp == null || previous.row.title == expectedTitle
            ) throw IOException("The catalog rename did not produce the expected metadata change")
            val renamed = previous.row.copy(title = expectedTitle, documentRevision = result.documentRevision, updatedAt = timestamp)
            // Derive the complete expected catalog from the authenticated predecessor, never from the mutation's readback.
            val expected = RoomLibrarySavedCatalog.Snapshot(baseline.albums.map { album ->
                if (album === previous) RoomLibrarySavedCatalog.Album(renamed, album.pages, album.undo) else album
            }, baseline.sources, baseline.originals, baseline.days)
            val candidate = closedEdit(file, result, schema, expected, checkpoint)
            requireFile()
            val available = measureRenameCapacity() ?: return@withReservedRenameCatalog candidate
            requireFile()
            val journalBudget = catalogRevisionJournalBudget(candidate.catalog.byteCount)
            if (available >= candidate.catalog.byteCount + journalBudget && checkNotNull(file.parentFile).usableSpace >= journalBudget) {
                val pinned = ParcelFileDescriptor.dup(fd)
                val rename = RenameCapacityStage(document, pinned) {
                    val context = currentCoroutineContext()
                    discardRefusedRename(file, requireFile, context::ensureActive, candidate.catalog)
                }
                retain(rename)
                return@withReservedRenameCatalog candidate.copy(rename = rename)
            }
            // No intent or provider mutation exists. The reserved descriptor still pins the exact closed stage.
            discardRefusedRename(file, requireFile, checkpoint, candidate.catalog)
            CatalogEdit.Refused(DocumentMutationResult.Rejected(
                OperationError(OperationErrorCode.RESOURCE_LIMIT, true, "selected_rename_no_space", document.value)),
                retireEmptyAttempt = true)
        }
    }

    private suspend fun discardRefusedRename(file: File, requireFile: () -> Unit, checkpoint: () -> Unit,
        expected: LibraryObjectTransfer.ObjectId? = null,
    ) {
        val path = file.toPath()
        fun requireClosed() {
            requireFile()
            if (listOf("-journal", "-wal", "-shm").any { !Files.notExists(path.resolveSibling(file.name + it), NOFOLLOW_LINKS) }) {
                throw IOException("The refused rename stage retains a SQLite sidecar")
            }
        }
        requireClosed()
        val proof = expected ?: fingerprintClosedLibraryCatalog(file, checkpoint)
        requireFile()
        requireRefusalCurrent()
        requireClosed()
        if (fingerprintClosedLibraryCatalog(file, proof.byteCount, checkpoint) != proof) {
            throw IOException("The refused rename catalog bytes changed")
        }
        requireClosed()
        Files.delete(path)
    }

    /** Take the descriptor at exclusive creation and hold it through Room closure and any refusal unlink, preventing inode reuse. */
    private suspend fun <T : Any> withReservedRenameCatalog(file: File, block: suspend (FileDescriptor, () -> Unit) -> T): T {
        val path = file.toPath()
        val parent = checkNotNull(path.parent)
        val parentOwner = localLibraryRootKey(parent)
        val fd = try {
            openAndroidNoFollow(file.path, OsConstants.O_RDONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
                OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        } catch (failure: ErrnoException) { throw IOException("The rename catalog could not be reserved", failure) }
        return AutoCloseable { Os.close(fd) }.use {
            val stat = try { Os.fstat(fd) }
            catch (failure: ErrnoException) { throw IOException("The reserved rename catalog could not be identified", failure) }
            val node = stat.st_dev to stat.st_ino
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino <= 0) throw IOException("Invalid reserved rename catalog")
            fun requireFile() {
                if (localLibraryRootKey(parent) != parentOwner || !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
                    androidPrivateLibraryNode(path) != node
                ) throw IOException("The reserved rename catalog changed")
            }
            requireFile()
            block(fd, ::requireFile)
        }
    }

    private fun <S : Any> closedEdit(
        file: File, result: S, schema: Int, expected: RoomLibrarySavedCatalog.Snapshot, checkpoint: () -> Unit,
    ): CatalogEdit.Ready<S> {
        val proof = fingerprintClosedLibraryCatalog(file, checkpoint)
        RoomLibraryCatalogReader(application, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES).verifyStagedProjection(file, expected, checkpoint)
        if (fingerprintClosedLibraryCatalog(file, checkpoint) != proof) throw IOException("The edited catalog changed after reopening")
        return CatalogEdit.Ready(result, schema, expected, proof)
    }

    private suspend fun <T : Any> withFreshStage(
        snapshot: RoomLibrarySavedCatalog.Snapshot, file: File, acknowledgeClose: () -> Unit,
        requireOwned: (() -> Unit)? = null,
        block: suspend (PortableV8Database, Int) -> T,
    ): T {
        if (requireOwned != null) requireOwned()
        else if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Library staging catalog already exists")
        val stage = database(file, create = true)
        var primary: Throwable? = null
        try {
            val sql = stage.openHelper.writableDatabase
            if (sql.path != file.path) throw IOException("Library stage path mismatch")
            requireOwned?.invoke()
            sql.query("PRAGMA journal_mode=DELETE").use {
                if (!it.moveToFirst() || it.getString(0) != "delete") throw IOException("Library stage cannot be closed without a journal")
            }
            val pageSize = sql.pageSize
            if (pageSize !in 512..65_536 || java.lang.Long.bitCount(pageSize) != 1) throw IOException("Invalid SQLite page size")
            val pageCap = RoomLibraryCatalogReader.MAX_PORTABLE_BYTES / pageSize
            sql.query("PRAGMA max_page_count=$pageCap").use {
                if (!it.moveToFirst() || it.getLong(0) !in 1..pageCap) throw IOException("Library stage capacity could not be set")
            }
            RoomLibrarySavedCatalog(stage).writeFresh(snapshot)
            return block(stage, sql.version)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally { close(stage, primary, acknowledgeClose) }
    }

    /** The caller verified this closed, app-built stage. Only structured metadata reads are exposed, not Room or local writes. */
    suspend fun <T : Any> useCatalog(
        file: File, access: LibraryWorkingCatalogAccess, acknowledgeClose: () -> Unit,
        block: suspend CoroutineScope.(DocumentCatalog, EditablePages) -> T,
    ): T {
        if (!Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) throw IOException("Working catalog is unavailable")
        val stage = database(file, create = false)
        var primary: Throwable? = null
        try {
            if (stage.openHelper.readableDatabase.path != file.path) throw IOException("Working catalog path mismatch")
            val metadata = RoomMetadataAccess(stage)
            val catalog = RoomDocumentCatalog(metadata, stage.catalog())
            val editable = RoomEditablePages(metadata, stage.catalog())
            val scoped = object : DocumentCatalog, app.pristinepage.data.repository.SearchableAlbumCatalog, SelectedLibraryOcr.Catalog {
                private val ocr by lazy { RoomOcrSearch(stage) }

                override suspend fun list(after: DocumentId?, limit: Int) =
                    access.read { catalog.list(after, limit) }
                override suspend fun load(documentId: DocumentId) =
                    access.read { catalog.load(documentId) }
                override suspend fun activeImport(documentId: DocumentId) =
                    access.read { catalog.activeImport(documentId) }
                override suspend fun listAlbums(order: app.pristinepage.data.model.AlbumOrder, locale: java.util.Locale,
                    after: app.pristinepage.data.model.AlbumPosition?, limit: Int) =
                    access.read { catalog.listAlbums(order, locale, after, limit) }
                override suspend fun searchAlbums(query: app.pristinepage.data.repository.AlbumSearchQuery, order: app.pristinepage.data.model.AlbumOrder,
                    locale: java.util.Locale, after: app.pristinepage.data.model.AlbumPosition?, limit: Int) =
                    access.read { catalog.searchAlbums(query, order, locale, after, limit) }

                override suspend fun find(query: String, after: PageId?, limit: Int): SelectedLibraryOcr.Page = access.read {
                    val window = ocr.find(query, after, limit)
                    // Resolve every label against this same immutable working catalog, with one guarded read for the whole window.
                    val albums = mutableMapOf<DocumentId, DocumentOverview?>()
                    val matches = window.hits.mapNotNull { hit ->
                        if (hit.document !in albums) {
                            albums[hit.document] = try { catalog.load(hit.document) }
                            catch (failure: RepositoryFailure) {
                                if (failure.error.code != OperationErrorCode.SOURCE_UNAVAILABLE) throw failure
                                null
                            }
                        }
                        val album = albums[hit.document] ?: return@mapNotNull null
                        val member = matchingPage(album, hit) ?: return@mapNotNull null
                        SelectedLibraryOcr.Match(SelectedLibraryOcr.Hit(hit.document, hit.page, hit.source, hit.recipeRevision,
                            hit.producingJob), album.document.title, member.ordinal + 1)
                    }
                    SelectedLibraryOcr.Page(Collections.unmodifiableList(matches), window.nextAfter)
                }

                override suspend fun open(hit: SelectedLibraryOcr.Hit): DocumentOverview? = access.read {
                    val binding = RoomOcrSearch.Hit(hit.document, hit.page, hit.source, hit.recipeRevision, hit.producingJob)
                    if (!ocr.canOpen(binding)) return@read null
                    catalog.load(hit.document).takeIf { matchingPage(it, binding) != null }
                }

                override suspend fun readText(document: DocumentId, page: PageId, expectedRevision: Long): SelectedLibraryOcr.Text? =
                    access.read {
                        ocr.readText(document, page, expectedRevision)?.let {
                            SelectedLibraryOcr.Text(it.text, it.configuration, it.previousGeneration)
                        }
                    }
            }
            val scopedEditable = object : EditablePages {
                override suspend fun load(documentId: DocumentId, pageId: PageId) =
                    access.read { editable.load(documentId, pageId) }
            }
            return coroutineScope {
                access.requireCurrent()
                block(scoped, scopedEditable)
            }
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            access.retire { close(stage, primary, acknowledgeClose) }
        }
    }

    private fun matchingPage(album: DocumentOverview, hit: RoomOcrSearch.Hit): DocumentPage? =
        album.pages.firstOrNull { it.pageId == hit.page && it.sourceId == hit.source && it.recipeRevision == hit.recipeRevision }

    private fun close(stage: PortableV8Database, primary: Throwable?, acknowledgeClose: () -> Unit) {
        try { stage.close() }
        catch (failure: Exception) {
            if (primary == null) throw failure
            if (failure !== primary) primary.addSuppressed(failure)
            return
        }
        acknowledgeClose()
    }

    private fun database(file: File, create: Boolean): PortableV8Database {
        val stagingContext = object : ContextWrapper(application) {
            override fun getDatabasePath(name: String): File {
                check(name == file.name)
                return file
            }
        }
        return Room.databaseBuilder(stagingContext, PortableV8Database::class.java, file.name)
            .openHelperFactory(RetainingRoomOpenHelper(create))
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
    }
}

/** Verify the freshly rebuilt rows, not merely whether SQLite can open the file. Derived counts and FTS are regenerated by the stage writer. */
internal fun RoomLibraryCatalogReader.verifyStagedProjection(
    file: File, expected: RoomLibrarySavedCatalog.Snapshot, checkpoint: () -> Unit,
) {
    read(file) { catalog ->
        val actual = LibraryPortableCatalogProjection(catalog, verifyDerivedOcr = true, checkpoint = checkpoint).snapshot()
        // The portable reader validates rebuilt counters against actual rows. The live snapshot may also pin jobs outside this projection.
        if (actual.originals.toSet() != expected.originals.map { it.copy(sourceCount = 0) }.toSet() ||
            actual.sources.toSet() != expected.sources.map { it.copy(refCount = 0) }.toSet() ||
            actual.days.toSet() != expected.days.toSet()
        ) throw IOException("Staged library metadata changed")
        requireExactLibraryAlbums(actual.albums, expected.albums, checkpoint)
    }
}

/** Bounded saved metadata comparison; never compare ByteArray fields by object identity. */
internal fun requireExactLibraryAlbums(actual: List<RoomLibrarySavedCatalog.Album>,
    expected: List<RoomLibrarySavedCatalog.Album>, checkpoint: () -> Unit,
) {
    val difference = libraryAlbumDifference(actual, expected, checkpoint)
    if (difference != null) throw IOException(difference)
}

internal fun libraryAlbumDifference(actual: List<RoomLibrarySavedCatalog.Album>,
    expected: List<RoomLibrarySavedCatalog.Album>, checkpoint: () -> Unit,
): String? {
    if (actual.map { it.row } != expected.map { it.row }) return "Staged library metadata changed"
    for ((album, other) in actual.zip(expected)) {
        if (album.undo.size != other.undo.size || album.undo.zip(other.undo).any { (a, b) ->
                checkpoint()
                !a.sameRecord(b)
            }) return "Staged library Undo history changed"
        if (album.pages.size != other.pages.size) return "Staged library page count changed"
        for ((page, prior) in album.pages.zip(other.pages)) {
            checkpoint()
            if (page.row != prior.row || page.filename != prior.filename || page.revisionCount != prior.revisionCount ||
                page.revisions.zip(prior.revisions).any { (a, b) ->
                    !sameLibraryRecipe(a, b)
                } || !sameLibraryOcr(page.savedOcr, prior.savedOcr)
            ) return "Staged library page history changed"
        }
    }
    return null
}

internal fun sameLibraryRecipe(a: RecipeRevisionRow, b: RecipeRevisionRow): Boolean =
    a.copy(canonicalRecipe = b.canonicalRecipe) == b && a.canonicalRecipe.contentEquals(b.canonicalRecipe)

internal fun sameLibraryOcr(a: LibrarySavedOcr?, b: LibrarySavedOcr?): Boolean = if (a == null || b == null) a === b else
    a.producerId == b.producerId && a.intent == b.intent && a.text.value == b.text.value &&
        a.attempt == b.attempt && a.createdAt == b.createdAt && a.updatedAt == b.updatedAt

/** Extent and fingerprint of a closed regular catalog under the caller's stable local ownership. */
internal fun fingerprintClosedLibraryCatalog(file: File, checkpoint: () -> Unit): LibraryObjectTransfer.ObjectId =
    fingerprintClosedLibraryCatalog(file, expectedBytes = null, checkpoint = checkpoint)

internal fun fingerprintClosedLibraryCatalog(file: File, expectedBytes: Long?, checkpoint: () -> Unit): LibraryObjectTransfer.ObjectId {
    val path = file.toPath()
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Library catalog is not a regular file")
    val observed = Files.size(path)
    val length = expectedBytes ?: observed
    if (length !in 1..RoomLibraryCatalogReader.MAX_PORTABLE_BYTES) throw IOException("Library catalog exceeds the size limit")
    if (observed != length) throw IOException("Library catalog extent changed")
    val hash = MessageDigest.getInstance("SHA-256")
    var remaining = length
    Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { stream ->
        val buffer = ByteArray(65536)
        while (remaining > 0) {
            checkpoint()
            val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count <= 0) throw IOException("Library catalog extent changed")
            hash.update(buffer, 0, count)
            remaining -= count
        }
        checkpoint()
        if (stream.read() != -1) throw IOException("Library catalog extent changed")
    }
    checkpoint()
    return LibraryObjectTransfer.ObjectId(hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }, length)
}
