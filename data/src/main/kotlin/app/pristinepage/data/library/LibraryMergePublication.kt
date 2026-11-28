package app.pristinepage.data.library

import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.library.AndroidLibraryTreeRead.Companion.MAX_TREE_ORIGINAL_BYTES
import app.pristinepage.data.library.RoomLibraryCatalogReader.Companion.MAX_PORTABLE_BYTES
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Path

/** Common immutable-generation append. The adapter must hold the exact roots, their grants, and durable per-attempt authority throughout. */
internal class LibraryMergePublication private constructor(
    private val destination: Destination,
    private val scratch: Path,
    private val requireRoots: () -> Unit,
    private val checkpoint: () -> Unit,
    private val incoming: LibraryBackupRead.Source?,
) {
    constructor(destination: Destination, incoming: LibraryBackupRead.Source, scratch: Path,
        requireRoots: () -> Unit, checkpoint: () -> Unit = {},
    ) : this(destination, scratch, requireRoots, checkpoint, incoming)

    interface Destination : LibraryMergePayloads.Destination, LibraryBackupRead.Source, LibraryCatalogPublication.Store {
        /** The revision journal must be an independent, cooperating private owner, not a folder supplied by the provider. */
        fun requireIndependentRevisionJournal(path: Path)

        /** Check the live owner before staging and again immediately before making the closed catalog visible. */
        fun createGuardedCatalog(generation: LibraryGeneration, requireCurrent: () -> Unit, write: (OutputStream) -> Unit)

        /** Complete staging first; call [requireCurrent] immediately before the externally visible move or link. */
        fun createMergeMarker(generation: LibraryGeneration, bytes: ByteArray, requireStage: () -> Unit, requireCurrent: () -> Unit)
    }

    fun publish(
        intent: LibraryMergeIntent,
        mode: LibraryMergeIntent.Resume,
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        availableBytes: Long,
        budgetedMetadataBytes: Long,
        openStage: () -> InputStream,
        verifyReopened: (File) -> Unit,
    ): LibraryGeneration {
        val source = checkNotNull(incoming)
        val verifyOnly = mode == LibraryMergeIntent.Resume.VERIFY_PUBLISHED
        return publishBound(intent, candidate, openStage, verifyReopened, verifyOnly, freshCatalogOnly = false,
            requireIncomingCurrent = {
                if (source.generationInventory(checkpoint).tip != intent.incoming) throw IOException("The incoming library generation changed")
            }, verifyIncoming = {
                requireRoots()
                source.openCatalog(intent.incoming)?.use { intent.incoming.verifyCatalog(it, checkpoint) }
                    ?: throw IOException("The incoming library catalog disappeared")
                requireRoots()
            }, preparePayload = {
                LibraryMergePayloads.prepare(candidate, destinationRows, incomingRows, destination, source::open,
                    requireRoots, budgetedMetadataBytes, availableBytes, verifyOnly, checkpoint)
            })
    }

    private fun publishBound(
        intent: LibraryMergeIntent,
        candidate: LibraryCatalogMerge.Candidate,
        openStage: () -> InputStream,
        verifyReopened: (File) -> Unit,
        verifyOnly: Boolean,
        freshCatalogOnly: Boolean,
        requireIncomingCurrent: () -> Unit,
        verifyIncoming: () -> Unit,
        preparePayload: () -> LibraryObjectTransfer.Prepared,
    ): LibraryGeneration {
        val before = if (verifyOnly) intent.candidate else intent.destination
        fun checkTips(expected: LibraryGeneration) {
            checkpoint()
            requireRoots()
            val current = destination.generationInventory(checkpoint)
            current.requireExact(intent.destination)
            if (current.tip != expected) throw IOException("Library generation changed during the copy")
            requireIncomingCurrent()
            requireRoots()
        }
        fun requireDestinationCatalog(expected: LibraryGeneration) {
            requireRoots()
            destination.openCatalog(expected)?.use { expected.verifyCatalog(it, checkpoint) }
                ?: throw IOException("The destination library catalog disappeared")
            requireRoots()
        }
        val plannedObjects = candidate.catalog.originals.map { LibraryObjectTransfer.ObjectId(it.byteSha256, it.byteCount) }
        // A fresh Default append must be readable by the normal selected-folder reader, even when most bytes are already at the destination.
        val admittedObjects = if (freshCatalogOnly) LibraryBackupRead.admitOriginals(plannedObjects, MAX_TREE_ORIGINAL_BYTES, checkpoint)
            else plannedObjects
        val objects = admittedObjects.map { LibraryObjectTransfer.Requirement(it, null) }
        val readOnly = object : LibraryObjectTransfer.Store {
            override fun open(id: LibraryObjectTransfer.ObjectId): InputStream? {
                requireRoots()
                return destination.open(id)
            }
            override fun create(id: LibraryObjectTransfer.ObjectId, write: (OutputStream) -> Unit): Nothing =
                throw IOException("The final library readback cannot create originals")
        }
        fun verifyDestinationPayload(expectedTip: LibraryGeneration) {
            requireDestinationCatalog(intent.candidate)
            LibraryObjectTransfer(readOnly, checkpoint).prepare(objects, 0, 0)
            checkTips(expectedTip)
        }
        checkTips(before)
        if (!verifyOnly) destination.generationInventory(checkpoint).requireAppendable(intent.candidate)
        requireDestinationCatalog(intent.destination)
        verifyIncoming()
        destination.openCatalog(intent.candidate)?.use {
            if (freshCatalogOnly) throw IOException("A fresh Move cannot write over an existing candidate catalog")
            intent.candidate.verifyCatalog(it, checkpoint)
        }
        openStage().use { LibraryCatalogVerification(scratch, checkpoint).read(it, intent.candidate, verifyReopened) }

        val payload = preparePayload()
        checkTips(before)
        if (!verifyOnly) payload.copyAndVerify()
        checkTips(before)
        val guardedStore = object : LibraryCatalogPublication.Store by destination {
            override fun createMarker(generation: LibraryGeneration, bytes: ByteArray) {
                destination.createMergeMarker(generation, bytes, requireStage = { checkTips(before) }) {
                    requireDestinationCatalog(intent.destination)
                    if (!freshCatalogOnly) verifyIncoming()
                    verifyDestinationPayload(before)
                    // Default's issuing pointer can remain unchanged while its actual Room projection changes.
                    if (freshCatalogOnly) {
                        checkTips(before)
                        verifyIncoming()
                    }
                    checkpoint()
                }
            }
        }
        val published = LibraryCatalogPublication(guardedStore, scratch, checkpoint).publish(
            intent.candidate, MAX_PORTABLE_BYTES, openStage, verifyExistingOnly = verifyOnly,
            requiresObjects = objects.isNotEmpty(), createOnly = freshCatalogOnly,
        ) { reopened ->
            verifyReopened(reopened)
            LibraryObjectTransfer(readOnly, checkpoint).prepare(objects, 0, 0)
            checkTips(before)
        }
        // Return no acknowledgment if a marker barrier changed the payload, including on read-only replay.
        verifyDestinationPayload(published)
        if (freshCatalogOnly) {
            checkTips(published)
            verifyIncoming()
        }
        return published
    }

    sealed interface ClosedDefaultPublication {
        fun generationFor(writer: LocalDefaultPopulatedMoveJournal.LiveWriter): LibraryGeneration
    }

    sealed interface DefaultPublisher {
        fun publish(
            destination: Destination, scratch: Path, candidate: LibraryCatalogMerge.Candidate,
            destinationRows: List<SourceBlobRow>, incomingRows: List<SourceBlobRow>,
            requireRoots: () -> Unit, requireDefaultProjection: () -> Unit, openPrivateOriginal: (String) -> InputStream?,
            maximumIncomingReadBytes: Long, availableBytes: Long, budgetedMetadataBytes: Long,
            openStage: () -> InputStream, verifyReopened: (File) -> Unit, checkpoint: () -> Unit = {},
        )
    }

    private class DefaultPublished(private val writer: LocalDefaultPopulatedMoveJournal.LiveWriter,
        private val generation: LibraryGeneration,
    ) : ClosedDefaultPublication {
        override fun generationFor(writer: LocalDefaultPopulatedMoveJournal.LiveWriter): LibraryGeneration {
            if (writer !== this.writer) throw IOException("The closed publication belongs to another Move writer")
            return generation
        }
    }

    private class ScopedDefaultPublisher(private val writer: LocalDefaultPopulatedMoveJournal.LiveWriter) : DefaultPublisher {
        private var available = true
        private var published: LibraryGeneration? = null

        @Synchronized
        override fun publish(
            destination: Destination, scratch: Path, candidate: LibraryCatalogMerge.Candidate,
            destinationRows: List<SourceBlobRow>, incomingRows: List<SourceBlobRow>,
            requireRoots: () -> Unit, requireDefaultProjection: () -> Unit, openPrivateOriginal: (String) -> InputStream?,
            maximumIncomingReadBytes: Long, availableBytes: Long, budgetedMetadataBytes: Long,
            openStage: () -> InputStream, verifyReopened: (File) -> Unit, checkpoint: () -> Unit,
        ) {
            if (!available) throw IOException("The Default Move publisher is already spent")
            available = false
            writer.requireFirstMutation()
            var startedWriting = false
            fun requireFirstWrite() {
                if (!startedWriting) {
                    writer.requireFirstMutation()
                    startedWriting = true
                }
            }
            val guarded = object : Destination by destination {
                override fun create(id: LibraryObjectTransfer.ObjectId, requireCurrent: () -> Unit, write: (OutputStream) -> Unit) {
                    requireFirstWrite()
                    destination.create(id, requireCurrent, write)
                }

                override fun createCatalog(generation: LibraryGeneration, write: (OutputStream) -> Unit) {
                    requireFirstWrite()
                    destination.createCatalog(generation, write)
                }
            }
            published = publishFromDefault(guarded, scratch, writer.intent, candidate, destinationRows, incomingRows,
                { requireRoots(); writer.requireWriter() }, requireDefaultProjection, openPrivateOriginal, maximumIncomingReadBytes,
                availableBytes, budgetedMetadataBytes, openStage, verifyReopened, checkpoint)
        }

        @Synchronized
        fun seal(): ClosedDefaultPublication {
            val actual = published ?: throw IOException("The Default Move did not publish an exact child")
            published = null
            writer.requireWriter()
            return DefaultPublished(writer, actual)
        }

        @Synchronized
        fun revoke() {
            available = false
            published = null
        }
    }

    companion object {
        /** Only the successful kernel can produce a publication result, and it stays private until the owning provider scope returns. */
        suspend fun withClosedDefaultPublication(writer: LocalDefaultPopulatedMoveJournal.LiveWriter,
            ownProvider: suspend (DefaultPublisher) -> Unit,
        ): ClosedDefaultPublication {
            writer.claimPublication()
            val scope = ScopedDefaultPublisher(writer)
            try {
                ownProvider(scope)
                return scope.seal()
            } finally {
                scope.revoke()
            }
        }

        /** The kernel does not authorize a durable receipt by returning a generation. Live callers use the scoped entry above. */
        fun publishFromDefault(
            destination: Destination, scratch: Path, move: DefaultPopulatedMoveIntent,
            candidate: LibraryCatalogMerge.Candidate, destinationRows: List<SourceBlobRow>, incomingRows: List<SourceBlobRow>,
            requireRoots: () -> Unit, requireDefaultProjection: () -> Unit, openPrivateOriginal: (blobId: String) -> InputStream?,
            maximumIncomingReadBytes: Long, availableBytes: Long, budgetedMetadataBytes: Long,
            openStage: () -> InputStream, verifyReopened: (File) -> Unit, checkpoint: () -> Unit = {},
        ): LibraryGeneration = LibraryMergePublication(destination, scratch, requireRoots, checkpoint, null).publishBound(
            move.merge, candidate, openStage, verifyReopened, verifyOnly = false, freshCatalogOnly = true,
            requireIncomingCurrent = requireRoots, verifyIncoming = {
                requireRoots()
                requireDefaultProjection()
                requireRoots()
            }, preparePayload = {
                LibraryMergePayloads.prepareFromPrivateOriginals(candidate, destinationRows, incomingRows, destination,
                    openPrivateOriginal, requireRoots, budgetedMetadataBytes, availableBytes, maximumIncomingReadBytes, false, checkpoint)
            })
    }
}
