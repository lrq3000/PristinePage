package app.pristinepage.data

import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.library.DefaultImportMatchProof
import app.pristinepage.data.library.LibraryCatalogMerge
import app.pristinepage.data.library.LibraryCatalogMerge.RequiredMatch
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DefaultImportMatchProofTest {
    private val first = "10000000-0000-4000-8000-000000000001"
    private val second = "10000000-0000-4000-8000-000000000002"
    private val incoming = "10000000-0000-4000-8000-000000000003"
    private val local = listOf(blob(first), blob(second))
    private val received = listOf(blob(incoming))
    private val matches = listOf(RequiredMatch(first, incoming), RequiredMatch(second, incoming))
    private val plan = LibraryCatalogMerge.Candidate(Snapshot(emptyList(), emptyList(), local, emptyList()), matches, emptyMap())

    @Test fun aSecondPrivateLocatorWithTheSameAdvertisedDigestMustAlsoMatchItsOwnBytes() {
        val opened = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            DefaultImportMatchProof.verify(plan, local, received, compareBytes = 6, checkpoint = {}, openDefault = { locator ->
                opened += locator
                (if (locator == first) "abc" else "abd").byteInputStream()
            }, openIncoming = { "abc".byteInputStream() })
        }
        assertEquals(listOf(first, second), opened)
    }

    @Test fun anOverBudgetPlanCannotOpenEvenItsFirstPair() {
        assertThrows(IOException::class.java) {
            DefaultImportMatchProof.verify(plan, local, received, compareBytes = 5, checkpoint = {},
                openDefault = { error("All comparison bytes must be admitted before a private read") },
                openIncoming = { error("All comparison bytes must be admitted before a provider read") })
        }
    }

    @Test fun proofForOneExactPlanDoesNotAdmitAnother() {
        val proof = DefaultImportMatchProof.verify(plan, local, received, compareBytes = 6, checkpoint = {},
            openDefault = { "abc".byteInputStream() }, openIncoming = { "abc".byteInputStream() })
        proof.requireExact(plan)
        val other = LibraryCatalogMerge.Candidate(plan.catalog, matches.reversed(), emptyMap())
        assertThrows(IOException::class.java) { proof.requireExact(other) }
    }

    private fun blob(id: String) = SourceBlobRow(id, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3,
        "image/png", 3, 2, "sources/$id/original.bin", "READY", 1, id, 0)
}
