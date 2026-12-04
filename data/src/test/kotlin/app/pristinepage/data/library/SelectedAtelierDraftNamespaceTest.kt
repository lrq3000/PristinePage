package app.pristinepage.data.library

import app.pristinepage.data.model.DocumentId
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SelectedAtelierDraftNamespaceTest {
    @Test fun sameActivationWithChangedBindingCannotOpenOrReplaceItsDraft() = inPrivateFiles { files ->
        val original = seal("original")
        val database = namespace(files).use(7, original, true, ::initialize) { it.database }!!
        assertEquals("retained", namespace(files).use(7, original, false, ::unexpectedInit) { Files.readString(it.database) })
        expectIo { namespace(files).use(7, seal("successor"), true, ::unexpectedInit) { error("Different binding opened") } }
        assertEquals("retained", Files.readString(database))
    }

    @Test fun newActivationDoesNotDiscoverAnOldDraft() = inPrivateFiles { files ->
        val original = namespace(files).use(7, seal("original"), true, ::initialize) { it.database }!!
        assertNull(namespace(files).use(8, seal("successor"), false, ::unexpectedInit) { error("No draft should open") })
        assertEquals("retained", Files.readString(original))
    }

    @Test fun interruptedInitializationIsRetainedAndNeverRetried() = inPrivateFiles { files ->
        var leftBehind: Path? = null
        expectIo {
            namespace(files).use(7, seal("original"), true, {
                initialize(it)
                leftBehind = it
                throw IOException("Injected interrupted initialization")
            }) { error("Interrupted initialization was acknowledged") }
        }
        expectIo { namespace(files).use(7, seal("original"), true, ::unexpectedInit) { error("Unsealed draft opened") } }
        assertEquals("retained", Files.readString(checkNotNull(leftBehind)))
    }

    @Test fun sealedNamespaceWithoutItsDatabaseCannotCreateAnEmptyReplacement() = inPrivateFiles { files ->
        val database = namespace(files).use(7, seal("original"), true, ::initialize) { it.database }!!
        Files.delete(database)
        expectIo { namespace(files).use(7, seal("original"), true, ::unexpectedInit) { error("Empty replacement opened") } }
        assertFalse(Files.exists(database))
    }

    @Test fun retainedSlotsStopNewOwnersButExistingOwnersStillReopen() = inPrivateFiles { files ->
        val retained = (7L..10L).map { activation ->
            namespace(files).use(activation, seal("$activation"), true, ::initialize) { it.database }!!
        }
        expectIo { namespace(files).use(11, seal("11"), true, ::unexpectedInit) { error("Unexpected new slot") } }
        assertEquals(retained[0], namespace(files).use(7, seal("7"), false, ::unexpectedInit) { it.database })
        assertTrue(retained.all(Files::isRegularFile))
    }

    @Test fun replacedDatabaseDoesNotBorrowThroughTheOriginalSeal() = inPrivateFiles { files ->
        val database = namespace(files).use(7, seal("original"), true, ::initialize) { it.database }!!
        val backup = database.resolveSibling("moved-fixture")
        Files.move(database, backup)
        Files.writeString(database, "retained")
        expectIo { namespace(files).use(7, seal("original"), true, ::unexpectedInit) { error("Replacement database opened") } }
        assertEquals("retained", Files.readString(backup))
        assertEquals("retained", Files.readString(database))
    }

    @Test fun failedDurabilityDoesNotDeliverAndExactReopenNeedsNoNewDatabase() = inPrivateFiles { files ->
        expectIo {
            SelectedAtelierDraftNamespace(files) { false }.use(7, seal("original"), true, ::initialize) {
                error("Unacknowledged slot was lent")
            }
        }
        assertEquals("retained", namespace(files).use(7, seal("original"), false, ::unexpectedInit) { Files.readString(it.database) })
    }

    @Test fun secondBorrowCannotOpenRoomWhileTheFirstHoldsItsSlot() = inPrivateFiles { files ->
        val borrowed = namespace(files).use(7, seal("original"), true, ::initialize) { slot ->
            expectIo { namespace(files).use(7, seal("original"), false, ::unexpectedInit) { error("Second slot borrow opened") } }
            slot.requireCurrent()
            Files.readString(slot.database)
        }
        assertEquals("retained", borrowed)
    }

    @Test fun eachDraftReopensWithItsExactTargetOrExplicitNewAlbumBinding() = inPrivateFiles { files ->
        namespace(files).use(7, seal("current"), true, ::initialize) { slot ->
            assertEquals(draft, slot.bindings.create(target) { draft })
            assertEquals(otherDraft, slot.bindings.create(null) { otherDraft })
        }
        val reopened = namespace(files).use(7, seal("current"), false, ::unexpectedInit) { slot ->
            slot.bindings.verifiedFor(setOf(draft, otherDraft))
        }
        assertEquals(mapOf(draft to target, otherDraft to null), reopened)
    }

    @Test fun partialTargetRecordFencesTheSlotBeforeAnyLaterRoomBorrow() = inPrivateFiles { files ->
        var database: Path? = null
        expectIo {
            namespace(files).use(7, seal("current"), true, ::initialize) { slot ->
                database = slot.database
                slot.bindings.create(target) {
                    Files.writeString(slot.database, "Room draft committed")
                    throw IOException("Interrupted after Room returned")
                }
            }
        }
        expectIo {
            namespace(files).use(7, seal("current"), false, ::unexpectedInit) { error("Partial record lent a slot") }
        }
        assertEquals("Room draft committed", Files.readString(checkNotNull(database)))
    }

    @Test fun noBindingForAnExistingDraftCannotBeReadAsNewAlbum() = inPrivateFiles { files ->
        expectIo {
            namespace(files).use(7, seal("current"), true, ::initialize) { slot ->
                slot.bindings.verifiedFor(setOf(draft))
            }
        }
    }

    @Test fun appendIntentMustBeDurableBeforeTheRoomDraftCanBeCreated() = inPrivateFiles { files ->
        var allowSync = true
        expectIo {
            SelectedAtelierDraftNamespace(files) { allowSync }.use(7, seal("current"), true, ::initialize) { slot ->
                allowSync = false
                slot.bindings.create(target) { error("Room ran before the intent was durable") }
            }
        }
    }

    @Test fun aCompleteUnacknowledgedBindingCanOnlyReopenWithItsExactTarget() = inPrivateFiles { files ->
        var allowSync = true
        expectIo {
            SelectedAtelierDraftNamespace(files) { allowSync }.use(7, seal("current"), true, ::initialize) { slot ->
                slot.bindings.create(target) { allowSync = false; draft }
                error("An unacknowledged target was delivered")
            }
        }
        val observed = namespace(files).use(7, seal("current"), false, ::unexpectedInit) { slot ->
            slot.bindings.verifiedFor(setOf(draft))
        }
        assertEquals(mapOf(draft to target), observed)
    }

    @Test fun completeRecordCannotBeBorrowedUnderAnotherGeneration() = inPrivateFiles { files ->
        val source = namespace(files).use(7, seal("one"), true, ::initialize) { slot ->
            slot.bindings.create(target) { draft }
            slot.database.parent
        }!!
        val successor = namespace(files).use(8, seal("two"), true, ::initialize) { it.database.parent }!!
        val name = "draft-binding-1.seal"
        Files.copy(source.resolve(name), successor.resolve(name))
        expectIo {
            namespace(files).use(8, seal("two"), false, ::unexpectedInit) { error("Foreign record opened") }
        }
        val original = namespace(files).use(7, seal("one"), false, ::unexpectedInit) { it.bindings.verifiedFor(setOf(draft)) }
        assertEquals(mapOf(draft to target), original)
    }

    @Test fun aLegacySlotCanReopenItsNewAlbumButCannotMintAnAppendBinding() = inPrivateFiles { files ->
        namespace(files).use(7, seal("legacy"), true, ::initialize) {}
        val reopened = namespace(files).use(7, seal("current"), false, ::unexpectedInit, legacySeal = seal("legacy")) { slot ->
            expectIo { slot.bindings.create(target) { error("Legacy slot started an append") } }
            slot.bindings.verifiedFor(setOf(draft))
        }
        assertEquals(mapOf(draft to null), reopened)
    }

    @Test fun aLegacyOwnerWithAPerDraftBindingIsRefusedBeforeTheDatabaseIsLent() = inPrivateFiles { files ->
        val legacy = seal("legacy")
        val database = checkNotNull(namespace(files).use(7, legacy, true, ::initialize) { slot ->
            slot.bindings.create(null) { draft }
            slot.database
        })
        val failure = runCatching {
            namespace(files).use(7, seal("current"), false, ::unexpectedInit, legacySeal = legacy) {
                error("A legacy owner with a current binding lent its database")
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("The Selected Atelier draft binding is incomplete or changed", failure?.message)
        assertEquals("retained", Files.readString(database))
    }

    @Test fun legacyArchiveMakesRoomForAFifthWithoutForgivingItsPayloadCharge() = inPrivateFiles { files ->
        val owner = SelectedAtelierDraftNamespace(files, key = { null }) { true }
        val retained = (7L..10L).map { activation ->
            owner.use(activation, seal("$activation"), true, ::initialize) { it.database }!!
        }
        val archived = settleFixture(files, 7, owner)
        assertFalse(Files.exists(retained[0]))
        assertEquals("retained", Files.readString(archived.resolve(retained[0].fileName)))
        owner.use(11, seal("11"), true, ::initialize) { slot ->
            val charges = slot.otherRetainedAttempts { catalog, archive ->
                if (catalog.parent == archived) {
                    val receipt = checkNotNull(archive) { "A legacy archive still needs terminal evidence" }
                    assertEquals(7L, receipt.activation)
                    assertFalse(receipt.hasCheckpoint)
                    assertEquals(catalog, receipt.match(seal("7"), null, "terminal\n".toByteArray())?.database)
                } else assertNull(archive)
                assertEquals("retained", Files.readString(catalog))
                1
            }
            assertEquals(4, charges)
            checkSelectedAtelierCopies(charges, 12)
            expectIo { checkSelectedAtelierCopies(charges, 13) }
        }
        assertTrue(retained.drop(1).all(Files::isRegularFile))
    }

    @Test fun theSeventeenthSaveCanArchiveWithoutDroppingEarlierReceipts() = inPrivateFiles { files ->
        val owner = recoverableNamespace(files) { true }
        val archives = (1L..17L).map { activation ->
            owner.use(activation, seal("$activation"), true, ::initialize) { }
            settleFixture(files, activation, owner, "terminal-$activation\n".toByteArray())
        }
        for (archive in archives) {
            assertEquals("retained", Files.readString(archive.resolve("atelier.sqlite")))
            assertTrue(Files.isRegularFile(archive.resolve("draft-settlement.seal")))
        }
    }

    @Test fun sixteenExactArchivesReleaseCopyCapacityButStillRequireTheirTerminalReceipt() = inPrivateFiles { files ->
        val owner = recoverableNamespace(files) { true }
        val terminal = "terminal\n".toByteArray()
        val history = (1L..16L).map { activation ->
            owner.use(activation, seal("$activation"), true, ::initialize) {}
            settleFixture(files, activation, owner, terminal)
        }
        owner.use(17, seal("17"), true, ::initialize) { slot ->
            fun charges(receipt: ByteArray) = slot.otherRetainedAttempts { catalog, archive ->
                val matched = archive?.match?.invoke(seal("${archive.activation}"), null, receipt)
                if (matched == null) 1 else {
                    assertEquals(catalog, matched.database)
                    0
                }
            }
            assertEquals(0, charges(terminal))
            checkSelectedAtelierCopies(charges(terminal), 1)
            assertEquals(16, charges("different\n".toByteArray()))
            expectIo { checkSelectedAtelierCopies(charges("different\n".toByteArray()), 1) }
            val changed = history.first().resolve("atelier.sqlite")
            Files.writeString(changed, "catalog with fewer transaction rows")
            expectIo {
                slot.otherRetainedAttempts { catalog, _ ->
                    check(catalog != changed) { "A changed checkpoint must not lend its catalog to the counter" }
                    0
                }
            }
        }
        assertEquals("catalog with fewer transaction rows", Files.readString(history.first().resolve("atelier.sqlite")))
        assertTrue(history.drop(1).all { Files.readString(it.resolve("atelier.sqlite")) == "retained" })
    }

    @Test fun byteBudgetRefusesBeforeWritingASettlementSeal() = inPrivateFiles { files ->
        val owner = SelectedAtelierDraftNamespace(files, archiveByteLimit = 1024) { true }
        val active = owner.use(7, seal("7"), true, ::initialize) { slot ->
            expectIo { slot.requireArchiveSpace() }
            slot.database
        }!!
        expectIo { settleFixture(files, 7, owner) }
        assertEquals("retained", Files.readString(active))
        assertFalse(Files.exists(active.resolveSibling("draft-settlement.seal")))
    }

    @Test fun preflightReservesRoomGrowthEvenWhenTheCurrentClosedCatalogWouldFit() = inPrivateFiles { files ->
        val owner = SelectedAtelierDraftNamespace(files, archiveByteLimit = 2048) { true }
        owner.use(7, seal("7"), true, ::initialize) { slot ->
            slot.requireArchiveSpace()
            expectIo { slot.requireArchiveSpace(maximumCatalogBytes = 2048) }
            assertEquals("retained", Files.readString(slot.database))
            assertFalse(Files.exists(slot.database.resolveSibling("draft-settlement.seal")))
        }
    }

    @Test fun refusedOrUnknownTerminalEvidenceLeavesTheActiveSlotIntact() = inPrivateFiles { files ->
        val active = namespace(files).use(7, seal("7"), true, ::initialize) { it.database }!!
        val unknown = Files.writeString(active.resolveSibling("unknown-fixture"), "keep")
        expectIo { settleFixture(files, 7) }
        assertEquals("retained", Files.readString(active))
        assertEquals("keep", Files.readString(unknown))
    }

    @Test fun aVisibleMoveWithLostAcknowledgmentOnlyReopensTheExactArchive() = inPrivateFiles { files ->
        val active = namespace(files).use(7, seal("7"), true, ::initialize) { it.database }!!
        val interrupted = SelectedAtelierDraftNamespace(files) { Files.exists(active) }
        expectIo { settleFixture(files, 7, interrupted) }
        assertFalse(Files.exists(active))
        val archived = settleFixture(files, 7)
        assertEquals("retained", Files.readString(archived.resolve(active.fileName)))
        expectIo { settleFixture(files, 7, receipt = "different\n".toByteArray()) }
    }

    @Test fun aSpentButNotMovedActiveSlotCannotBeMovedAgain() = inPrivateFiles { files ->
        val unknown = SelectedAtelierDraftNamespace(files, key = { null }) { true }
        val active = unknown.use(7, seal("7"), true, ::initialize) { it.database }!!
        val failBeforeMove = SelectedAtelierDraftNamespace(files, key = { null }) { directory ->
            !Files.exists(directory.resolve("draft-settlement.seal"))
        }
        expectIo { settleFixture(files, 7, failBeforeMove) }
        assertTrue(Files.exists(active))
        expectIo { settleFixture(files, 7, unknown) }
        assertEquals("retained", Files.readString(active))
    }

    @Test fun aPositivelyUnmovedPrivateSlotCompletesWithoutCreatingAnotherSeal() = inPrivateFiles { files ->
        val interrupted = recoverableNamespace(files) { !Files.exists(it.resolve("draft-settlement.seal")) }
        val active = interrupted.use(7, seal("7"), true, ::initialize) { it.database }!!
        expectIo { settleFixture(files, 7, interrupted) }
        val record = Files.readAllBytes(active.resolveSibling("draft-settlement.seal"))
        val recovered = settleFixture(files, 7, recoverableNamespace(files) { true })
        assertFalse(Files.exists(active))
        assertTrue(Files.readAllBytes(recovered.resolve("draft-settlement.seal")).contentEquals(record))
        assertEquals("retained", Files.readString(recovered.resolve(active.fileName)))
    }

    @Test fun replacedPrivateNodesDoNotAuthorizeFinishingAnActiveArchive() = inPrivateFiles { files ->
        val interrupted = recoverableNamespace(files) { !Files.exists(it.resolve("draft-settlement.seal")) }
        val active = interrupted.use(7, seal("7"), true, ::initialize) { it.database }!!
        expectIo { settleFixture(files, 7, interrupted) }
        val substituted = SelectedAtelierDraftNamespace(files, key = { path ->
            Files.getAttribute(path, "basic:creationTime") to (path == active)
        }) { true }
        expectIo { settleFixture(files, 7, substituted) }
        assertEquals("retained", Files.readString(active))
    }

    @Test fun aLeafAddedDuringTerminalVerificationStaysInTheActiveSlot() = inPrivateFiles { files ->
        val active = namespace(files).use(7, seal("7"), true, ::initialize) { it.database }!!
        val unexplained = active.resolveSibling("unexplained")
        expectIo {
            namespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {}) { slot ->
                assertEquals("retained", Files.readString(slot.database))
                Files.writeString(unexplained, "keep")
            }
        }
        assertEquals("retained", Files.readString(active))
        assertEquals("keep", Files.readString(unexplained))
        assertFalse(Files.exists(active.resolveSibling("draft-settlement.seal")))
    }

    @Test fun unconfirmedArchiveBarrierDoesNotFreeCapacityForAnotherSlot() = inPrivateFiles { files ->
        val catalogs = (7L..10L).associateWith { activation ->
            namespace(files).use(activation, seal("$activation"), true, ::initialize) { it.database }!!
        }
        val active = catalogs.getValue(7)
        val interrupted = SelectedAtelierDraftNamespace(files) { Files.exists(active) }
        expectIo { settleFixture(files, 7, interrupted) }
        assertFalse(Files.exists(active))
        expectIo { interrupted.use(11, seal("11"), true, ::unexpectedInit) { error("Unconfirmed capacity delivered") } }
        val archived = settleFixture(files, 7)
        assertEquals("retained", Files.readString(archived.resolve(active.fileName)))
        assertEquals("retained", namespace(files).use(11, seal("11"), true, ::initialize) { Files.readString(it.database) })
    }

    @Test fun exactPrivatePayloadAndOwnershipNodesArePreservedInTheArchive() = inPrivateFiles { files ->
        val original = namespace(files).use(7, seal("7"), true, ::initialize) { slot ->
            slot.bindings.create(target) { draft }
            installArchivedPayloadFixture(slot)
        }!!
        suspend fun archive() = payloadNamespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {}) { slot ->
            assertEquals(mapOf(draft to target), slot.bindings.verifiedFor(setOf(draft)))
            requireExactSelectedAtelierSlotFiles(slot, listOf(terminalImport, secondTerminalImport)) {}
        }
        val archived = archive()
        assertFalse(Files.exists(original))
        assertEquals("original", Files.readString(archived.resolve("store/sources/$otherDraft/original.bin")))
        assertEquals("original", Files.readString(archived.resolve("store/sources/$secondBlob/original.bin")))
        assertEquals(archived, archive())
    }

    @Test fun multiChunkVerificationChecksOwnershipOnlyAtFileBoundaries() = inPrivateFiles { files ->
        namespace(files).use(7, seal("7"), true, ::initialize) { slot ->
            val original = installArchivedPayloadFixture(slot)
            val bytes = ByteArray(8 * 1024 * 1024) { 0x5a.toByte() }
            Files.write(original, bytes)
            val imports = listOf(terminalImport, secondTerminalImport.copy(length = bytes.size.toLong(), hash = backupSha256(bytes)))
            var ownershipChecks = 0
            var cancellationChecks = 0
            val checkOwner = { ownershipChecks++; Unit }
            val checkCancellation = { cancellationChecks++; Unit }
            requireExactSelectedAtelierSlotFiles(slot, imports, requireOwner = checkOwner, checkpoint = checkCancellation)
            assertEquals(8, ownershipChecks) // Two originals and two seals, each bracketed by ownership checks.
            assertTrue(cancellationChecks >= 258)

            bytes[bytes.lastIndex] = 0x5b.toByte()
            Files.write(original, bytes)
            expectIo { requireExactSelectedAtelierSlotFiles(slot, imports, requireOwner = checkOwner, checkpoint = checkCancellation) }
        }
    }

    @Test fun changedPrivatePayloadAndExpiredAdoptionRefuseTheMove() = inPrivateFiles { files ->
        val original = namespace(files).use(7, seal("7"), true, ::initialize) { installArchivedPayloadFixture(it) }!!
        Files.writeString(original, "altered!")
        expectIo {
            payloadNamespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {}) { slot ->
                requireExactSelectedAtelierSlotFiles(slot, listOf(terminalImport, secondTerminalImport)) {}
            }
        }
        assertEquals("altered!", Files.readString(original))
        Files.writeString(original, "original")
        var adoptionIsCurrent = true
        expectIo {
            payloadNamespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {
                if (!adoptionIsCurrent) throw IOException("Adoption was superseded")
            }) { slot ->
                requireExactSelectedAtelierSlotFiles(slot, listOf(terminalImport, secondTerminalImport)) {}
                adoptionIsCurrent = false
            }
        }
        assertEquals("original", Files.readString(original))
    }

    @Test fun everyRetainedImportNeedsItsOwnOwnershipMarker() = inPrivateFiles { files ->
        var root: Path? = null
        val original = namespace(files).use(7, seal("7"), true, ::initialize) { slot ->
            root = slot.originals
            installArchivedPayloadFixture(slot)
        }!!
        val store = checkNotNull(root)
        Files.delete(store.resolve("ownership/operations/$secondOperation.owner"))
        expectIo {
            payloadNamespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {}) { slot ->
                requireExactSelectedAtelierSlotFiles(slot, listOf(terminalImport, secondTerminalImport)) {}
            }
        }
        assertEquals("original", Files.readString(store.resolve("sources/$otherDraft/original.bin")))
        assertEquals("original", Files.readString(original))
    }

    @Test fun sameLengthProcessLockAliasRefusesArchiveWithoutChangingPrivateBytes() = inPrivateFiles { files ->
        val original = namespace(files).use(7, seal("7"), true, ::initialize) { installArchivedPayloadFixture(it) }!!
        val store = original.parent.parent.parent
        val active = store.parent
        val processLock = store.resolve("ownership/processes/$otherDraft.lock")
        val secondLock = store.resolve("ownership/processes/$secondProcess.lock")
        assertEquals(Files.size(secondLock), Files.size(processLock))
        Files.delete(secondLock)
        Files.createLink(secondLock, processLock)
        assertTrue(Files.isSameFile(secondLock, processLock))

        expectIo { archivePayload(files) }
        assertEquals("retained", Files.readString(active.resolve("atelier.sqlite")))
        assertEquals("original", Files.readString(original))
        assertEquals("original", Files.readString(store.resolve("sources/$otherDraft/original.bin")))
        assertEquals("seal", Files.readString(store.resolve("staging/$draft/seal.json")))
        assertEquals("seal", Files.readString(store.resolve("staging/$secondTransaction/seal.json")))
        assertTrue(Files.isSameFile(secondLock, processLock))
        assertFalse(Files.exists(active.resolve("draft-settlement.seal")))
        assertFalse(Files.exists(files.resolve("library-selected-atelier-acknowledged-v1/activation-7")))
    }

    @Test fun distinctOperationIdsCanShareOneNamedProcessLock() = inPrivateFiles { files ->
        val original = namespace(files).use(7, seal("7"), true, ::initialize) { installArchivedPayloadFixture(it, sharedProcess = true) }!!
        val archived = archivePayload(files)
        val archivedStore = archived.resolve("store")
        assertFalse(Files.exists(original))
        assertTrue(Files.isSameFile(archived.resolve("atelier.sqlite"), archived.resolve("atelier.sqlite.owner")))
        assertTrue(Files.isRegularFile(archivedStore.resolve("ownership/processes/$otherDraft.lock")))
        assertFalse(Files.exists(archivedStore.resolve("ownership/processes/$secondProcess.lock")))
        assertEquals("pristinepage-operation-owner-v1\n$firstOperation\n$otherDraft\n",
            Files.readString(archivedStore.resolve("ownership/operations/$firstOperation.owner")))
        assertEquals("pristinepage-operation-owner-v1\n$secondOperation\n$otherDraft\n",
            Files.readString(archivedStore.resolve("ownership/operations/$secondOperation.owner")))
    }

    @Test fun olderArchiveSealAliasedToItsLockBlocksAnotherSettlement() = inPrivateFiles { files ->
        namespace(files).use(7, seal("7"), true, ::initialize) { installArchivedPayloadFixture(it) }
        val archived = archivePayload(files)
        val next = payloadNamespace(files).use(8, seal("8"), true, ::initialize) { it.database }!!
        val archiveSeal = archived.resolve("draft-settlement.seal")
        val sealBytes = Files.readAllBytes(archiveSeal)
        val processLock = archived.resolve("store/ownership/processes/$otherDraft.lock")
        Files.delete(processLock)
        Files.createLink(processLock, archiveSeal)
        assertTrue(Files.isSameFile(processLock, archiveSeal))

        expectIo { settleFixture(files, 8, payloadNamespace(files)) }
        assertEquals("retained", Files.readString(next))
        assertFalse(Files.exists(next.resolveSibling("draft-settlement.seal")))
        assertTrue(Files.readAllBytes(archiveSeal).contentEquals(sealBytes))
        assertTrue(Files.isSameFile(processLock, archiveSeal))
    }

    private suspend fun archivePayload(files: Path): Path =
        payloadNamespace(files).archive(7, seal("7"), "terminal\n".toByteArray(), requireAdopted = {}) { slot ->
            requireExactSelectedAtelierSlotFiles(slot, listOf(terminalImport, secondTerminalImport)) {}
        }

    private fun payloadNamespace(files: Path) = SelectedAtelierDraftNamespace(files, key = { path ->
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        attributes.fileKey() ?: if (attributes.isDirectory) attributes.creationTime() else {
            // Some Windows JVMs omit fileKey(). Use the host's same-file oracle on this closed fixture.
            val slotRoot = files.relativize(path).let { files.resolve(it.subpath(0, 2)) }
            Files.walk(slotRoot).use { entries ->
                val firstName = entries.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }
                    .sorted().filter { Files.isSameFile(path, it) }.findFirst().orElseThrow()
                slotRoot.relativize(firstName) to attributes.creationTime()
            }
        }
    }) { true }

    private fun installArchivedPayloadFixture(slot: SelectedAtelierDraftNamespace.Slot, sharedProcess: Boolean = false): Path {
        fun write(relative: String, body: String): Path {
            val path = slot.originals.resolve(relative)
            Files.createDirectories(path.parent)
            return Files.writeString(path, body)
        }
        write("staging/$draft/seal.json", "seal")
        write("ownership/operations/$firstOperation.owner", "pristinepage-operation-owner-v1\n$firstOperation\n$otherDraft\n")
        write("ownership/processes/$otherDraft.lock", "pristinepage-process-owner-v1\n$otherDraft\n")
        write("staging/$secondTransaction/seal.json", "seal")
        val process = if (sharedProcess) otherDraft else secondProcess
        write("ownership/operations/$secondOperation.owner", "pristinepage-operation-owner-v1\n$secondOperation\n$process\n")
        if (!sharedProcess) write("ownership/processes/$secondProcess.lock", "pristinepage-process-owner-v1\n$secondProcess\n")
        write("sources/$otherDraft/original.bin", "original")
        return write("sources/$secondBlob/original.bin", "original")
    }

    private suspend fun settleFixture(
        files: Path, activation: Long, owner: SelectedAtelierDraftNamespace = namespace(files),
        receipt: ByteArray = "terminal\n".toByteArray(),
    ): Path = owner.archive(activation, seal("$activation"), receipt, requireAdopted = {}) { slot ->
        assertEquals("retained", Files.readString(slot.database))
        Files.newDirectoryStream(slot.database.parent).use { entries ->
            if (entries.any { it.fileName.toString() == "unknown-fixture" }) throw IOException("Unowned leaf")
        }
    }

    private fun namespace(files: Path) = SelectedAtelierDraftNamespace(files) { true }
    private fun recoverableNamespace(files: Path, sync: (Path) -> Boolean) =
        SelectedAtelierDraftNamespace(files, key = { Files.getAttribute(it, "basic:creationTime") to false }, syncDirectory = sync)
    private fun seal(key: String) = "seal:$key\n".toByteArray()
    private fun initialize(path: Path) { Files.writeString(path, "retained") }
    private fun unexpectedInit(path: Path): Nothing = error("Unexpected initialization of ${path.fileName}")

    private suspend fun expectIo(action: suspend () -> Unit) {
        try {
            action()
            error("Expected a private-storage refusal")
        } catch (_: IOException) { /* Refusal leaves the fixture intact for the caller's assertion. */ }
    }

    private fun inPrivateFiles(action: suspend (Path) -> Unit) {
        val root = Files.createTempDirectory("selected-atelier-draft-test-").toRealPath()
        try {
            runBlocking { action(root) }
        } finally {
            check(root.toFile().deleteRecursively() && Files.notExists(root))
        }
    }

    private companion object {
        const val draft = "00000000-0000-4000-8000-000000000001"
        const val otherDraft = "00000000-0000-4000-8000-000000000002"
        const val secondTransaction = "00000000-0000-4000-8000-000000000004"
        const val secondBlob = "00000000-0000-4000-8000-000000000005"
        const val secondProcess = "00000000-0000-4000-8000-000000000006"
        const val publishedDocument = "00000000-0000-4000-8000-000000000007"
        const val publishedPage = "00000000-0000-4000-8000-000000000008"
        const val retainedDocument = "00000000-0000-4000-8000-000000000009"
        const val retainedPage = "00000000-0000-4000-8000-000000000010"
        const val firstOperation = "00000000-0000-4000-8000-000000000011"
        const val secondOperation = "00000000-0000-4000-8000-000000000012"
        val target = SelectedAtelierAppendTarget(DocumentId("00000000-0000-4000-8000-000000000003"), 13)
        val terminalImport = SelectedAtelierTerminalImport(publishedDocument, publishedPage, draft, otherDraft,
            "f0f668bf610e5cf9f11d2aa50f924ada10797100e8f05de085842ddb6370a867", 8,
            "0682c5f2076f099c34cfdd15a9e063849ed437a49677e6fcc5b4198c76575be5")
        val secondTerminalImport = SelectedAtelierTerminalImport(retainedDocument, retainedPage, secondTransaction, secondBlob,
            "f0f668bf610e5cf9f11d2aa50f924ada10797100e8f05de085842ddb6370a867", 8,
            "0682c5f2076f099c34cfdd15a9e063849ed437a49677e6fcc5b4198c76575be5")
    }
}
