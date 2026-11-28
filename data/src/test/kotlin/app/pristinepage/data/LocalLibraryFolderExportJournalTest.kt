package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.LocalLibraryBackupAttempts
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderExportState
import app.pristinepage.data.library.LibraryFolderExportRecords
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryFolderExportJournal
import app.pristinepage.data.library.LocalLibraryFolderExportJournal.Phase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LocalLibraryFolderExportJournalTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test fun definiteCapacityRefusalsDoNotFillOutstandingSlotsOrAuthorizeUnlinkingUncertainEvidence() {
        val (first, intent) = staged()
        val files = checkNotNull(first.parentFile).toPath()
        val bytes = first.resolve("catalog.sqlite").readBytes()
        val sync = DirectorySync { true }
        val attempts = LocalLibraryBackupAttempts(files, sync)
        for (index in 1..4) {
            val id = "10000000-0000-4000-8000-00000000000$index"
            val root = if (index == 1) first else attempts.requireNew(id).toFile().apply {
                check(mkdir())
                resolve("catalog.sqlite").writeBytes(bytes)
            }
            val journal = LocalLibraryFolderExportJournal(root, sync)
            journal.anchorClosedStage(id, intent.generation).discardCapacityRefusal()
            assertFalse(root.exists())
        }
        val id = "10000000-0000-4000-8000-000000000005"
        assertFalse(attempts.requireNew(id).toFile().exists())
        val ambiguous = attempts.requireNew(intent.operationId).toFile().apply {
            check(mkdir())
            resolve("catalog.sqlite").writeBytes(bytes)
        }
        val journal = LocalLibraryFolderExportJournal(ambiguous, sync)
        val prepared = journal.anchorClosedStage(intent.operationId, intent.generation)
        prepared.start(intent)
        assertFailsWith<IOException> { prepared.discardCapacityRefusal() }
        assertEquals(Phase.INTENT_ONLY, journal.reopen(intent.operationId)?.phase)
        assertContentEquals(bytes, ambiguous.resolve("catalog.sqlite").readBytes())
    }

    @Test fun capacityCleanupRetainsAByteIdenticalReplacementAndTheOriginalLinkedOwner() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        val prepared = journal.anchorClosedStage(intent.operationId, intent.generation)
        val catalog = root.resolve("catalog.sqlite").toPath()
        val bytes = Files.readAllBytes(catalog)
        Files.delete(catalog)
        Files.write(catalog, bytes)
        assertFailsWith<IOException> { prepared.discardCapacityRefusal() }
        assertContentEquals(bytes, Files.readAllBytes(catalog))
        assertContentEquals(bytes, root.resolve("export.catalog.owner").readBytes())
    }

    @Test fun capacityCleanupRefusesEvenWhenBothNamesAreReplacedByHardLinksToTheSameBytes() {
        val (root, intent) = staged()
        val catalog = root.resolve("catalog.sqlite").toPath()
        val owner = root.resolve("export.catalog.owner").toPath()
        val original = checkNotNull(root.parentFile).resolve("original-inode").toPath()
        Files.createLink(original, catalog)
        val bytes = Files.readAllBytes(original)
        val prepared = LocalLibraryFolderExportJournal(root, DirectorySync { true }).anchorClosedStage(
            intent.operationId, intent.generation,
        ) {
            if (!Files.isSameFile(original, catalog)) throw IOException("The prepared catalog identity changed")
        }
        Files.delete(owner)
        Files.delete(catalog)
        Files.write(catalog, bytes)
        Files.createLink(owner, catalog)
        assertTrue(Files.isSameFile(catalog, owner))
        assertFalse(Files.isSameFile(catalog, original))
        assertFailsWith<IOException> { prepared.discardCapacityRefusal() }
        assertContentEquals(bytes, Files.readAllBytes(catalog))
        assertContentEquals(bytes, Files.readAllBytes(owner))
    }

    @Test fun coldDiscoveryFindsAnExactReceiptAndDoesNotPromoteAnUnresolvedAttempt() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val remaining = "10000000-0000-4000-8000-000000000006"
        Files.createDirectory(files.resolve("library-out-$remaining"))
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val before = root.resolve("export.complete").readBytes()
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        val found = attempts.discoverActive(intent.issuedAt)
        val receipt = (found.receipts.single() as LibraryFolderExportState.Completed).receipt
        assertEquals(intent.operationId, receipt.operationId)
        assertEquals(intent.backupName, receipt.folderName)
        assertEquals(1, found.unresolvedCount)
        assertFalse(root.resolve("export.ack").exists())
        assertContentEquals(before, root.resolve("export.complete").readBytes())
        assertTrue(attempts.discoverActive(intent.issuedAt.copy(number = 2)).receipts.isEmpty())
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
    }

    @Test fun mixedHistoryCanArchiveOnlyTheExactSelectedCompletionWithoutFreeingUnresolvedAttempts() {
        val (root, defaultIntent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val sync = DirectorySync { true }
        val selected = defaultIntent.copy(
            issuedAt = defaultIntent.issuedAt.copy(number = 2),
            selectedSource = LibraryFolderExportRecords.SelectedSource(
                "10000000-0000-4000-8000-000000000071", "10000000-0000-4000-8000-000000000072",
                "b".repeat(64), "c".repeat(64),
            ),
        )
        val journal = LocalLibraryFolderExportJournal(root, sync)
        journal.start(selected).recordCompletion()
        val pendingId = "10000000-0000-4000-8000-000000000009"
        val pending = files.resolve("library-out-$pendingId").toFile().also { check(it.mkdir()) }
        pending.resolve("catalog.sqlite").writeBytes(root.resolve("catalog.sqlite").readBytes())
        LocalLibraryFolderExportJournal(pending, sync).start(selected.copy(operationId = pendingId,
            destination = selected.destination.copy(grantId = pendingId)))
        val attempts = LocalLibraryBackupAttempts(files, sync)
        val admits: (LibraryFolderExportRecords.Intent) -> Boolean = { it.selectedSource == selected.selectedSource }
        val before = attempts.discoverWithOwners(admits)
        assertEquals(selected.operationId, (before.receipts.single() as LibraryFolderExportState.Completed).receipt.operationId)
        assertEquals(1, before.unresolvedCount)
        assertFalse(attempts.archiveWithOwner(pendingId, admits))
        assertFalse(attempts.archiveWithOwner(selected.operationId, admits))
        journal.acknowledge(selected)
        assertFailsWith<IOException> { attempts.archiveWithOwner(selected.operationId) { false } }
        assertTrue(root.resolve("catalog.sqlite").isFile)
        assertTrue(attempts.archiveWithOwner(selected.operationId, admits))
        assertEquals(1, attempts.discoverWithOwners(admits).unresolvedCount)
        assertTrue(attempts.discoverWithOwners(admits).receipts.isEmpty())
        assertTrue(pending.resolve("export.intent").isFile)
        assertFailsWith<IOException> { attempts.requireNew(selected.operationId) }
        assertFailsWith<IOException> { attempts.requireNew(pendingId) }
    }

    @Test fun acknowledgmentCannotLinkAfterItsOwnerChangesDuringThePrivateStage() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val before = root.resolve("export.complete").readBytes()
        var stageSeen = false
        val refusal = assertFailsWith<IOException> {
            journal.acknowledge(intent, ::fixtureNode) {
                if (checkNotNull(root.list()).any { it.endsWith(".part") }) {
                    stageSeen = true
                    throw IOException("The previously verified owner changed")
                }
            }
        }
        assertEquals("The previously verified owner changed", refusal.message)
        assertTrue(stageSeen)
        assertFalse(root.resolve("export.ack").exists())
        assertContentEquals(before, root.resolve("export.complete").readBytes())
        assertTrue(root.resolve("catalog.sqlite").isFile)
        val recovered = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        assertEquals(Phase.COMPLETED, recovered.reopen(intent.operationId)?.phase)
        recovered.acknowledge(intent, ::fixtureNode) {}
        assertEquals(Phase.ACKNOWLEDGED, recovered.reopen(intent.operationId)?.phase)
    }

    @Test fun guardedAcknowledgmentWithNoExactNodeEvidenceLeavesTheCompletedBackupReadable() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val before = checkNotNull(root.list()).toSet()
        val refusal = assertFailsWith<IOException> {
            journal.acknowledge(intent, { _, _ -> throw IOException("No stable node identity") }) {}
        }
        assertEquals("No stable node identity", refusal.message)
        assertEquals(before, checkNotNull(root.list()).toSet())
        assertEquals(Phase.COMPLETED, journal.reopen(intent.operationId)?.phase)
    }

    @Test fun sameInodeChangedAcknowledgmentStageIsRetainedOnRefusal() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        lateinit var changed: File
        lateinit var bytes: ByteArray
        assertFailsWith<IOException> {
            journal.acknowledge(intent, ::fixtureNode) {
                root.listFiles()?.singleOrNull { it.name.endsWith(".part") }?.let { stage ->
                    changed = stage
                    bytes = stage.readBytes().also { it[0] = 'x'.code.toByte() }
                    stage.writeBytes(bytes)
                }
            }
        }
        assertFalse(root.resolve("export.ack").exists())
        assertTrue(changed.isFile, "A rejected stage with different bytes must remain in place")
        assertContentEquals(bytes, changed.readBytes())
    }

    @Test fun acknowledgmentCannotLinkIntoAReplacementAttemptWithIdenticalHardLinks() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val original = root.resolveSibling("original-attempt")
        var replaced = false
        assertFailsWith<IOException> {
            journal.acknowledge(intent, ::fixtureNode) {
                val entries = checkNotNull(root.list())
                if (entries.any { it.endsWith(".part") }) {
                    val before = Files.readAttributes(root.toPath(), BasicFileAttributes::class.java)
                    Files.move(root.toPath(), original.toPath())
                    Files.createDirectory(root.toPath())
                    Files.getFileAttributeView(root.toPath(), BasicFileAttributeView::class.java)
                        .setTimes(null, null, FileTime.fromMillis(before.creationTime().toMillis() - 60_000))
                    for (name in entries) Files.createLink(root.resolve(name).toPath(), original.resolve(name).toPath())
                    replaced = true
                }
            }
        }
        assertTrue(replaced)
        assertFalse(root.resolve("export.ack").exists())
        assertFalse(original.resolve("export.ack").exists())
        val part = checkNotNull(original.list()).single { it.endsWith(".part") }
        assertTrue(Files.isSameFile(root.resolve(part).toPath(), original.resolve(part).toPath()))
    }

    // Only the Windows fixture substitutes its controlled creation time; Android uses lstat device/inode.
    private fun fixtureNode(@Suppress("UNUSED_PARAMETER") path: Path, attrs: BasicFileAttributes): Any =
        attrs.fileKey() ?: attrs.creationTime()

    @Test fun aMalformedSelectedSpendKeepsTheActiveAttemptAndBothCatalogLinks() {
        val (root, defaultIntent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val sync = DirectorySync { true }
        val intent = defaultIntent.copy(issuedAt = defaultIntent.issuedAt.copy(number = 2),
            selectedSource = LibraryFolderExportRecords.SelectedSource(
                "10000000-0000-4000-8000-000000000071", "10000000-0000-4000-8000-000000000072",
                "b".repeat(64), "c".repeat(64),
            ))
        val journal = LocalLibraryFolderExportJournal(root, sync)
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val malformed = root.resolve("${"e".repeat(64)}.spent").also { it.writeText("uncertain\n") }
        val attempts = LocalLibraryBackupAttempts(files, sync)
        assertFailsWith<IOException> { attempts.archiveWithOwner(intent.operationId) { it == intent } }
        assertEquals(root.toPath(), attempts.find(intent.operationId))
        assertTrue(Files.isSameFile(root.resolve("catalog.sqlite").toPath(), root.resolve("export.catalog.owner").toPath()))
        assertEquals("uncertain\n", malformed.readText())
    }

    @Test fun aRefusedFinalOwnerCheckDoesNotMoveTheAttempt() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val catalog = root.resolve("catalog.sqlite")
        var finalDirectorySeen = false
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        assertFailsWith<IOException> {
            attempts.archiveWithOwner(intent.operationId) {
                if (!catalog.exists()) finalDirectorySeen = true
                !finalDirectorySeen && it == intent
            }
        }
        assertTrue(finalDirectorySeen)
        assertTrue(root.isDirectory)
        assertFalse(files.resolve("library-backup-acknowledged/${root.name}").toFile().exists())
        assertTrue(root.resolve("export.ack").isFile)
    }

    @Test fun unexplainedBytesAppearingDuringTheFinalOwnerCheckStayAtTheActivePath() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val unknown = root.resolve("unexplained.bin")
        val sync = DirectorySync { true }
        val journal = LocalLibraryFolderExportJournal(root, sync)
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val attempts = LocalLibraryBackupAttempts(files, sync)
        assertFailsWith<IOException> {
            attempts.archiveWithOwner(intent.operationId) {
                if (!root.resolve("catalog.sqlite").exists() && !unknown.exists()) unknown.writeText("preserve")
                it == intent
            }
        }
        assertEquals("preserve", unknown.readText())
        assertFalse(files.resolve("library-backup-acknowledged/${root.name}").toFile().exists())
    }

    @Test fun corruptingTheAcknowledgmentDuringTheFinalOwnerCheckDoesNotFreeTheActiveSlot() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val sync = DirectorySync { true }
        val journal = LocalLibraryFolderExportJournal(root, sync)
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val ack = root.resolve("export.ack")
        val invalid = ack.readBytes().also { it[0] = 'x'.code.toByte() }
        val attempts = LocalLibraryBackupAttempts(files, sync)
        assertFailsWith<IOException> {
            attempts.archiveWithOwner(intent.operationId) {
                if (!root.resolve("catalog.sqlite").exists()) ack.writeBytes(invalid)
                it == intent
            }
        }
        assertContentEquals(invalid, ack.readBytes())
        assertFalse(files.resolve("library-backup-acknowledged/${root.name}").toFile().exists())
    }

    @Test fun aVerifiedReturnToTheSameDefaultCanSettleItsOldReceiptWithoutMakingItAReplay() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        val afterReturn = intent.issuedAt.copy(number = 3)
        // Returning to Default is not a picker replay. Only a verified origin enables historical read and settlement.
        assertTrue(attempts.discoverActive(afterReturn).receipts.isEmpty())
        val historical = attempts.discoverActive(afterReturn, verifiedOrigin = intent.issuedAt)
        assertEquals(intent.operationId, historical.receipts.single().receipt.operationId)
        assertTrue(historical.receipts.single() is LibraryFolderExportState.Completed)
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
        journal.acknowledge(intent)
        assertTrue(attempts.archiveAcknowledged(intent.operationId, afterReturn, verifiedOrigin = intent.issuedAt))
        assertTrue(attempts.discoverActive(afterReturn, verifiedOrigin = intent.issuedAt).receipts.isEmpty())
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
    }

    @Test fun legacyReceiptAdmissionCannotUseForeignAncestryOrExposeAFutureActivation() {
        val (root, future) = staged(issuedNumber = 5)
        val files = checkNotNull(root.parentFile).toPath()
        LocalLibraryFolderExportJournal(root, DirectorySync { true }).start(future).recordCompletion()
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        val current = future.issuedAt.copy(number = 3)
        val origin = current.copy(number = 1)
        assertTrue(attempts.discoverActive(current, verifiedOrigin = origin).receipts.isEmpty())
        assertFailsWith<IOException> {
            attempts.discoverActive(current, verifiedOrigin = origin.copy(libraryId = future.generation.libraryId))
        }
    }

    @Test fun aSelectedBackupCannotBeDiscoveredOrArchivedAsDefaultEvenWithMatchingActivation() {
        val (root, baseline) = staged(issuedNumber = 2)
        val intent = baseline.copy(selectedSource = LibraryFolderExportRecords.SelectedSource(
            "10000000-0000-4000-8000-000000000005", "10000000-0000-4000-8000-000000000006", "a".repeat(64), "b".repeat(64),
        ))
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        for ((current, origin) in listOf(intent.issuedAt to null, intent.issuedAt.copy(number = 3) to intent.issuedAt.copy(number = 1))) {
            val found = attempts.discoverActive(current, origin)
            assertTrue(found.receipts.isEmpty())
            assertEquals(0, found.unresolvedCount)
            assertFailsWith<IOException> { attempts.archiveAcknowledged(intent.operationId, current, origin) }
        }
        assertTrue(root.resolve("catalog.sqlite").isFile)
        assertEquals(intent, journal.reopen(intent.operationId)?.intent)
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
    }

    @Test fun discoveryCannotSubstituteACompleteIntentWithTheSameIssuingActivation() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        LocalLibraryFolderExportJournal(root, DirectorySync { true }).start(intent).recordCompletion()
        Files.createDirectory(files.resolve("library-backup-acknowledged"))
        val substitute = intent.copy(parentInode = intent.parentInode + 1)
        var changed = false
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { directory ->
            if (!changed && directory.toPath() == files) {
                changed = true
                root.resolve("export.intent").writeBytes(substitute.encode())
                root.resolve("export.complete").writeBytes(substitute.completion())
            }
            true
        })
        val found = attempts.discoverActive(intent.issuedAt)
        assertTrue(changed)
        assertTrue(found.receipts.isEmpty())
        assertEquals(1, found.unresolvedCount)
    }

    @Test fun archiveCannotReclaimTheCatalogOfAReplacementAcknowledgment() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val substitute = intent.copy(parentInode = intent.parentInode + 1)
        var changed = false
        var parentBarriers = 0
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { directory ->
            // Skip the initial authenticated reopen. Replace the record during the archive namespace barrier.
            if (directory.toPath() == files && ++parentBarriers == 2) {
                changed = true
                root.resolve("export.intent").writeBytes(substitute.encode())
                root.resolve("export.complete").writeBytes(substitute.completion())
                root.resolve("export.ack").writeBytes(substitute.acknowledgment())
            }
            true
        })
        assertFailsWith<IOException> { attempts.archiveAcknowledged(intent.operationId, intent.issuedAt) }
        assertTrue(changed)
        assertTrue(root.resolve("catalog.sqlite").isFile)
        assertTrue(root.resolve("export.catalog.owner").isFile)
        assertEquals(substitute, journal.reopen(intent.operationId)?.intent)
        assertFalse(files.resolve("library-backup-acknowledged").resolve(root.name).toFile().exists())
    }

    @Test fun unexplainedBytesAppearingDuringTheFinalArchiveReopenStayAtTheActivePath() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val catalog = root.resolve("catalog.sqlite")
        val unknown = root.resolve("unexplained.bin")
        val payload = byteArrayOf(4, 2)
        var closedBarriers = 0
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { directory ->
            // Reclaim's unlink barrier and readback run first. The third barrier is the final pre-move reopen.
            if (directory == root && !catalog.exists() && ++closedBarriers == 3) {
                check(unknown.createNewFile())
                unknown.writeBytes(payload)
            }
            true
        })
        assertFailsWith<IOException> { attempts.archiveAcknowledged(intent.operationId, intent.issuedAt) }
        assertTrue(closedBarriers >= 3)
        assertTrue(root.isDirectory)
        assertContentEquals(payload, unknown.readBytes())
        assertFalse(files.resolve("library-backup-acknowledged").resolve(root.name).toFile().exists())
    }

    @Test fun coldDiscoveryKeepsAVerifiedReceiptVisibleBesideAnUnreadableAttemptAndRemovesArchivedRowsFromTheInbox() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val wrongId = "10000000-0000-4000-8000-000000000006"
        val wrong = files.resolve("library-out-$wrongId").toFile().apply { writeText("preserve") }
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        val found = attempts.discoverActive(intent.issuedAt)
        assertTrue(found.receipts.single() is LibraryFolderExportState.Acknowledged)
        assertEquals(intent.operationId, found.receipts.single().receipt.operationId)
        assertEquals(1, found.unresolvedCount)
        assertTrue(attempts.archiveAcknowledged(intent.operationId, intent.issuedAt))
        val after = attempts.discoverActive(intent.issuedAt)
        assertTrue(after.receipts.isEmpty())
        assertEquals(1, after.unresolvedCount)
        assertEquals("preserve", wrong.readText())
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
    }

    @Test fun anInvalidAttemptNameDoesNotHideTheExactReceiptOrAllowAFifthSlot() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        for (index in 1..3) Files.createDirectory(files.resolve("library-out-invalid-$index"))
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        val observed = attempts.discoverActive(intent.issuedAt)
        assertEquals(listOf(intent.operationId), observed.receipts.map { it.receipt.operationId })
        assertEquals(3, observed.unresolvedCount)
        Files.createDirectory(files.resolve("library-out-invalid-4"))
        assertFailsWith<IOException> { attempts.discoverActive(intent.issuedAt) }
    }

    @Test fun aFailedDurabilityCheckRevealsNoForeignOperationAndDoesNotConfirmAnOwnReceipt() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        LocalLibraryFolderExportJournal(root, DirectorySync { true }).start(intent).recordCompletion()
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { it != root })
        val foreign = attempts.discoverActive(intent.issuedAt.copy(number = 2))
        assertTrue(foreign.receipts.isEmpty())
        assertEquals(0, foreign.unresolvedCount)
        val own = attempts.discoverActive(intent.issuedAt)
        assertTrue(own.receipts.isEmpty())
        assertEquals(1, own.unresolvedCount)
        assertTrue(root.resolve("export.complete").isFile)
    }

    @Test fun leftoverVerificationCatalogKeepsItsActiveSlotAndAllOfItsBytes() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val extra = root.resolve("library-catalog-interrupted.sqlite").apply { writeBytes(ByteArray(512) { 53 }) }
        val attempts = LocalLibraryBackupAttempts(checkNotNull(root.parentFile).toPath(), DirectorySync { true })
        assertFailsWith<IOException> { attempts.archiveAcknowledged(intent.operationId, intent.issuedAt) }
        assertEquals(root.toPath(), attempts.find(intent.operationId))
        assertContentEquals(ByteArray(512) { 53 }, extra.readBytes())
        assertTrue(root.resolve("catalog.sqlite").isFile)
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
    }

    @Test fun theArchiveCapRefusesANewOperationWithoutLosingTheExistingAcknowledgment() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val archive = files.resolve("library-backup-acknowledged").toFile().apply { assertTrue(mkdir()) }
        repeat(127) { index -> assertTrue(archive.resolve("library-out-${java.util.UUID(0L, index.toLong())}").mkdir()) }
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        assertTrue(attempts.archiveAcknowledged(intent.operationId, intent.issuedAt))
        val retained = assertNotNull(attempts.find(intent.operationId))
        assertEquals(Phase.ACKNOWLEDGED, LocalLibraryFolderExportJournal(retained.toFile(), DirectorySync { true }).reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { attempts.requireNew("10000000-0000-4000-8000-000000000006") }
    }

    @Test fun twoNamesForTheSameAttemptOrARegularFileCannotBeReadAsPositiveAbsence() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val archive = files.resolve("library-backup-acknowledged").toFile().apply { assertTrue(mkdir()) }
        val wrong = archive.resolve(root.name).apply { writeText("not a directory") }
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
        assertEquals("not a directory", wrong.readText())
        Files.move(wrong.toPath(), archive.resolve("preserved").toPath())
        assertTrue(wrong.mkdir())
        assertFailsWith<IOException> { attempts.find(intent.operationId) }
        assertTrue(root.isDirectory)
        assertTrue(wrong.isDirectory)
    }

    @Test fun mirroredReceiptDoesNotAuthorizeARepeatAndAnArchivedAttemptDoesNotUseAnUnresolvedSlot() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val catalog = root.resolve("catalog.sqlite")
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        val attempts = LocalLibraryBackupAttempts(files, DirectorySync { true })
        journal.start(intent).recordCompletion()
        assertFalse(attempts.archiveAcknowledged(intent.operationId, intent.issuedAt))
        assertTrue(catalog.isFile)
        journal.acknowledge(intent)
        assertTrue(attempts.archiveAcknowledged(intent.operationId, intent.issuedAt))
        assertFalse(root.exists())
        val archived = checkNotNull(attempts.find(intent.operationId))
        assertFalse(archived.toFile().resolve("catalog.sqlite").exists())
        assertEquals(Phase.ACKNOWLEDGED, LocalLibraryFolderExportJournal(archived.toFile(), DirectorySync { true }).reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { attempts.requireNew(intent.operationId) }
        for (number in 7..9) files.resolve("library-out-10000000-0000-4000-8000-00000000000$number").toFile().mkdir()
        assertEquals(files.resolve("library-out-10000000-0000-4000-8000-000000000006"), attempts.requireNew("10000000-0000-4000-8000-000000000006"))
        files.resolve("library-out-10000000-0000-4000-8000-000000000005").toFile().mkdir()
        assertFailsWith<IOException> { attempts.requireNew("10000000-0000-4000-8000-000000000006") }
    }

    @Test fun uncertainArchiveMoveStillBlocksReplayUntilBothParentsCanBeReverified() {
        val (root, intent) = staged()
        val files = checkNotNull(root.parentFile).toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val barrier = DirectorySync { dir -> dir.toPath() != files || root.exists() }
        val interrupted = LocalLibraryBackupAttempts(files, barrier)
        assertFailsWith<IOException> { interrupted.archiveAcknowledged(intent.operationId, intent.issuedAt) }
        assertFalse(root.exists())
        assertFailsWith<IOException> { interrupted.requireNew(intent.operationId) }
        val recovered = LocalLibraryBackupAttempts(files, DirectorySync { true })
        assertNotNull(recovered.find(intent.operationId))
        assertTrue(recovered.archiveAcknowledged(intent.operationId, intent.issuedAt))
        assertFailsWith<IOException> { recovered.requireNew(intent.operationId) }
    }

    @Test fun onlyAnAcknowledgedOperationCanDropItsExactPrivateCatalogWithoutBecomingReusable() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        val live = journal.start(intent)
        assertFalse(journal.reclaimAcknowledgedCatalog(intent.operationId))
        live.recordCompletion()
        assertFalse(journal.reclaimAcknowledgedCatalog(intent.operationId))
        journal.acknowledge(intent)
        val spend = File(root, "${"c".repeat(64)}.spent").apply { writeText("retained spend evidence") }
        val retained = listOf("export.intent", "export.complete", "export.ack", spend.name).associateWith { File(root, it).readBytes() }
        val unrelated = File(root, "reserved-evidence").apply { writeText("preserve") }
        assertTrue(journal.reclaimAcknowledgedCatalog(intent.operationId))
        assertFalse(File(root, "catalog.sqlite").exists())
        assertFalse(File(root, "export.catalog.owner").exists())
        assertEquals("preserve", unrelated.readText())
        for ((name, bytes) in retained) assertContentEquals(bytes, File(root, name).readBytes())
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
        assertTrue(journal.reclaimAcknowledgedCatalog(intent.operationId))
        assertFailsWith<IOException> { journal.start(intent) }
    }

    @Test fun aCatalogWhoseBytesChangedIsNotOwnedForReclamationEvenAfterAcknowledgment() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val candidate = File(root, "catalog.sqlite")
        val replacement = ByteArray(512) { 99 }
        candidate.writeBytes(replacement)
        assertFailsWith<IOException> { journal.reclaimAcknowledgedCatalog(intent.operationId) }
        assertContentEquals(replacement, candidate.readBytes())
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
    }

    @Test fun byteIdenticalReplacementCannotBorrowTheOriginalCatalogsCleanupAuthority() {
        val (root, intent) = staged()
        val catalog = root.resolve("catalog.sqlite").toPath()
        val original = root.resolve("displaced-catalog").toPath()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        Files.move(catalog, original)
        Files.copy(original, catalog)
        assertFalse(Files.isSameFile(catalog, original))
        assertFailsWith<IOException> { LocalLibraryFolderExportJournal(root, DirectorySync { true }).reclaimAcknowledgedCatalog(intent.operationId) }
        assertContentEquals(Files.readAllBytes(original), Files.readAllBytes(catalog))
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
    }

    @Test fun unexpectedJournalEvidenceBlocksReclamationWithoutDeletingEitherFile() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val artifact = root.resolve(".pristinepage-unresolved.part").apply { writeText("unresolved") }
        assertFailsWith<IOException> { journal.reclaimAcknowledgedCatalog(intent.operationId) }
        assertEquals("unresolved", artifact.readText())
        assertTrue(root.resolve("catalog.sqlite").isFile)
    }

    @Test fun anInterruptedUnlinkOrLegacyReceiptWithOnlyOneCatalogNameIsNotCleanupAuthority() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        val original = root.resolve("catalog.sqlite")
        val bytes = original.readBytes()
        Files.delete(root.resolve("export.catalog.owner").toPath())
        assertFailsWith<IOException> { LocalLibraryFolderExportJournal(root, DirectorySync { true }).reclaimAcknowledgedCatalog(intent.operationId) }
        assertContentEquals(bytes, original.readBytes())
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { journal.start(intent) }
    }

    @Test fun lossOfThePostReclamationBarrierKeepsTheSpentOperationAndCanReconcile() {
        val (root, intent) = staged()
        var permitSync = true
        val candidate = File(root, "catalog.sqlite")
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { permitSync || candidate.exists() })
        journal.start(intent).recordCompletion()
        journal.acknowledge(intent)
        permitSync = false
        assertFailsWith<IOException> { journal.reclaimAcknowledgedCatalog(intent.operationId) }
        assertFalse(candidate.exists())
        assertFailsWith<IOException> { journal.reopen(intent.operationId) }
        permitSync = true
        assertTrue(journal.reclaimAcknowledgedCatalog(intent.operationId))
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { journal.start(intent) }
    }

    @Test fun lostDeliveryCanReopenAndAcknowledgeTheSamePrivateReceiptWithoutAnotherWriteIntent() {
        val (root, intent) = staged()
        val readback = { LocalLibraryFolderExportJournal(root, DirectorySync { true }) }
        assertNull(readback().reopen(intent.operationId))
        val writer = readback().start(intent)
        assertEquals(Phase.INTENT_ONLY, readback().reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { readback().acknowledge(intent) }
        assertFailsWith<IOException> { readback().start(intent) }

        writer.recordCompletion()
        assertEquals(Phase.COMPLETED, readback().reopen(intent.operationId)?.phase)
        assertFailsWith<IOException> { writer.recordCompletion() }
        val complete = File(root, "export.complete").readBytes()
        assertFailsWith<IOException> { readback().acknowledge(intent.copy(issuedAt = intent.issuedAt.copy(number = 2))) }
        assertFalse(File(root, "export.ack").exists())
        readback().acknowledge(intent)
        readback().acknowledge(intent)
        assertEquals(Phase.ACKNOWLEDGED, readback().reopen(intent.operationId)?.phase)
        assertContentEquals(complete, File(root, "export.complete").readBytes())
        assertFailsWith<IOException> { readback().start(intent) }
    }

    @Test fun failedDirectoryAcknowledgmentRequiresPositiveSyncBeforeAnObservedReceiptCanBeReported() {
        val (root, intent) = staged()
        var permitSync = true
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync {
            permitSync || !File(root, "export.complete").isFile
        })
        val writer = journal.start(intent)
        permitSync = false
        assertFailsWith<IOException> { writer.recordCompletion() }
        val observed = File(root, "export.complete").readBytes()
        assertFailsWith<IOException> { journal.reopen(intent.operationId) }
        assertFailsWith<IOException> { writer.recordCompletion() }
        assertContentEquals(observed, File(root, "export.complete").readBytes())
        permitSync = true
        assertEquals(Phase.COMPLETED, journal.reopen(intent.operationId)?.phase)
    }

    @Test fun cancellationWhileForcingAnAcknowledgmentStageDoesNotHideTheCompletedBackup() {
        val (root, intent) = staged()
        LocalLibraryFolderExportJournal(root, DirectorySync { true }).start(intent).recordCompletion()
        val job = Job()
        var publishing = false
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync {
            if (root.resolve("export.ack").isFile) publishing = true
            true
        }) {
            if (publishing || root.list().orEmpty().any { it.endsWith(".part") }) job.cancel()
            job.ensureActive()
        }

        assertFailsWith<CancellationException> { journal.acknowledge(intent) }
        val reopened = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        assertEquals(Phase.ACKNOWLEDGED, reopened.reopen(intent.operationId)?.phase)
        assertContentEquals(intent.completion(), root.resolve("export.complete").readBytes())
    }

    @Test fun corruptOrOutOfOrderReceiptNeverLooksLikeAnUnspentOperation() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        File(root, "export.ack").writeBytes(intent.acknowledgment())
        assertFailsWith<IOException> { journal.reopen(intent.operationId) }
        assertFailsWith<IOException> { journal.start(intent) }
        assertFalse(File(root, "export.intent").exists())

        val (different, stable) = staged()
        val next = LocalLibraryFolderExportJournal(different, DirectorySync { true })
        next.start(stable)
        File(different, "export.complete").writeBytes(stable.completion().copyOf(12))
        assertFailsWith<IOException> { next.reopen(stable.operationId) }
        assertFailsWith<IOException> { next.acknowledge(stable) }
        assertFalse(File(different, "export.ack").exists())
    }

    @Test fun aWrongClosedCatalogDoesNotSpendAPrivateIntent() {
        val (root, intent) = staged()
        val candidate = File(root, "catalog.sqlite")
        candidate.writeBytes(ByteArray(512) { 81 })
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        assertFailsWith<IOException> { journal.start(intent) }
        assertFalse(File(root, "export.intent").exists())
        assertContentEquals(ByteArray(512) { 81 }, candidate.readBytes())
    }

    @Test fun leftoverPrivatePublicationEvidencePreventsStartingTheSameOperationAgain() {
        val (root, intent) = staged()
        val scratch = File(root, ".pristinepage-interrupted.part")
        scratch.writeBytes(byteArrayOf(28, 9))
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        assertFailsWith<IOException> { journal.reopen(intent.operationId) }
        assertFailsWith<IOException> { journal.start(intent) }
        assertFalse(File(root, "export.intent").exists())
        assertContentEquals(byteArrayOf(28, 9), scratch.readBytes())
    }

    @Test fun readbackMustRefuseACatalogChangedDuringItsPrepublicationBarrier() {
        val (root, intent) = staged()
        val candidate = File(root, "catalog.sqlite")
        val altered = ByteArray(512) { 16 }
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync {
            candidate.writeBytes(altered)
            true
        })
        assertFailsWith<IOException> { journal.start(intent) }
        assertFalse(File(root, "export.intent").exists())
        assertContentEquals(altered, candidate.readBytes())
    }

    @Test fun anUnlinkedTerminalStageIsNotAnOrdinaryCompletedReceipt() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        val writer = journal.start(intent)
        val stage = File(root, ".pristinepage-interrupted.part")
        stage.writeBytes(intent.completion())
        assertFailsWith<IOException> { journal.reopen(intent.operationId) }
        assertFailsWith<IOException> { writer.recordCompletion() }
        assertFalse(File(root, "export.complete").exists())
        assertContentEquals(intent.completion(), stage.readBytes())
    }

    @Test fun anExactFinalRecordAndItsOwnSurvivingHardLinkCanBeReconciledWithoutRewritingEither() {
        val (root, intent) = staged()
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync { true })
        journal.start(intent).recordCompletion()
        val stage = root.resolve(".pristinepage-interrupted.part").toPath()
        val complete = root.resolve("export.complete").toPath()
        Files.createLink(stage, complete)
        journal.acknowledge(intent)
        assertEquals(Phase.ACKNOWLEDGED, journal.reopen(intent.operationId)?.phase)
        assertEquals(true, Files.isSameFile(stage, complete))
        assertContentEquals(intent.completion(), Files.readAllBytes(complete))
    }

    @Test fun mutationDuringTheIntentWriterBarrierStillRefusesBeforeExternalWorkCanStart() {
        val (root, intent) = staged()
        val candidate = File(root, "catalog.sqlite")
        val changed = ByteArray(512) { 7 }
        var privateBarriers = 0
        val journal = LocalLibraryFolderExportJournal(root, DirectorySync {
            // This is after the early catalog check and while the closed journal stage is being linked/forced.
            if (root.list().orEmpty().any { name -> name.endsWith(".part") }) {
                privateBarriers++
                candidate.writeBytes(changed)
            }
            true
        })
        assertFailsWith<IOException> { journal.start(intent) }
        assertEquals(1, privateBarriers)
        assertContentEquals(changed, candidate.readBytes())
    }

    private fun staged(issuedNumber: Long = 1): Pair<File, LibraryFolderExportRecords.Intent> {
        val id = "10000000-0000-4000-8000-000000000001"
        val root = temporary.newFolder().resolve("library-out-$id").canonicalFile.also { check(it.mkdir()) }
        val catalog = ByteArray(512) { 73 }
        File(root, "catalog.sqlite").writeBytes(catalog)
        val digest = MessageDigest.getInstance("SHA-256").digest(catalog).joinToString("") { "%02x".format(it) }
        val generation = LibraryGeneration(
            "10000000-0000-4000-8000-000000000003", "10000000-0000-4000-8000-000000000004", null, 8, ObjectId(digest, 512),
        )
        return root to LibraryFolderExportRecords.Intent(
            id, LibraryActivation("10000000-0000-4000-8000-000000000002", issuedNumber),
            LibraryFolderGrantRecord(id, "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FB", 3),
            1, 42, generation,
        )
    }
}
