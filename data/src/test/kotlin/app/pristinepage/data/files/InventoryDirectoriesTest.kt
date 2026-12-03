package app.pristinepage.data.files

import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Assume.assumeNoException

class InventoryDirectoriesTest {
    @get:Rule val scratch: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    @Test fun `each step advances across unexpected entries without opening or descending into them`() {
        val root = scratch.root.toPath().resolve("store")
        val sources = Files.createDirectories(root.resolve("sources"))
        val valid = Files.createDirectory(sources.resolve(ID))
        Files.write(valid.resolve("original.bin"), byteArrayOf(1))
        val unknown = Files.createDirectories(sources.resolve("private-name").resolve(ID))
        Files.write(unknown.resolve("original.bin"), byteArrayOf(2))
        Files.createDirectory(valid.resolve("unexpected-directory"))
        Files.write(Files.createDirectories(root.resolve("ownership")).resolve("outside"), byteArrayOf(3))

        InventoryDirectories(root).use { scan ->
            val entries = generateSequence { scan.next(InventoryNamespace.SOURCES) }
                .takeWhile { it != InventoryDirectoryEntry.End }.take(8).toList()
            assertEquals(4, entries.size)
            assertEquals(1, entries.count { it is InventoryDirectoryEntry.Member })
            assertEquals(2, entries.count { it == InventoryDirectoryEntry.Unexpected })
            assertEquals(1, entries.count { it == InventoryDirectoryEntry.Container })
        }
    }

    @Test fun `symlink to an excluded directory cannot become a member`() {
        val root = scratch.root.toPath().resolve("store")
        val sources = Files.createDirectories(root.resolve("sources"))
        val excluded = Files.createDirectories(root.resolve("ownership"))
        Files.write(excluded.resolve("original.bin"), byteArrayOf(3))
        try {
            Files.createSymbolicLink(sources.resolve(ID), excluded)
        } catch (failure: Exception) {
            assumeNoException(failure)
        }

        InventoryDirectories(root).use { scan ->
            assertEquals(InventoryDirectoryEntry.Blocked, scan.next(InventoryNamespace.SOURCES))
            assertEquals(InventoryDirectoryEntry.End, scan.next(InventoryNamespace.SOURCES))
        }
    }

    @Test fun `a non-directory root reports failure distinctly from absence`() {
        val root: Path = Files.createDirectory(scratch.root.toPath().resolve("store"))
        Files.write(root.resolve("renders"), byteArrayOf(1))
        InventoryDirectories(root).use { scan ->
            assertEquals(InventoryDirectoryEntry.Blocked, scan.next(InventoryNamespace.RENDERS))
            assertEquals(InventoryDirectoryEntry.End, scan.next(InventoryNamespace.SOURCES))
        }
    }

    @Test fun `a changed directory cannot resume as exhausted`() {
        val root = scratch.root.toPath().resolve("store")
        val sources = Files.createDirectories(root.resolve("sources"))
        Files.createDirectory(sources.resolve(ID))
        InventoryDirectories(root).use { scan ->
            assertEquals(InventoryDirectoryEntry.Container, scan.next(InventoryNamespace.SOURCES))
            Files.createDirectory(sources.resolve("new-entry"))
            Files.setLastModifiedTime(sources, java.nio.file.attribute.FileTime.fromMillis(12_000))
            assertEquals(InventoryDirectoryEntry.Blocked, scan.next(InventoryNamespace.SOURCES))
        }
    }

    @Test fun `same length different bytes cannot pass an exact member probe`() {
        val root = scratch.root.toPath().resolve("store")
        val source = Files.createDirectories(root.resolve("sources/$ID")).resolve("original.bin")
        Files.write(source, byteArrayOf(1))
        val member = InventoryObject(InventoryNamespace.SOURCES, ID, InventoryLeaf.ORIGINAL)
        InventoryDirectories(root).use { scan ->
            assertEquals(InventoryDirectories.Probe.MATCH, scan.probe(member, 1, ONE_HASH) {})
            Files.write(source, byteArrayOf(2))
            assertEquals(InventoryDirectories.Probe.MISMATCH, scan.probe(member, 1, ONE_HASH) {})
        }
    }

    private companion object {
        const val ID = "00000000-0000-0000-0000-000000000001"
        const val ONE_HASH = "4bf5122f344554c53bde2ebb8cd2b7e3d1600ad631c385a5d7cce23c7785459a"
    }
}
