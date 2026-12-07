package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.data.db.CatalogRoomDatabase
import app.pristinepage.data.files.PlatformDirectorySync
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.model.ImportSessionId
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.repository.RoomIngestCompletion
import app.pristinepage.data.repository.RoomIngestLookup
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** Maintenance-only proof for the closed Default source. Neither Room nor SQLite opens the retained original database. */
internal class AndroidDefaultOriginalRetirement(private val app: Context, private val files: Path, private val scratch: File) {
    data class Proof(
        val binding: LocalDefaultOriginalRetirement.Binding, val database: ObjectId,
        val original: LocalDefaultOriginalRetirement.Node,
    )

    suspend fun verify(
        selected: Selected.Folder, lease: SelectedLibraryWriteLease, sourceLoan: DefaultSourceScope.Lease,
        requireCurrent: () -> Unit, confirmed: Proof? = null, claimConfirmation: (() -> Boolean)? = null,
    ): Proof {
        require((confirmed == null) == (claimConfirmation == null))
        if (confirmed == null) sourceLoan.requireCurrent() else sourceLoan.requireExclusive()
        requireDefaultNotRetired(files)
        val attempts = LocalMoveToEmptyAttempts(files, identity = ::androidPrivateLibraryNode)
        val move = attempts.acknowledgedDefaultMove(selected, requireCurrent = requireCurrent) ?: unavailable()
        val intent = move.intent
        val database = requireDefaultMoveDatabasePath(app.getDatabasePath("pristinepage.db").absoluteFile.toPath(), files)
        val privateScratch = canonicalLibraryDirectory(scratch, files)
        val catalogReader = RoomLibraryCatalogReader(app, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
        fun requireSource() {
            requireCurrent()
            if (defaultMoveSourceRootKey(app, files) != intent.sourceRootKey) unavailable()
            requireClosed(database)
        }
        requireSource()
        val fingerprint = fingerprintClosedLibraryCatalog(database.toFile(), ::requireSource)
        var bound: LocalDefaultOriginalRetirement.Binding? = null
        val originals = SourceFiles(files.resolve("store").toFile())
        LibraryOriginalScratch(privateScratch).use(::requireSource, { output ->
            Files.newInputStream(database, READ, NOFOLLOW_LINKS).use {
                transferExactBytes(it, output, fingerprint.byteCount, fingerprint.sha256, ::requireSource)
            }
        }) { clone ->
            if (fingerprintClosedLibraryCatalog(clone, fingerprint.byteCount, ::requireSource) != fingerprint) unavailable()
            RoomDefaultRetirementCatalog(app).useClone(clone) { room ->
                val sql = room.openHelper.writableDatabase
                sql.query("PRAGMA journal_mode=DELETE").use {
                    if (!it.moveToFirst() || it.getString(0) != "delete") unavailable()
                }
                sql.query("PRAGMA integrity_check(1)").use {
                    if (!it.moveToFirst() || it.getString(0) != "ok" || it.moveToNext()) unavailable()
                }
                sql.query("PRAGMA foreign_key_check").use {
                    if (it.moveToFirst()) unavailable()
                }
                // This fingerprint-verified clone belongs to the old Default root under the source loan. Check it before either comparing the review fingerprint or spending confirmation.
                requireClearDefaultRetirementLedger(sql)
                val projection = RoomLibrarySavedCatalog(room).capture(requireNoOrientationReview = true)
                val blob = projection.originals.singleOrNull() ?: unavailable()
                val source = projection.sources.singleOrNull() ?: unavailable()
                val page = projection.albums.singleOrNull()?.pages?.singleOrNull() ?: unavailable()
                if (source.sourceBlobId != blob.sourceBlobId || page.row.sourceId != source.sourceId || page.row.state != "ACTIVE") unavailable()
                val transaction = room.ingestPreparation().fileTransaction(blob.ingestTransactionId) ?: unavailable()
                val ingest = RoomIngestLookup(room).find(ImportSessionId(transaction.ownerId)) ?: unavailable()
                if (ingest.sourceBlobId.value != blob.sourceBlobId || ingest.sourceId.value != source.sourceId ||
                    ingest.pageId.value != page.row.pageId
                ) unavailable()
                assertNoPins(room, ingest.jobId.value, source.sourceId, blob.sourceBlobId, page.revisionCount)
                sourceLoan.requireCurrent()
                if (RoomIngestCompletion(room, originals).replay(ingest) !is IngestResult.Committed) unavailable()
                attempts.withCatalog(move, ::requireSource) { staged ->
                    catalogReader.verifyStagedProjection(staged, projection, ::requireSource)
                }
                val pointer = selected.selection.location as ActiveLibraryFence.Location.Folder
                bound = LocalDefaultOriginalRetirement.Binding(intent.generation.id, backupSha256(intent.acknowledgment()),
                    checkNotNull(pointer.verificationSha256), blob.sourceBlobId, ObjectId(blob.byteSha256, blob.byteCount))
                Unit
            }
        }
        requireSource()
        if (fingerprintClosedLibraryCatalog(database.toFile(), ::requireSource) != fingerprint) unavailable()
        val binding = checkNotNull(bound)
        val original = originals.finalFile(binding.blob).toPath()
        val originalNode = AndroidRetirementOriginal.describe(original)
        if (originalNode.bytes != binding.payload.byteCount || originalNode.links != 1L || original.toRealPath() != original) unavailable()
        val proof = Proof(binding, fingerprint, originalNode)
        if (confirmed != null && proof != confirmed) unavailable()
        val reader = AndroidLibraryTreeRead(app, scratch)
        val generation = intent.generation
        return reader.withDefaultRetirementRoot(Uri.parse(intent.destination.exactUri), intent.destinationRootKey,
            generation, binding.payload, ::requireSource) { destination, rebind, forceCopy ->
            fun requireLive() {
                requireSource()
                attempts.requireExact(move, ::requireSource)
                destination.requireCurrentAfterRebind(generation, rebind)
                requireSource()
            }
            requireLive()
            if (confirmed == null) {
                AndroidRetirementOriginal.open(original).use { held ->
                    if (held.describe() != originalNode || AndroidRetirementOriginal.describe(original) != originalNode) unavailable()
                    held.openFromStart().use { a ->
                        destination.openAdmittedOriginal(binding.payload).use { b ->
                            compareExactLibraryObjects(a, b, binding.payload, ::requireSource)
                        }
                    }
                }
                requireLive()
            } else {
                val custody = LocalDefaultOriginalRetirement(files, PlatformDirectorySync, ::androidPrivateLibraryNode,
                    AndroidRetirementOriginal::describe) { path ->
                    AndroidRetirementOriginal.open(path).also { held ->
                        try {
                            if (held.describe() != confirmed.original) unavailable()
                        } catch (failure: Throwable) {
                            try { held.close() } catch (close: IOException) { failure.addSuppressed(close) }
                            throw failure
                        }
                    }
                }
                fun openCopy() = destination.openAdmittedOriginal(binding.payload)
                // Keep the exact destination inode alive and require a fresh provider open of that same object after each root/catalog check.
                openCopy().use { anchor ->
                    val selectedNode = destinationNode(anchor, binding.payload)
                    if (selectedNode == originalNode.identity) unavailable()
                    fun openBoundCopy(): InputStream {
                        val opened = openCopy()
                        try {
                            if (destinationNode(opened, binding.payload) != selectedNode) unavailable()
                            return opened
                        } catch (failure: Throwable) {
                            try { opened.close() } catch (close: IOException) { failure.addSuppressed(close) }
                            throw failure
                        }
                    }
                    fun requireCopy() {
                        if (destinationNode(anchor, binding.payload) != selectedNode) unavailable()
                        forceCopy(selectedNode)
                    }
                    if (!checkNotNull(claimConfirmation).invoke()) throw IOException("This retirement confirmation was already used")
                    custody.reclaim(binding, lease, ::requireLive, ::requireCopy, ::openBoundCopy)
                }
            }
            proof
        }
    }

    private fun destinationNode(input: InputStream, payload: ObjectId): Pair<Long, Long> {
        val file = input as? FileInputStream ?: unavailable()
        val stat = try { Os.fstat(file.fd) } catch (failure: ErrnoException) {
            throw IOException("The selected copy descriptor cannot be verified", failure)
        }
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino <= 0 || stat.st_nlink <= 0L || stat.st_size != payload.byteCount) unavailable()
        return stat.st_dev to stat.st_ino
    }
    private fun assertNoPins(room: CatalogRoomDatabase, job: String, source: String, blob: String, recipes: Int) {
        val sql = room.openHelper.readableDatabase
        // A live/frozen owner is independent even when it references the same already copied page or original.
        sql.query("""SELECT EXISTS (
            SELECT 1 FROM UndoEntry UNION ALL SELECT 1 FROM Confirmation UNION ALL SELECT 1 FROM Mask
            UNION ALL SELECT 1 FROM RecipeMask UNION ALL SELECT 1 FROM MaskReference UNION ALL SELECT 1 FROM AssetPin
            UNION ALL SELECT 1 FROM RenderReference UNION ALL SELECT 1 FROM RenderedPage UNION ALL SELECT 1 FROM ExportSnapshot
            UNION ALL SELECT 1 FROM ExportPage UNION ALL SELECT 1 FROM ExportArtifact UNION ALL SELECT 1 FROM Publication
            UNION ALL SELECT 1 FROM ShareLease UNION ALL SELECT 1 FROM OcrTextPublication
            UNION ALL SELECT 1 FROM Job WHERE jobId IS NOT ?
            UNION ALL SELECT 1 FROM SourceReference WHERE sourceId IS NOT ? OR ownerType NOT IN ('PAGE','RECIPE_HISTORY')
            UNION ALL SELECT 1 FROM ImportSession WHERE state IS NOT 'COMMITTED'
            LIMIT 1)""".trimIndent(), arrayOf(job, source)).use {
            if (!it.moveToFirst() || it.getInt(0) != 0) pinned()
        }
        sql.query("SELECT (SELECT count(*) FROM FileTransaction), (SELECT count(*) FROM ImportSession), (SELECT count(*) FROM Page)").use {
            if (!it.moveToFirst() || it.getLong(0) != 1L || it.getLong(1) != 2L || it.getLong(2) != 1L) pinned()
        }
        val audit = room.referenceAudit()
        val count = recipes.toLong() + 1
        if (audit.sourcesAfter(null, 2).singleOrNull()?.let { it.objectId == source && it.actualCount == count && it.storedCount == count } != true ||
            audit.directSourceOwnersAfter(null, 2).singleOrNull()?.let { it.objectId == source && it.actualCount == count && it.storedCount == count } != true ||
            audit.sourceBlobsAfter(null, 2).singleOrNull()?.let { it.objectId == blob && it.actualCount == 1L && it.storedCount == 1L } != true
        ) pinned()
    }

    private fun requireClosed(database: Path) {
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            if (!Files.notExists(database.resolveSibling(database.fileName.toString() + suffix), NOFOLLOW_LINKS)) unavailable()
        }
    }

    private fun pinned(): Nothing = throw RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, false, "library_default_source_pinned", null))
    private fun unavailable(): Nothing = throw IOException("The old Default original could not be verified for retirement")
}
