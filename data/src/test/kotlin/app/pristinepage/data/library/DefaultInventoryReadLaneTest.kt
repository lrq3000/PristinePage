package app.pristinepage.data.library

import app.pristinepage.data.files.DirectorySync
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultInventoryReadLaneTest {
    @get:Rule val scratch: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    @Test fun `missing guard refuses without creating a lock or running inspection`() {
        val files = scratch.root.toPath().toRealPath()
        assertThrows(java.nio.file.NoSuchFileException::class.java) {
            withExistingSelectedLibraryReadLane(files) { fail("Without a guard there is no delivery") }
        }
        assertArrayEquals(emptyArray<String>(), scratch.root.list()!!)
    }

    @Test fun `a contended Move lane prevents delivery without writing the existing lock`() {
        val files = scratch.root.toPath().toRealPath()
        val lock = Files.write(files.resolve("library-selected-merge-v1.lock"), byteArrayOf(21, 54))
        withSelectedLibraryWriteLane(files) {
            assertThrows(SelectedLibraryWriteLaneBusy::class.java) {
                withExistingSelectedLibraryReadLane(files) { fail("A contended guard must withhold delivery") }
            }
        }
        assertEquals(42, withExistingSelectedLibraryReadLane(files) { lease -> lease.requireCurrent(files); 42 })
        assertArrayEquals(byteArrayOf(21, 54), Files.readAllBytes(lock))
    }

    @Test fun `activation changed during inspection cannot be delivered`() {
        val files = scratch.root.toPath().toRealPath()
        val lock = Files.write(files.resolve("library-selected-merge-v1.lock"), byteArrayOf(21, 54))
        val settings = LocalLibrarySettingsBootstrap(files.toFile()) { true }
        settings.open()
        val issued = checkNotNull(settings.observeExistingDefault())
        val identity: (java.nio.file.Path) -> Any = {
            Files.readAttributes(it, BasicFileAttributes::class.java, NOFOLLOW_LINKS).creationTime()
        }
        val pointer = LocalActiveLibrarySelection(files.resolve("library-settings").toFile(), DirectorySync { true })
        val sourceScope = sourceScope(files)
        var replaced = false
        val failure = assertThrows(java.io.IOException::class.java) {
            runBlocking {
                withDefaultInventoryAdmission(files, LibraryActivation(issued.libraryId, issued.activation), identity, {},
                    sourceScope = sourceScope,
                ) {
                    val previous = checkNotNull(pointer.observe())
                    assertTrue(pointer.replace(previous, ActiveLibraryFence.Selection(
                        ActiveLibraryFence.Location.Default, previous.identity.copy(activation = issued.activation + 1))))
                    replaced = true
                    42
                }
            }
        }
        assertTrue("The callback must reach the pointer replacement before refusal: ${failure::class.java.name}: ${failure.message}", replaced)
        assertTrue("The refusal must be the post-inspection activation check: ${failure.message}",
            failure.message.orEmpty().contains("activation", ignoreCase = true))
        assertArrayEquals(byteArrayOf(21, 54), Files.readAllBytes(lock))
    }

    @Test fun `a different activation cannot deliver inventory despite sharing the same root`() {
        val files = scratch.root.toPath().toRealPath()
        val lock = Files.write(files.resolve("library-selected-merge-v1.lock"), byteArrayOf(21, 54))
        val settings = LocalLibrarySettingsBootstrap(files.toFile()) { true }
        settings.open()
        val issued = checkNotNull(settings.observeExistingDefault())
        val identity: (java.nio.file.Path) -> Any = {
            Files.readAttributes(it, BasicFileAttributes::class.java, NOFOLLOW_LINKS).creationTime()
        }
        val sourceScope = sourceScope(files)
        assertThrows(java.io.IOException::class.java) {
            runBlocking {
                withDefaultInventoryAdmission(files, LibraryActivation(issued.libraryId, issued.activation + 1), identity, {},
                    sourceScope = sourceScope,
                ) { fail("A stale activation must not receive inventory") }
            }
        }
        assertEquals(42, runBlocking {
            withDefaultInventoryAdmission(files, LibraryActivation(issued.libraryId, issued.activation), identity, {},
                sourceScope = sourceScope,
            ) { 42 }
        })
        assertArrayEquals(byteArrayOf(21, 54), Files.readAllBytes(lock))
    }

    private fun sourceScope(files: Path) = DefaultSourceScope(files, { files }, {
        val marker = files.resolve("source-marker")
        val channel = FileChannel.open(marker, CREATE, READ, WRITE, NOFOLLOW_LINKS)
        DefaultSourceScope.Marker(channel, marker) { check(channel.isOpen) }
    })
}
