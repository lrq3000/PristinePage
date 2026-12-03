package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryNamedPublication.FileProof
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal.AcquisitionProof
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal.Intent
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal.Phase
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalSelectedRecipeAttempts
import app.pristinepage.data.library.SelectedAtelierDraftNamespace
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertFailsWith

class LocalSelectedAcquisitionJournalTest {
    @get:Rule val roots = TemporaryFolder.builder().assureDeletion().build()
    private val sync = DirectorySync { true }
    private val library = "1c45277c-3f1d-42a2-9ad2-c3996a22ba7a"
    private val predecessor = LibraryGeneration(library, "25c49d9b-02d8-418f-b982-154980d89cfb", null, 8, ObjectId("a".repeat(64), 512))
    private val grant = LibraryFolderGrantRecord("34adcfe8-fc9e-46d0-bc74-da5355276c24",
        "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FScans", 3)
    private val catalog = ByteArray(512) { (it % 7).toByte() }
    private val successor = LibraryGeneration(library, "e6cbf4e1-0560-4e04-82eb-1d77fd44d961", predecessor.id, 8,
        ObjectId(digest(catalog), catalog.size.toLong()))
    private val raw = Selection(Location.Folder(grant.grantId, predecessor.id), Identity(library, 3))
    private val binding = LocalSelectedLibraryAuthority.Selected.Folder(
        LocalSelectedLibraryAuthority.boundSelection(raw, grant, predecessor), grant, predecessor)
    private val rootDigest = "c".repeat(64)
    private val original = ObjectId("d".repeat(64), 1025)
    private val draftId = "613ff385-e061-43c7-932f-c4714c3186b2"
    private val proof = AcquisitionProof(draftId, 5, "e".repeat(64), listOf(original))
    private val acquisition = Intent(binding, rootDigest, successor, proof)

    @Test fun retainedRecipeEnvelopeAndRecoveryStillNeedNoAcquisitionSpends() {
        val (files, attempt) = fixture()
        val intent = Intent(binding, rootDigest, successor)
        val verification = (binding.selection.location as Location.Folder).verificationSha256
        val expected = ascii("pristinepage-recipe-edit-intent-v1\n3\n${grant.grantId}\n$verification\n$rootDigest\n") +
            predecessor.encode() + successor.encode()
        val completed = ascii("pristinepage-recipe-edit-complete-v1\n${digest(expected)}\n")
        val adopted = intent.adoptedSelection()
        val adoptedDigest = (adopted.selection.location as Location.Folder).verificationSha256
        val acknowledged = ascii("pristinepage-recipe-edit-adopted-v1\n${digest(completed)}\n4\n$adoptedDigest\n")
        val writer = journal(attempt)
        writer.start(intent) {}.recordAfterProviderClosure(successor)
        assertArrayEquals(expected, attempt.resolve("recipe-edit.intent").toFile().readBytes())
        assertArrayEquals(completed, attempt.resolve("recipe-edit.complete").toFile().readBytes())
        assertEquals(Phase.COMPLETED, journal(attempt).observeForRecovery(binding).phase)
        assertEquals(true, attempts(files).settleAdopted(intent, adopted) {})
        val archive = checkNotNull(attempts(files).find(successor.id))
        assertArrayEquals(acknowledged, archive.resolve("recipe-edit.adopted").toFile().readBytes())
    }

    @Test fun eachMissingOrChangedLiveSpendWithholdsCompletion() {
        val required = providerLeaves()
        for (omitted in required.keys + "revision" + "changed-object") {
            val (files, attempt) = fixture()
            val live = journal(attempt).start(acquisition) {}
            if (omitted != "revision") LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
            spend(live, required - omitted)
            if (omitted == "changed-object") changeParent(attempt.resolve("${objectKey()}.spent"))
            assertThrows(IOException::class.java) { live.recordAfterProviderClosure(successor) }
            assertFalse(Files.exists(attempt.resolve("recipe-edit.complete")))
        }
    }

