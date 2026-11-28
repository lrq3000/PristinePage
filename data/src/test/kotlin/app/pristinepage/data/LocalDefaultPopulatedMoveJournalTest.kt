package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.DefaultPopulatedMoveIntent
import app.pristinepage.data.library.LibraryCatalogMerge
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMergeIntent
import app.pristinepage.data.library.LibraryMergePublication
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalDefaultPopulatedMoveJournal
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.library.backupSha256
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalDefaultPopulatedMoveJournalTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()
    private val sourceBytes = ByteArray(512) { 's'.code.toByte() }
    private val childBytes = ByteArray(512) { 'c'.code.toByte() }
    private val source = LibraryGeneration(id(1), id(2), null, 8, ObjectId(backupSha256(sourceBytes), 512))
    private val baselineBytes = ByteArray(512) { 'b'.code.toByte() }
    private val baseline = LibraryGeneration(id(3), id(4), null, 8, ObjectId(backupSha256(baselineBytes), 512))
    private val child = baseline.copy(id = id(5), predecessorId = baseline.id, catalog = ObjectId(backupSha256(childBytes), 512))
    private val move = DefaultPopulatedMoveIntent(
        Selected.Default(Selection(Location.Default, Identity(source.libraryId, 3))),
        LibraryFolderGrantRecord(id(6), "content://com.android.externalstorage.documents/tree/home%3ADestination", 3),
        LibraryMergeIntent("b".repeat(64), "c".repeat(64), baseline, source, child), 19,
    )

    @Test fun durableIntentDoesNotBecomeACompletionWhenTheWriterDisappears() {
        val f = Fixture()
        assertNull(f.journal().inspect(child.id) {})
        val writer = f.stage.start(move)
        writer.requireWriter()

        val pending = f.journal().inspect(child.id) {}
        assertEquals(move, pending?.intent)
        assertFalse(checkNotNull(pending).completed)
        assertThrows(IOException::class.java) { f.journal().allocate(child.id) {} }
        assertFalse(Files.exists(f.path.resolve("move-default-populated.complete")))

        val publication = f.publish(writer)
        val completed = writer.complete(publication) {}
        assertTrue(completed.completed)
        assertEquals(completed, f.journal().inspect(child.id) {})
        assertThrows(IOException::class.java) { writer.complete(publication) {} }
        assertThrows(IOException::class.java) { writer.requireWriter() }
        assertArrayEquals(sourceBytes, Files.readAllBytes(f.sourceFile))
        assertArrayEquals(childBytes, Files.readAllBytes(f.childFile))
    }

    @Test fun aChangedPrivateSourceCatalogCannotPassTheFirstMutationGuard() {
        val f = Fixture()
        val writer = f.stage.start(move)
        val publication = f.publish(writer)
        Files.write(f.sourceFile, childBytes)
        assertThrows(IOException::class.java) { writer.requireFirstMutation() }
        assertThrows(IOException::class.java) { writer.complete(publication) {} }
        assertFalse(Files.exists(f.path.resolve("move-default-populated.complete")))
        assertArrayEquals(childBytes, Files.readAllBytes(f.sourceFile))
    }

    @Test fun aCatalogEditAtTheIntentDirectoryBarrierCannotReleaseALiveWriter() {
        val f = Fixture()
        var tampered = false
        f.onSync = DirectorySync { dir ->
            if (dir.toPath() == f.path && Files.list(f.path).use { files ->
                    files.anyMatch { it.fileName.toString().endsWith(".part") }
                }) {
                tampered = true
                Files.write(f.childFile, sourceBytes)
            }
            true
        }
        assertThrows(IOException::class.java) { f.stage.start(move) }
        assertTrue(tampered)
        assertThrows(IOException::class.java) { f.journal().inspect(child.id) {} }
        assertFalse(Files.exists(f.path.resolve("move-default-populated.complete")))
    }

    @Test fun aFalseCatalogOrCompletionCannotBeSubstitutedOnColdRead() {
        val f = Fixture()
        val writer = f.stage.start(move)
        writer.complete(f.publish(writer)) {}
        val completion = f.path.resolve("move-default-populated.complete")
        Files.write(completion, "selected-merge.complete\n".encodeToByteArray())
        assertThrows(IOException::class.java) { f.journal().inspect(child.id) {} }
        assertArrayEquals(childBytes, Files.readAllBytes(f.childFile))
        assertArrayEquals(sourceBytes, Files.readAllBytes(f.sourceFile))
    }

    @Test fun coldDiscoveryRefusesAByteIdenticalCatalogSubstitutedAtTheCompletionBarrier() {
        val f = Fixture()
        val writer = f.stage.start(move)
        val publication = f.publish(writer)
        val replacement = Files.write(f.path.parent.resolve("replacement"), sourceBytes)
        var replaced = false
        f.onSync = DirectorySync { dir ->
            if (!replaced && dir.toPath() == f.path && Files.isRegularFile(f.path.resolve("move-default-populated.complete"))) {
                Files.move(replacement, f.sourceFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                replaced = true
            }
            true
        }
        assertThrows(IOException::class.java) { writer.complete(publication) {} }
        assertTrue(replaced)
        assertThrows(IOException::class.java) { f.journal().pending(move.issuer) {} }
        assertArrayEquals(sourceBytes, Files.readAllBytes(f.sourceFile))
    }

    @Test fun firstMutationWillNotIgnoreAnUnknownPrivateLeaf() {
        val f = Fixture()
        val writer = f.stage.start(move)
        val poison = Files.writeString(f.path.resolve("${"f".repeat(64)}.spent"), "not a spend")
        assertThrows(IOException::class.java) { writer.requireFirstMutation() }
        assertEquals("not a spend", Files.readString(poison))
        assertThrows(IOException::class.java) { f.journal().pending(move.issuer) {} }
    }

    @Test fun aVisibleChildWithAFailedPublisherCloseIsNeverACompletionAndCannotReplay() {
        val f = Fixture()
        val writer = f.stage.start(move)
        val closeFailure = IOException("The publisher's resource did not close")
        assertSame(closeFailure, assertThrows(IOException::class.java) { f.publish(writer, closeFailure) })
        assertEquals(child, f.target.readTip())
        assertThrows(IOException::class.java) { f.publish(writer) }
        assertFalse(checkNotNull(f.journal().pending(move.issuer) {}).completed)
        assertFalse(Files.exists(f.path.resolve("move-default-populated.complete")))
    }

    @Test fun unexpectedEvidenceAfterPrivatePreflightPreventsTheFirstDestinationWrite() {
        val f = Fixture()
        val writer = f.stage.start(move)
        val unexpected = f.path.resolve(".pristinepage-unexplained.part")
        assertThrows(IOException::class.java) {
            f.publish(writer, beforePublication = { Files.writeString(unexpected, "unknown evidence") })
        }
        assertEquals("unknown evidence", Files.readString(unexpected))
        assertNull(f.target.openCatalog(child))
        assertNull(f.target.openMarker(child))
        assertEquals(baseline, f.target.readTip())
    }

    @Test fun allocatedStagesHaveOneOwnerAndAnUnstartedAttemptCannotBlockDiscoveryOrBeReused() {
        val f = Fixture()
        val journal = f.journal()
        val stage = journal.allocate(id(7)) {}
        assertEquals("source.sqlite", stage.source.fileName.toString())
        assertEquals("catalog.sqlite", stage.catalog.fileName.toString())
        Files.write(stage.source, sourceBytes)
        assertNull(journal.inspect(id(7)) {})
        assertNull(journal.pending(move.issuer) {})
        assertThrows(IOException::class.java) { journal.allocate(id(7)) {} }
        assertArrayEquals(sourceBytes, Files.readAllBytes(stage.source))
    }

    @Test fun repeatedDefinitePreflightRefusalsDoNotConsumeAnyRetainedAttemptSlots() {
        val f = Fixture()
        val journal = f.journal()
        val parent = f.path.parent
        for (i in 10..14) {
            val refused = IOException("The destination does not support the append")
            assertSame(refused, assertThrows(IOException::class.java) {
                runBlocking { journal.allocateAfterPreflight(id(i), {}) { throw refused } }
            })
        }
        assertEquals(listOf(f.path), Files.list(parent).use { it.toList() })
        val accepted = runBlocking { journal.allocateAfterPreflight(id(20), {}) {} }
        assertEquals(parent, accepted.source.parent.parent)
    }

    @Test fun pendingDiscoveryOnlyRecognizesTheExactIssuingOrAdoptedBinding() {
        val f = Fixture()
        val journal = f.journal()
        val writer = f.stage.start(move)
        assertEquals(move, journal.pending(move.issuer) {}?.intent)
        assertThrows(IOException::class.java) { journal.pending(move.adopted) {} }
        val next = writer.complete(f.publish(writer)) {}
        assertEquals(next, journal.pending(move.adopted) {})
        assertEquals(next, journal.pending(move.issuer) {})
        val staleIssuer = move.issuer.copy(selection = move.issuer.selection.copy(identity = Identity(source.libraryId, 4)))
        assertThrows(IOException::class.java) { journal.pending(staleIssuer) {} }
    }

    @Test fun acknowledgmentRequiresTheExactAdoptedPointerAndAStillReadableChild() {
        val f = Fixture()
        val journal = f.journal()
        val writer = f.stage.start(move)
        val completed = writer.complete(f.publish(writer)) {}
        assertEquals(move, completed.requirePendingReconnect(move.adopted))
        assertThrows(IOException::class.java) { completed.requirePendingReconnect(move.issuer) }
        val expected = f.path.resolve("move-default-populated.ack")
        assertThrows(IOException::class.java) { journal.acknowledge(completed, move.issuer, {}, {}) }
        assertFalse(Files.exists(expected))
        assertThrows(IOException::class.java) {
            journal.acknowledge(completed, move.adopted, {}, { throw IOException("Missing original destination") })
        }
        assertFalse(Files.exists(expected))
        assertEquals(completed, journal.pending(move.adopted) {})

        journal.acknowledge(completed, move.adopted, {}, {})
        assertTrue(Files.isRegularFile(expected))
        assertNull(checkNotNull(journal.inspect(child.id) {}).requirePendingReconnect(move.adopted))
        assertNull(journal.pending(move.adopted) {})
        assertThrows(IOException::class.java) { journal.pending(move.issuer) {} }
    }

    @Test fun aCompletedIssuingMoveCanKeepDefaultWithoutProviderAuthorityOrRemovingEitherCatalog() {
        val f = Fixture()
        val journal = f.journal()
        val started = f.stage.start(move)
        assertThrows(IOException::class.java) { journal.keepDefault(checkNotNull(journal.pending(move.issuer) {}), move.issuer) {} }
        val completed = started.complete(f.publish(started)) {}
        assertThrows(IOException::class.java) { journal.keepDefault(completed, move.adopted) {} }
        journal.keepDefault(completed, move.issuer) {}
        assertTrue(Files.isRegularFile(f.path.resolve("move-default-populated.keep-default")))
        val independentlyOpened = move.adopted.copy(selection = move.adopted.selection.copy(identity = Identity(child.libraryId, 5)))
        assertNull(checkNotNull(journal.inspect(child.id) {}).requirePendingReconnect(independentlyOpened))
        assertNull(journal.pending(move.issuer) {})
        assertThrows(IOException::class.java) { journal.pending(move.adopted) {} }
        assertArrayEquals(childBytes, Files.readAllBytes(f.childFile))
        assertArrayEquals(sourceBytes, Files.readAllBytes(f.sourceFile))
    }

    private inner class Fixture {
        private val files = temporary.newFolder().canonicalFile.toPath()
        var onSync = DirectorySync { true }
        val stage = journal().allocate(child.id) {}
        val sourceFile: Path = Files.write(stage.source, sourceBytes)
        val childFile: Path = Files.write(stage.catalog, childBytes)
        val path: Path = childFile.parent
        val target = LocalLibraryDirectory(temporary.newFolder().canonicalFile, DirectorySync { true }).also {
            it.createCatalog(baseline) { out -> out.write(baselineBytes) }
            it.createMarker(baseline, baseline.encode())
        }
        private val verification = temporary.newFolder().canonicalFile.toPath()

        fun journal() = LocalDefaultPopulatedMoveJournal(files, DirectorySync { onSync.sync(it) }) { path ->
            // Windows may not provide file keys for these test nodes. Production injects Android lstat identity.
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).let { it.fileKey() ?: it.creationTime() }
        }

        fun publish(writer: LocalDefaultPopulatedMoveJournal.LiveWriter, closeFailure: IOException? = null,
            beforePublication: () -> Unit = {},
        ) = runBlocking {
            var verified = false
            LibraryMergePublication.withClosedDefaultPublication(writer) { scope ->
                scope.publish(target, verification, LibraryCatalogMerge.Candidate(Snapshot(emptyList(), emptyList(), emptyList(), emptyList()),
                    emptyList(), emptyMap()), emptyList(), emptyList(), requireRoots = {}, requireDefaultProjection = {},
                    openPrivateOriginal = { error("The empty fixture has no originals") }, maximumIncomingReadBytes = 0,
                    availableBytes = 1024, budgetedMetadataBytes = 1024, openStage = { childBytes.inputStream() },
                    verifyReopened = {
                        assertArrayEquals(childBytes, it.readBytes())
                        if (!verified) beforePublication()
                        verified = true
                    })
                closeFailure?.let { throw it }
            }
        }
    }

    private fun id(value: Int) = UUID(0, value.toLong()).toString()
}
