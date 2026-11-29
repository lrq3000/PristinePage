package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryNamedPublication.FileProof
import app.pristinepage.data.library.LocalEmptyLibraryAttempts
import app.pristinepage.data.library.LocalLibraryMoveAuthorization
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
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
