package app.pristinepage.data.library

import android.content.Context
import android.net.Uri
import app.pristinepage.core.io.transferExactBytes
import app.pristinepage.data.db.PristineDatabase
import app.pristinepage.data.files.SourceFiles
import app.pristinepage.data.library.AndroidLibraryTreeRead.Companion.MAX_TREE_ORIGINAL_BYTES
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import app.pristinepage.data.repository.RoomMetadataAccess
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Never opens or replaces the Default database; the application lends the exact issuing graph exclusively. */
internal class DefaultPopulatedMoveSource(
    private val app: Context, private val database: PristineDatabase, private val originals: File,
    val sourceScope: DefaultSourceScope,
    val requireUnfinishedWorkClear: suspend () -> Unit,
) {
    private val reader = RoomLibraryCatalogReader(app, MAX_PORTABLE_BYTES)
    private val files = SourceFiles(originals)

    fun requireRoot(expected: Path) {
        val supplied = originals.absoluteFile.toPath()
        if (supplied != expected || !Files.notExists(supplied, NOFOLLOW_LINKS) && supplied.toRealPath() != expected) {
            throw IOException("The issuing Default original store changed")
        }
    }

    fun capture(checkpoint: () -> Unit): RoomLibrarySavedCatalog.Snapshot =
        RoomMetadataAccess(database).transaction {
            // A portable move cannot carry the private orientation stop; refuse while any page still needs review.
            RoomLibrarySavedCatalog(database).captureInTransaction(checkpoint, requireNoOrientationReview = true)
        }

    fun verifyProjection(stage: File, checkpoint: () -> Unit) = reader.verifyStagedProjection(stage, capture(checkpoint), checkpoint)

    fun verifyOriginals(snapshot: RoomLibrarySavedCatalog.Snapshot, checkpoint: () -> Unit) {
        var remaining = MAX_TREE_ORIGINAL_BYTES
        for (blob in snapshot.originals) {
            checkpoint()
            if (blob.byteCount !in 1..remaining) throw IOException("The Default Move exceeds its private original read budget")
            remaining -= blob.byteCount
        }
        for (blob in snapshot.originals) {
            checkpoint()
            openOriginal(blob.sourceBlobId).use { transferExactBytes(it, null, blob.byteCount, blob.byteSha256, checkpoint) }
        }
    }

    fun openOriginal(blob: String) = openDefaultMoveCatalog(files.finalFile(blob).toPath())
}

