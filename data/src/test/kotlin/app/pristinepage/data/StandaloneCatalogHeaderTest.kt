package app.pristinepage.data

import app.pristinepage.data.library.StandaloneCatalogHeader
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StandaloneCatalogHeaderTest {
    @get:Rule val scratch = TemporaryFolder.builder().assureDeletion().build()

    @Test fun onlyPrivateCloneAdmissionAcceptsACheckpointedWalHeaderAndStillRefusesSidecars() {
        val clone = scratch.newFile("clone.db").toPath()
        val bytes = ByteArray(102_400)
        val walHeader = header(4096, 25).apply { this[18] = 2; this[19] = 2 }
        walHeader.copyInto(bytes)
        Files.write(clone, bytes)
        StandaloneCatalogHeader.requirePrivateClone(clone, bytes.size.toLong())
        assertThrows(IOException::class.java) { StandaloneCatalogHeader.verify(walHeader, bytes.size.toLong()) }
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val sidecar = Files.createFile(clone.resolveSibling("clone.db$suffix"))
            assertThrows(IOException::class.java) { StandaloneCatalogHeader.requirePrivateClone(clone, bytes.size.toLong()) }
            Files.delete(sidecar)
        }
        bytes[19] = 1
        Files.write(clone, bytes)
        assertThrows(IOException::class.java) { StandaloneCatalogHeader.requirePrivateClone(clone, bytes.size.toLong()) }
    }

    @Test fun aClosedCatalogUsesTheExactSizeAndCommittedPageCount() {
        StandaloneCatalogHeader.verify(header(encodedPageSize = 4096, pages = 25), 102_400)
        StandaloneCatalogHeader.verify(header(encodedPageSize = 1, pages = 2), 131_072)
    }

    @Test fun truncatedAndExtraPagesDoNotMatchTheCatalogHeader() {
        for (extent in listOf(102_399L, 102_401L, 106_496L)) {
            assertThrows(IOException::class.java) { StandaloneCatalogHeader.verify(header(4096, 25), extent) }
        }
    }

    @Test fun staleHeaderCountNonPowerOfTwoPagesAndWalModeAreRefused() {
        for (invalid in listOf(
            header(4096, 25).also { ByteBuffer.wrap(it).putInt(92, 42) },
            header(1536, 25),
            header(4096, 0),
            header(4096, 25).also { it[18] = 2; it[19] = 2 },
        )) {
            assertThrows(IOException::class.java) { StandaloneCatalogHeader.verify(invalid, 102_400) }
        }
    }

    private fun header(encodedPageSize: Int, pages: Int) = ByteArray(100).apply {
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(this)
        this[18] = 1
        this[19] = 1
        ByteBuffer.wrap(this).putShort(16, encodedPageSize.toShort()).putInt(24, 1).putInt(28, pages).putInt(92, 1)
    }
}
