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
import app.pristinepage.data.db.PageRow
import app.pristinepage.data.db.RecipeRevisionRow
import app.pristinepage.data.db.SourceBlobRow
import app.pristinepage.data.db.SourceCaptureDayRow
import app.pristinepage.data.db.SourceRow
import app.pristinepage.data.db.UndoEntryRow
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LibrarySavedOcr
import app.pristinepage.data.library.PortableUndoEntry
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Album
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Page
import app.pristinepage.data.library.RoomLibrarySavedCatalog.Snapshot
import app.pristinepage.data.library.SelectedAtelierAcquisitionPlan
import app.pristinepage.data.library.SelectedAtelierAcquisitionPlan.Target
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.JobId
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceBlobId
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.model.TransactionId
import app.pristinepage.data.repository.LibraryUndoCodec
import app.pristinepage.data.repository.LibraryUndoCodec.RecipePointer
import app.pristinepage.data.repository.OcrJobInput
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class SelectedAtelierAcquisitionPlanTest {
    @Test fun appendsOnlyToTheExactAlbumAndKeepsItsRowsHistoryOcrAndUndo() {
        val other = fixture(1, Scan(11, "Other.png"))
        val selected = fixture(2, Scan(22, "Café.png", withHistory = true), Scan(23, "cafe\u0301 (2).PNG", removed = true))
        val draft = fixture(3, Scan(32, "CAFE\u0301.PNG", withHistory = true), Scan(31, "Second.png"))
        val plan = plan(combine(other, selected), draft, Target(DocumentId(id(2)), 7))
        val result = plan.snapshot.albums.single { it.row.documentId == id(2) }
        val prior = selected.albums.single()
        assertEquals(other.albums.single().row, plan.snapshot.albums.first().row)
        assertPagePreserved(other.albums.single().pages.single(), plan.snapshot.albums.first().pages.single())
        assertEquals(prior.row.copy(documentRevision = 8L, updatedAt = 3L), result.row)
        assertPagePreserved(prior.pages[0], result.pages[0])
        assertPagePreserved(prior.pages[1], result.pages[3])
        assertTrue(prior.undo.single().sameRecord(result.undo.single()))
        assertEquals(selected.sources, plan.snapshot.sources.filter { it.sourceId in selected.sources.map(SourceRow::sourceId) })
        assertEquals(selected.originals, plan.snapshot.originals.filter { it.sourceBlobId in selected.originals.map(SourceBlobRow::sourceBlobId) })
        assertEquals(selected.days, plan.snapshot.days.filter { it.sourceBlobId in selected.days.map(SourceCaptureDayRow::sourceBlobId) })
        val appended = result.pages.subList(1, 3)
        assertEquals(listOf(0, 1, 2, null), result.pages.map { it.row.ordinal })
        assertEquals(listOf("CAFE\u0301 (3).PNG", "Second.png"), appended.map { it.filename })
        assertEquals(listOf(id(132), id(131)), appended.map { it.row.sourceId })
        assertEquals(appended.map { it.row.pageId }, plan.addedPages.map { it.value })
        assertTrue(plan.addedPages.none { added -> draft.albums.single().pages.any { it.row.pageId == added.value } })
        assertEquals(plan.addedPages, plan(combine(other, selected), draft, Target(DocumentId(id(2)), 7)).addedPages)
        val newPage = appended.first()
        val reviewed = draft.albums.single().pages.first()
        assertEquals(reviewed.revisions.map { it.recipeSha256 }, newPage.revisions.map { it.recipeSha256 })
        assertArrayEquals(reviewed.revisions.last().canonicalRecipe, newPage.revisions.last().canonicalRecipe)
        assertEquals(listOf(1L to null, 2L to 1L), newPage.revisions.map { it.recipeRevision to it.parentRevision })
        assertTrue(newPage.revisions.all { it.pageId == newPage.row.pageId && it.sourceId == id(132) })
        val copiedOcr = checkNotNull(newPage.savedOcr)
        val originalOcr = checkNotNull(reviewed.savedOcr)
        assertEquals(originalOcr.producerId, copiedOcr.producerId)
        assertEquals(originalOcr.intent.copy(documentId = DocumentId(id(2)),
            input = originalOcr.intent.input.copy(pageId = newPage.row.pageId)), copiedOcr.intent)
        assertEquals(originalOcr.text.value, copiedOcr.text.value)
        assertEquals(id(3), reviewed.row.documentId)
        assertEquals(id(32), reviewed.row.pageId)
    }

    @Test fun independentAlbumKeepsItsExactTitleAndUndoEvenWhenATitleAlreadyMatches() {
        val existing = fixture(1, Scan(11, "One.png", withHistory = true))
        val draft = fixture(3, Scan(31, "One.png", withHistory = true))
        val plan = plan(existing, draft)
        assertEquals(DocumentId(id(3)), plan.document)
        assertEquals(listOf(existing.albums.single().row, draft.albums.single().row), plan.snapshot.albums.map { it.row })
        assertPagePreserved(draft.albums.single().pages.single(), plan.snapshot.albums.last().pages.single())
        assertTrue(draft.albums.single().undo.single().sameRecord(plan.snapshot.albums.last().undo.single()))
        assertEquals(listOf(id(31)), plan.addedPages.map { it.value })
    }

    @Test fun missingOrStaleTargetsDoNotFallBackToASameTitleAlbum() {
        val selected = fixture(2, Scan(22, "Prior.png"))
        val draft = fixture(3, Scan(31, "New.png"))
        assertRefusal(OperationErrorCode.SOURCE_UNAVAILABLE) { plan(selected, draft, Target(DocumentId(id(1)), 7)) }
        assertRefusal(OperationErrorCode.REVISION_CONFLICT) { plan(selected, draft, Target(DocumentId(id(2)), 6)) }
    }

    @Test fun collidingSourceIdsAndReservedPageIdsRefuseRatherThanRebindingPriorState() {
        val selected = fixture(2, Scan(22, "Prior.png"))
        assertRefusal(OperationErrorCode.REVISION_CONFLICT) { plan(selected, fixture(3, Scan(22, "New.png"))) }
        val draft = fixture(3, Scan(31, "New.png"))
        val request = Target(DocumentId(id(2)), 7)
        val reserved = plan(selected, draft, request).addedPages.single().value
        val priorPage = selected.albums.single().pages.single()
        val conflictingPage = Page(priorPage.row.copy(pageId = reserved), priorPage.filename,
            priorPage.revisions.map { it.copy(pageId = reserved) }, null)
        val conflict = Snapshot(listOf(Album(selected.albums.single().row, listOf(conflictingPage))),
            selected.sources, selected.originals, selected.days)
        assertRefusal(OperationErrorCode.REVISION_CONFLICT) { plan(conflict, draft, request) }
    }

    @Test fun anAppendCannotLaunderAnInvalidDraftOcrOwner() {
        val selected = fixture(2, Scan(22, "Prior.png"))
        val draft = fixture(3, Scan(31, "New.png", withHistory = true))
        val album = draft.albums.single()
        val page = album.pages.single()
        val ocr = checkNotNull(page.savedOcr)
        val changed = LibrarySavedOcr(ocr.producerId, ocr.intent.copy(documentId = DocumentId(id(2))),
            ocr.text, ocr.attempt, ocr.createdAt, ocr.updatedAt)
        val invalid = Snapshot(listOf(Album(album.row, listOf(Page(page.row, page.filename, page.revisions, changed)), album.undo)),
            draft.sources, draft.originals, draft.days)
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { plan(selected, invalid, Target(DocumentId(id(2)), 7)) }
    }

    @Test fun refusesAnInvalidDraftRecipeEvenWhenItsHashMatchesItsOwnBytes() {
        val draft = fixture(3, Scan(31, "New.png"))
        val album = draft.albums.single()
        val page = album.pages.single()
        val foreign = Recipe(1, GeometryRecipe.None(binding.copy(sourcePixelHash = "e".repeat(64))))
        val revision = page.revisions.single().copy(canonicalRecipe = RecipeCodec.encode(foreign), recipeSha256 = RecipeCodec.hash(foreign))
        val invalid = Snapshot(listOf(Album(album.row, listOf(Page(page.row, page.filename, listOf(revision), null)))),
            draft.sources, draft.originals, draft.days)
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { plan(fixture(2, Scan(22, "Prior.png")), invalid) }
    }

    @Test fun acceptsOnlyOneStandaloneDraftAlbumWithContiguousActiveSlots() {
        val selected = fixture(2, Scan(22, "Prior.png"))
        val draft = fixture(3, Scan(31, "First.png"), Scan(32, "Second.png"))
        val album = draft.albums.single()
        val outOfOrder = Snapshot(listOf(Album(album.row, album.pages.reversed())), draft.sources, draft.originals, draft.days)
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { plan(selected, outOfOrder) }
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { plan(selected, combine(selected, draft)) }
    }

    @Test fun refusingCapacityDoesNotTruncateDraftPagesOrRollOverTheRevision() {
        val full = fixture(2, *Array(100) { Scan(it + 1_000, "Scan $it.png") })
        val draft = fixture(3, Scan(31, "New.png"))
        assertRefusal(OperationErrorCode.RESOURCE_LIMIT) { plan(full, draft, Target(DocumentId(id(2)), 7)) }
        val album = full.albums.single()
        val saturated = Snapshot(listOf(Album(album.row.copy(documentRevision = Long.MAX_VALUE), listOf(album.pages.first()))),
            full.sources.take(1), full.originals.take(1), full.days.take(1))
        assertRefusal(OperationErrorCode.RESOURCE_LIMIT) { plan(saturated, draft, Target(DocumentId(id(2)), Long.MAX_VALUE)) }
    }

    @Test fun proofMapsOnlyMissingObjectsAndAuthenticatesEachPrivateLocator() {
        val shared = byteArrayOf(7)
        val missing = byteArrayOf(9, 4)
        val selected = fixture(2, Scan(22, "Prior.png", bytes = shared))
        val draft = fixture(3, Scan(31, "A.png", bytes = shared), Scan(32, "B.png", bytes = missing),
            Scan(33, "C.png", bytes = missing))
        val plan = plan(selected, draft)
        val reads = mutableSetOf<String>()
        val destination = mapOf(objectId(shared) to shared)
        val originals = mapOf(id(231) to shared, id(232) to missing, id(233) to missing)
        fun verify(bytes: Map<String, ByteArray>) = plan.verifyOriginals(
            { destination[it]?.inputStream() },
            { reads += it.value; bytes[it.value]?.inputStream() },
        ) {}
        assertEquals(mapOf(objectId(missing) to SourceBlobId(id(232))), verify(originals))
        assertEquals(originals.keys, reads)
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { verify(originals + (id(233) to byteArrayOf(9, 5))) }
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) {
            plan.verifyOriginals({ null }, { originals[it.value]?.inputStream() }) {}
        }
        assertEquals(emptyMap<ObjectId, SourceBlobId>(), plan.verifyOriginals(
            { (destination + (objectId(missing) to missing))[it]?.inputStream() },
            { originals[it.value]?.inputStream() },
        ) {})
    }

    @Test fun sameDigestWithAConflictingExtentRefusesBeforeOpeningOriginals() {
        val bytes = byteArrayOf(8, 9)
        val selected = fixture(2, Scan(22, "Prior.png", bytes = bytes))
        val draft = fixture(3, Scan(31, "New.png", bytes = bytes))
        val impossible = Snapshot(draft.albums, draft.sources, listOf(draft.originals.single().copy(byteCount = 1)), draft.days)
        assertRefusal(OperationErrorCode.INTEGRITY_FAILED) { plan(selected, impossible) }
    }

    @Test fun appendRefusesACandidateOneByteOverTheDistinctOriginalBudget() {
        val selected = selectedWith8100MiBOfDistinctOriginals()
        val draft = fixture(3, Scan(31, "New.png", byteCount = 92 * MIB + 1))
        assertRefusal(OperationErrorCode.RESOURCE_LIMIT) {
            plan(selected, draft, Target(DocumentId(id(2)), 7))
        }
    }

    @Test fun admitsExactlyEightGiBWithoutCountingASharedObjectTwice() {
        val selected = selectedWith8100MiBOfDistinctOriginals()
        val draft = fixture(3, Scan(31, "New.png", byteCount = 92 * MIB),
            Scan(32, "Shared.png", bytes = "1000".encodeToByteArray(), byteCount = 100 * MIB))
        val result = plan(selected, draft)
        assertEquals(83, result.snapshot.originals.size)
        assertEquals(listOf(id(31), id(32)), result.addedPages.map { it.value })
    }

    // Only the metadata declares large extents; each synthetic digest comes from a few bytes.
    private fun selectedWith8100MiBOfDistinctOriginals() =
        fixture(2, *Array(81) { Scan(it + 1_000, "Retained $it.png", byteCount = 100 * MIB) })

    private fun assertPagePreserved(prior: Page, candidate: Page) {
        assertEquals(prior.row, candidate.row)
        assertEquals(prior.filename, candidate.filename)
        assertEquals(prior.revisionCount, candidate.revisionCount)
        for ((a, b) in prior.revisions.zip(candidate.revisions)) {
            assertArrayEquals(a.canonicalRecipe, b.canonicalRecipe)
            assertEquals(a, b.copy(canonicalRecipe = a.canonicalRecipe))
        }
        assertEquals(prior.savedOcr?.producerId, candidate.savedOcr?.producerId)
        assertEquals(prior.savedOcr?.intent, candidate.savedOcr?.intent)
        assertEquals(prior.savedOcr?.text?.value, candidate.savedOcr?.text?.value)
        assertEquals(prior.savedOcr?.attempt, candidate.savedOcr?.attempt)
    }

    private fun plan(selected: Snapshot, draft: Snapshot, target: Target? = null) =
        SelectedAtelierAcquisitionPlan.plan(TransactionId(id(999)), selected, draft, target)

    private fun assertRefusal(code: OperationErrorCode, block: () -> Unit) {
        val failure = assertThrows(RepositoryFailure::class.java) { block() }
        assertEquals(code, failure.error.code)
    }

    private data class Scan(
        val key: Int, val name: String, val withHistory: Boolean = false, val removed: Boolean = false,
        val bytes: ByteArray = key.toString().encodeToByteArray(), val byteCount: Long = bytes.size.toLong(),
    )

    private fun fixture(album: Int, vararg scans: Scan): Snapshot {
        val document = DocumentRow(id(album), "Same title", 7, "ACTIVE", 0, album.toLong(), null)
        var index = 0
        val pages = scans.map { scan ->
            val page = id(scan.key)
            val source = id(100 + scan.key)
            val recipe = Recipe(1, GeometryRecipe.None(binding))
            val revision = RecipeRevisionRow(page, 1L, source, 1, RecipeCodec.encode(recipe), RecipeCodec.hash(recipe), null, 9)
            val history = if (!scan.withHistory) listOf(revision) else listOf(revision, revision.copy(recipeRevision = 2, parentRevision = 1))
            val current = history.last()
            val ocr = if (!scan.withHistory) null else LibrarySavedOcr(JobId(id(400 + scan.key)),
                OcrJobInput(DocumentId(document.documentId), OcrInput(page, current.recipeRevision, binding.sourcePixelHash),
                    SourceId(source), current.recipeSha256, 4, config), OcrText("  Exact text\r\n"), 2, 10, 11)
            Page(PageRow(page, document.documentId, source, current.recipeRevision, if (scan.removed) "REMOVED" else "ACTIVE",
                if (scan.removed) null else index++, if (scan.removed) 20L else null, 9), scan.name, history, ocr)
        }
        val noUndo = Album(document, pages)
        val undo = pages.firstOrNull { it.revisionCount > 1 }?.let { page ->
            val row = page.row
            fun state(revision: Long) = LibraryUndoCodec.encodeRecipe(listOf(RecipePointer(row.pageId, row.sourceId, revision)))
            PortableUndoEntry.Owners(noUndo).admit(
                UndoEntryRow(id(album + 500), document.documentId, state(1), state(2), "RECIPE_EDIT", 6, 30, "AVAILABLE"),
            )
        }
        val originals = scans.map {
            val blob = id(200 + it.key)
            val bytes = objectId(it.bytes)
            SourceBlobRow(blob, bytes.sha256, it.byteCount, "image/png", 3, 2, "sources/$blob/original.bin",
                "READY", 1, id(300 + it.key), 8)
        }
        val sources = scans.map { SourceRow(id(100 + it.key), id(200 + it.key), binding.sourcePixelHash,
            3, 2, 1, binding.orientationColorConversionVersion, null, 2, "READY", 8) }
        return Snapshot(listOf(Album(document, pages, listOfNotNull(undo))), sources, originals,
            originals.map { SourceCaptureDayRow(it.sourceBlobId, it.byteSha256, 10) })
    }

    private fun combine(vararg catalogs: Snapshot) = Snapshot(catalogs.flatMap { it.albums }, catalogs.flatMap { it.sources },
        catalogs.flatMap { it.originals }, catalogs.flatMap { it.days })

    private fun objectId(bytes: ByteArray) = ObjectId(MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }, bytes.size.toLong())

    private companion object {
        const val MIB = 1024L * 1024
        fun id(n: Int) = "00000000-0000-4000-8000-%012d".format(n)
        val binding = SourceBinding("a".repeat(64), PixelSize(3, 2), "fixture-normalization")
        val config = OcrConfiguration("fixture-ocr", 1, OcrLayout.SPARSE_TEXT,
            OcrLanguagePacks(listOf(OcrLanguagePack("eng", "b".repeat(64)))))
    }
}
