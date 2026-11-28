package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.ActiveLibraryFence
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryMergeIntent
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryMergeJournal
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalSelectedMergeAttempts
import app.pristinepage.data.library.confirmSelectedImportPresentation
import app.pristinepage.data.library.requireImportCutoverEvidence
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalSelectedImportRecoveryTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()
    private val payload = ObjectId("471be6558b665e4f6dd49f1184814d1491b0315d466beea768c153cc5500c836", 512)
    private val previous = LibraryGeneration(id(1), id(2), null, 8, payload)
    private val source = LibraryGeneration(id(3), id(4), null, 8, payload)
    private val child = previous.copy(id = id(5), predecessorId = previous.id)
    private val grant = LibraryFolderGrantRecord(id(6), "content://com.android.externalstorage.documents/tree/home%3ATarget", 3)
    private val issuer = issuerAt(2)
    private val detached = LibraryMergeIntent("a".repeat(64), "b".repeat(64), previous, source, child)
    private val imported = detached.copy(issuingImport = LibraryMergeIntent.SelectedImport.capture(issuer))

    @Test fun recoveryRequiresTheExactTypedCompletionAndIssuingBinding() {
        val attempts = attempts()
        assertNull(attempts.inspectCompletedImport(child.id, issuer))
        val stage = attempts.allocate(child.id)
        stage.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        val live = stage.journal.startSelected(imported, importIssuer = issuer, requireImportOwner = {})
        assertThrows(IOException::class.java) { attempts.inspectCompletedImport(child.id, issuer) }
        live.recordCompletion(child)
        val evidence = checkNotNull(attempts.inspectCompletedImport(child.id, issuer))
        assertEquals(imported, evidence.intent)
        attempts.requireImportRecoveryScope(issuer, evidence) {}
        assertThrows(IOException::class.java) { attempts.inspectCompletedImport(child.id, issuerAt(3)) }
        assertThrows(IOException::class.java) { attempts.requireNoUnsettledMove(issuer) }
    }

    @Test fun aDetachedCompletionCannotNominateAnImportCutover() {
        val attempts = attempts()
        val stage = attempts.allocate(child.id)
        stage.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        stage.journal.startSelected(detached).recordCompletion(child)
        assertNull(attempts.inspectCompletedImport(child.id, issuer))
    }

    @Test fun recoveryReceiptRecheckDetectsByteIdenticalReplacementAcrossProviderReadback() {
        val attempts = attempts()
        val stage = attempts.allocate(child.id)
        stage.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
        stage.journal.startSelected(imported, importIssuer = issuer, requireImportOwner = {}).recordCompletion(child)
        val receipt = checkNotNull(attempts.inspectCompletedImport(child.id, issuer))
        val leaf = stage.stage.resolve("selected-merge.complete")
        val saved = Files.move(leaf, stage.stage.parent.resolve("retained-receipt"))
        Files.copy(saved, leaf)
        Files.getFileAttributeView(leaf, BasicFileAttributeView::class.java).setTimes(null, null, FileTime.fromMillis(1_000_000))
        val replaced = checkNotNull(attempts.inspectCompletedImport(child.id, issuer))
        assertFalse(Files.isSameFile(saved, leaf))
        assertArrayEquals(Files.readAllBytes(saved), Files.readAllBytes(leaf))
        assertNotEquals(receipt, replaced)
        assertThrows(IOException::class.java) { attempts.requireImportRecoveryScope(issuer, receipt) {} }
    }

    @Test fun aSecondCompletionAtTheSameIssuingPointerDisqualifiesRecovery() {
        val attempts = attempts()
        fun record(intent: LibraryMergeIntent) {
            val stage = attempts.allocate(intent.candidate.id)
            stage.stage.resolve("catalog.sqlite").toFile().writeText("a".repeat(512))
            stage.journal.startSelected(intent, importIssuer = issuer, requireImportOwner = {}).recordCompletion(intent.candidate)
        }
        record(imported)
        val evidence = checkNotNull(attempts.inspectCompletedImport(child.id, issuer))
        record(imported.copy(candidate = child.copy(id = id(7))))
        assertThrows(IOException::class.java) { attempts.requireImportRecoveryScope(issuer, evidence) {} }
    }

    @Test fun lateGrantObservationCannotDeliverASupersededImportSelection() {
        var reads = 0
        var selectable = issuer
        assertThrows(IOException::class.java) {
            confirmSelectedImportPresentation(read = { reads++; selectable }, expected = issuer) {
                selectable = issuerAt(3)
                "Stale available location"
            }
        }
        assertEquals(2, reads)
        assertEquals("Current available location", confirmSelectedImportPresentation(read = { selectable }, expected = selectable) {
            "Current available location"
        })
    }

    @Test fun lossOfWriteAccessDuringThePrivateBarrierPreventsPointerReplacement() {
        var writable = true
        var pointer = previous
        assertThrows(IOException::class.java) {
            requireImportCutoverEvidence(requirePrivate = { writable = false }, requireProvider = {
                if (!writable) throw IOException("The retained destination grant was lost")
            })
            pointer = child
        }
        assertEquals(previous, pointer)
    }

    private fun attempts(): LocalSelectedMergeAttempts {
        val files = temporary.newFolder().canonicalFile.toPath()
        return LocalSelectedMergeAttempts(files.resolve("library-selected-merge-v1")) { journal(it, files) }
    }

    private fun journal(path: Path, owner: Path) = LocalLibraryMergeJournal(path.toFile(), owner, DirectorySync { true },
        nodeIdentity = { _, attrs -> attrs.fileKey() ?: attrs.creationTime() })

    private fun issuerAt(activation: Long): LocalSelectedLibraryAuthority.Selected.Folder {
        val pointer = ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, previous.id),
            ActiveLibraryFence.Identity(previous.libraryId, activation))
        return LocalSelectedLibraryAuthority.Selected.Folder(LocalSelectedLibraryAuthority.boundSelection(pointer, grant, previous), grant, previous)
    }

    private fun id(n: Int) = "11000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
}