    @Test fun coldRecoveryAndArchiveRefuseSpendDriftWithoutRecreatingEvidence() {
        val (files, attempt) = fixture()
        val live = journal(attempt).start(acquisition) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        spend(live, providerLeaves())
        val receipt = live.recordAfterProviderClosure(successor)
        val cold = journal(attempt)
        assertEquals(LocalLibraryRecipeEditJournal.Observation(acquisition, Phase.COMPLETED), cold.observeForRecovery(binding))
        val objectSpend = attempt.resolve("${objectKey()}.spent")
        val exact = objectSpend.toFile().readBytes()
        changeParent(objectSpend)
        assertThrows(IOException::class.java) { receipt.requireCurrent() }
        assertThrows(IOException::class.java) { cold.observeForRecovery(binding) }
        objectSpend.toFile().writeBytes(exact)
        val adopted = acquisition.adoptedSelection()
        assertEquals(true, attempts(files).settleAdopted(acquisition, adopted) {})
        val archive = checkNotNull(attempts(files).find(successor.id))
        val markerSpend = archive.resolve("${key("generations/${successor.id}.complete")}.spent")
        Files.delete(markerSpend)
        assertThrows(IOException::class.java) { journal(archive).reclaimedEvidence(acquisition) }
        assertFalse(Files.exists(markerSpend))
    }

    @Test fun adoptedAcquisitionMustSettleItsExactPrivateDraftBeforeAnotherWrite() = runBlocking {
        val (files, attempt) = fixture()
        val intent = acquisition.copy(acquisition = AcquisitionProof(successor.id, 5, proof.reviewSha256, listOf(original)))
        val live = journal(attempt).start(intent) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        spend(live, providerLeaves())
        live.recordAfterProviderClosure(successor)
        val selected = intent.adoptedSelection()
        val attempts = attempts(files)
        Files.createDirectories(files.toPath().resolve("library-selected-atelier-v1/activation-3"))
        val next = "443f27bc-4106-4298-ad09-288e5083e82a"
        val verifyChild: suspend (Intent) -> Unit = { assertEquals(intent, it) }

        assertFailsWith<IOException> {
            attempts.prepareFollowingEdit(selected, next, { binding }, {}, { selected }, verifyChild,
                readArchivedPredecessor = { _, _, _ -> binding }) {}
        }
        assertFalse(Files.exists(attempt.parent.resolve(next)))
        assertFalse(Files.exists(attempt))

        assertFailsWith<IOException> {
            attempts.prepareFollowingEdit(selected, next, { error("The catalog attempt is archived") },
                {}, { selected }, { throw IOException("The old acquisition mount no longer exists") },
                readArchivedPredecessor = { _, _, _ -> binding },
                settleDraft = { _, _ -> error("Do not settle a live draft without verifying its acquisition root") }) {}
        }
        assertFalse(Files.exists(attempt.parent.resolve(next)))

        var settled = false
        val admitted = attempts.prepareFollowingEdit(selected, next, { error("The catalog attempt is archived") },
            {}, { selected }, verifyChild, readArchivedPredecessor = { _, _, _ -> binding },
            settleDraft = { archived, archivedOnly ->
                assertFalse(archivedOnly)
                assertEquals(intent, archived)
                val terminal = attempts.requireTerminalAcquisition(archived, selected) {}
                assertEquals(successor.id, terminal.draftId)
                assertEquals(proof.reviewSha256, terminal.reviewSha256)
                settled = true
            }) {}
        assertEquals(true, settled)
        assertEquals(next, admitted.fileName.toString())
        assertFalse(Files.exists(admitted))
    }

