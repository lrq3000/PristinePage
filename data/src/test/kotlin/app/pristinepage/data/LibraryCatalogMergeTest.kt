package app.pristinepage.data

import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrInput
import app.pristinepage.core.ocr.OcrLanguagePack
import app.pristinepage.core.ocr.OcrLanguagePacks
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.ocr.OcrText
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.data.db.DocumentRow
import app.pristinepage.data.db.OcrPageWorkRow
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.db.RecipeRevisionRow
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.db.SourceCaptureDayRow
import app.pristinepage.data.db.SourceRow
import app.pristinepage.data.db.SourceReferenceRow
import app.pristinepage.data.db.UndoEntryRow
import app.pristinepage.data.library.DefaultImportDelta
import app.pristinepage.data.library.DefaultImportOcrReview
import app.pristinepage.data.library.LibraryCatalogMerge
import app.pristinepage.data.library.LibrarySavedOcr
import app.pristinepage.data.library.PortableUndoEntry
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.matchesVerifiedPortableBackup
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.model.UndoId
import app.pristinepage.data.repository.OcrJobInput
import app.pristinepage.data.repository.LibraryUndoCodec
import app.pristinepage.data.repository.LibraryUndoCodec.RecipePointer
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.RoomDocumentRepository
import java.io.IOException
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryCatalogMergeTest {
    @get:Rule val backupFolders = TemporaryFolder.builder().assureDeletion().build()

    @Test fun identicalBackupInADisjointFolderMatchesEditsUndoAndSavedOcrBeforePlanning() {
        val original = byteArrayOf(1, 2, 3, 4, 5)
        val active = backupFolders.newFolder("active").resolve("original").apply { writeBytes(original) }
        val backup = backupFolders.newFolder("backup").resolve("original").apply { writeBytes(original) }
        val snapshot = editedBackup(original)
        val exactCopy = editedBackup(original)
        assertTrue(matchesVerifiedPortableBackup(snapshot, exactCopy, 5, { active.inputStream() }, { backup.inputStream() }) {})

        val changedRevision = editedBackup(original, firstRevisionTurns = 2)
        assertFalse(matchesVerifiedPortableBackup(snapshot, changedRevision, 5,
            { error("Opened originals after a saved revision already differed") }, { error("Opened backup after metadata differed") }) {})
    }

    @Test fun corruptOrInaccessibleOriginalIsAVerificationFailureEvenWhenMetadataMatches() {
        val original = byteArrayOf(1, 2, 3, 4, 5)
        val snapshot = editedBackup(original)
        val exactCopy = editedBackup(original)
        val corrupt = byteArrayOf(1, 2, 3, 4, 6)
        for (incoming: () -> InputStream? in listOf({ ByteArrayInputStream(corrupt) }, { null })) {
            val failure = assertThrows(IOException::class.java) {
                matchesVerifiedPortableBackup(snapshot, exactCopy, 5, { ByteArrayInputStream(original) }, { incoming() }) {}
            }
            assertTrue(failure.message.orEmpty().isNotBlank())
        }
    }

    @Test fun differingUndoAndSavedOcrEachPreventAnIdenticalBackupRefusal() {
        val original = byteArrayOf(1, 2, 3, 4, 5)
        val active = editedBackup(original)
        val backup = editedBackup(original)
        val album = backup.albums.single()
        val page = album.pages.single()
        val saved = checkNotNull(page.savedOcr)
        val changedOcr = RoomLibrarySavedCatalog.Page(page.row, page.filename, page.revisions,
            LibrarySavedOcr(saved.producerId, saved.intent, OcrText("different saved text"), saved.attempt, saved.createdAt, saved.updatedAt))
        val originalUndo = album.undo.single().row
        val changedUndo = PortableUndoEntry.admit(originalUndo.copy(expiresAt = originalUndo.expiresAt - 1), album.row,
            { key -> page.row.takeIf { key == it.pageId } },
            { key, rev -> page.revisions.singleOrNull { key == it.pageId && rev == it.recipeRevision } })
        val controls = listOf(
            RoomLibrarySavedCatalog.Album(album.row, album.pages, listOf(changedUndo)),
            RoomLibrarySavedCatalog.Album(album.row, listOf(changedOcr), album.undo),
        )
        for (different in controls) {
            val incoming = RoomLibrarySavedCatalog.Snapshot(listOf(different), backup.sources, backup.originals, backup.days)
            assertFalse(matchesVerifiedPortableBackup(active, incoming, 5,
                { error("Opened originals after saved metadata differed") }, { error("Opened backup after saved metadata differed") }) {})
        }
    }

    private fun editedBackup(original: ByteArray, firstRevisionTurns: Int? = null): RoomLibrarySavedCatalog.Snapshot {
        val fixture = withRecipeUndo(Fixture(1, "Saved receipts",
            Scan(1, "one.jpg", 'a', ocrJob = 8, secondRevision = true, day = null, firstRevisionTurns = firstRevisionTurns)))
        val hash = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        return RoomLibrarySavedCatalog.Snapshot(fixture.albums, fixture.sources,
            fixture.originals.map { it.copy(byteSha256 = hash, byteCount = original.size.toLong()) }, emptyList())
    }

    @Test fun defaultOcrStagesAnIncomingResultAboveTheCurrentRerunRatherThanItsOldResult() {
        val target = Fixture(1, "Cover album", Scan(1, "One.png", 'a', ocrJob = 8))
        val source = Fixture(2, "Cover album", Scan(2, "one.png", 'a', ocrJob = 9, secondRevision = true))
        val merged = merge(target, source)
        val before = OcrPageWorkRow(id(101), id(501), 12, "e".repeat(64), 200, id(408), 1)
        val prepared = DefaultImportOcrReview.prepare(target.catalog, merged, {}) { retained ->
            assertEquals(id(101), retained.pageId)
            assertEquals(1L, retained.currentRecipeRevision)
            before
        }
        val imported = checkNotNull(prepared.candidate.catalog.albums.single().pages.single().savedOcr)
        assertEquals(13L, imported.intent.generation)
        assertEquals(3L, imported.intent.input.recipeRevision)
        assertEquals(id(409), imported.producerId.value)
        assertEquals("  exact job 9\n", imported.text.value)
        assertEquals(1L, merged.catalog.albums.single().pages.single().savedOcr?.intent?.generation)
        assertEquals(before, prepared.expectedCurrent(prepared.candidate, id(101)))
        assertThrows(IOException::class.java) { prepared.expectedCurrent(merged, id(101)) }
    }

    @Test fun defaultOcrDoesNotStageAGenerationAfterTheLiveLimit() {
        val target = Fixture(1, "Cover album", Scan(1, "One.png", 'a', ocrJob = 8))
        val source = Fixture(2, "Cover album", Scan(2, "one.png", 'a', ocrJob = 9, secondRevision = true))
        val merged = merge(target, source)
        assertThrows(IOException::class.java) {
            DefaultImportOcrReview.prepare(target.catalog, merged, {}) {
                OcrPageWorkRow(id(101), id(501), Long.MAX_VALUE, "e".repeat(64), 200, id(408), 1)
            }
        }
    }

    @Test fun defaultOcrRemapsAnIncomingProducerStillOccupiedByHistoricalWorkOutsideTheProjection() {
        val target = Fixture(1, "Cover album", Scan(1, "One.png", 'a', ocrJob = 8))
        val source = Fixture(2, "Cover album", Scan(2, "one.png", 'a', ocrJob = 9, secondRevision = true))
        val merged = merge(target, source)
        val checked = mutableListOf<String>()
        val prepared = DefaultImportOcrReview.prepare(target.catalog, merged, {}, isJobOccupied = {
            checked += it
            it == id(409)
        }) { OcrPageWorkRow(id(101), id(501), 12, "e".repeat(64), 200, id(408), 1) }
        val admitted = checkNotNull(prepared.candidate.catalog.albums.single().pages.single().savedOcr)
        assertNotEquals(id(409), admitted.producerId.value)
        assertEquals(listOf(id(409), admitted.producerId.value), checked)
        assertEquals(13L, admitted.intent.generation)
        assertEquals("  exact job 9\n", admitted.text.value)
    }

    @Test fun defaultOcrAlsoRemapsHistoricalProducersForAppendedPagesAndSeparateAlbums() {
        val cover = Fixture(1, "Cover album", Scan(1, "Cover.png", 'a', ocrJob = 8))
        val renamed = Fixture(2, "Renamed album", Scan(2, "Old.png", 'b', ocrJob = 10))
        val restoredCover = Fixture(3, "Cover album",
            Scan(3, "cover.png", 'a', ocrJob = 9, secondRevision = true),
            Scan(4, "Appendix.png", 'c', ocrJob = 12),
        )
        val restoredOldName = Fixture(2, "Old title", Scan(2, "Old.png", 'b', ocrJob = 11))
        val target = combine(cover, renamed)
        val incoming = combine(restoredCover, restoredOldName)
        val merged = LibraryCatalogMerge.plan(id(99), target, incoming)
        val checked = mutableSetOf<String>()
        val prepared = DefaultImportOcrReview.prepare(target, merged, {}, isJobOccupied = {
            checked += it
            it == id(411) || it == id(412)
        }) { page ->
            assertEquals(id(101), page.pageId)
            OcrPageWorkRow(id(101), id(501), 12, "e".repeat(64), 200, id(408), 1)
        }
        val albums = prepared.candidate.catalog.albums.associateBy { it.row.title }
        val same = checkNotNull(albums["Cover album"])
        val appended = checkNotNull(same.pages.last().savedOcr)
        val separate = checkNotNull(albums.values.single { it.row.title.startsWith("Old title") }.pages.single().savedOcr)
        assertNotEquals(id(412), appended.producerId.value)
        assertNotEquals(id(411), separate.producerId.value)
        assertEquals("  exact job 12\n", appended.text.value)
        assertEquals("  exact job 11\n", separate.text.value)
        assertEquals(id(410), albums["Renamed album"]?.pages?.single()?.savedOcr?.producerId?.value)
        assertTrue(id(410) !in checked)
    }

    @Test fun defaultDeltaRetainsTheMatchedPageAndAppendsOnlyTheNewRows() {
        val local = Fixture(1, "Test album", Scan(1, "Cover.png", 'a'))
        val incoming = Fixture(2, "Test album",
            Scan(2, "cover.png", 'a', secondRevision = true),
            Scan(3, "Appendix.png", 'b'),
        )
        val delta = DefaultImportDelta.derive(local.catalog, merge(local, incoming)) {}
        assertTrue(delta.newRows.albums.isEmpty())
        assertEquals(listOf(id(303)), delta.newRows.originals.map { it.sourceBlobId })
        assertEquals(listOf(id(203)), delta.newRows.sources.map { it.sourceId })
        val album = delta.patches.single()
        assertEquals(id(1), album.target.documentId)
        assertEquals(5L, album.target.documentRevision)
        assertEquals(listOf(id(103)), album.appended.map { it.row.pageId })
        val retained = album.edits.single()
        assertEquals(id(101), retained.row.pageId)
        assertEquals(id(201), retained.row.sourceId)
        assertEquals(3L, retained.row.currentRecipeRevision)
        assertEquals(listOf(2L to null, 3L to 2L), retained.revisions.map { it.recipeRevision to it.parentRevision })
    }

    @Test fun defaultDeltaRefusesARewrittenRetainedPageEvenInAVerifiedNamedMatch() {
        val local = Fixture(1, "Test album", Scan(1, "Cover.png", 'a'))
        val incoming = Fixture(2, "Test album", Scan(2, "cover.png", 'a', secondRevision = true))
        val valid = merge(local, incoming)
        val rows = valid.catalog
        val album = rows.albums.single()
        val page = album.pages.single()
        val changed = RoomLibrarySavedCatalog.Page(page.row.copy(createdAt = page.row.createdAt + 1), page.filename, page.revisions, page.savedOcr)
        val replaced = RoomLibrarySavedCatalog.Snapshot(listOf(RoomLibrarySavedCatalog.Album(album.row, listOf(changed), album.undo)),
            rows.sources, rows.originals, rows.days)
        assertThrows(IOException::class.java) {
            DefaultImportDelta.derive(local.catalog, LibraryCatalogMerge.Candidate(replaced, valid.requiredMatches, valid.incomingBlobByCandidate)) {}
        }
    }

    @Test fun defaultDeltaCannotChangeAnExistingPageWithoutAnOriginalMatch() {
        val local = Fixture(1, "Test album", Scan(1, "Cover.png", 'a'))
        val incoming = Fixture(2, "Test album", Scan(2, "cover.png", 'a', secondRevision = true))
        val candidate = merge(local, incoming)
        assertThrows(IOException::class.java) {
            DefaultImportDelta.derive(local.catalog, LibraryCatalogMerge.Candidate(candidate.catalog, emptyList(), emptyMap())) {}
        }
    }

    @Test fun anIdenticalRecipeCannotSupersedeTheExactRevisionOfPendingOcr() {
        val local = Fixture(1, "Test album", Scan(1, "Cover.png", 'a'))
        val incoming = Fixture(2, "Test album", Scan(2, "cover.png", 'a'))
        val delta = DefaultImportDelta.derive(local.catalog, merge(local, incoming)) {}
        assertThrows(IOException::class.java) {
            delta.requireQuiescentOcr { original ->
                assertEquals(id(101), original.pageId)
                assertEquals(1L, original.currentRecipeRevision)
                true
            }
        }
        delta.requireQuiescentOcr { false }
    }

    @Test fun matchingBytesPlanRetainsLocalHistoryAndRemapsIncomingAcceptedHistoryAndOcr() {
        val target = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a', ocrJob = 8), Scan(2, "local.jpg", 'b'))
        val source = Fixture(2, "RECEIPTS", Scan(3, "ONE.JPG", 'a', ocrJob = 9, secondRevision = true), Scan(4, "incoming.jpg", 'c'))
        val merged = merge(target, source)
        val album = merged.catalog.albums.single()
        assertEquals(id(1), album.row.documentId)
        assertEquals(5L, album.row.documentRevision)
        assertEquals(listOf("one.jpg", "local.jpg", "incoming.jpg"), album.pages.map { it.filename })
        assertEquals(listOf(0, 1, 2), album.pages.map { it.row.ordinal })
        val match = album.pages.first()
        assertEquals(id(101), match.row.pageId)
        assertEquals(id(201), match.row.sourceId)
        assertEquals(3L, match.row.currentRecipeRevision)
        assertEquals(listOf(1L to null, 2L to null, 3L to 2L), match.revisions.map { it.recipeRevision to it.parentRevision })
        assertTrue(match.revisions.all { it.pageId == id(101) && it.sourceId == id(201) })
        assertEquals(listOf(0, 0, 1), match.revisions.map { RecipeCodec.decode(it.canonicalRecipe).geometry.outputQuarterTurns })
        val saved = checkNotNull(match.savedOcr)
        assertEquals(id(409), saved.producerId.value)
        assertEquals(OcrInput(id(101), 3, "a".repeat(64)), saved.intent.input)
        assertEquals(id(1), saved.intent.documentId.value)
        assertEquals(id(201), saved.intent.sourceId.value)
        assertEquals("  exact job 9\n", saved.text.value)
        assertEquals(listOf(id(301) to id(303)), merged.requiredMatches.map { it.destinationBlobId to it.incomingBlobId })
        assertEquals(setOf(id(304)), merged.incomingBlobByCandidate.keys)
        assertEquals(1L, target.catalog.albums.single().pages.first().row.currentRecipeRevision)
        assertEquals(2L, source.catalog.albums.single().pages.first().row.currentRecipeRevision)
    }

    @Test fun conflictingAlbumRemapsAllCollidingOwnershipWithoutChangingTheDestinationAlbum() {
        val target = Fixture(1, "Receipts", Scan(1, "same.jpg", 'a', ocrJob = 7))
        val source = Fixture(1, "Receipts", Scan(1, "same.jpg", 'b', ocrJob = 7), Scan(2, "extra.jpg", 'c', removed = true))
        val merged = merge(target, source)
        val (original, added) = merged.catalog.albums
        assertSame(target.catalog.albums.single(), original)
        assertEquals("Receipts (imported)", added.row.title)
        assertNotEquals(id(1), added.row.documentId)
        val (conflict, removed) = added.pages
        assertNotEquals(id(101), conflict.row.pageId)
        assertNotEquals(id(201), conflict.row.sourceId)
        assertEquals(added.row.documentId, conflict.row.documentId)
        assertEquals(conflict.row.pageId, conflict.revisions.single().pageId)
        assertEquals(conflict.row.sourceId, conflict.revisions.single().sourceId)
        val saved = checkNotNull(conflict.savedOcr)
        assertNotEquals(id(407), saved.producerId.value)
        assertEquals(conflict.row.pageId, saved.intent.input.pageId)
        assertEquals(added.row.documentId, saved.intent.documentId.value)
        val blobId = merged.catalog.sources.single { it.sourceId == conflict.row.sourceId }.sourceBlobId
        assertNotEquals(id(301), blobId)
        assertEquals("sources/$blobId/original.bin", merged.catalog.originals.single { it.sourceBlobId == blobId }.relativePath)
        assertEquals(19_001L, merged.catalog.days.single { it.sourceBlobId == blobId }.epochDay)
        assertEquals(id(301), merged.incomingBlobByCandidate.getValue(blobId))
        assertEquals("REMOVED", removed.row.state)
        assertNull(removed.row.ordinal)
        assertTrue(merged.requiredMatches.isEmpty())
        val replay = merge(target, source)
        assertEquals(added.row, replay.catalog.albums[1].row)
        assertEquals(added.pages.map { it.row }, replay.catalog.albums[1].pages.map { it.row })
        assertEquals(saved.producerId, replay.catalog.albums[1].pages.first().savedOcr?.producerId)
    }

    @Test fun aRemovedNameOrDifferentNormalizedDimensionsCannotHideAnIncomingActiveScan() {
        for (local in listOf(Scan(1, "one.jpg", 'a', removed = true), Scan(1, "one.jpg", 'a', width = 3))) {
            val target = Fixture(1, "Receipts", local)
            val source = Fixture(2, "Receipts", Scan(2, "one.jpg", 'a'))
            val merged = merge(target, source)
            assertEquals(listOf("Receipts", "Receipts (imported)"), merged.catalog.albums.map { it.row.title })
            assertEquals("ACTIVE", merged.catalog.albums.last().pages.single().row.state)
            assertTrue(merged.requiredMatches.isEmpty())
        }
    }

    @Test fun refusesAnAddendumAboveThePortableAlbumPageLimit() {
        val target = Fixture(1, "Receipts", *Array(100) { Scan(it + 1, "local $it.jpg", 'a') })
        val source = Fixture(2, "Receipts", Scan(101, "append.jpg", 'b'))
        assertThrows(IOException::class.java) { merge(target, source) }
        assertEquals(100, target.catalog.albums.single().pages.size)
    }

    @Test fun aMissingIncomingResultDoesNotEraseSavedOcrForTheSameAcceptedRecipe() {
        val target = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a', ocrJob = 8))
        val source = Fixture(2, "Receipts", Scan(2, "one.jpg", 'a'))
        val page = merge(target, source).catalog.albums.single().pages.single()
        val saved = checkNotNull(page.savedOcr)
        val producer = checkNotNull(target.catalog.albums.single().pages.single().savedOcr)
        assertEquals(id(408), saved.producerId.value)
        assertEquals(1L, saved.intent.input.recipeRevision)
        assertEquals(1L, page.row.currentRecipeRevision)
        assertEquals(producer.intent, saved.intent)
        assertEquals(producer.intent.digest, saved.intent.digest)
        assertEquals("  exact job 8\n", saved.text.value)
    }

    @Test fun anIncomingRecipeWithoutOcrKeepsAnOtherwiseLostLocalResultInItsOwnAlbum() {
        val target = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a', ocrJob = 8))
        val source = Fixture(2, "Receipts", Scan(2, "one.jpg", 'a', initialTurns = 3))
        val albums = merge(target, source).catalog.albums
        assertEquals(listOf("Receipts", "Receipts (imported)"), albums.map { it.row.title })
        assertEquals(id(408), albums.first().pages.single().savedOcr?.producerId?.value)
        assertNull(albums.last().pages.single().savedOcr)
    }

    @Test fun incompatibleIncomingCaptureDaysForOneSharedOriginalSeparateEveryAffectedAlbum() {
        val a = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a'))
        val b = Fixture(2, "Statements", Scan(2, "two.jpg", 'a'))
        val x = Fixture(3, "Receipts", Scan(3, "one.jpg", 'a', day = 19_001L))
        val y = Fixture(4, "Statements", Scan(4, "two.jpg", 'a', day = null))
        val merged = LibraryCatalogMerge.plan(id(99), sharedOriginal(listOf(a, b)), combine(x, y))
        assertEquals(listOf("Receipts", "Statements", "Receipts (imported)", "Statements (imported)"), merged.catalog.albums.map { it.row.title })
        assertTrue(merged.requiredMatches.isEmpty())
        assertEquals(listOf(19_001L, null), merged.catalog.days.map { it.epochDay })
    }

    @Test fun incompatibleCaptureDaysWithinOneAlbumDoNotApplyEvenItsNonconflictingPages() {
        val a = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a'), Scan(2, "two.jpg", 'a'))
        val x = Fixture(2, "Receipts", Scan(3, "one.jpg", 'a', day = 19_001L),
            Scan(4, "two.jpg", 'a', day = 19_002L), Scan(5, "extra.jpg", 'b'))
        val merged = LibraryCatalogMerge.plan(id(99), sharedOriginal(listOf(a)), x.catalog)
        assertEquals(listOf(listOf("one.jpg", "two.jpg"), listOf("one.jpg", "two.jpg", "extra.jpg")),
            merged.catalog.albums.map { album -> album.pages.map { it.filename } })
        assertEquals("Receipts (imported)", merged.catalog.albums.last().row.title)
        assertTrue(merged.requiredMatches.isEmpty())
    }

    @Test fun candidateUsesTheSameAlbumOrderAsTheClosedCatalogReader() {
        val target = Fixture(2, "Receipts", Scan(1, "one.jpg", 'a'))
        val source = Fixture(1, "Statements", Scan(2, "two.jpg", 'b'))
        val albums = merge(target, source).catalog.albums
        assertEquals(listOf(id(1), id(2)), albums.map { it.row.documentId })
    }

    @Test fun incomingRecipeUndoFollowsTheMatchedSlotAndRemappedHistory() = runTest {
        val target = Fixture(1, "Receipts", Scan(1, "one.jpg", 'a'))
        val source = Fixture(1, "Receipts", Scan(2, "one.jpg", 'a', secondRevision = true))
        val candidate = LibraryCatalogMerge.plan(id(99), target.catalog, withRecipeUndo(source, documentRevision = 7, appliedRevision = 5))
        val undo = candidate.catalog.albums.single().undo.single()
        assertEquals(id(1), undo.row.documentId)
        assertEquals(listOf(RecipePointer(id(101), id(201), 2)), LibraryUndoCodec.decodeRecipe(undo.row.beforeState).pages)
        assertEquals(listOf(RecipePointer(id(101), id(201), 3)), LibraryUndoCodec.decodeRecipe(undo.row.afterState).pages)
        assertEquals(setOf(id(201)), undo.pinnedSources)
        assertEquals(5L, undo.row.appliedDocumentRevision)
        assertEquals(86_400_042L, undo.row.expiresAt)

        // Use the ordinary repository to consume the candidate on the host. This exercises
        // remapped pointer semantics, not Android SQLite writes or backup reopen.
        val album = candidate.catalog.albums.single()
        val page = album.pages.single()
        val metadata = MemoryMetadata().apply {
            insertDocument(album.row)
            insertPage(page.row)
            for (revision in page.revisions) insertRecipe(revision)
            val blob = candidate.catalog.originals.single().copy(sourceCount = 1)
            blobs[blob.sourceBlobId] = blob
            val stored = candidate.catalog.sources.single().copy(refCount = 5)
            sources[stored.sourceId] = stored
            insertReference(SourceReferenceRow("PAGE", id(101), id(201), 0))
            for (revision in 1..3) insertReference(SourceReferenceRow("RECIPE_HISTORY", "recipe-v1/${id(101)}/$revision", id(201), 0))
            insertReference(SourceReferenceRow("UNDO", undo.id, id(201), 0))
            insertUndo(undo.row)
        }
        val normalUndo = RoomDocumentRepository(metadata, RecipeAdmission { _, _ -> null }, { 43 }, Dispatchers.Unconfined)
        assertEquals(1, RecipeCodec.decode(metadata.recipes.getValue(id(101) to 3L).canonicalRecipe).geometry.outputQuarterTurns)
        // Revision 6 was once current on the incoming album but is already stale there.
        val stale = normalUndo.undoDocumentEdit(UndoId(undo.id), 6)
        assertEquals(DocumentMutationResult.Conflict(8), stale)
        assertEquals("AVAILABLE", metadata.undos.getValue(undo.id).state)
        val reverted = normalUndo.undoDocumentEdit(UndoId(undo.id), 8) as DocumentMutationResult.Applied
        assertEquals(9L, reverted.documentRevision)
        assertEquals(4L, metadata.pages.getValue(id(101)).currentRecipeRevision)
        assertEquals(0, RecipeCodec.decode(metadata.recipes.getValue(id(101) to 4L).canonicalRecipe).geometry.outputQuarterTurns)
        assertEquals("APPLIED", metadata.undos.getValue(undo.id).state)
    }

    @Test fun conflictingUpdatesKeepBothIndependentUndoHistoriesAndResolveTheirCollidingOwners() {
        val local = withRecipeUndo(Fixture(1, "Receipts", Scan(1, "one.jpg", 'a', secondRevision = true)))
        val incoming = withRecipeUndo(Fixture(1, "Receipts", Scan(1, "one.jpg", 'a', secondRevision = true, initialTurns = 1)))
        val result = LibraryCatalogMerge.plan(id(99), local, incoming)
        val (target, added) = result.catalog.albums
        assertEquals("Receipts (imported)", added.row.title)
        val preserved = target.undo.single()
        val remapped = added.undo.single()
        val copied = added.pages.single().row
        assertNotEquals(preserved.row.undoId, remapped.row.undoId)
        assertEquals(added.row.documentId, remapped.row.documentId)
        assertEquals(setOf(copied.sourceId), remapped.pinnedSources)
        assertEquals(listOf(RecipePointer(copied.pageId, copied.sourceId, 2)), LibraryUndoCodec.decodeRecipe(remapped.row.afterState).pages)
    }

    private fun withRecipeUndo(fixture: Fixture, documentRevision: Long = 4, appliedRevision: Long = 4): RoomLibrarySavedCatalog.Snapshot {
        val snapshot = fixture.catalog
        val album = snapshot.albums.single()
        val page = album.pages.single()
        val row = page.row
        fun encode(rev: Long) = LibraryUndoCodec.encodeRecipe(listOf(RecipePointer(row.pageId, row.sourceId, rev)))
        val document = album.row.copy(documentRevision = documentRevision)
        val undo = PortableUndoEntry.admit(UndoEntryRow(id(999), document.documentId, encode(1), encode(2), "RECIPE_EDIT", appliedRevision, 86_400_042, "AVAILABLE"),
            document, { row.takeIf { p -> p.pageId == it } }, { key, rev -> page.revisions.singleOrNull { it.pageId == key && it.recipeRevision == rev } })
        return RoomLibrarySavedCatalog.Snapshot(listOf(RoomLibrarySavedCatalog.Album(document, album.pages, listOf(undo))),
            snapshot.sources, snapshot.originals, snapshot.days)
    }

    private fun merge(target: Fixture, source: Fixture) = LibraryCatalogMerge.plan(id(99), target.catalog, source.catalog)

    private fun combine(vararg fixtures: Fixture) = RoomLibrarySavedCatalog.Snapshot(fixtures.flatMap { it.catalog.albums },
        fixtures.flatMap { it.catalog.sources }, fixtures.flatMap { it.catalog.originals }, fixtures.flatMap { it.catalog.days })

    private fun sharedOriginal(fixtures: List<Fixture>): RoomLibrarySavedCatalog.Snapshot {
        val combined = combine(*fixtures.toTypedArray())
        val source = combined.sources.first()
        val albums = combined.albums.map { album ->
            RoomLibrarySavedCatalog.Album(album.row, album.pages.map { page ->
                RoomLibrarySavedCatalog.Page(page.row.copy(sourceId = source.sourceId), page.filename,
                    page.revisions.map { it.copy(sourceId = source.sourceId) }, null)
            })
        }
        return RoomLibrarySavedCatalog.Snapshot(albums, listOf(source), listOf(combined.originals.first()), emptyList())
    }

    private class Scan(val key: Int, val name: String, val hash: Char, val ocrJob: Int? = null,
        val secondRevision: Boolean = false, val removed: Boolean = false, val width: Int = 2, val initialTurns: Int = 0,
        val day: Long? = 19_001L, val firstRevisionTurns: Int? = null)

    private class Fixture(document: Int, title: String, vararg scans: Scan) {
        val catalog: RoomLibrarySavedCatalog.Snapshot

        init {
            val originals = scans.map {
                val blob = id(300 + it.key)
                SourceBlobRow(blob, it.hash.toString().repeat(64), 5, "image/jpeg", it.width, 2, "sources/$blob/original.bin", "READY", 0, id(800 + it.key), 10)
            }
            val sources = scans.zip(originals).map { (scan, blob) ->
                SourceRow(id(200 + scan.key), blob.sourceBlobId, blob.byteSha256, scan.width, 2, 1, "fixture-v1", null, 0, "READY", 11)
            }
            var ordinal = 0
            val pages = scans.zip(sources).map { (scan, source) ->
                val page = id(100 + scan.key)
                val current = if (scan.secondRevision) 2L else 1L
                val row = PageRow(page, id(document), source.sourceId, current, if (scan.removed) "REMOVED" else "ACTIVE",
                    if (scan.removed) null else ordinal++, if (scan.removed) 20L else null, 12)
                val binding = SourceBinding(source.pixelSha256, PixelSize(source.width, source.height), source.conversionFingerprint)
                val revisions = (1..current).map { revision ->
                    val turns = scan.firstRevisionTurns.takeIf { revision == 1L } ?: (scan.initialTurns + (revision - 1).toInt())
                    val recipe = Recipe(geometry = GeometryRecipe.None(binding, outputQuarterTurns = turns))
                    RecipeRevisionRow(page, revision, source.sourceId, 1, RecipeCodec.encode(recipe), RecipeCodec.hash(recipe),
                        (revision - 1).takeIf { it > 0 }, 12 + revision)
                }
                val saved = scan.ocrJob?.let {
                    val input = OcrJobInput(DocumentId(id(document)), OcrInput(page, current, source.pixelSha256), SourceId(source.sourceId),
                        revisions.last().recipeSha256, 1, CONFIG)
                    LibrarySavedOcr(JobId(id(400 + it)), input, OcrText("  exact job $it\n"), 1, 21, 22)
                }
                RoomLibrarySavedCatalog.Page(row, scan.name, revisions, saved)
            }
            val album = RoomLibrarySavedCatalog.Album(DocumentRow(id(document), title, 4, "ACTIVE", 10, 30, null), pages)
            val dates = originals.zip(scans).map { (blob, scan) -> SourceCaptureDayRow(blob.sourceBlobId, blob.byteSha256, scan.day) }
            catalog = RoomLibrarySavedCatalog.Snapshot(listOf(album), sources, originals, dates)
        }
    }

    private companion object {
        fun id(i: Int) = UUID(0, i.toLong()).toString()
        val CONFIG = OcrConfiguration("fixture", 1, OcrLayout.SPARSE_TEXT, OcrLanguagePacks(listOf(OcrLanguagePack("eng", "b".repeat(64)))))
    }
}