/** Appends only a verified new child; afterward the provider is read-only for pointer adoption and acknowledgment. */
internal class AndroidDefaultPopulatedMove(private val app: Context, private val scratch: File, private val files: Path) {
    private val reader = AndroidLibraryTreeRead(app, scratch)
    private val mover = AndroidLibraryWritableFolder(app)
    private val originals = files.resolve("store")
    val journal = LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode)

    suspend fun publish(issuing: Selected.Default, target: AndroidLibraryTreeRead.PairInput, operation: String, boot: Int,
        source: DefaultPopulatedMoveSource, requireIssuing: () -> Unit, retainDestination: () -> Unit,
    ): LocalDefaultPopulatedMoveJournal.Receipt {
        val predecessor = target.expected ?: throw IOException("The confirmed Move predecessor is missing")
        val root = target.root ?: throw IOException("The confirmed Move folder is missing")
        val targetKey = selectedMergeRootKey(target.tree, root)
        val sourceKey = defaultMoveSourceRootKey(app, files)
        val job = currentCoroutineContext()
        val checkpointRoom = { job.ensureActive() }
        val privateDirectories = setOfNotNull(androidPrivateLibraryNode(files),
            originals.takeUnless { Files.notExists(it, NOFOLLOW_LINKS) }?.let(::androidPrivateLibraryNode))
        if ((root.identity.device to root.identity.inode) in privateDirectories) {
            throw IOException("The populated Move destination aliases private storage")
        }
        fun requireSource() {
            requireIssuing()
            source.requireRoot(originals)
            if (defaultMoveSourceRootKey(app, files) != sourceKey) throw IOException("The Default Move source changed")
        }
        requireSource()
        val snapshot = source.capture(checkpointRoom)
        requireSource()
        val (targetRows, candidate) = reader.usePortableSource(target, ::requireSource) { exact, destination, _ ->
            if (exact != target) throw IOException("The confirmed Move destination changed")
            val planned = LibraryCatalogMerge.plan(operation, destination, snapshot, ::requireSource)
            LibraryBackupRead.admitOriginals(planned.catalog.originals.map { LibraryObjectTransfer.ObjectId(it.byteSha256, it.byteCount) },
                MAX_TREE_ORIGINAL_BYTES, ::requireSource)
            destination.originals to planned
        }
        if (files.toFile().usableSpace < 4 * MAX_PORTABLE_BYTES) throw IOException("Not enough private space for both Move catalogs")
        val names = candidate.catalog.originals.mapTo(HashSet()) { it.byteSha256 }
        val metadataOverhead = 16L * 1024 * (candidate.catalog.originals.size + 8L)
        val metadataReserve = LibraryMergePayloads.defaultMoveSharedMetadataBudget(MAX_PORTABLE_BYTES, metadataOverhead)
        val incomingLimit = 3 * MAX_TREE_ORIGINAL_BYTES
        val placement = predecessor.copy(id = operation, predecessorId = predecessor.id)
        val stage = journal.allocateAfterPreflight(operation, ::requireSource) {
            // Use a conservative upper catalog budget and the fresh child name, without retaining an attempt on a definite refusal.
            withDestination(target.tree, root, placement, files, ::requireSource) { scope ->
                scope.destination.requireReady(names)
                val required = LibraryMergePayloads.prepareFromPrivateOriginals(candidate, targetRows, snapshot.originals,
                    scope.destination, source::openOriginal, scope.rebind, metadataReserve,
                    scope.available(), incomingLimit, published = false, checkpoint = scope.checkpoint).requiredBytes
                if (scope.available() < required || scope.destination.generationInventory(scope.checkpoint).tip != predecessor) {
                    throw IOException("The populated Move destination no longer fits its reviewed inputs")
                }
                scope.rebind()
            }
        }
        val verifier = RoomLibraryCatalogReader(app, MAX_PORTABLE_BYTES)
        val writer = RoomLibraryCatalogStage(app)
        val sourceSchema = writer.write(snapshot, stage.source.toFile())
        verifier.verifyStagedProjection(stage.source.toFile(), snapshot, ::requireSource)
        val sourceGeneration = LibraryGeneration(issuing.selection.identity.libraryId, UUID.randomUUID().toString(), null,
            sourceSchema, fingerprintClosedLibraryCatalog(stage.source.toFile(), ::requireSource))
        val childSchema = writer.write(candidate.catalog, stage.catalog.toFile())
        verifier.verifyStagedProjection(stage.catalog.toFile(), candidate.catalog, ::requireSource)
        val child = LibraryGeneration(predecessor.libraryId, operation, predecessor.id, childSchema,
            fingerprintClosedLibraryCatalog(stage.catalog.toFile(), ::requireSource))
        val grant = LibraryFolderGrantRecord(operation, target.tree.toString(), 3)
        val intent = DefaultPopulatedMoveIntent(issuing, grant, LibraryMergeIntent(targetKey, sourceKey, predecessor, sourceGeneration, child), boot)
        fun requireProjection(checkpoint: () -> Unit) {
            // Extent and hash are separate from the live Room projection, which never encompasses a provider call.
            openDefaultMoveCatalog(stage.source).use { sourceGeneration.verifyCatalog(it, checkpoint) }
            source.verifyProjection(stage.source.toFile(), checkpointRoom)
            openDefaultMoveCatalog(stage.source).use { sourceGeneration.verifyCatalog(it, checkpoint) }
        }
        val attempt = stage.catalog.parent
        // The two staged catalogs already exist; the held volume still needs the child and the private readback.
        val metadata = 2 * child.catalog.byteCount + metadataOverhead
        requireProjection(::requireSource)
        val compiledMove = stage.start(intent)
        val closed = LibraryMergePublication.withClosedDefaultPublication(compiledMove) { publication ->
            withDestination(target.tree, root, child, attempt, ::requireSource, beforeMutation = {
                requireProjection(::requireSource)
                compiledMove.requireFirstMutation()
                retainDestination()
            }) { scope ->
                scope.destination.requireReady(names)
                publication.publish(scope.destination, scope.scratch, candidate, targetRows, snapshot.originals,
                    requireRoots = scope.rebind, requireDefaultProjection = { requireProjection(::requireSource) },
                    openPrivateOriginal = source::openOriginal, maximumIncomingReadBytes = incomingLimit,
                    availableBytes = scope.available(), budgetedMetadataBytes = metadata,
                    openStage = { openDefaultMoveCatalog(stage.catalog) },
                    verifyReopened = { verifier.verifyStagedProjection(it, candidate.catalog, ::requireSource) },
                    checkpoint = scope.checkpoint)
            }
            val verified = reader.verifyRecipeEditTarget(target.tree, child, ::requireSource)
            reader.requireConfirmedRoot(verified, root)
            requireProjection(::requireSource)
        }
        return compiledMove.complete(closed, ::requireSource)
    }

    private class DestinationScope(val destination: AndroidSelectedLibraryDestination, val scratch: Path, val available: () -> Long,
        val rebind: () -> Unit, val checkpoint: () -> Unit,
    )

    private suspend fun withDestination(tree: Uri, root: AndroidLibraryDescriptorAncestry.Observation, child: LibraryGeneration,
        attempt: Path, requireSource: () -> Unit, beforeMutation: () -> Unit = { throw IOException("A Move preflight cannot write") },
        use: (DestinationScope) -> Unit,
    ) = mover.useTree(tree, AndroidLibraryWritableFolder.Access.PERSISTED) { provider ->
        provider.openDirectory(provider.root).use { held ->
            fun rebind() {
                requireSource()
                provider.openDirectory(provider.root).use { current ->
                    if (AndroidLibraryDescriptorAncestry.observe(held) != root || AndroidLibraryDescriptorAncestry.observe(current) != root) {
                        throw LibraryTreeUnavailable("The confirmed populated Move folder changed")
                    }
                }
                provider.requireExactAccess()
            }
            rebind()
            val scratchRoot = canonicalLibraryDirectory(scratch, files)
            LibraryPairScratch.use(scratchRoot, bind = { path -> bindScratch(path) }) { verification ->
                AndroidSelectedLibraryDestination.use(provider, root, verification, LocalLibraryMoveAuthorization(attempt.toFile()), child,
                    ::rebind, beforeFirstMutation = {
                        beforeMutation()
                        // The final descriptor and exact persisted mode checks follow the potentially lengthy private proofs.
                        rebind()
                    }) { destination ->
                    use(DestinationScope(destination, verification, { provider.capacity(provider.root, held) }, ::rebind, provider.checkpoint))
                }
            }
        }
    }

    private fun bindScratch(path: Path): () -> Unit {
        val identity = androidPrivateLibraryNode(path)
        return { if (androidPrivateLibraryNode(path) != identity) throw IOException("Private Move readback scratch changed") }
    }

    suspend fun <T : Any> reopen(receipt: LocalDefaultPopulatedMoveJournal.Receipt, source: DefaultPopulatedMoveSource?,
        requireCurrent: () -> Unit, choose: (LibraryGeneration, () -> Unit) -> T,
    ): T {
        val intent = receipt.intent
        val job = currentCoroutineContext()
        val checkpointRoom = { job.ensureActive() }
        fun requireSourceRoot() {
            requireCurrent()
            if (defaultMoveSourceRootKey(app, files) != intent.merge.incomingRootKey) throw IOException("The Default Move source changed")
            source?.requireRoot(originals)
        }
        fun requireProjection() {
            requireSourceRoot()
            if (source != null) journal.withSource(receipt, ::requireSourceRoot) { source.verifyProjection(it, checkpointRoom) }
        }
        requireProjection()
        if (source != null) source.verifyOriginals(source.capture(checkpointRoom), ::requireSourceRoot)
        val tree = Uri.parse(intent.destinationGrant.exactUri)
        val offered = reader.verifyRecipeEditTarget(tree, intent.merge.candidate, ::requireSourceRoot)
        val bound = reader.confirmedWritableInput(offered).root ?: throw IOException("The populated Move child has no bound root")
        if (selectedMergeRootKey(tree, bound) != intent.merge.destinationRootKey) {
            throw LibraryTreeUnavailable("The populated Move destination changed")
        }
        return reader.openConfirmedFolder(offered, ::requireSourceRoot, retainedPredecessor = intent.merge.destination) { child, requireDestination ->
            choose(child) {
                requireDestination()
                requireProjection()
            }
        }
    }

    suspend fun acknowledge(receipt: LocalDefaultPopulatedMoveJournal.Receipt, adopted: Selected.Folder, requireCurrent: () -> Unit) {
        val intent = receipt.intent
        fun requireRoots() {
            requireCurrent()
            if (defaultMoveSourceRootKey(app, files) != intent.merge.incomingRootKey) throw IOException("The Default Move source changed")
        }
        reader.withWritableMoveAcknowledgmentRoot(Uri.parse(intent.destinationGrant.exactUri), intent.merge.destinationRootKey, ::requireRoots) { read, rebind ->
            journal.acknowledge(receipt, adopted, ::requireRoots) {
                read.requireCurrentAfterRebind(intent.merge.candidate, intent.merge.destination, rebind)
            }
        }
    }
}

internal fun openDefaultMoveCatalog(path: Path): java.io.InputStream {
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("The exact private Move file is unavailable")
    return Files.newInputStream(path, READ, NOFOLLOW_LINKS)
}

internal fun requireNoUnsettledDefaultPopulatedMove(files: Path, current: Selected, checkpoint: () -> Unit) {
    if (LocalDefaultPopulatedMoveJournal(files, identity = ::androidPrivateLibraryNode).pending(current, checkpoint) != null) {
        throw IOException("An earlier Default Move needs attention")
    }
}
