package app.pristinepage.data

import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryBackupRead
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMoveToEmptyIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.LocalMoveToEmptyAttempts
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.SelectedLibraryWriteLaneBusy
import app.pristinepage.data.library.withSelectedLibraryWriteLane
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
        val (_, reader) = publishedDestination(stage)
        val receipt = checkNotNull(journal.pending(intent.adopted) {})
        val leaf = stage.catalog.resolveSibling("move-empty.complete")
        val saved = Files.move(leaf, temporary.root.toPath().resolve("closed-completion"))
        Files.copy(saved, leaf)
        Files.getFileAttributeView(leaf, BasicFileAttributeView::class.java).setTimes(null, null, FileTime.fromMillis(1_000_000))
        assertFalse(Files.isSameFile(saved, leaf))
        assertArrayEquals(Files.readAllBytes(saved), Files.readAllBytes(leaf))
        assertThrows(IOException::class.java) { journal.acknowledge(receipt, intent.adopted, {}, {}, reader) }
        assertFalse(Files.exists(leaf.resolveSibling("move-empty.ack")))
        val replacement = checkNotNull(journal.pending(intent.adopted) {})
        stage.catalog.toFile().writeText("b".repeat(512))
        assertThrows(IOException::class.java) { journal.acknowledge(replacement, intent.adopted, {}, {}, reader) }
        assertFalse(Files.exists(leaf.resolveSibling("move-empty.ack")))
    }

    @Test fun acknowledgmentIsPrivateAndOnlyResolvesItsAdoptedBinding() {
        val journal = attempts()
        val intent = LibraryMoveToEmptyIntent.capture(selected, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val stage = staged(journal)
        stage.recordIntent(intent) {}.complete {}
        val (_, reader) = publishedDestination(stage)
        val receipt = checkNotNull(journal.pending(selected) {})
        assertThrows(IOException::class.java) { attempts().acknowledgedDestinationRoot(intent.adopted) {} }
        assertThrows(IOException::class.java) { journal.acknowledgedDestinationRoot(intent.adopted) {} }
        assertThrows(IOException::class.java) { journal.acknowledge(receipt, selected, {}, {}, reader) }
        assertEquals(receipt, journal.pending(intent.adopted) {})
        journal.acknowledge(receipt, intent.adopted, {}, {}, reader)
        assertEquals("c".repeat(64), journal.acknowledgedDestinationRoot(intent.adopted) {})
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

    @Test fun firstProviderCreateRefusesAnInPlaceSameLengthCatalogEditAfterIntent() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val live = stage.recordIntent(intent) {}
        live.requireFirstCreate()
        java.io.RandomAccessFile(stage.catalog.toFile(), "rw").use { file ->
            file.writeByte('b'.code)
            assertEquals(512L, file.length())
        }
        assertThrows(IOException::class.java) { live.requireFirstCreate() }
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.complete")))
    }

    @Test fun definiteLateAcknowledgmentRefusalKeepsTheExactCompletionRecoverable() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val (_, reader) = publishedDestination(stage)
        assertThrows(IOException::class.java) {
            journal.acknowledge(receipt, intent.adopted, {}, { throw IOException("Late grant loss") }, reader)
        }
        assertEquals(receipt, journal.pending(intent.adopted) {})
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.ack")))
        journal.acknowledge(receipt, intent.adopted, {}, {}, reader)
        assertNull(journal.pending(intent.adopted) {})
    }

    @Test fun missingDestinationMarkerAfterAdoptionCannotLinkAnAcknowledgment() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val (marker, reader) = publishedDestination(stage)
        reader.requireCurrent(generation)
        val retained = Files.move(marker, temporary.root.toPath().resolve("retained-marker"))
        assertThrows(IOException::class.java) {
            journal.acknowledge(receipt, intent.adopted, {}, {}, reader)
        }
        assertEquals(receipt, journal.pending(intent.adopted) {})
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.ack")))
        Files.move(retained, marker)
        journal.acknowledge(receipt, intent.adopted, {}, {}, reader)
        assertNull(journal.pending(intent.adopted) {})
    }

    @Test fun catalogDisappearingDuringFinalRootCheckDoesNotBecomeAnAcknowledgedMove() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val (marker, reader) = publishedDestination(stage)
        val catalog = marker.parent.parent.resolve(generation.catalogPath)
        val retained = temporary.root.toPath().resolve("retained-destination-catalog")
        var rootChecks = 0
        assertThrows(IOException::class.java) {
            journal.acknowledge(receipt, intent.adopted, {}, {
                if (++rootChecks == 2) Files.move(catalog, retained)
            }, reader)
        }
        assertTrue(Files.isRegularFile(retained))
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.ack")))
        assertEquals(receipt, journal.pending(intent.adopted) {})
    }

    @Test fun catalogLossAfterTheAcknowledgmentLinkWithholdsDeliveryWithoutRelinking() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val (marker, reader) = publishedDestination(stage)
        val catalog = marker.parent.parent.resolve(generation.catalogPath)
        val retained = temporary.root.toPath().resolve("retained-destination-catalog")
        val acknowledgment = stage.catalog.resolveSibling("move-empty.ack")
        var removed = false
        assertThrows(IOException::class.java) {
            journal.acknowledge(receipt, intent.adopted, {}, {
                if (Files.exists(acknowledgment) && !removed) {
                    Files.move(catalog, retained)
                    removed = true
                }
            }, reader)
        }
        assertTrue(removed)
        val linked = Files.readAllBytes(acknowledgment)
        Files.move(retained, catalog)
        assertThrows(IOException::class.java) { journal.acknowledge(receipt, intent.adopted, {}, {}, reader) }
        assertArrayEquals(linked, Files.readAllBytes(acknowledgment))
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.keep-default")))
    }

    @Test fun heldWriteLaneReportsRetryableContentionAndDoesNotRunTheOtherOperation() {
        val owner = temporary.newFolder().canonicalFile.toPath()
        withSelectedLibraryWriteLane(owner) {
            assertThrows(SelectedLibraryWriteLaneBusy::class.java) {
                withSelectedLibraryWriteLane(owner) { error("A second writer entered the lane") }
            }
        }
        withSelectedLibraryWriteLane(owner) { it.requireCurrent(owner) }
    }

    @Test fun keepingDefaultAfterACopyRetainsBothCopiesAndPreventsLaterAdoption() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val (marker, reader) = publishedDestination(stage)
        val markerBefore = Files.readAllBytes(marker)
        val catalogBefore = Files.readAllBytes(stage.catalog)
        assertThrows(IOException::class.java) { journal.keepDefault(receipt, intent.adopted) {} }
        assertEquals(receipt, journal.pending(default) {})

        journal.keepDefault(receipt, default) {}

        val reopened = LocalMoveToEmptyAttempts(stage.catalog.parent.parent.parent, DirectorySync { true }, ::nodeIdentity)
        reopened.requireClear(default) {}
        assertNull(reopened.pending(default) {})
        assertThrows(IOException::class.java) { reopened.pending(intent.adopted) {} }
        assertThrows(IOException::class.java) { reopened.keepDefault(receipt, default) {} }
        assertThrows(IOException::class.java) { reopened.allocate(generation.id) }
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.ack")))
        assertArrayEquals(catalogBefore, Files.readAllBytes(stage.catalog))
        assertArrayEquals(markerBefore, Files.readAllBytes(marker))
        reader.requireCurrent(generation)
    }

    @Test fun aClosedKeepDefaultStageWithoutItsLinkRemainsPendingUntilFreshConfirmation() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        stage.recordIntent(intent) {}.complete {}
        val held = Files.write(stage.catalog.resolveSibling(".pristinepage-keep-default-fixture.part"), intent.keepDefault())
        val observed = checkNotNull(journal.pending(default) {})
        assertEquals(LibraryMoveToEmptyIntent.Recovery.Adopt, observed.recovery(default, 11))
        assertFalse(observed.keptDefault)
        assertFalse(Files.exists(held.resolveSibling("move-empty.keep-default")))
        journal.keepDefault(observed, default) {}
        assertNull(journal.pending(default) {})
        assertTrue(Files.isSameFile(held, held.resolveSibling("move-empty.keep-default")))
    }

    @Test fun aTypedKeepDefaultStageCannotBeAnAliasOfTheCompletionRecord() {
        val journal = attempts()
        val stage = staged(journal)
        val intent = LibraryMoveToEmptyIntent.capture(default, "b".repeat(64), targetGrant, "c".repeat(64), generation, 11)
        val receipt = stage.recordIntent(intent) {}.complete {}
        val completed = stage.catalog.resolveSibling("move-empty.complete")
        val held = Files.createLink(stage.catalog.resolveSibling(".pristinepage-keep-default-fixture.part"), completed)
        assertThrows(IOException::class.java) {
            journal.keepDefault(checkNotNull(journal.pending(default) {}), default) {}
        }
        assertFalse(Files.exists(stage.catalog.resolveSibling("move-empty.keep-default")))
        assertTrue(Files.isSameFile(held, completed))
        assertArrayEquals(intent.completion(), Files.readAllBytes(completed))
        assertFalse(receipt.keptDefault)
    }

    private fun publishedDestination(stage: LocalMoveToEmptyAttempts.Stage): Pair<Path, LibraryBackupRead> {
        val destination = temporary.newFolder().canonicalFile.toPath()
        val reader = LibraryBackupRead(LocalLibraryDirectory(destination.toFile(), DirectorySync { true }),
            temporary.newFolder().canonicalFile.toPath(), 1024)
        val catalog = destination.resolve("catalogs/${generation.id}.sqlite")
        Files.createDirectory(catalog.parent)
        Files.copy(stage.catalog, catalog)
        val marker = destination.resolve("generations/${generation.id}.complete")
        Files.createDirectory(marker.parent)
        Files.write(marker, generation.encode())
        return marker to reader
    }

    private fun attempts(): LocalMoveToEmptyAttempts =
        LocalMoveToEmptyAttempts(temporary.newFolder().canonicalFile.toPath(), DirectorySync { true }, ::nodeIdentity)

    // The Windows test JVM exposes no file key; the substitution test independently proves different inodes.
    private fun nodeIdentity(path: Path): Any =
        Files.readAttributes(path, BasicFileAttributes::class.java).let { node -> node.fileKey() ?: node.creationTime() }

    private fun staged(journal: LocalMoveToEmptyAttempts): LocalMoveToEmptyAttempts.Stage =
        journal.allocate(generation.id).also { it.catalog.toFile().writeText("a".repeat(512)) }

    private fun grant(n: Int, name: String) =
        LibraryFolderGrantRecord(id(n), "content://com.android.externalstorage.documents/tree/home%3A$name", 3)

    private fun id(n: Int) = "12000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
}
