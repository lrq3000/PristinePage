package app.pristinepage.data

import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.AndroidLibraryStartup.SelectedMoveStatus
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMergeIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryMergeJournal.SelectedState
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.SelectedLibraryMoveIntent
import app.pristinepage.data.library.SelectedLibraryMoveIntent.Recovery
import app.pristinepage.data.library.selectedMoveStatusFor
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SelectedLibraryMoveIntentTest {
    private val source = LibraryGeneration(id(1), id(2), null, 8, ObjectId("a".repeat(64), 512))
    private val destination = LibraryGeneration(id(3), id(4), id(5), 8, ObjectId("b".repeat(64), 1024))
    private val child = destination.copy(id = id(6), predecessorId = destination.id, catalog = ObjectId("c".repeat(64), 1536))
    private val sourceGrant = LibraryFolderGrantRecord(id(7), "${TREE}home%3ASource", 3)
    private val destinationGrant = LibraryFolderGrantRecord(id(8), "${TREE}home%3ADestination", 3)
    private val sourceRoot = "d".repeat(64)
    private val destinationRoot = "e".repeat(64)
    private val merge = LibraryMergeIntent(destinationRoot, sourceRoot, destination, source, child)
    private val move = SelectedLibraryMoveIntent(child.id, 13, sourceRoot, destinationRoot, sourceGrant, destinationGrant, source, destination)
    private val issuing = folder(13, sourceGrant, source)
    private val adopted = folder(14, destinationGrant, child)

    @Test fun exactMoveRecordRoundTripsAndCannotBeReadAsACopyIntent() {
        val bytes = move.encode()
        assertEquals(1057, bytes.size)
        assertEquals("e2cd3bf9c5abac894de7f7446547870689a2662c351db71352e9f4d19eabb19a",
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) })
        assertEquals(move, bytes.inputStream().use(SelectedLibraryMoveIntent::read))
        assertContentEquals(bytes, bytes.inputStream().use(SelectedLibraryMoveIntent::read).encode())
        assertFailsWith<IOException> { merge.encode().inputStream().use(SelectedLibraryMoveIntent::read) }
        assertFailsWith<IOException> { bytes.copyOf(bytes.size - 1).inputStream().use(SelectedLibraryMoveIntent::read) }
        assertFailsWith<IOException> { (bytes + byteArrayOf(10)).inputStream().use(SelectedLibraryMoveIntent::read) }
        assertFailsWith<IOException> {
            bytes.toString(Charsets.US_ASCII).replace("\n13\n", "\n013\n").byteInputStream(Charsets.US_ASCII).use(SelectedLibraryMoveIntent::read)
        }
    }

    @Test fun absentOrIncompleteMergeEvidenceCannotNominateAnyRecovery() {
        assertNull(move.recovery(null, issuing))
        assertNull(move.recovery(SelectedState(merge, completed = false, move = move), issuing))
        assertNull(move.recovery(SelectedState(merge, completed = false, move = move), adopted))
        assertNull(move.recovery(SelectedState(merge, completed = true), issuing))
    }

    @Test fun onlyTheExactSourceOrDestinationPointerCanNominateAnAdoptionState() {
        val sameBoot = move.copy(bootCount = 42)
        val completion = SelectedState(merge, completed = true, move = sameBoot)
        assertEquals(Recovery.AdoptVerifiedChild(child), sameBoot.recovery(completion, issuing, observedBoot = 42))
        assertEquals(Recovery.VerifyAdoptedChild(child), sameBoot.recovery(completion, adopted, observedBoot = 42))
        assertFailsWith<IOException> { sameBoot.recovery(completion, folder(14, destinationGrant.copy(grantId = id(9)), child), 42) }
        assertFailsWith<IOException> { sameBoot.recovery(completion, folder(15, destinationGrant, child), 42) }
        assertFailsWith<IOException> {
            sameBoot.recovery(completion, folder(13, sourceGrant, source.copy(catalog = ObjectId("f".repeat(64), 512))), 42)
        }
    }

    @Test fun coldMoveRequiresAnExplicitlyRecordedMatchForTheCurrentAndroidBoot() {
        val stamped = move.copy(bootCount = 42)
        val current = stamped.encode().inputStream().use(SelectedLibraryMoveIntent::read)
        assertEquals(stamped, current)
        assertEquals(42, current.bootCount)
        val completion = SelectedState(merge, completed = true, move = current)
        assertEquals(Recovery.AdoptVerifiedChild(child), current.recovery(completion, issuing, observedBoot = 42))
        assertEquals(Recovery.VerifyAdoptedChild(child), current.recovery(completion, adopted, observedBoot = 42))
        for (unknownOrNew in listOf(null, 0, 41, 43)) {
            assertFailsWith<IOException> { current.recovery(completion, issuing, observedBoot = unknownOrNew) }
            assertFailsWith<IOException> { current.recovery(completion, adopted, observedBoot = unknownOrNew) }
        }
        assertFailsWith<IOException> { move.recovery(SelectedState(merge, completed = true, move = move), issuing, observedBoot = 42) }
        assertFailsWith<IllegalArgumentException> { move.copy(bootCount = 0) }
    }

    @Test fun settingsOnlyOffersRecoveryForACompletedMoveFromTheCurrentBoot() {
        val pending = SelectedState(merge, completed = false, move = move.copy(bootCount = 42))
        val completed = pending.copy(completed = true)
        assertEquals(SelectedMoveStatus.Clear, selectedMoveStatusFor(null) { error("No attempt needs a boot check") })
        assertEquals(SelectedMoveStatus.Incomplete, selectedMoveStatusFor(pending) { error("An incomplete move must stay blocked") })
        assertEquals(SelectedMoveStatus.Recoverable(child.id), selectedMoveStatusFor(completed) { 42 })
        for (boot in listOf(null, 0, 41, 43)) {
            assertEquals(SelectedMoveStatus.Incomplete, selectedMoveStatusFor(completed) { boot })
        }
        assertEquals(SelectedMoveStatus.Incomplete, selectedMoveStatusFor(completed.copy(move = move)) { 42 })
    }

    @Test fun exactOperationCannotBeReboundByAnUnrelatedCompletedMerge() {
        val sameBoot = move.copy(bootCount = 42)
        for (wrong in listOf(
            merge.copy(destinationRootKey = "f".repeat(64)),
            merge.copy(incomingRootKey = "f".repeat(64)),
            merge.copy(incoming = source.copy(catalog = ObjectId("f".repeat(64), 512))),
            merge.copy(destination = destination.copy(catalog = ObjectId("f".repeat(64), 1024))),
            merge.copy(candidate = child.copy(id = id(10))),
        )) assertFailsWith<IOException> { sameBoot.recovery(SelectedState(wrong, completed = true, move = sameBoot), issuing, 42) }
    }

    private fun folder(activation: Long, grant: LibraryFolderGrantRecord, generation: LibraryGeneration): LocalSelectedLibraryAuthority.Selected.Folder {
        val selection = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, activation))
        return LocalSelectedLibraryAuthority.Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(selection, grant, generation), grant, generation)
    }

    private companion object {
        const val TREE = "content://com.android.externalstorage.documents/tree/"
        fun id(number: Int) = "aaaaaaaa-aaaa-4aaa-8aaa-${number.toString().padStart(12, '0')}"
    }
}
