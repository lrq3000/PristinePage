package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.EmptyLibraryAttemptCheck
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryNamedPublication.FileProof
import app.pristinepage.data.library.LocalEmptyLibraryAttempts
import app.pristinepage.data.library.LocalLibraryMoveAuthorization
import app.pristinepage.data.library.SelectedLibraryWriteLaneBusy
import app.pristinepage.data.library.checkEarlierEmptyLibraryAttempts
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.library.withSelectedLibraryWriteLane
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalEmptyLibraryAttemptsTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test fun fourRetainedSetupAttemptsBlockAFifthAllocation() {
        val scratch = saturatedSetups()
        val failure = assertThrows(IOException::class.java) { LocalEmptyLibraryAttempts(scratch, sync, ::node).allocate() }
        assertEquals("Retained empty library attempts need verification", failure.message)
        assertEquals((1..4).map { "empty-$it" }, activeNames(scratch))
    }

    @Test fun explicitCheckArchivesOnlyTheEmptyCanonicalAttemptAndReleasesOneSlot() {
        val scratch = saturatedSetups()
        val active = scratch.resolve("files-empty-attempts-v2")
        val empty = active.resolve("empty-1")
        val originalNode = node(empty)
        val archive = scratch.resolve("files-empty-history-v2/empty-1")
        val reserved = retainedEvidence(scratch)

        assertEquals(EmptyLibraryAttemptCheck(1, 3), checkSetups(scratch))
        assertFalse(Files.exists(empty))
        assertEquals(originalNode, node(archive))
        assertTrue(Files.newDirectoryStream(archive).use { !it.iterator().hasNext() })
        assertEquals(reserved, retainedEvidence(scratch))
        assertEquals(EmptyLibraryAttemptCheck(0, 3), checkSetups(scratch))
        val newAttempt = LocalEmptyLibraryAttempts(scratch, sync, ::node).allocate()
        assertTrue(Files.isDirectory(newAttempt.directory))
        assertEquals(4, activeNames(scratch).size)
    }

    @Test fun catalogOnlyAttemptIsStillBlockedAlongWithTheOtherUncertainEntries() {
        val scratch = saturatedSetups()
        val catalog = Files.writeString(scratch.resolve("files-empty-attempts-v2/empty-1/catalog.sqlite"), "unclassified catalog")
        val reserved = retainedEvidence(scratch)
        assertEquals(EmptyLibraryAttemptCheck(0, 4), checkSetups(scratch))
        assertEquals("unclassified catalog", Files.readString(catalog))
        assertEquals(reserved, retainedEvidence(scratch))
        assertThrows(IOException::class.java) { LocalEmptyLibraryAttempts(scratch, sync, ::node).allocate() }
    }

    @Test fun inaccessibleAttemptDoesNotBecomeAReportedRelease() {
        val scratch = saturatedSetups()
        val inaccessible = scratch.resolve("files-empty-attempts-v2/empty-1")
        val result = checkEarlierEmptyLibraryAttempts(scratch.parent, scratch, sync, {
            if (it == inaccessible) throw java.nio.file.AccessDeniedException(it.toString())
            node(it)
        }) {}
        assertEquals(EmptyLibraryAttemptCheck(0, 4), result)
        assertTrue(Files.isDirectory(inaccessible))
    }

    @Test fun aFailedHistoryBarrierOnlyReleasesAfterExactDurableReadback() {
        val scratch = saturatedSetups()
        val archive = scratch.resolve("files-empty-history-v2/empty-1")
        val failed = DirectorySync { it.toPath() != archive.parent || !Files.exists(archive) }
        assertThrows(IOException::class.java) { checkSetups(scratch, failed) }
        assertTrue(Files.isDirectory(archive))
        assertTrue(Files.exists(scratch.resolve("files-empty-attempts-v2/settlement-unconfirmed")))
        assertThrows(IOException::class.java) { checkSetups(scratch, failed) }
        assertEquals(EmptyLibraryAttemptCheck(0, 3, settled = 1), checkSetups(scratch))
        assertEquals(EmptyLibraryAttemptCheck(0, 3), checkSetups(scratch))
    }

    @Test fun repeatCheckCanReleaseAnExactEmptyAttemptAfterTheFenceBarrierRefusedBeforeRename() {
        val scratch = saturatedSetups()
        val active = scratch.resolve("files-empty-attempts-v2")
        val empty = active.resolve("empty-1")
        val fence = active.resolve("settlement-unconfirmed")
        val original = node(empty)
        val failed = DirectorySync { it.toPath() != active || !Files.exists(fence) }
        assertThrows(IOException::class.java) { checkSetups(scratch, failed) }
        assertTrue(Files.exists(fence))
        assertEquals(original, node(empty))
        assertEquals(EmptyLibraryAttemptCheck(1, 3), checkSetups(scratch))
        assertEquals(original, node(scratch.resolve("files-empty-history-v2/empty-1")))
    }

    @Test fun aLaterBarrierFailureDoesNotUndoAnEarlierDurableSlotRelease() {
        val scratch = temporary.newFolder().canonicalFile.toPath().let { Files.createDirectory(it.resolve("scratch")) }
        val active = Files.createDirectory(scratch.resolve("files-empty-attempts-v2"))
        val history = Files.createDirectory(scratch.resolve("files-empty-history-v2"))
        val first = Files.createDirectory(active.resolve("empty-1"))
        val second = Files.createDirectory(active.resolve("empty-2"))
        val firstNode = node(first)
        val failed = DirectorySync { it.toPath() != second }
        assertThrows(IOException::class.java) { checkSetups(scratch, failed) }
        assertFalse(Files.exists(first))
        assertEquals(firstNode, node(history.resolve(first.fileName)))
        assertTrue(Files.isDirectory(second))
        assertTrue(Files.notExists(active.resolve("settlement-unconfirmed")))
        assertEquals(EmptyLibraryAttemptCheck(1, 0), checkSetups(scratch))
    }

    @Test fun aSubstitutedEmptyArchiveDoesNotSettleAVisibleDisposition() {
        val scratch = saturatedSetups()
        val archive = scratch.resolve("files-empty-history-v2/empty-1")
        assertThrows(IOException::class.java) {
            checkSetups(scratch, DirectorySync { it.toPath() != archive.parent || !Files.exists(archive) })
        }
        val displaced = Files.move(archive, scratch.resolve("displaced-empty"))
        Files.createDirectory(archive)
        Files.setAttribute(archive, "basic:creationTime", FileTime.fromMillis(100_000))
        assertThrows(IOException::class.java) { checkSetups(scratch) }
        assertTrue(Files.isDirectory(displaced))
        assertTrue(Files.isDirectory(archive))
        assertTrue(Files.exists(scratch.resolve("files-empty-attempts-v2/settlement-unconfirmed")))
    }

    @Test fun completedExistingPublicationDispositionSettlesOnceWithoutCountingAnAlreadyAbsentSlot() {
        val files = temporary.newFolder().canonicalFile.toPath()
        val scratch = Files.createDirectory(files.resolve("scratch"))
        val archived = interruptArchive(scratch)
        val records = archived.toFile().listFiles()!!.associate { it.name to it.readBytes().toList() }
        assertEquals(EmptyLibraryAttemptCheck(0, 0, settled = 1), checkSetups(scratch))
        assertEquals(EmptyLibraryAttemptCheck(0, 0), checkSetups(scratch))
        assertEquals(records, archived.toFile().listFiles()!!.associate { it.name to it.readBytes().toList() })
    }

    @Test fun staleAuthorityAndAContendedSelectedLaneCannotInspectOrChangeAttempts() {
        val scratch = saturatedSetups()
        var touched = false
        val readIdentity: (Path) -> String = { path -> touched = true; node(path) }
        val before = activeNames(scratch)
        assertThrows(IOException::class.java) {
            checkEarlierEmptyLibraryAttempts(scratch.parent, scratch, sync, readIdentity) { throw IOException("Obsolete activation") }
        }
        withSelectedLibraryWriteLane(scratch.parent) {
            assertThrows(SelectedLibraryWriteLaneBusy::class.java) {
                checkEarlierEmptyLibraryAttempts(scratch.parent, scratch, sync, readIdentity) {}
            }
        }
        assertFalse(touched)
        assertEquals(before, activeNames(scratch))
    }

    @Test fun fourCompletedInitializationsPreserveTheirSpendsWithoutBlockingTheNext() {
        val attempts = attempts()
        val archived = (1..4).map { index ->
            val attempt = attempts.allocate()
            stage(attempt, index)
            val intent = "intent $index".toByteArray()
            attempt.recordIntent(intent)
            val journal = LocalLibraryMoveAuthorization(attempt.directory.toFile(), sync, attempt::noteSpend)
            for (leaf in listOf("a", "b")) journal.consume(leaf.repeat(64), "c".repeat(64), FileProof("1:2", "d".repeat(64), 10))
            val closedSpends = listOf("a", "b").associate { leaf ->
                val name = "${leaf.repeat(64)}.spent"
                name to Files.readAllBytes(attempt.directory.resolve(name))
            }
            val history = attempt.archivePublished()
            assertFalse(Files.exists(attempt.directory))
            assertArrayEquals(intent, Files.readAllBytes(history.resolve("new-library.intent")))
            closedSpends.forEach { (leaf, bytes) -> assertArrayEquals(bytes, Files.readAllBytes(history.resolve(leaf))) }
            history
        }
        assertEquals(4, archived.toSet().size)
        assertTrue(Files.isDirectory(attempts.allocate().directory))
    }

    @Test fun definiteCapacityRefusalsReleaseSlotsButAnIntentDoesNot() {
        val attempts = attempts()
        repeat(5) {
            val attempt = attempts.allocate()
            stage(attempt, it)
            attempt.discardBeforeIntent()
            assertFalse(Files.exists(attempt.directory))
        }
        repeat(4) {
            val attempt = attempts.allocate()
            stage(attempt, it)
            val intent = byteArrayOf(it.toByte())
            attempt.recordIntent(intent)
            assertThrows(IOException::class.java) { attempt.discardBeforeIntent() }
            assertArrayEquals(intent, Files.readAllBytes(attempt.directory.resolve("new-library.intent")))
        }
        assertThrows(IOException::class.java) { attempts.allocate() }
    }

    @Test fun aByteIdenticalReplacementIsNotDisposable() {
        val attempt = attempts().allocate()
        stage(attempt, 42)
        val catalog = attempt.directory.resolve("catalog.sqlite")
        val bytes = Files.readAllBytes(catalog)
        val displaced = temporary.newFolder().toPath().resolve("relocated")
        Files.move(catalog, displaced)
        Files.write(catalog, bytes)
        Files.setAttribute(catalog, "basic:creationTime", FileTime.fromMillis(100_000))
        assertThrows(IOException::class.java) { attempt.discardBeforeIntent() }
        assertArrayEquals(bytes, Files.readAllBytes(catalog))
        assertArrayEquals(bytes, Files.readAllBytes(displaced))
    }

    @Test fun aReplacementBeforeVerificationCannotBorrowTheRoomFileIdentity() {
        val attempt = attempts().allocate()
        val catalog = Files.write(attempt.directory.resolve("catalog.sqlite"), byteArrayOf(42))
        val original = node(catalog)
        val bytes = Files.readAllBytes(catalog)
        val displaced = temporary.newFolder().toPath().resolve("original.sqlite")
        Files.move(catalog, displaced)
        Files.write(catalog, bytes)
        Files.setAttribute(catalog, "basic:creationTime", FileTime.fromMillis(100_000))
        val generation = LibraryGeneration(UUID.randomUUID().toString(), UUID.randomUUID().toString(), null, 1,
            fingerprintClosedLibraryCatalog(catalog.toFile()) {})
        assertThrows(IOException::class.java) { attempt.pinCatalog(generation, original) }
        assertArrayEquals(bytes, Files.readAllBytes(catalog))
        assertArrayEquals(bytes, Files.readAllBytes(displaced))
    }

    @Test fun failedArchiveBarrierDoesNotReleaseAnUnresolvedSlot() {
        val root = temporary.newFolder().canonicalFile.toPath()
        var moved = false
        val barrier = DirectorySync { directory ->
            if (directory.name == "files-empty-history-v2" && directory.list()?.isNotEmpty() == true) {
                moved = true
                false
            } else true
        }
        val attempts = LocalEmptyLibraryAttempts(root, barrier, ::node)
        repeat(3) { attempts.allocate() }
        val attempt = attempts.allocate()
        stage(attempt, 42)
        attempt.recordIntent(byteArrayOf(42))
        val journal = LocalLibraryMoveAuthorization(attempt.directory.toFile(), sync, attempt::noteSpend)
        for (leaf in listOf("a", "b")) journal.consume(leaf.repeat(64), "c".repeat(64), FileProof("1:2", "d".repeat(64), 10))
        assertThrows(IOException::class.java) { attempt.archivePublished() }
        assertTrue(moved)
        assertThrows(IOException::class.java) { LocalEmptyLibraryAttempts(root, barrier, ::node).allocate() }
    }

    @Test fun aFreshOwnerSettlesAnInterruptedMoveOfTheExactPrivateArchive() {
        val root = temporary.newFolder().canonicalFile.toPath()
        val archived = interruptArchive(root)
        val namesAndBytes = archived.toFile().listFiles()!!.associate { it.name to it.readBytes().toList() }
        val next = LocalEmptyLibraryAttempts(root, sync, ::node).allocate()
        assertTrue(Files.isDirectory(next.directory))
        assertEquals(namesAndBytes, archived.toFile().listFiles()!!.associate { it.name to it.readBytes().toList() })
    }

    @Test fun anInterruptedArchiveWithAByteIdenticalReplacementRemainsFenced() {
        val root = temporary.newFolder().canonicalFile.toPath()
        val archived = interruptArchive(root)
        val catalog = archived.resolve("catalog.sqlite")
        val held = root.resolve("displaced.sqlite")
        Files.move(catalog, held)
        val bytes = Files.readAllBytes(held)
        Files.write(catalog, bytes)
        Files.setAttribute(catalog, "basic:creationTime", FileTime.fromMillis(100_000))
        assertThrows(IOException::class.java) { LocalEmptyLibraryAttempts(root, sync, ::node).allocate() }
        assertArrayEquals(bytes, Files.readAllBytes(catalog))
        assertArrayEquals(bytes, Files.readAllBytes(held))
    }

    @Test fun aDamagedDiscardFenceCannotSettleAgainstAnUnusedAttemptName() {
        val root = temporary.newFolder().canonicalFile.toPath()
        val active = root.resolve("files-empty-attempts-v2")
        val fence = active.resolve("settlement-unconfirmed")
        val barrier = DirectorySync { directory -> directory.toPath() != active || !Files.exists(fence) }
        val attempt = LocalEmptyLibraryAttempts(root, barrier, ::node).allocate()
        stage(attempt, 42)
        assertThrows(IOException::class.java) { attempt.discardBeforeIntent() }
        val stage = attempt.directory.resolve("catalog.sqlite")
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(stage))

        val name = attempt.directory.fileName.toString()
        val unused = name.dropLast(1) + if (name.last() == '0') '1' else '0'
        assertFalse(Files.exists(active.resolve(unused)))
        val damaged = Files.readString(fence).replace("\n$name\n", "\n$unused\n")
        Files.writeString(fence, damaged)
        assertThrows(IOException::class.java) { LocalEmptyLibraryAttempts(root, sync, ::node).allocate() }
        assertEquals(damaged, Files.readString(fence))
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(stage))
    }

    @Test fun anInterruptedDiscardKeepsTheOriginalAttemptWithoutBlockingAnother() {
        val root = temporary.newFolder().canonicalFile.toPath()
        val active = root.resolve("files-empty-attempts-v2")
        val fence = active.resolve("settlement-unconfirmed")
        val barrier = DirectorySync { directory -> directory.toPath() != active || !Files.exists(fence) }
        val attempt = LocalEmptyLibraryAttempts(root, barrier, ::node).allocate()
        stage(attempt, 42)
        assertThrows(IOException::class.java) { attempt.discardBeforeIntent() }

        val next = LocalEmptyLibraryAttempts(root, sync, ::node).allocate()
        assertTrue(next.directory != attempt.directory)
        assertFalse(Files.exists(fence))
        assertArrayEquals(byteArrayOf(42), Files.readAllBytes(attempt.directory.resolve("catalog.sqlite")))
    }

    private fun interruptArchive(root: Path): Path {
        val barrier = DirectorySync { directory ->
            directory.name != "files-empty-history-v2" || directory.list()?.isEmpty() == true
        }
        val attempt = LocalEmptyLibraryAttempts(root, barrier, ::node).allocate()
        stage(attempt, 42)
        attempt.recordIntent(byteArrayOf(42))
        val journal = LocalLibraryMoveAuthorization(attempt.directory.toFile(), sync, attempt::noteSpend)
        for (leaf in listOf("a", "b")) journal.consume(leaf.repeat(64), "c".repeat(64), FileProof("1:2", "d".repeat(64), 10))
        assertThrows(IOException::class.java) { attempt.archivePublished() }
        val archive = root.resolve("files-empty-history-v2").resolve(attempt.directory.fileName)
        assertTrue(Files.isDirectory(archive))
        assertFalse(Files.exists(attempt.directory))
        return archive
    }

    @Test fun aWellFormedSubstituteForASpentLeafCannotSettle() {
        val attempt = attempts().allocate()
        stage(attempt, 42)
        attempt.recordIntent(byteArrayOf(42))
        val journal = LocalLibraryMoveAuthorization(attempt.directory.toFile(), sync, attempt::noteSpend)
        for (leaf in listOf("a", "b")) journal.consume(leaf.repeat(64), "c".repeat(64), FileProof("1:2", "d".repeat(64), 10))
        val changed = attempt.directory.resolve("${"a".repeat(64)}.spent")
        Files.writeString(changed, Files.readString(changed).replace("1:2", "1:3"))
        assertThrows(IOException::class.java) { attempt.archivePublished() }
        assertTrue(Files.exists(changed))
    }

    private fun attempts() = LocalEmptyLibraryAttempts(temporary.newFolder().canonicalFile.toPath(), sync, ::node)

    private fun saturatedSetups(): Path {
        val files = temporary.newFolder().canonicalFile.toPath()
        val scratch = Files.createDirectory(files.resolve("scratch"))
        val active = Files.createDirectory(scratch.resolve("files-empty-attempts-v2"))
        Files.createDirectory(scratch.resolve("files-empty-history-v2"))
        val entries = (1..4).map { Files.createDirectory(active.resolve("empty-$it")) }
        Files.writeString(entries[1].resolve("new-library.intent"), "unresolved intent")
        val journal = LocalLibraryMoveAuthorization(entries[2].toFile(), sync)
        journal.consume("a".repeat(64), "c".repeat(64), FileProof("1:2", "d".repeat(64), 10))
        Files.writeString(entries[3].resolve("unexplained.part"), "keep this evidence")
        val legacy = Files.createDirectory(scratch.resolve("files-empty-attempts"))
        Files.writeString(Files.createDirectory(legacy.resolve("empty-5")).resolve("legacy.part"), "retained legacy")
        return scratch
    }

    private fun activeNames(scratch: Path) = Files.newDirectoryStream(scratch.resolve("files-empty-attempts-v2")).use {
        it.map { path -> path.fileName.toString() }.sorted()
    }

    private fun checkSetups(scratch: Path, barrier: DirectorySync = sync) =
        checkEarlierEmptyLibraryAttempts(scratch.parent, scratch, barrier, ::node) {}

    private fun retainedEvidence(scratch: Path) = listOf(
        "files-empty-attempts-v2/empty-2/new-library.intent",
        "files-empty-attempts-v2/empty-3/${"a".repeat(64)}.spent",
        "files-empty-attempts-v2/empty-4/unexplained.part",
        "files-empty-attempts/empty-5/legacy.part",
    ).associateWith { Files.readAllBytes(scratch.resolve(it)).toList() }

    private fun node(path: Path): String =
        Files.readAttributes(path, BasicFileAttributes::class.java).let { (it.fileKey() ?: it.creationTime()).toString() }

    private fun stage(attempt: LocalEmptyLibraryAttempts.Attempt, value: Int) {
        val path = Files.write(attempt.directory.resolve("catalog.sqlite"), byteArrayOf(value.toByte()))
        val file = path.toFile()
        attempt.pinCatalog(LibraryGeneration(UUID.randomUUID().toString(), UUID.randomUUID().toString(), null,
            1, fingerprintClosedLibraryCatalog(file) {}), node(path))
    }

    private val sync = DirectorySync { true }
}
