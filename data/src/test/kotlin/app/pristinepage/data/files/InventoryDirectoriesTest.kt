package app.pristinepage.data.files

import java.io.IOException
import java.io.InputStream
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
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

    @Test fun `one distinct stage matches the durable original byte for byte`() {
        val (root, stage, original) = duplicateFixture()
        InventoryDirectories(root).use { files ->
            assertTrue(files.proveIngestDuplicate(ID, ID, 1, ONE_HASH, { it }, {}) { true })
            Files.write(stage, byteArrayOf(2))
            assertFalse(files.proveIngestDuplicate(ID, ID, 1, ONE_HASH, { it }, {}) { true })
            assertArrayEquals(byteArrayOf(2), Files.readAllBytes(stage))
            assertArrayEquals(byteArrayOf(1), Files.readAllBytes(original))
        }
    }

    @Test fun `a byte-identical replacement after file proof fails the final identity check`() {
        val (root, stage, original) = duplicateFixture()
        val parked = stage.resolveSibling("parked")
        val ready = Files.write(stage.resolveSibling("replacement"), byteArrayOf(1))
        // Keep both identities live so an inode slot cannot be reused by the fixture.
        val oldStage = Files.createLink(stage.resolveSibling("old-identity"), stage)
        var rebound = false
        InventoryDirectories(root).use { files ->
            val matched = files.proveIngestDuplicate(ID, ID, 1, ONE_HASH,
                { path -> if (Files.isSameFile(path, oldStage)) oldStage else path }, {}) {
                Files.move(stage, parked)
                Files.move(ready, stage)
                rebound = true
                true
            }
            assertTrue("The changed-name check must run after a successful byte comparison", rebound)
            assertFalse(matched)
            assertFalse(Files.isSameFile(stage, parked))
            assertArrayEquals(byteArrayOf(1), Files.readAllBytes(stage))
            assertArrayEquals(byteArrayOf(1), Files.readAllBytes(parked))
            assertArrayEquals(byteArrayOf(1), Files.readAllBytes(original))
        }
    }

    @Test fun `negative alias or metadata evidence cannot be promoted to proof`() {
        val (root, stage, original) = duplicateFixture()
        InventoryDirectories(root).use { files ->
            assertFalse(files.proveIngestDuplicate(ID, ID, 1, ONE_HASH, { if (it == stage) null else it }, {}) {
                fail("An unproven stage reached the metadata rebind")
                true
            })
            assertFalse(files.proveIngestDuplicate(ID, ID, 1, ONE_HASH, { it }, {}) { false })
            Files.delete(stage)
            Files.createLink(stage, original)
            assertFalse(files.proveIngestDuplicate(ID, ID, 1, ONE_HASH, { it }, {}) { true })
        }
    }

    private fun duplicateFixture(): Triple<Path, Path, Path> {
        val root = scratch.root.canonicalFile.toPath().resolve("store")
        val stage = Files.write(Files.createDirectories(root.resolve("staging/$ID")).resolve("original.part"), byteArrayOf(1))
        val original = Files.write(Files.createDirectories(root.resolve("sources/$ID")).resolve("original.bin"), byteArrayOf(1))
        return Triple(root, stage, original)
    }

    @Test fun `parent replaced after pathname admission is blocked before hashing`() {
        val root = scratch.root.toPath().resolve("store")
        val parent = Files.createDirectories(root.resolve("sources/$ID"))
        val parked = parent.resolveSibling("parked")
        val original = Files.write(parent.resolve("original.bin"), byteArrayOf(1))
        val member = InventoryObject(InventoryNamespace.SOURCES, ID, InventoryLeaf.ORIGINAL)
        var checkpoints = 0
        InventoryDirectories(root).use { scan ->
            val result = try {
                scan.probe(member, 1, ONE_HASH) {
                    if (++checkpoints == 1) {
                        Files.move(parent, parked)
                        Files.createDirectory(parent)
                        Files.createLink(original, parked.resolve("original.bin"))
                    } else if (checkpoints == 2) {
                        Files.delete(original)
                        Files.delete(parent)
                        Files.move(parked, parent)
                    }
                }
            } finally {
                if (Files.exists(parked)) {
                    Files.deleteIfExists(original)
                    Files.delete(parent)
                    Files.move(parked, parent)
                }
            }
            assertEquals(InventoryDirectories.Probe.BLOCKED, result)
            assertEquals("The substituted parent must not reach the hash loop", 1, checkpoints)
        }
    }

    @Test fun `a successful same-mount topology probe reaches the hash checkpoint`() {
        val root = scratch.root.toPath().resolve("store")
        val source = Files.createDirectories(root.resolve("sources/$ID")).resolve("original.bin")
        Files.write(source, byteArrayOf(1))
        val member = InventoryObject(InventoryNamespace.SOURCES, ID, InventoryLeaf.ORIGINAL)
        val topology = object : InventoryTopology {
            var opened = 0
            override fun observe(path: Path): InventoryTopologyToken {
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                return InventoryTopologyToken(attrs.fileKey() ?: path.toRealPath(), "stable-mount")
            }
            override fun openListing(path: Path, token: InventoryTopologyToken): DirectoryStream<Path> =
                Files.newDirectoryStream(path)
            override fun openFile(path: Path, token: InventoryTopologyToken, key: Any?, extent: Long): InputStream {
                opened++
                return Files.newInputStream(path, READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        }
        var checkpoints = 0
        InventoryDirectories(root, androidTopology = topology).use { scan ->
            val result = scan.probe(member, 1, ONE_HASH) { checkpoints++ }
            assertEquals(InventoryDirectories.Probe.MATCH, result)
            assertTrue("The hash checkpoint must run before the topology is treated as stable", checkpoints > 0)
            assertEquals("A stable mount may open the payload exactly once", 1, topology.opened)
        }
    }

    @Test fun `a same-device mount change is blocked after the replacement checkpoint runs`() {
        val root = scratch.root.toPath().resolve("store")
        val source = Files.createDirectories(root.resolve("sources/$ID")).resolve("original.bin")
        Files.write(source, byteArrayOf(1))
        val member = InventoryObject(InventoryNamespace.SOURCES, ID, InventoryLeaf.ORIGINAL)
        val topology = object : InventoryTopology {
            var mount = "mount-a"
            var opened = 0
            override fun observe(path: Path): InventoryTopologyToken {
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                return InventoryTopologyToken(attrs.fileKey() ?: path.toRealPath(), mount)
            }
            override fun openListing(path: Path, token: InventoryTopologyToken): DirectoryStream<Path> {
                if (token.mount != mount) throw IOException("The mounted directory changed")
                return Files.newDirectoryStream(path)
            }
            override fun openFile(path: Path, token: InventoryTopologyToken, key: Any?, extent: Long): InputStream {
                if (token.mount != mount) throw IOException("The mounted directory changed")
                opened++
                return Files.newInputStream(path, READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            }
        }
        var checkpoints = 0
        InventoryDirectories(root, androidTopology = topology).use { scan ->
            val result = scan.probe(member, 1, ONE_HASH) {
                checkpoints++
                topology.mount = "mount-b"
            }
            assertEquals(InventoryDirectories.Probe.BLOCKED, result)
            assertEquals("The replacement must happen at the first hash checkpoint", 1, checkpoints)
            assertEquals("A replaced mount must not reach the payload read", 0, topology.opened)
        }
    }

    private companion object {
        const val ID = "00000000-0000-0000-0000-000000000001"
        const val ONE_HASH = "4bf5122f344554c53bde2ebb8cd2b7e3d1600ad631c385a5d7cce23c7785459a"
    }
}
