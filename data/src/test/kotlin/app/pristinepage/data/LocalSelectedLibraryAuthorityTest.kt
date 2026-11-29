package app.pristinepage.data

import app.pristinepage.data.files.DirectorySync
import app.pristinepage.data.library.LocalLibrarySettingsBootstrap
import app.pristinepage.data.library.ActiveLibraryFence.Identity
import app.pristinepage.data.library.ActiveLibraryFence.Location
import app.pristinepage.data.library.ActiveLibraryFence.Selection
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderExportRecords
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalSelectedLibraryAuthority
import app.pristinepage.data.library.LocalLibraryBackupOwners
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class LocalSelectedLibraryAuthorityTest {
    @get:Rule val roots = TemporaryFolder.builder().assureDeletion().build()
    private val sync = DirectorySync { true }
    private val initial = Selection(Location.Default, Identity("130a8d5d-c9c8-4b02-b6ea-3ea03139983d", 1))
    private val generation = LibraryGeneration(
        "1c45277c-3f1d-42a2-9ad2-c3996a22ba7a", "25c49d9b-02d8-418f-b982-154980d89cfb", null, 8, ObjectId("a".repeat(64), 512),
    )
    private val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FScans"
    private val grant = LibraryFolderGrantRecord("34adcfe8-fc9e-46d0-bc74-da5355276c24", uri, 1)
    private val successor = generation.copy(
        id = "e6cbf4e1-0560-4e04-82eb-1d77fd44d961", predecessorId = generation.id, catalog = ObjectId("c".repeat(64), 621),
    )

    @Test fun selectedBackupHistorySurvivesReturnToDefaultOnlyWithItsExactRetainedIssuer() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val issuing = select(writer, writable = false)
        val intent = selectedBackupIntent(issuing)
        assertEquals(true, writer.admitsSelectedBackupIssuer(issuing, intent))
        val returned = writer.returnToDefault(issuing.selection) {}
        val cold = LocalSelectedLibraryAuthority(root, sync)
        assertEquals(true, cold.admitsSelectedBackupIssuer(returned, intent))
        assertEquals(false, cold.admitsSelectedBackupIssuer(returned, intent.copy(selectedSource = null)))
        Files.delete(root.resolve("default-origin").toPath())
        val active = LibraryActivation(initial.identity.libraryId, 3L)
        val owners = LocalLibraryBackupOwners(cold, active)
        assertEquals(true, owners.admits(intent))
        assertEquals(true, owners.admits(intent.copy(issuedAt = active, selectedSource = null)))
        assertFailsWith<IOException> { owners.admits(intent.copy(issuedAt = active.copy(number = 1), selectedSource = null)) }
        val ancestor = root.resolve("folder-verifications/${grant.grantId}-${generation.id}")
        ancestor.writeBytes(generation.copy(catalog = ObjectId("f".repeat(64), 512)).encode())
        assertEquals(false, cold.admitsSelectedBackupIssuer(returned, intent))
        Files.delete(ancestor.toPath())
        assertEquals(false, cold.admitsSelectedBackupIssuer(returned, intent))
        assertEquals(returned, cold.read())
    }

    @Test fun selectedBackupHistoryRefusesFutureOrConflictingCurrentIssuers() {
        val authority = LocalSelectedLibraryAuthority(roots.newFolder().canonicalFile, sync)
        val issuing = select(authority, writable = true)
        val intent = selectedBackupIntent(issuing)
        val current = authority.advanceVerifiedFolderGeneration(issuing, successor) {}
        assertEquals(true, authority.admitsSelectedBackupIssuer(current, intent))
        val selectedOwners = LocalLibraryBackupOwners(authority, intent.issuedAt.copy(number = 3))
        assertFailsWith<IOException> { selectedOwners.admits(intent.copy(selectedSource = null)) }
        assertEquals(false, authority.admitsSelectedBackupIssuer(current,
            intent.copy(issuedAt = intent.issuedAt.copy(number = 3))))
        assertEquals(false, authority.admitsSelectedBackupIssuer(current,
            intent.copy(issuedAt = intent.issuedAt.copy(number = 4))))
        assertEquals(false, authority.admitsSelectedBackupIssuer(current,
            intent.copy(issuedAt = intent.issuedAt.copy(libraryId = initial.identity.libraryId))))
        assertFailsWith<IOException> { authority.admitsSelectedBackupIssuer(issuing, intent) }
    }

    private fun selectedBackupIntent(issuing: LocalSelectedLibraryAuthority.Selected.Folder): LibraryFolderExportRecords.Intent {
        val operation = "ad3053d6-69d5-4c0b-a2a3-bda3fa8627bc"
        val location = assertIs<Location.Folder>(issuing.selection.location)
        val backup = generation.copy(libraryId = "06d863dc-1b1d-463d-8254-8180acd41213", id = "414eda87-741d-4992-90e2-555ac7bdcb9f")
        return LibraryFolderExportRecords.Intent(operation,
            LibraryActivation(issuing.selection.identity.libraryId, issuing.selection.identity.activation),
            LibraryFolderGrantRecord(operation, "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FBackup", 3),
            24L, 128L, backup, LibraryFolderExportRecords.SelectedSource(
                issuing.grant.grantId, generation.id, checkNotNull(location.verificationSha256), "a".repeat(64),
            ),
        )
    }

    @Test fun sameFolderAdvanceReopensAtOneNewActivationAndRetainsThePriorVerification() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val selected = select(writer, writable = true)
        val selectedPath = root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}")
        val next = writer.advanceVerifiedFolderGeneration(selected, successor) {}
        val reopened = assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(next, reopened)
        assertEquals(selected.grant, reopened.grant)
        assertEquals(Identity(generation.libraryId, 3), reopened.selection.identity)
        assertEquals(successor, reopened.expectedGeneration)
        assertEquals(generation.encode().toList(), selectedPath.readBytes().toList())
        assertFailsWith<IOException> { writer.advanceVerifiedFolderGeneration(selected, successor) { error("Stale binding used") } }
        assertEquals(reopened, writer.read())
    }

    @Test fun reconstructsAnIssuingBindingOnlyFromTheCurrentChildAndRetainedSameGrantProof() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val issuing = select(writer, writable = true)
        val adopted = writer.advanceVerifiedFolderGeneration(issuing, successor) {}
        val cold = LocalSelectedLibraryAuthority(root, sync)
        assertEquals(issuing, cold.readVerifiedRecipePredecessor(adopted))
        assertEquals(issuing, cold.readArchivedRecipePredecessor(2, grant.grantId, generation))
        assertEquals(null, cold.readArchivedRecipePredecessor(2, grant.grantId, generation.copy(catalog = ObjectId("9".repeat(64), 512))))
        val predecessor = root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}")
        java.nio.file.Files.delete(predecessor.toPath())
        assertEquals(null, cold.readVerifiedRecipePredecessor(adopted))
        assertEquals(null, cold.readArchivedRecipePredecessor(2, grant.grantId, generation))
        assertEquals(adopted, cold.read())
        writer.returnToDefault(adopted.selection) {}
        assertFailsWith<IOException> { cold.readVerifiedRecipePredecessor(adopted) }
    }

    @Test fun sameFolderAdvanceRefusesReadOnlyBindingsAndUnrelatedGenerationsBeforeStaging() {
        val readOnly = LocalSelectedLibraryAuthority(roots.newFolder().canonicalFile, sync)
        val readSelection = select(readOnly, writable = false)
        assertFailsWith<IOException> { readOnly.advanceVerifiedFolderGeneration(readSelection, successor) { error("Read-only binding used") } }
        assertEquals(readSelection, readOnly.read())

        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val selected = select(writer, writable = true)
        val folder = root.resolve("folder-verifications")
        val oldNames = folder.list()!!.toSet()
        for (wrong in listOf(generation, successor.copy(libraryId = initial.identity.libraryId),
            successor.copy(predecessorId = null), successor.copy(catalogSchema = 7))) {
            assertFailsWith<IOException> { writer.advanceVerifiedFolderGeneration(selected, wrong) { error("Invalid generation used") } }
        }
        assertEquals(selected, writer.read())
        assertEquals(oldNames, folder.list()!!.toSet())
    }

    @Test fun sameFolderAdvanceRefusesAuthorityLossAtThePointerAndDoesNotTreatAnUncertainMoveAsRefusal() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val selected = select(writer, writable = true)
        val newVerification = root.resolve("folder-verifications").resolve("${grant.grantId}-${successor.id}")
        assertFailsWith<IOException> {
            writer.advanceVerifiedFolderGeneration(selected, successor) {
                if (newVerification.exists()) throw IOException("Provider authority ended")
            }
        }
        assertEquals(selected, writer.read())
        val pointer = root.resolve("active-library")
        val predecessor = pointer.readBytes().toList()
        val failAck = LocalSelectedLibraryAuthority(root, DirectorySync { pointer.readBytes().toList() == predecessor })
        assertFailsWith<IOException> { failAck.advanceVerifiedFolderGeneration(selected, successor) {} }
        val reconciled = assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(writer.read())
        assertEquals(successor, reconciled.expectedGeneration)
        assertFailsWith<IOException> { writer.advanceVerifiedFolderGeneration(selected, successor) { error("Acknowledgment retried a write") } }
        assertEquals(reconciled, writer.read())
    }

    @Test fun authorityLostDuringTheFinalPrivateReadCannotPublishThePointer() {
        val root = roots.newFolder().canonicalFile
        val good = LocalSelectedLibraryAuthority(root, sync)
        val selected = select(good, writable = true)
        var allowed = true
        val writer = LocalSelectedLibraryAuthority(root, DirectorySync {
            if (root.list().orEmpty().any { name -> name.startsWith(".active-library-") && name.endsWith(".pending") }) allowed = false
            true
        })
        assertFailsWith<IOException> {
            writer.advanceVerifiedFolderGeneration(selected, successor) {
                if (!allowed) throw IOException("Provider grant ended during the final private read")
            }
        }
        assertEquals(selected, good.read())
    }

    @Test fun reconnectGrantIsHandedOffOnlyAtTheActualPointerSwap() {
        val root = roots.newFolder().canonicalFile
        val stable = LocalSelectedLibraryAuthority(root, sync)
        val selected = select(stable, writable = true)
        val pointer = root.resolve("active-library")
        val original = pointer.readBytes().toList()
        val verification = root.resolve("folder-verifications").resolve("${grant.grantId}-${successor.id}")
        var handoffs = 0
        val unavailable = LocalSelectedLibraryAuthority(root, DirectorySync { !verification.exists() })
        assertFailsWith<IOException> {
            unavailable.advanceOrReadVerifiedFolderGeneration(selected, successor, beforePointerReplace = { handoffs++ }) {}
        }
        assertEquals(0, handoffs)
        assertEquals(original, pointer.readBytes().toList())

        val advanced = stable.advanceOrReadVerifiedFolderGeneration(selected, successor, beforePointerReplace = {
            assertEquals(original, pointer.readBytes().toList())
            handoffs++
        }) {}
        assertEquals(1, handoffs)
        assertEquals(advanced, stable.read())
    }

    @Test fun exactSuccessorReadbackNeverChangesAnUnadvancedPointer() {
        val writer = LocalSelectedLibraryAuthority(roots.newFolder().canonicalFile, sync)
        val selected = select(writer, writable = true)
        assertEquals(null, writer.readAdvancedFolderGeneration(selected, successor))
        assertEquals(selected, writer.read())

        val advanced = writer.advanceVerifiedFolderGeneration(selected, successor) {}
        assertEquals(advanced, writer.readAdvancedFolderGeneration(selected, successor))
        assertEquals(null, writer.readAdvancedFolderGeneration(selected, successor.copy(catalogSchema = 7)))
        assertEquals(null, writer.readAdvancedFolderGeneration(selected, successor.copy(catalog = ObjectId("d".repeat(64), 621))))
    }

    @Test fun moveCutoverUsesTheDestinationLibraryAndRetainsTheExactSourceBinding() {
        val root = roots.newFolder().canonicalFile
        val authority = LocalSelectedLibraryAuthority(root, sync)
        val source = select(authority, writable = true)
        val pointer = root.resolve("active-library")
        val before = pointer.readBytes().toList()
        val sourceMarker = root.resolve("folder-verifications/${grant.grantId}-${generation.id}")
        val destinationMarker = successor.copy(libraryId = "6c4a282e-ccab-489a-9e57-119a0608b416")
        val destinationGrant = LibraryFolderGrantRecord("114a07aa-0a31-410c-b5b1-b031859a779e", uri.replace("Scans", "Archive"), 3)
        assertFailsWith<IOException> {
            authority.switchVerifiedFolder(source, destinationGrant, destinationMarker, ::moveNode, beforePointerReplace = {
                error("The unverified destination must not reach pointer replacement")
            }) {
                if (root.list().orEmpty().any { it.startsWith(".active-library-") && it.endsWith(".pending") }) {
                    throw IOException("The destination changed during pointer staging")
                }
            }
        }
        assertEquals(before, pointer.readBytes().toList())
        var replacements = 0
        val moved = authority.switchVerifiedFolder(source, destinationGrant, destinationMarker, ::moveNode, beforePointerReplace = {
            assertEquals(before, pointer.readBytes().toList())
            assertEquals(source, authority.read())
            replacements++
        }) {}
        val reopened = LocalSelectedLibraryAuthority(root, sync)
        assertEquals(moved, reopened.read())
        assertEquals(Identity(destinationMarker.libraryId, 3), moved.selection.identity)
        assertEquals(destinationMarker, moved.expectedGeneration)
        assertEquals(destinationGrant, moved.grant)
        assertEquals(source, reopened.readArchivedRecipePredecessor(2, grant.grantId, generation))
        assertEquals(generation.encode().toList(), sourceMarker.readBytes().toList())
        assertFailsWith<IOException> {
            reopened.switchVerifiedFolder(source, destinationGrant, destinationMarker, ::moveNode) { error("A stale Move entered verification") }
        }
        assertEquals(1, replacements)
        assertEquals(moved, reopened.read())
        assertEquals(initial.identity.copy(activation = 4), reopened.returnToDefault(moved.selection) {}.selection.identity)
    }

    @Test fun crossFolderCutoverReconcilesOnlyTheExactDurablePointerAfterLostAcknowledgment() {
        val root = roots.newFolder().canonicalFile
        val stable = LocalSelectedLibraryAuthority(root, sync)
        val source = select(stable, writable = true)
        val pointer = root.resolve("active-library")
        val before = pointer.readBytes().toList()
        val destinationGrant = LibraryFolderGrantRecord("114a07aa-0a31-410c-b5b1-b031859a779e", uri.replace("Scans", "Archive"), 3)
        var lost = false
        var replacements = 0
        val flaky = LocalSelectedLibraryAuthority(root, DirectorySync {
            if (pointer.readBytes().toList() != before && !lost) { lost = true; false } else true
        })
        assertFailsWith<IOException> { stable.switchVerifiedFolder(source, source.grant, successor, ::moveNode) { error("Same grant accepted") } }
        assertFailsWith<IOException> {
            stable.switchVerifiedFolder(source, destinationGrant.copy(exactUri = uri), successor, ::moveNode) { error("Same tree accepted") }
        }
        val moved = flaky.switchVerifiedFolder(source, destinationGrant, successor, ::moveNode, beforePointerReplace = { replacements++ }) {
            check(!lost) { "A lost acknowledgment cannot trigger another provider check or pointer write" }
        }
        assertEquals(true, lost)
        assertEquals(1, replacements)
        assertEquals(destinationGrant, moved.grant)
        assertEquals(moved, stable.read())
        assertEquals(source, stable.readArchivedRecipePredecessor(2, grant.grantId, generation))
    }

    @Test fun repeatedDefiniteMoveRefusalsDoNotSpendSharedPointerStageSlots() {
        val root = roots.newFolder().canonicalFile
        val authority = LocalSelectedLibraryAuthority(root, sync)
        val source = select(authority, writable = true)
        val destinationGrant = LibraryFolderGrantRecord("114a07aa-0a31-410c-b5b1-b031859a779e", uri.replace("Scans", "Archive"), 3)
        var lateRefusals = 0
        repeat(5) {
            assertFailsWith<IOException> {
                authority.switchVerifiedFolder(source, destinationGrant, successor, ::moveNode) {
                    if (movePointerStages(root).isNotEmpty()) {
                        lateRefusals++
                        throw IOException("Synthetic late grant refusal before pointer replacement")
                    }
                }
            }
            assertEquals(source, authority.read())
        }
        assertEquals(5, lateRefusals)
        assertEquals(emptyList(), movePointerStages(root))
        assertEquals(initial.identity.copy(activation = 3), authority.returnToDefault(source.selection) {}.selection.identity)
    }

    @Test fun aReboundMovePointerStageIsNotDeletedOrPublished() {
        val root = roots.newFolder().canonicalFile
        val authority = LocalSelectedLibraryAuthority(root, sync)
        val source = select(authority, writable = true)
        val destinationGrant = LibraryFolderGrantRecord("114a07aa-0a31-410c-b5b1-b031859a779e", uri.replace("Scans", "Archive"), 3)
        val retained = root.resolve("fixture-owned-original")
        assertFailsWith<IOException> {
            authority.switchVerifiedFolder(source, destinationGrant, successor, ::moveNode) {
                movePointerStages(root).singleOrNull()?.let { staged ->
                    Files.move(staged.toPath(), retained.toPath())
                    Files.copy(retained.toPath(), staged.toPath())
                    Files.getFileAttributeView(staged.toPath(), BasicFileAttributeView::class.java)
                        .setTimes(null, null, FileTime.fromMillis(946_684_800_000))
                }
            }
        }
        assertEquals(source, authority.read())
        assertEquals(retained.readBytes().toList(), movePointerStages(root).single().readBytes().toList())
    }

    private fun movePointerStages(root: java.io.File) =
        root.listFiles().orEmpty().filter { it.name.startsWith(".active-library-") && it.name.endsWith(".pending") }

    // On Windows JVMs without fileKey(), the substitution fixture assigns a distinct creation time.
    private fun moveNode(path: Path): Any =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).let { it.fileKey() ?: it.creationTime() }

    @Test fun aDeliberateReturnToDefaultReadsOnlyTheOriginalPrivateLibraryIdentity() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        val folder = select(writer, writable = true)
        val switched = writer.returnToDefault(folder.selection) {}
        assertEquals(Selection(Location.Default, initial.identity.copy(activation = 3)), switched.selection)
        assertEquals(switched, LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(LibraryActivation(initial.identity.libraryId, 1), writer.verifiedDefaultOrigin(switched))
        assertFailsWith<IOException> { writer.returnToDefault(folder.selection) { error("Stale switch offered another mutation") } }
        val next = folder.selection.copy(identity = folder.selection.identity.copy(activation = 4))
        writer.chooseFolder(switched.selection, next, folder.grant, folder.expectedGeneration)
        val reread = assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(writer.read())
        assertFailsWith<IOException> { writer.verifiedDefaultOrigin(switched) }
        assertEquals(initial.identity.copy(activation = 5), writer.returnToDefault(reread.selection) {}.selection.identity)
    }

    @Test fun retiredDefaultRefusesReturnWhileLeavingTheSelectedLibraryUsable() {
        val files = roots.newFolder().canonicalFile
        val settings = files.resolve("library-settings").apply { check(mkdir()) }
        val folder = select(LocalSelectedLibraryAuthority(settings, sync), writable = true)
        val pointer = settings.resolve("active-library")
        val before = pointer.readBytes().toList()
        check(files.resolve("library-default-retirement-v1").mkdir())
        val startup = LocalLibrarySettingsBootstrap(files, sync)
        val writer = startup.open()
        assertEquals(folder, writer.read())
        assertEquals(null, startup.observeExistingDefault())
        assertFailsWith<IOException> { writer.returnToDefault(folder.selection) {} }
        assertEquals(folder, startup.open().read())
        assertEquals(before, pointer.readBytes().toList())
    }

    @Test fun returnedDefaultHistoryNeedsItsOriginalIdentityWithoutForcingThePointer() {
        val files = roots.newFolder().canonicalFile
        val settings = files.resolve("library-settings").apply { check(mkdir()) }
        val writer = LocalSelectedLibraryAuthority(settings, sync)
        val folder = select(writer, writable = true)
        val returned = writer.returnToDefault(folder.selection) {}
        val observer = LocalLibrarySettingsBootstrap(files, DirectorySync { error("History may not force private directories") })
        assertEquals(initial.identity, observer.observeDefaultOrigin(returned.selection.identity))
        val pointer = settings.resolve("active-library").readBytes().toList()
        val origin = settings.resolve("default-origin")
        assertEquals(true, origin.delete()) // This directory belongs only to this test.
        assertFailsWith<IOException> { observer.observeDefaultOrigin(returned.selection.identity) }
        assertEquals(pointer, settings.resolve("active-library").readBytes().toList())
        assertEquals(false, origin.exists())
    }

    @Test fun aLostPointerAcknowledgmentReadsBackTheExactSuccessorWithoutReenteringPublication() {
        val root = roots.newFolder().canonicalFile
        val pointer = root.resolve("active-library")
        val stable = LocalSelectedLibraryAuthority(root, sync)
        val before = select(stable, writable = true)
        val original = pointer.readBytes().toList()
        var lost = false
        var writerChecks = 0
        val flaky = LocalSelectedLibraryAuthority(root, DirectorySync {
            if (!lost && pointer.readBytes().toList() != original) { lost = true; false } else true
        })
        val advanced = flaky.advanceOrReadVerifiedFolderGeneration(before, successor) {
            check(!lost) { "Cannot repeat live writer activity after the uncertain replacement" }
            writerChecks++
        }
        assertEquals(true, lost)
        assertEquals(2, writerChecks)
        assertEquals(successor, advanced.expectedGeneration)
        assertEquals(advanced, stable.read())
    }

    private fun select(writer: LocalSelectedLibraryAuthority, writable: Boolean): LocalSelectedLibraryAuthority.Selected.Folder {
        writer.initializeDefault(initial)
        val exact = grant.copy(returnedModes = if (writable) 3 else 1)
        val next = Selection(Location.Folder(exact.grantId, generation.id), Identity(generation.libraryId, 2))
        writer.chooseFolder(initial, next, exact, generation)
        return assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(writer.read())
    }

    @Test fun durableSelectionReopensWithTheSameTreeAndExactFullGeneration() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        writer.initializeDefault(initial)
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        val published = writer.chooseFolder(initial, next, grant, generation)
        val reopened = assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(published, reopened.selection)
        assertEquals(uri, reopened.grant.exactUri)
        assertEquals(generation, reopened.expectedGeneration)
        assertFailsWith<IOException> { reopened.requireExact(uri, generation.copy(catalog = ObjectId("b".repeat(64), 512))) }
        assertFailsWith<IOException> { reopened.requireExact(uri.replace("Scans", "Other"), generation) }
        reopened.requireExact(uri, generation)
    }

    @Test fun aFinalDestinationRefusalDoesNotRetainTheProvisionalFolderGrant() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        assertEquals(true, writer.initializeDefault(initial))
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        var retained = false
        assertFailsWith<IOException> {
            writer.chooseFolder(initial, next, grant, generation, beforePointerReplace = { retained = true }) {
                if (root.list().orEmpty().any { it.startsWith(".active-library-") && it.endsWith(".pending") }) {
                    throw IOException("The destination changed during pointer staging")
                }
            }
        }
        assertEquals(false, retained)
        assertEquals(initial, writer.read()?.selection)
    }

    @Test fun grantRetentionPrecedesTheSinglePointerReplacementEvenIfTheResultCannotBeAcknowledged() {
        val root = roots.newFolder().canonicalFile
        val stable = LocalSelectedLibraryAuthority(root, sync)
        assertEquals(true, stable.initializeDefault(initial))
        var retained = 0
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        val writer = LocalSelectedLibraryAuthority(root, DirectorySync {
            // The first post-replacement barrier fails, leaving the exact selected pointer visible but unacknowledged.
            !root.resolve("active-library").readBytes().toString(Charsets.US_ASCII).contains("\n2\n")
        })
        assertFailsWith<IOException> {
            writer.chooseFolder(initial, next, grant, generation, beforePointerReplace = {
                assertEquals(initial, stable.read()?.selection)
                retained++
            })
        }
        assertEquals(1, retained)
        assertEquals(next.identity, stable.read()?.selection?.identity)
    }

    @Test fun refusingANewerFolderBindingCannotReplaceTheAuthoritativeDefault() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        writer.initializeDefault(initial)
        val wrongRoot = Selection(Location.Folder(grant.grantId, generation.id), initial.identity.copy(activation = 2))
        assertFailsWith<IOException> { writer.chooseFolder(initial, wrongRoot, grant, generation) }
        assertEquals(LocalSelectedLibraryAuthority.Selected.Default(initial), writer.read())
    }

    @Test fun missingGrantDoesNotFallBackToDefaultAfterReopen() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        writer.initializeDefault(initial)
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        val published = writer.chooseFolder(initial, next, grant, generation)
        check(root.resolve("folder-grants").resolve(grant.grantId).delete())
        val refused = assertIs<LocalSelectedLibraryAuthority.Selected.Reconnect>(LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(published, refused.selection)
    }

    @Test fun missingGenerationDoesNotFallBackToDefaultAfterReopen() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        writer.initializeDefault(initial)
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        val published = writer.chooseFolder(initial, next, grant, generation)
        check(root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}").delete())
        val refused = assertIs<LocalSelectedLibraryAuthority.Selected.Reconnect>(LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(published, refused.selection)
    }

    @Test fun aCanonicalButChangedPrivateGenerationRecordCannotSupplyANewExpectedDigest() {
        val root = roots.newFolder().canonicalFile
        val writer = LocalSelectedLibraryAuthority(root, sync)
        writer.initializeDefault(initial)
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        writer.chooseFolder(initial, next, grant, generation)
        val marker = root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}")
        marker.writeBytes(generation.copy(catalog = ObjectId("b" + "a".repeat(63), 512)).encode())
        val refused = assertIs<LocalSelectedLibraryAuthority.Selected.Reconnect>(LocalSelectedLibraryAuthority(root, sync).read())
        assertEquals(next.identity, refused.selection.identity)
    }

    @Test fun failedGenerationDirectorySyncDoesNotPublishTheFolderPointer() {
        val root = roots.newFolder().canonicalFile
        val good = LocalSelectedLibraryAuthority(root, sync)
        good.initializeDefault(initial)
        val support = root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}")
        val failing = LocalSelectedLibraryAuthority(root, DirectorySync { !support.exists() })
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        assertFailsWith<IOException> { failing.chooseFolder(initial, next, grant, generation) }
        assertEquals(LocalSelectedLibraryAuthority.Selected.Default(initial), good.read())
    }

    @Test fun cancellationAfterSupportRecordsAreStagedDoesNotChangeThePointer() {
        val root = roots.newFolder().canonicalFile
        val good = LocalSelectedLibraryAuthority(root, sync)
        good.initializeDefault(initial)
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        val support = root.resolve("folder-verifications").resolve("${grant.grantId}-${generation.id}")
        assertFailsWith<CancellationException> {
            good.chooseFolder(initial, next, grant, generation) {
                if (support.exists()) throw CancellationException("Canceled before publication")
            }
        }
        assertEquals(LocalSelectedLibraryAuthority.Selected.Default(initial), LocalSelectedLibraryAuthority(root, sync).read())
    }

    @Test fun failedPointerAcknowledgementCanBeReconciledOnlyAsTheExactPublishedFolder() {
        val root = roots.newFolder().canonicalFile
        val good = LocalSelectedLibraryAuthority(root, sync)
        good.initializeDefault(initial)
        val pointer = root.resolve("active-library")
        val before = pointer.readBytes().toList()
        val failing = LocalSelectedLibraryAuthority(root, DirectorySync { pointer.readBytes().toList() == before })
        val next = Selection(Location.Folder(grant.grantId, generation.id), Identity(generation.libraryId, 2))
        assertFailsWith<IOException> { failing.chooseFolder(initial, next, grant, generation) }
        assertFailsWith<IOException> { failing.read() }
        val reopened = assertIs<LocalSelectedLibraryAuthority.Selected.Folder>(good.read())
        assertEquals(next.identity, reopened.selection.identity)
        assertEquals(grant, reopened.grant)
        assertEquals(generation, reopened.expectedGeneration)
        assertFailsWith<IOException> { good.chooseFolder(initial, next, grant, generation) }
        assertEquals(reopened, good.read())
    }
}
