package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMergeIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryMergeJournal
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalSelectedMergeAttempts
import app.pristinepage.data.library.SelectedLibraryMoveIntent
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalSelectedMergeAttemptsTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()
    private val payload = ObjectId("471be6558b665e4f6dd49f1184814d1491b0315d466beea768c153cc5500c836", 512)
    private val destination = LibraryGeneration(id(100), id(101), null, 8, payload)
    private val incoming = LibraryGeneration(id(200), id(201), null, 8, payload)

    @Test fun verifiedCompletionAdmitsANewIdButNeverReissuesThePriorId() {
        val (root, attempts) = fixture()
        val first = complete(attempts, 1)
        val firstStage = File(root, "merge-stages/${id(1)}")
        val before = File(firstStage, "selected-merge.complete").readBytes()
        assertThrows(IOException::class.java) { attempts.allocate(id(1)) }
        val second = complete(attempts, 2)
        assertEquals(id(2), second.candidate.id)
        assertEquals(first, firstReceipt(root, 1))
        assertArrayEquals(before, File(firstStage, "selected-merge.complete").readBytes())
    }

    @Test fun aBoundMoveReceiptRetainsItsIntentWithoutConsumingAnotherMergeSlot() {
        val (_, attempts) = fixture()
        val allocated = attempts.allocate(id(1))
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val first = intent(1)
        val move = SelectedLibraryMoveIntent(first.candidate.id, 2, first.incomingRootKey, first.destinationRootKey,
            LibraryFolderGrantRecord(id(50), "content://com.android.externalstorage.documents/tree/home%3ASource", 3),
            LibraryFolderGrantRecord(id(51), "content://com.android.externalstorage.documents/tree/home%3ATarget", 3), incoming, destination)
        val receipt = allocated.stage.resolve("move.intent").toFile()
        allocated.journal.startSelected(first, move = move).recordCompletion(first.candidate)
        Files.createLink(allocated.stage.resolve(".pristinepage-move.part"), receipt.toPath())
        assertThrows(IOException::class.java) { attempts.allocate(id(1)) }
        assertEquals(intent(2), complete(attempts, 2))
        assertArrayEquals(move.encode(), receipt.readBytes())
    }

    @Test fun coldMoveReadbackRequiresAMoveCompletionAndKeepsEveryRetainedFile() {
        val (root, attempts) = fixture()
        assertNull(attempts.inspectCompletedMove(id(1)))
        complete(attempts, 1)
        assertNull(attempts.inspectCompletedMove(id(1)))
        val allocated = attempts.allocate(id(2))
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val second = intent(2)
        val move = move(second)
        val live = allocated.journal.startSelected(second, move = move)
        assertNull(attempts.inspectCompletedMove(id(2)))
        live.recordCompletion(second.candidate)
        val reopened = LocalSelectedMergeAttempts(root.toPath()) { journal(it) }
        val expected = LocalLibraryMergeJournal.SelectedState(second, completed = true, move = move)
        assertEquals(expected, reopened.inspectCompletedMove(id(2)))
        val receipt = allocated.stage.resolve("selected-merge.complete")
        val pending = allocated.stage.resolve(".pristinepage-cold-copy.part")
        Files.copy(receipt, pending)
        assertThrows(IOException::class.java) { reopened.inspectCompletedMove(id(2)) }
        assertArrayEquals(Files.readAllBytes(receipt), Files.readAllBytes(pending))
        Files.delete(pending)
        Files.createLink(pending, receipt)
        assertEquals(expected, reopened.inspectCompletedMove(id(2)))
        assertTrue(Files.isSameFile(receipt, pending))
    }

    @Test fun discoveryFindsAnInterruptedMoveForItsExactSelectionWithoutTreatingImportAsMove() {
        val (root, attempts) = fixture()
        val generic = complete(attempts, 1)
        val merge = intent(2)
        val move = move(merge).copy(bootCount = 9)
        val issuing = selected(move.issuingActivation, move.sourceGrant, move.source)
        assertNull(attempts.discoverMove(issuing))
        val allocation = attempts.allocate(id(2))
        allocation.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val live = allocation.journal.startSelected(merge, move = move)
        assertEquals(LocalLibraryMergeJournal.SelectedState(merge, false, move), attempts.discoverMove(issuing))
        assertNull(attempts.discoverMove(selected(move.issuingActivation + 1, move.sourceGrant, move.source)))
        assertThrows(IOException::class.java) { attempts.discoverMove(selected(move.issuingActivation + 1, move.destinationGrant, merge.candidate)) }
        live.recordCompletion(merge.candidate)
        val reopened = LocalSelectedMergeAttempts(root.toPath()) { journal(it) }
        val expected = LocalLibraryMergeJournal.SelectedState(merge, true, move)
        assertEquals(expected, reopened.discoverMove(issuing))
        assertEquals(expected, reopened.discoverMove(selected(move.issuingActivation + 1, move.destinationGrant, merge.candidate)))
        assertNull(reopened.discoverMove(selected(move.issuingActivation + 2, move.destinationGrant, merge.candidate)))
        assertEquals(generic, firstReceipt(root, 1))
    }

    @Test fun discoveryRefusesUnexplainedFilesEvenBesideAGenericReceiptOrAnIncompleteMove() {
        val (root, attempts) = fixture()
        complete(attempts, 1)
        val merge = intent(2)
        val move = move(merge).copy(bootCount = 9)
        val selection = selected(move.issuingActivation, move.sourceGrant, move.source)
        val allocated = attempts.allocate(merge.candidate.id)
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        allocated.journal.startSelected(merge, move = move)
        for (operation in listOf(id(1), id(2))) {
            val partial = File(root, "merge-stages/$operation/.pristinepage-unbound.part")
            partial.writeText("retained interruption")
            assertThrows(IOException::class.java) { attempts.discoverMove(selection) }
            assertEquals("retained interruption", partial.readText())
            Files.delete(partial.toPath())
        }
    }

    @Test fun discoveryRefusesTwoCompletedMovesBoundToTheSameIssuingSelection() {
        val (root, attempts) = fixture()
        for (number in 1..2) {
            val merge = intent(number)
            val allocated = attempts.allocate(merge.candidate.id)
            allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
            allocated.journal.startSelected(merge, move = move(merge).copy(bootCount = 9)).recordCompletion(merge.candidate)
        }
        val move = move(intent(1))
        val issuing = selected(move.issuingActivation, move.sourceGrant, move.source)
        assertThrows(IOException::class.java) { attempts.discoverMove(issuing) }
        assertEquals((1..2).map(::id), File(root, "merge-stages").list()?.sorted())
    }

    @Test fun discoveryRefusesTwoIncompleteMovesEvenWithDifferentIssuingBindings() {
        val (root, attempts) = fixture()
        val stages = (1..2).map { number ->
            val merge = intent(number)
            val move = move(merge).copy(issuingActivation = number + 1L, bootCount = 9)
            val allocated = attempts.allocate(merge.candidate.id)
            allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
            allocated.journal.startSelected(merge, move = move).recordCompletion(merge.candidate)
            allocated.stage
        }
        // A second incomplete attempt could not be allocated normally. Model contradictory retained evidence.
        stages.forEach { Files.delete(it.resolve("selected-merge.complete")) }
        val move = move(intent(1))
        val issuing = selected(move.issuingActivation, move.sourceGrant, move.source)
        assertThrows(IOException::class.java) { attempts.discoverMove(issuing) }
        assertEquals((1..2).map(::id), File(root, "merge-stages").list()?.sorted())
    }

    @Test fun coldMoveReadbackRefusesAnUnexplainedRetainedNodeCreatedDuringVerification() {
        var inject = false
        val (root, attempts) = fixture(DirectorySync { parent ->
            if (inject && parent.name == id(1)) File(parent, "retained-alien").writeText("preserve")
            true
        })
        val allocated = attempts.allocate(id(1))
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val first = intent(1)
        allocated.journal.startSelected(first, move = move(first)).recordCompletion(first.candidate)
        inject = true
        assertThrows(IOException::class.java) { attempts.inspectCompletedMove(id(1)) }
        assertEquals("preserve", File(root, "merge-stages/${id(1)}/retained-alien").readText())
    }

    @Test fun coldMoveReadbackRejectsAllowedInventoryThatChangesAcrossTheBarrier() {
        var rename = false
        val (root, attempts) = fixture(DirectorySync { parent ->
            if (rename && parent.name == id(1)) {
                rename = false
                Files.move(parent.resolve(".pristinepage-original.part").toPath(), parent.resolve(".pristinepage-renamed.part").toPath())
            }
            true
        })
        val allocated = attempts.allocate(id(1))
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val first = intent(1)
        allocated.journal.startSelected(first, move = move(first)).recordCompletion(first.candidate)
        val receipt = allocated.stage.resolve("selected-merge.complete")
        Files.createLink(allocated.stage.resolve(".pristinepage-original.part"), receipt)
        rename = true
        assertThrows(IOException::class.java) { attempts.inspectCompletedMove(id(1)) }
        assertFalse(rename)
        assertTrue(Files.isSameFile(receipt, File(root, "merge-stages/${id(1)}/.pristinepage-renamed.part").toPath()))
    }

    @Test fun anUnresolvedPriorAttemptBlocksAnotherWriteWithoutChangingEvidence() {
        val (root, attempts) = fixture()
        val allocated = attempts.allocate(id(1))
        val catalog = allocated.stage.resolve("catalog.sqlite").toFile().apply { writeText("a".repeat(512)) }
        assertThrows(IOException::class.java) { attempts.allocate(id(2)) }
        val first = intent(1)
        allocated.journal.startSelected(first)
        val recorded = allocated.stage.resolve("merge.intent").toFile().readBytes()
        assertThrows(IOException::class.java) { attempts.allocate(id(2)) }
        assertEquals(listOf(id(1)), File(root, "merge-stages").list()?.toList())
        assertEquals("a".repeat(512), catalog.readText())
        assertArrayEquals(recorded, allocated.stage.resolve("merge.intent").toFile().readBytes())
    }

    @Test fun unknownPrivateEntriesRefuseAdmissionAndStayUntouched() {
        val (root, attempts) = fixture()
        complete(attempts, 1)
        val unknown = File(root, "unexpected").apply { writeText("retain") }
        assertThrows(IOException::class.java) { attempts.allocate(id(2)) }
        assertEquals("retain", unknown.readText())
    }

    @Test fun aCompletedReceiptDoesNotHideUnrelatedRetainedStageBytes() {
        val (root, attempts) = fixture()
        complete(attempts, 1)
        val firstStage = File(root, "merge-stages/${id(1)}")
        val remainder = File(firstStage, ".pristinepage-interrupted.part").apply { writeText("retain") }
        val receipt = File(firstStage, "selected-merge.complete")
        val before = receipt.readBytes()
        assertThrows(IOException::class.java) { attempts.allocate(id(2)) }
        assertEquals(listOf(id(1)), File(root, "merge-stages").list()?.toList())
        assertEquals("retain", remainder.readText())
        assertArrayEquals(before, receipt.readBytes())
    }

    @Test fun theExactHardLinkedJournalTemporaryNameDoesNotBlockAnotherAttempt() {
        val (root, attempts) = fixture()
        complete(attempts, 1)
        val firstStage = File(root, "merge-stages/${id(1)}")
        val temporary = firstStage.resolve(".pristinepage-proved.part")
        val receipt = firstStage.resolve("selected-merge.complete")
        Files.createLink(temporary.toPath(), receipt.toPath())
        assertEquals(intent(2), complete(attempts, 2))
        assertTrue(Files.isSameFile(temporary.toPath(), receipt.toPath()))
    }

    @Test fun lostAuthorityDuringPriorReceiptSyncDoesNotConsumeAFreshSlot() {
        var revokeOnSync = false
        var authorized = true
        val (root, attempts) = fixture(DirectorySync { directory ->
            if (revokeOnSync && directory.name == id(1)) authorized = false
            true
        })
        complete(attempts, 1)
        revokeOnSync = true
        fun requireAuthority() {
            if (!authorized) throw IOException("No current append authority")
        }
        assertThrows(IOException::class.java) { attempts.allocate(id(2), requireAuthority = ::requireAuthority) }
        assertFalse(authorized)
        assertEquals(listOf(id(1)), File(root, "merge-stages").list()?.toList())
        revokeOnSync = false
        authorized = true
        assertEquals(id(2), attempts.allocate(id(2), requireAuthority = ::requireAuthority).stage.fileName.toString())
    }

    @Test fun completedAttemptsStayBoundedUntilAnExplicitRetentionPolicyExists() {
        val (root, attempts) = fixture()
        for (n in 1..4) complete(attempts, n)
        assertThrows(IOException::class.java) { attempts.allocate(id(5)) }
        assertEquals((1..4).map(::id), File(root, "merge-stages").list()?.sorted())
        assertEquals(intent(4), firstReceipt(root, 4))
    }

    private fun fixture(sync: DirectorySync = DirectorySync { true }): Pair<File, LocalSelectedMergeAttempts> {
        val root = temporary.newFolder().canonicalFile.resolve("selected")
        return root to LocalSelectedMergeAttempts(root.toPath()) { journal(it, sync) }
    }

    private fun journal(root: Path, sync: DirectorySync = DirectorySync { true }) =
        LocalLibraryMergeJournal(root.toFile(), root.parent, sync, nodeIdentity = { _, attrs -> attrs.fileKey() ?: attrs.creationTime() })

    private fun complete(attempts: LocalSelectedMergeAttempts, n: Int): LibraryMergeIntent {
        val allocated = attempts.allocate(id(n))
        allocated.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        return intent(n).also { allocated.journal.startSelected(it).recordCompletion(it.candidate) }
    }

    private fun firstReceipt(root: File, n: Int): LibraryMergeIntent? =
        journal(root.toPath()).inspectSelected(id(n))?.takeIf { it.completed }?.intent

    private fun intent(n: Int) =
        LibraryMergeIntent("a".repeat(64), "b".repeat(64), destination, incoming, destination.copy(id = id(n), predecessorId = destination.id))

    private fun move(intent: LibraryMergeIntent) = SelectedLibraryMoveIntent(intent.candidate.id, 2, intent.incomingRootKey, intent.destinationRootKey,
        LibraryFolderGrantRecord(id(50), "content://com.android.externalstorage.documents/tree/home%3ASource", 3),
        LibraryFolderGrantRecord(id(51), "content://com.android.externalstorage.documents/tree/home%3ATarget", 3), incoming, destination)

    private fun selected(activation: Long, grant: LibraryFolderGrantRecord, generation: LibraryGeneration): LocalSelectedLibraryAuthority.Selected.Folder {
        val selection = ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, generation.id),
            ActiveLibraryFence.Identity(generation.libraryId, activation))
        return LocalSelectedLibraryAuthority.Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(selection, grant, generation), grant, generation)
    }

    private fun id(n: Int) = UUID(0, n.toLong()).toString()
}
