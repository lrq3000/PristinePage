package app.pristinepage.data.library

import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibraryObjectTransfer.Requirement
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Checks the planned locators against admitted original inventories. A successful estimate cannot write, publish, or activate anything. */
internal object LibraryMergePayloads {
    data class Estimate(val missingBytes: Long, val requiredBytes: Long)

    /** Shared or unproven backing must fit two private stages, one published catalog and one closed private readback. */
    fun defaultMoveSharedMetadataBudget(maximumCatalogBytes: Long, journalBytes: Long): Long {
        require(maximumCatalogBytes > 0 && journalBytes >= 0)
        return Math.addExact(Math.multiplyExact(maximumCatalogBytes, 4L), journalBytes)
    }

    interface Destination {
        /** Return null only for positively known absence under this exact root. */
        fun open(id: ObjectId): InputStream?

        /** Keep the stage under its admitted owner; call [requireCurrent] before staging and before making the closed object visible. Never replace a final name. */
        fun create(id: ObjectId, requireCurrent: () -> Unit, write: (OutputStream) -> Unit)
    }

    fun check(
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        destination: LocalLibraryDirectory,
        source: LocalLibraryDirectory,
        catalogAndJournalBytes: Long,
        availableBytes: Long,
        checkpoint: () -> Unit = {},
    ): Estimate = estimate(candidate, destinationRows, incomingRows, destination::open, source::open,
        requireSeparate = { destination.requireIndependentScratch(source.rootPath) }, catalogAndJournalBytes, availableBytes, checkpoint)

    /** No writable port is needed to compare matched bytes or count distinct missing objects. */
    fun estimate(
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        openDestination: (ObjectId) -> InputStream?,
        openSource: (ObjectId) -> InputStream?,
        requireSeparate: () -> Unit,
        catalogAndJournalBytes: Long,
        availableBytes: Long,
        checkpoint: () -> Unit = {},
    ): Estimate {
        val readOnly = object : Destination {
            override fun open(id: ObjectId) = openDestination(id)
            override fun create(id: ObjectId, requireCurrent: () -> Unit, write: (OutputStream) -> Unit): Nothing =
                throw IOException("A library dry run cannot create original objects")
        }
        val prepared = prepare(candidate, destinationRows, incomingRows, readOnly, openSource, requireSeparate,
            catalogAndJournalBytes, availableBytes, published = false, checkpoint)
        return Estimate(prepared.missingBytes, prepared.requiredBytes)
    }

    fun prepare(
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        destination: Destination,
        openSource: (ObjectId) -> InputStream?,
        requireSeparate: () -> Unit,
        catalogAndJournalBytes: Long,
        availableBytes: Long,
        published: Boolean,
        checkpoint: () -> Unit,
    ): LibraryObjectTransfer.Prepared = prepareWithLocators(candidate, destinationRows, incomingRows, destination,
        { _, objectId -> openSource(objectId) }, null, requireSeparate, catalogAndJournalBytes, availableBytes, published, checkpoint)

    /** A Default source owns an original per blob locator; equal hashes must not collapse distinct physical inputs. */
    fun prepareFromPrivateOriginals(
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        destination: Destination,
        openSource: (blobId: String) -> InputStream?,
        requireSeparate: () -> Unit,
        catalogAndJournalBytes: Long,
        availableBytes: Long,
        maximumIncomingReadBytes: Long,
        published: Boolean,
        checkpoint: () -> Unit,
    ): LibraryObjectTransfer.Prepared = prepareWithLocators(candidate, destinationRows, incomingRows, destination,
        { blobId, _ -> openSource(blobId) }, maximumIncomingReadBytes, requireSeparate, catalogAndJournalBytes, availableBytes, published, checkpoint)