    @Test fun rememberedAcquisitionRequiresItsRecordedPhysicalRootWithCleanupInterrupted() {
        val (files, attempt) = fixture()
        val live = journal(attempt).start(acquisition) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        spend(live, providerLeaves())
        live.recordAfterProviderClosure(successor)
        val adopted = acquisition.adoptedSelection()
        journal(attempt).acknowledgeAdopted(acquisition, adopted) {}
        Files.delete(attempt.resolve("recipe-edit.catalog-owner"))
        val attempts = attempts(files)
        val resolve = { _: Long, _: String, _: LibraryGeneration -> binding }

        attempts.requireRecordedAcquisitionRoot(adopted, rootDigest, resolve)
        assertThrows(IOException::class.java) {
            attempts.requireRecordedAcquisitionRoot(adopted, "f".repeat(64), resolve)
        }
        assertArrayEquals(catalog, attempt.resolve("catalog.sqlite").toFile().readBytes())
        assertFalse(Files.exists(attempt.resolve("recipe-edit.catalog-owner")))
    }

    @Test fun rememberedAcquisitionRequiresItsRecordedRootEvenAfterTheDraftNameMoved() {
        val (files, attempt) = fixture()
        val live = journal(attempt).start(acquisition) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        spend(live, providerLeaves())
        live.recordAfterProviderClosure(successor)
        val adopted = acquisition.adoptedSelection()
        val attempts = attempts(files)
        assertEquals(true, attempts.settleAdopted(acquisition, adopted) {})
        assertFalse(attempts.hasPreviousActiveDraft(adopted))
        val resolve = { _: Long, _: String, _: LibraryGeneration -> binding }

        attempts.requireRecordedAcquisitionRoot(adopted, rootDigest, resolve)
        assertThrows(IOException::class.java) {
            attempts.requireRecordedAcquisitionRoot(adopted, "f".repeat(64), resolve)
        }
    }

    @Test fun freshApplyAndMoveCanFollowAnExactlyArchivedAcquisitionAfterTheMountChanges() = runBlocking {
        val (files, attempt) = fixture()
        val intent = acquisition.copy(acquisition = AcquisitionProof(successor.id, 5, proof.reviewSha256, listOf(original)))
        val live = journal(attempt).start(intent) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        spend(live, providerLeaves())
        live.recordAfterProviderClosure(successor)
        val selected = intent.adoptedSelection()
        val attempts = attempts(files)
        assertEquals(true, attempts.settleAdopted(intent, selected) {})

        val drafts = SelectedAtelierDraftNamespace(files.toPath(), syncDirectory = { true })
        val ownerSeal = ascii("synthetic owner\n")
        val terminal = ascii("synthetic terminal receipt\n")
        val originalSlot = checkNotNull(drafts.use(3, ownerSeal, true, { Files.write(it, catalog) }) { it.database.parent })
        suspend fun archive(archivedOnly: Boolean = false) =
            drafts.archive(3, ownerSeal, terminal, requireAdopted = {}, archivedOnly = archivedOnly) { slot ->
                assertArrayEquals(catalog, Files.readAllBytes(slot.database))
            }
        assertFailsWith<IOException> { archive(archivedOnly = true) }
        assertArrayEquals(catalog, Files.readAllBytes(originalSlot.resolve("atelier.sqlite")))
        val archivedSlot = archive()
        val observedRoot = "f".repeat(64)
        val resolve = { _: Long, _: String, _: LibraryGeneration -> binding }
        val verifyOldRoot: suspend (Intent) -> Unit = {
            if (it.rootSha256 != observedRoot) throw IOException("The old acquisition mount no longer exists")
        }
        val verifyDraft: suspend (Intent, Boolean) -> Unit = { observed, archivedOnly ->
            assertEquals(intent, observed)
            assertEquals(true, archivedOnly)
            assertEquals(archivedSlot, archive(archivedOnly))
        }
        assertThrows(IOException::class.java) { attempts.requireRecordedAcquisitionRoot(selected, observedRoot, resolve) }

        val next = "443f27bc-4106-4298-ad09-288e5083e82a"
        val candidate = attempts.prepareFollowingEdit(selected, next, { error("Acquisition already adopted") }, {},
            { selected }, verifyOldRoot, resolve, verifyDraft) {}
        attempts.settleCurrentForPublication(selected, { error("Acquisition already adopted") }, {},
            { selected }, verifyOldRoot, resolve, verifyDraft, requireOwner = {})
        assertFalse(Files.exists(candidate))
        assertFalse(Files.exists(originalSlot))
        assertArrayEquals(catalog, Files.readAllBytes(archivedSlot.resolve("atelier.sqlite")))
    }

