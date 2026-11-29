package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalDefaultOriginalRetirement
import app.pristinepage.data.library.LocalDefaultOriginalRetirement.HeldOriginal
import app.pristinepage.data.library.LocalDefaultOriginalRetirement.Node
import app.pristinepage.data.library.withSelectedLibraryWriteLane
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalDefaultOriginalRetirementTest {
    @get:Rule val scratch: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

    @Test fun exactConsentReclaimsOnlyTheProvenOriginalAndRetainsHistory() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        fixture.retire()
        assertFalse(Files.exists(fixture.original))
        assertFalse(Files.exists(fixture.custody))
        assertTrue(Files.isRegularFile(fixture.fence.resolve("retirement.complete")))
        assertTrue(LocalDefaultOriginalRetirement.recordedRemoved(fixture.files, DirectorySync { true }))
        assertFalse(LocalDefaultOriginalRetirement.recordedRemoved(fixture.files, DirectorySync { false }))
        assertEquals("retained evidence", Files.readString(fixture.other))
        assertEquals("owned original", Files.readString(fixture.destination))
    }

    @Test fun destinationRefusalDoesNotFenceOrUnlinkTheDefaultCopy() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        Files.writeString(fixture.destination, "other content")
        assertFailsWith<IOException> { fixture.retire() }
        assertFalse(Files.exists(fixture.fence))
        assertEquals("owned original", Files.readString(fixture.original))
    }

    @Test fun interruptionAfterSourceUnlinkKeepsCustodyAndCannotSpendConsentAgain() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        val sync = DirectorySync { directory ->
            if (directory.toPath() == fixture.original.parent && Files.notExists(fixture.original)) {
                throw IOException("Interrupted before the original directory barrier")
            }
            true
        }
        assertFailsWith<IOException> { fixture.retire(sync) }
        assertFalse(Files.exists(fixture.original))
        assertEquals("owned original", Files.readString(fixture.custody))
        assertFalse(Files.exists(fixture.fence.resolve("retirement.complete")))
        Files.writeString(fixture.original, "owned original")
        assertFailsWith<IOException> { fixture.retire() }
        assertEquals("owned original", Files.readString(fixture.original))
        assertEquals("owned original", Files.readString(fixture.custody))
    }

    @Test fun failedFenceBarrierLeavesOriginalInPlace() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        val sync = DirectorySync { it.toPath() != fixture.files }
        assertFailsWith<IOException> { fixture.retire(sync) }
        assertEquals("owned original", Files.readString(fixture.original))
        assertFalse(Files.exists(fixture.custody))
        assertFalse(Files.exists(fixture.fence.resolve("retirement.complete")))
    }

    @Test fun lateDestinationRefusalRetainsBothExactPrivateNames() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        var opens = 0
        assertFailsWith<IOException> {
            fixture.retire {
                if (++opens == 2) throw IOException("Destination is unavailable")
                Files.newInputStream(fixture.destination)
            }
        }
        assertEquals("owned original", Files.readString(fixture.original))
        assertTrue(Files.isSameFile(fixture.original, fixture.custody))
        assertFalse(Files.exists(fixture.fence.resolve("retirement.complete")))
    }

    @Test fun losingTheDestinationAfterItsFinalRootCheckRetainsCustody() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        val requireCurrent = {
            if (Files.notExists(fixture.original)) Files.deleteIfExists(fixture.destination)
            Unit
        }
        val requireDestination = {
            if (!Files.isRegularFile(fixture.destination)) throw IOException("The verified destination copy disappeared")
        }
        assertFailsWith<IOException> { fixture.retire(requireCurrent = requireCurrent, requireDestination = requireDestination) }
        assertFalse(Files.exists(fixture.original))
        assertEquals("owned original", Files.readString(fixture.custody))
        assertFalse(Files.exists(fixture.fence.resolve("retirement.complete")))
    }

    @Test fun terminalBarrierMustRecheckThatTheOriginalHasNotReappeared() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        val sync = DirectorySync { directory ->
            if (directory.toPath() == fixture.fence && Files.exists(fixture.fence.resolve("retirement.complete"))) {
                Files.writeString(fixture.original, "replacement must survive")
            }
            true
        }
        assertFailsWith<IOException> { fixture.retire(sync) }
        assertEquals("replacement must survive", Files.readString(fixture.original))
        assertFalse(LocalDefaultOriginalRetirement.recordedRemoved(fixture.files, DirectorySync { true }))
    }

    @Test fun originalHavingAnIndependentHardLinkIsNotReclaimable() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        Files.createLink(fixture.alias, fixture.original)
        assertFailsWith<IOException> { fixture.retire() }
        assertTrue(Files.isSameFile(fixture.original, fixture.alias))
        assertFalse(Files.exists(fixture.fence))
    }

    @Test fun custodyReplacementAfterSourceUnlinkDoesNotAuthorizeDeletingIt() {
        val fixture = Fixture(scratch.newFolder().canonicalFile.toPath())
        var opens = 0
        assertFailsWith<IOException> {
            fixture.retire {
                if (++opens == 3) {
                    Files.move(fixture.custody, fixture.alias)
                    Files.move(fixture.other, fixture.custody, REPLACE_EXISTING)
                }
                Files.newInputStream(fixture.destination)
            }
        }
        assertFalse(Files.exists(fixture.original))
        assertEquals("owned original", Files.readString(fixture.alias))
        assertEquals("retained evidence", Files.readString(fixture.custody))
        assertFalse(Files.exists(fixture.fence.resolve("retirement.complete")))
    }

    private class Fixture(val files: Path) {
        private val blob = "1c45277c-3f1d-42a2-9ad2-c3996a22ba7a"
        val original: Path = Files.createDirectories(files.resolve("store/sources/$blob")).resolve("original.bin")
        val destination: Path = files.resolve("synthetic-independent-destination")
        val other: Path = original.resolveSibling("unknown.dat")
        val fence: Path = files.resolve("library-default-retirement-v1")
        val custody: Path = fence.resolve("original.owner")
        val alias: Path = original.resolveSibling("other-link")

        init {
            Files.writeString(original, "owned original")
            Files.writeString(destination, "owned original")
            Files.writeString(other, "retained evidence")
        }

        private val binding = LocalDefaultOriginalRetirement.Binding(
            "bfa71fc7-f530-4dee-934d-04e19fd67c67", "a".repeat(64), "b".repeat(64), blob,
            ObjectId("aef76ac394b42204752b62b8fabaa4b4933a9923d3769c3910cb7b6208ae20c8", 14),
        )

        fun retire(sync: DirectorySync = DirectorySync { true }, requireCurrent: () -> Unit = {},
            requireDestination: () -> Unit = {}, open: () -> InputStream = { Files.newInputStream(destination) },
        ) {
            withSelectedLibraryWriteLane(files) { lease ->
                val retirement = LocalDefaultOriginalRetirement(files, sync, ::identity, ::describe, ::hold)
                retirement.reclaim(binding, lease, requireCurrent, requireDestination, open)
            }
        }

        private fun identity(path: Path): Any =
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).let { it.fileKey() ?: it.creationTime() }

        private fun links(key: Any): Long {
            // NTFS has no Unix nlink view. Count the known fixture aliases; the Android adapter uses real lstat/fstat.
            val attached = listOf(original, custody, alias).filter { Files.isRegularFile(it, NOFOLLOW_LINKS) && identity(it) == key }
            val anchor = attached.firstOrNull() ?: return 0L
            return attached.count { Files.isSameFile(anchor, it) }.toLong()
        }

        private fun describe(path: Path): Node {
            val key = identity(path)
            return Node(key, Files.size(path), links(key))
        }

        private fun hold(path: Path): HeldOriginal {
            val key = identity(path)
            val channel = FileChannel.open(path, READ, NOFOLLOW_LINKS)
            return object : HeldOriginal {
                override fun describe() = Node(key, channel.size(), links(key))

                override fun openFromStart(): InputStream {
                    channel.position(0)
                    return object : FilterInputStream(Channels.newInputStream(channel)) {
                        override fun close() = Unit
                    }
                }

                override fun close() = channel.close()
            }
        }
    }
}