    private fun prepareWithLocators(
        candidate: LibraryCatalogMerge.Candidate,
        destinationRows: List<SourceBlobRow>,
        incomingRows: List<SourceBlobRow>,
        destination: Destination,
        openSource: (blobId: String, id: ObjectId) -> InputStream?,
        privateReadLimit: Long?,
        requireSeparate: () -> Unit,
        catalogAndJournalBytes: Long,
        availableBytes: Long,
        published: Boolean,
        checkpoint: () -> Unit,
    ): LibraryObjectTransfer.Prepared {
        fun requireCurrent() {
            checkpoint()
            requireSeparate()
        }
        fun openCurrent(opener: () -> InputStream?): InputStream? {
            requireCurrent()
            val input = opener()
            try {
                requireCurrent()
            } catch (failure: Throwable) {
                if (input != null) runCatching { input.close() }.exceptionOrNull()?.let {
                    if (it !== failure) failure.addSuppressed(it)
                }
                throw failure
            }
            return input
        }
        requireCurrent()
        val target = inventory(destinationRows)
        val incoming = inventory(incomingRows)
        val staged = inventory(candidate.catalog.originals)
        val added = candidate.incomingBlobByCandidate
        if (added.keys.any { it in target } || target.keys + added.keys != staged.keys) mismatch()
        for ((id, objectId) in target) if (staged[id] != objectId) mismatch()

        val seenIncoming = LinkedHashMap<String, ObjectId>()
        fun requireIncoming(blob: String, expected: ObjectId?) {
            checkpoint()
            val id = incoming[blob] ?: mismatch()
            if (id != expected) mismatch()
            seenIncoming[blob] = id
        }

        for ((newBlob, sourceBlob) in added) requireIncoming(sourceBlob, staged[newBlob])
        for ((localBlob, sourceBlob) in candidate.requiredMatches) requireIncoming(sourceBlob, target[localBlob])
        if (seenIncoming.keys != incoming.keys) mismatch()
        // A portable digest locates exactly one stream; Default may have several stored originals with the same digest.
        var privateReadsRemaining = privateReadLimit
        if (privateReadLimit != null) {
            var budget = privateReadLimit
            for (id in seenIncoming.values) {
                checkpoint()
                // Across preflight, duplicate comparison, copy and closed readback, n equal locators cost at most 3n opens.
                if (id.byteCount > budget / 3) throw IOException("The Default merge exceeds its original read budget")
                budget -= id.byteCount * 3
            }
        }
        val incomingObjects = if (privateReadLimit == null) seenIncoming.entries.distinctBy { it.value } else seenIncoming.entries
        val existing = target.values.toSet()
        val requirements = existing.map { Requirement(it, null) } + incomingObjects.map { (blob, id) ->
            Requirement(id) {
                privateReadsRemaining?.let { remaining ->
                    if (id.byteCount > remaining) throw IOException("The Default merge original read budget was exhausted")
                    privateReadsRemaining = remaining - id.byteCount
                }
                openCurrent { openSource(blob, id) } ?: throw IOException("Merge source original is missing")
            }
        }
        val guarded = object : LibraryObjectTransfer.Store {
            override fun open(id: ObjectId) = openCurrent { destination.open(id) }
            override fun create(id: ObjectId, write: (OutputStream) -> Unit) {
                requireCurrent()
                destination.create(id, ::requireCurrent, write)
            }
        }
        val prepared = LibraryObjectTransfer(guarded, checkpoint).prepare(requirements, catalogAndJournalBytes, availableBytes,
            requiredExisting = if (published) staged.values.toSet() else existing)
        requireCurrent()
        return LibraryObjectTransfer.Prepared(prepared.missingBytes, prepared.requiredBytes) {
            requireCurrent()
            prepared.copyAndVerify()
            requireCurrent()
        }
    }

    private fun inventory(rows: List<SourceBlobRow>): Map<String, ObjectId> {
        val byId = rows.associate { it.sourceBlobId to ObjectId(it.byteSha256, it.byteCount) }
        if (byId.size != rows.size) mismatch()
        return byId
    }

    private fun mismatch(): Nothing = throw IOException("Merge original references do not match the two admitted catalogs")
}