    @Test fun missingOriginalInventoryIsBoundedCanonicalAndDetachedFromItsCaller() {
        val eight = ('0'..'7').map { ObjectId(it.toString().repeat(64), 100L) }.reversed().toMutableList()
        val bounded = AcquisitionProof(draftId, 5, proof.reviewSha256, eight)
        assertThrows(IllegalArgumentException::class.java) {
            AcquisitionProof(draftId, 5, proof.reviewSha256, eight + ObjectId("f0".repeat(32), 100L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcquisitionProof(draftId, 5, proof.reviewSha256, listOf(original, original.copy(byteCount = 1)))
        }
        eight.clear()

        val (files, attempt) = fixture()
        val intent = acquisition.copy(acquisition = bounded)
        val live = journal(attempt).start(intent) {}
        LocalLibraryDirectory(files, sync).spendCatalogRevision(predecessor, successor) {}
        val objects = bounded.missingOriginals
        assertEquals(('0'..'7').toList(), objects.map { it.sha256.first() })
        spend(live, providerLeaves() - objectKey() + objects.associateBy { key("objects/${it.sha256}") })
        live.recordAfterProviderClosure(successor)
        assertEquals(LocalLibraryRecipeEditJournal.Observation(intent, Phase.COMPLETED), journal(attempt).observeForRecovery(binding))
        val noObjects = acquisition.copy(acquisition = AcquisitionProof(draftId, 5, proof.reviewSha256, emptyList()))
        assertThrows(IOException::class.java) { journal(attempt).inspect(noObjects) }
    }

    private fun providerLeaves(): Map<String, ObjectId> {
        val marker = successor.encode()
        return mapOf(objectKey() to original, key(successor.catalogPath) to successor.catalog,
            key("generations/${successor.id}.complete") to ObjectId(digest(marker), marker.size.toLong()))
    }

    private fun spend(live: LocalLibraryRecipeEditJournal.LiveCompletion, leaves: Map<String, ObjectId>) {
        val writer = live.acquisitionMoveAuthorization()
        leaves.entries.forEachIndexed { index, (leaf, id) ->
            writer.consume(leaf, "1".repeat(64), FileProof("4:${index + 1}", id.sha256, id.byteCount))
        }
    }

    private fun changeParent(path: Path) {
        path.toFile().writeText(path.toFile().readText(Charsets.US_ASCII).replace("\n${"1".repeat(64)}\n", "\n${"2".repeat(64)}\n"),
            Charsets.US_ASCII)
    }

    private fun fixture(): Pair<File, Path> {
        val files = roots.newFolder().canonicalFile
        val attempt = attempts(files).requireNew(successor.id)
        Files.createDirectory(attempt.parent)
        Files.createDirectory(attempt)
        attempt.resolve("catalog.sqlite").toFile().writeBytes(catalog)
        return files to attempt
    }

    private fun journal(attempt: Path) =
        LocalLibraryRecipeEditJournal(attempt.toFile(), sync, nodeIdentity = { _, attrs -> nodeIdentity(attrs) })

    private fun attempts(files: File) =
        LocalSelectedRecipeAttempts(files.toPath(), sync, nodeIdentity = { _, attrs -> nodeIdentity(attrs) })

    private fun nodeIdentity(attrs: BasicFileAttributes): Any = attrs.fileKey() ?: attrs.creationTime()
    private fun objectKey() = key("objects/${original.sha256}")
    private fun key(relativePath: String) = digest(ascii(relativePath))
    private fun ascii(value: String) = value.toByteArray(Charsets.US_ASCII)
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
