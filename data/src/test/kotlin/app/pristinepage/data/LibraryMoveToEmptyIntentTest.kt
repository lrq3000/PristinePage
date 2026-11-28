package app.pristinepage.data

import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMoveToEmptyIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.LocalMoveToEmptyAttempts
import app.pristinepage.data.files.DirectorySync
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryMoveToEmptyIntentTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()
    private val payload = ObjectId("471be6558b665e4f6dd49f1184814d1491b0315d466beea768c153cc5500c836", 512)
    private val default = Selected.Default(Selection(Location.Default, Identity(id(1), 4)))
    private val sourceGrant = grant(2, "Source")
    private val targetGrant = grant(3, "Destination")
    private val generation = LibraryGeneration(id(1), id(4), null, 8, payload)
    private val sourceGeneration = generation.copy(id = id(5), predecessorId = id(6))
    private val selected = Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(
        Selection(Location.Folder(sourceGrant.grantId, sourceGeneration.id), Identity(id(1), 4)),
        sourceGrant, sourceGeneration,
    ), sourceGrant, sourceGeneration)

    @Test fun completedDefaultMoveNominatesOnlyItsExactIssuingAndAdoptedBindings() {
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val adopted = Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(
            Selection(Location.Folder(targetGrant.grantId, generation.id), Identity(id(1), 5)),
            targetGrant, generation,
        ), targetGrant, generation)
        for (boot in listOf(null, 10, 12)) {
            assertNull(intent.match(default, boot))
            assertNull(intent.match(adopted, boot))
        }
        assertEquals(LibraryMoveToEmptyIntent.Recovery.Adopt, intent.match(default, 11))
        assertEquals(LibraryMoveToEmptyIntent.Recovery.VerifyAdopted, intent.match(adopted, 11))
        assertNull(intent.match(default.copy(selection = default.selection.copy(identity = Identity(id(1), 6))), 11))
        assertNull(intent.match(adopted.copy(grant = grant(7, "Destination")), 11))
        assertNull(intent.match(selected, 11))
    }

    @Test fun selectedMoveRejectsAliasExistingDestinationGenerationAndWrongLibrary() {
        fun attempt(grant: LibraryFolderGrantRecord = targetGrant, root: String = "c".repeat(64),
            child: LibraryGeneration = generation,
        ) = LibraryMoveToEmptyIntent.capture(selected, "b".repeat(64), grant, root, child, 11)
        assertThrows(IllegalArgumentException::class.java) { attempt(grant = sourceGrant.copy(grantId = id(7))) }
        assertThrows(IllegalArgumentException::class.java) { attempt(root = "b".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) { attempt(child = generation.copy(predecessorId = id(8))) }
        assertThrows(IllegalArgumentException::class.java) { attempt(child = generation.copy(id = sourceGeneration.id)) }
        assertThrows(IllegalArgumentException::class.java) { attempt(child = generation.copy(libraryId = id(8))) }
        assertThrows(IllegalArgumentException::class.java) { attempt(grant = targetGrant.copy(returnedModes = 1)) }
    }

    @Test fun recoveryRecordIsCanonicalBoundedAndNotInterchangeableWithIntent() {
        for (origin in listOf(default, selected)) {
            val intent = LibraryMoveToEmptyIntent.capture(origin, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
            val bytes = intent.encode()
            val closed = intent.completion()
            assertEquals(intent, LibraryMoveToEmptyIntent.read(bytes.inputStream()))
            intent.requireCompletion(closed.inputStream())
            assertThrows(IOException::class.java) { intent.requireCompletion(bytes.inputStream()) }
            assertThrows(IOException::class.java) { LibraryMoveToEmptyIntent.read(closed.inputStream()) }
            assertThrows(IOException::class.java) { LibraryMoveToEmptyIntent.read((bytes + byteArrayOf(10)).inputStream()) }
            assertThrows(IOException::class.java) { LibraryMoveToEmptyIntent.read(ByteArray(12_000) { 65 }.inputStream()) }
            val otherRoot = LibraryMoveToEmptyIntent.capture(origin, "b".repeat(64), targetGrant, "d".repeat(64), generation, 11)
            assertThrows(IOException::class.java) { otherRoot.requireCompletion(closed.inputStream()) }
        }
    }

    @Test fun durableIntentAloneNeverAuthorizesAdoptionOrATwiceInvokedWriter() {
        val journal = attempts()
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val stage = staged(journal)
        val live = stage.recordIntent(intent) {}
        val retained = checkNotNull(journal.pending(default) {})
        assertEquals(intent, retained.intent)
        assertFalse(retained.completed)
        assertNull(retained.recovery(default, 11))
        assertThrows(IOException::class.java) { journal.allocate(generation.id) }
        live.complete {}
        assertTrue(checkNotNull(journal.pending(default) {}).completed)
        assertThrows(IOException::class.java) { live.complete {} }
        assertThrows(IOException::class.java) {
            journal.pending(default.copy(selection = default.selection.copy(identity = Identity(id(1), 6)))) {}
        }
    }

    @Test fun replacedCompletionAndChangedCatalogCannotAuthorizeAcknowledgment() {
        val journal = attempts()
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val stage = staged(journal)
        val live = stage.recordIntent(intent) {}
        live.complete {}
        val receipt = checkNotNull(journal.pending(intent.adopted) {})
        val leaf = stage.catalog.resolveSibling("move-empty.complete")
        val saved = Files.move(leaf, temporary.root.toPath().resolve("closed-completion"))
        Files.copy(saved, leaf)
        Files.getFileAttributeView(leaf, BasicFileAttributeView::class.java).setTimes(null, null, FileTime.fromMillis(1_000_000))
        assertFalse(Files.isSameFile(saved, leaf))
        assertArrayEquals(Files.readAllBytes(saved), Files.readAllBytes(leaf))
        assertThrows(IOException::class.java) { journal.acknowledge(receipt, intent.adopted, {}) }
        assertFalse(Files.exists(leaf.resolveSibling("move-empty.ack")))
        val replacement = checkNotNull(journal.pending(intent.adopted) {})
        stage.catalog.toFile().writeText("b".repeat(512))
        assertThrows(IOException::class.java) { journal.acknowledge(replacement, intent.adopted, {}) }
        assertFalse(Files.exists(leaf.resolveSibling("move-empty.ack")))
    }

    @Test fun acknowledgmentIsPrivateAndOnlyResolvesItsAdoptedBinding() {
        val journal = attempts()
        val intent = LibraryMoveToEmptyIntent.capture(selected, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val stage = staged(journal)
        stage.recordIntent(intent) {}.complete {}
        val receipt = checkNotNull(journal.pending(selected) {})
        assertThrows(IOException::class.java) { journal.acknowledge(receipt, selected, {}) }
        assertEquals(receipt, journal.pending(intent.adopted) {})
        journal.acknowledge(receipt, intent.adopted, {})
        assertNull(journal.pending(intent.adopted) {})
        assertThrows(IOException::class.java) { journal.pending(selected) {} }
        assertTrue(Files.isRegularFile(stage.catalog))
        assertThrows(IOException::class.java) { journal.allocate(generation.id) }
    }

    @Test fun aLinkedCompletionSurvivesAnUnacknowledgedTemporaryUnlink() {
        val journal = attempts()
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val stage = staged(journal)
        stage.recordIntent(intent) {}.complete {}
        val complete = stage.catalog.resolveSibling("move-empty.complete")
        val part = Files.createLink(complete.resolveSibling(".pristinepage-fixture.part"), complete)
        assertTrue(Files.isSameFile(part, complete))
        assertTrue(checkNotNull(journal.pending(default) {}).completed)
        val saved = Files.move(part, temporary.root.toPath().resolve("kept-completion-link"))
        Files.copy(saved, part)
        assertFalse(Files.isSameFile(part, complete))
        assertThrows(IOException::class.java) { journal.pending(default) {} }
    }

    @Test fun liveWriterRefusesReplacedAttemptBeforeAnotherProviderCall() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val live = stage.recordIntent(intent) {}
        val path = stage.catalog.parent
        val retained = Files.move(path, temporary.root.toPath().resolve("retained-attempt"))
        Files.createDirectory(path)
        Files.copy(retained.resolve("catalog.sqlite"), stage.catalog)
        Files.copy(retained.resolve("move-empty.intent"), path.resolve("move-empty.intent"))
        Files.getFileAttributeView(path, BasicFileAttributeView::class.java).setTimes(null, null, FileTime.fromMillis(1_000_000))
        assertFalse(Files.isSameFile(path, retained))
        assertThrows(IOException::class.java) { live.requireWriter() }
    }

    @Test fun definiteLateAcknowledgmentRefusalKeepsTheExactCompletionRecoverable() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        assertThrows(IOException::class.java) {
            journal.acknowledge(receipt, intent.adopted, {}, requireLive = { throw IOException("Late grant loss") })
        }
        assertEquals(receipt, journal.pending(intent.adopted) {})
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.ack")))
        journal.acknowledge(receipt, intent.adopted, {})
        assertNull(journal.pending(intent.adopted) {})
    }

    private fun attempts(): LocalMoveToEmptyAttempts =
        LocalMoveToEmptyAttempts(temporary.newFolder().canonicalFile.toPath(), DirectorySync { true }) {
            // The Windows test JVM exposes no file key; the substitution test independently proves different inodes.
            Files.readAttributes(it, BasicFileAttributes::class.java).let { node -> node.fileKey() ?: node.creationTime() }
        }

    private fun staged(journal: LocalMoveToEmptyAttempts): LocalMoveToEmptyAttempts.Stage =
        journal.allocate(generation.id).also { it.catalog.toFile().writeText("a".repeat(512)) }

    private fun grant(n: Int, name: String) =
        LibraryFolderGrantRecord(id(n), "content://com.android.externalstorage.documents/tree/home%3A$name", 3)

    private fun id(n: Int) = "12000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
}
