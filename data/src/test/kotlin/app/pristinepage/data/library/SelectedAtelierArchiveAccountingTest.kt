package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryNamedPublication.FileProof
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal.AcquisitionProof
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal.Intent
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelectedAtelierArchiveAccountingTest {
    @get:Rule val temp = TemporaryFolder.builder().assureDeletion().build()

    @Test fun sixteenAcknowledgedAcquisitionsBoundRecordChecksAndVerifyTheFullOriginal() = runBlocking<Unit> {
        val files = temp.newFolder().toPath().toRealPath()
        val namespace = SelectedAtelierDraftNamespace(files, key = { path ->
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
            // Windows can omit fileKey. The fixture's only intentional alias is the catalog owner link.
            attrs.fileKey() ?: (attrs.creationTime() to path.fileName.toString().removeSuffix(".owner"))
        }) { true }
        val smallOriginal = byteArrayOf(40, 41, 42)
        val largeOriginal = ByteArray(8 * 1024 * 1024) { (it % 251).toByte() }
        val fixture = (1L..16L).associateWith { activation ->
            val bytes = if (activation == 16L) largeOriginal else smallOriginal
            createArchive(files, namespace, activation, bytes)
        }
        var recordChecks = 0
        var receiptOwnerChecks = 0
        var fileChecks = 0
        var chunkChecks = 0
        fun verifyReceipt(activation: Long, requireOwner: () -> Unit, checkpoint: () -> Unit): Pair<Intent, SelectedAtelierDraftTerminalProof> {
            val intent = fixture.getValue(activation).first
            return requireArchivedSelectedAtelierAcquisition(
                files, activation, intent.successor.id,
                resolve = { number, grantId, predecessor ->
                    intent.binding.takeIf { number == activation && grantId == grant.grantId && predecessor == it.expectedGeneration }
                },
                requireOwner = requireOwner, checkpoint = checkpoint, sync = sync, nodeIdentity = ::nodeIdentity,
            )
        }
        val current = namespace.use(17, seal(17), true, ::initialize) { slot ->
            assertEquals(0, slot.otherRetainedAttempts { _, archive ->
                val receipt = checkNotNull(archive)
                assertTrue(receipt.hasCheckpoint)
                val imported = fixture.getValue(receipt.activation).second
                val (intent, proof) = verifyReceipt(receipt.activation, { receiptOwnerChecks++ }, { recordChecks++ })
                val archived = checkNotNull(receipt.match(seal(receipt.activation), null, terminal(intent)))
                assertEquals(intent.successor.id, proof.draftId)
                requireExactSelectedAtelierSlotFiles(archived, listOf(imported), requireOwner = {
                    archived.requireCurrent()
                    fileChecks++
                }, checkpoint = { chunkChecks++ })
                0
            })
            assertEquals(64, fileChecks)
            assertTrue("Expected chunk checkpoints for the full 8 MiB original, saw $chunkChecks", chunkChecks >= 258)
            slot.database
        }
        assertTrue(Files.isRegularFile(checkNotNull(current)))
        println("16 archives: $receiptOwnerChecks receipt ownership checks, $recordChecks record checkpoints, $fileChecks file ownership checks, $chunkChecks file checkpoints")
        assertEquals("Two ownership checks per terminal receipt", 32, receiptOwnerChecks)
        assertTrue("16 archived receipts used $recordChecks record checkpoints; expected 1 to 8,192", recordChecks in 1..8_192)

        val before = verifyReceipt(16L, {}, {})
        val acknowledgment = checkNotNull(attempts(files).find(before.first.successor.id)).resolve("recipe-edit.adopted")
        val original = Files.readAllBytes(acknowledgment)
        val changed = original.copyOf().also { it[it.lastIndex - 1] = 'x'.code.toByte() }
        try {
            Files.write(acknowledgment, changed)
            val failure = assertThrows(IOException::class.java) { verifyReceipt(16L, {}, {}) }
            assertEquals("The selected recipe edit evidence is not exact", failure.message)
        } finally {
            Files.write(acknowledgment, original)
        }
        assertEquals(before, verifyReceipt(16L, {}, {}))
    }

    private suspend fun createArchive(
        files: Path, namespace: SelectedAtelierDraftNamespace, activation: Long, bytes: ByteArray,
    ): Pair<Intent, SelectedAtelierTerminalImport> {
        val objectId = ObjectId(backupSha256(bytes), bytes.size.toLong())
        val catalog = ByteArray(512)
        val generation = { prior: String? ->
            LibraryGeneration(libraryId, id(), prior, 8, ObjectId(backupSha256(catalog), catalog.size.toLong()))
        }
        val predecessor = generation(null)
        val successor = generation(predecessor.id)
        val selection = Selection(Location.Folder(grant.grantId, predecessor.id), Identity(libraryId, activation))
        val binding = LocalSelectedLibraryAuthority.Selected.Folder(
            LocalSelectedLibraryAuthority.boundSelection(selection, grant, predecessor), grant, predecessor,
        )
        val intent = Intent(binding, "c".repeat(64), successor, AcquisitionProof(successor.id, 4, "d".repeat(64), listOf(objectId)))
        val attempts = attempts(files)
        val attempt = attempts.requireNew(successor.id)
        Files.createDirectories(attempt)
        Files.write(attempt.resolve("catalog.sqlite"), catalog)
        val live = journal(attempt).start(intent) {}
        LocalLibraryDirectory(files.toFile(), sync).spendCatalogRevision(predecessor, successor) {}
        val auth = live.acquisitionMoveAuthorization()
        val marker = successor.encode()
        listOf(
            successor.catalogPath to successor.catalog,
            "generations/${successor.id}.complete" to ObjectId(backupSha256(marker), marker.size.toLong()),
            "objects/${objectId.sha256}" to objectId,
        ).forEachIndexed { index, (name, identity) ->
            auth.consume(backupSha256(name.toByteArray(Charsets.US_ASCII)), "1".repeat(64),
                FileProof("4:${index + 1}", identity.sha256, identity.byteCount))
        }
        live.recordAfterProviderClosure(successor)
        assertTrue(attempts.settleAdopted(intent, intent.adoptedSelection()) {})

        val ingestSeal = "fixture ingest seal\n".toByteArray(Charsets.US_ASCII)
        val imported = SelectedAtelierTerminalImport(id(), id(), id(), id(), backupSha256(ingestSeal), objectId.byteCount, objectId.sha256)
        val process = id()
        val operation = id()
        namespace.use(activation, seal(activation), true, ::initialize) { slot ->
            fun write(relative: String, data: ByteArray) {
                val path = slot.originals.resolve(relative)
                Files.createDirectories(path.parent)
                Files.write(path, data)
            }
            write("sources/${imported.blobId}/original.bin", bytes)
            write("staging/${imported.transactionId}/seal.json", ingestSeal)
            write("ownership/operations/$operation.owner", "pristinepage-operation-owner-v1\n$operation\n$process\n".toByteArray())
            write("ownership/processes/$process.lock", "pristinepage-process-owner-v1\n$process\n".toByteArray())
        }
        namespace.archive(activation, seal(activation), terminal(intent), requireAdopted = {}) { slot ->
            requireExactSelectedAtelierSlotFiles(slot, listOf(imported)) {}
        }
        return intent to imported
    }

    private fun attempts(files: Path) =
        LocalSelectedRecipeAttempts(files, sync, nodeIdentity = ::nodeIdentity)

    private fun journal(path: Path) =
        LocalLibraryRecipeEditJournal(path.toFile(), sync, nodeIdentity = ::nodeIdentity)

    private fun nodeIdentity(@Suppress("UNUSED_PARAMETER") path: Path, attrs: BasicFileAttributes): Any =
        attrs.fileKey() ?: (attrs.creationTime() to attrs.isDirectory)

    private fun initialize(path: Path) { Files.writeString(path, "fixture catalog") }
    private fun seal(activation: Long) = "fixture owner $activation\n".toByteArray(Charsets.US_ASCII)
    private fun terminal(intent: Intent) = intent.acknowledgment("e".repeat(64))
    private fun id() = UUID.randomUUID().toString()

    private val libraryId = id()
    private val grant = LibraryFolderGrantRecord(id(), "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FScans", 3)
    private val sync = DirectorySync { true }
}
