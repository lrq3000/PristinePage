package app.pristinepage.data

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.data.files.SourceInspector
import app.pristinepage.data.library.ActiveLibraryFence
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.library.LibraryFolderGrantRecord
import app.pristinepage.data.library.LibraryGeneration
import app.pristinepage.data.library.LibraryNamedPublication.FileProof
import app.pristinepage.data.library.LibraryObjectTransfer.ObjectId
import app.pristinepage.data.library.LocalLibraryDirectory
import app.pristinepage.data.library.LocalLibraryRecipeEditJournal
import app.pristinepage.data.library.LocalLibrarySettingsBootstrap
import app.pristinepage.data.library.LocalSelectedLibraryAuthority.Selected.Folder
import app.pristinepage.data.library.RoomLibraryCatalogReader
import app.pristinepage.data.library.RoomLibraryCatalogStage
import app.pristinepage.data.library.RoomLibrarySavedCatalog
import app.pristinepage.data.library.RoomSelectedAtelierAcquisitionStage
import app.pristinepage.data.library.SelectedAtelierDraftStore
import app.pristinepage.data.library.androidRecipeAttempts
import app.pristinepage.data.library.androidRecipeEditJournal
import app.pristinepage.data.library.backupSha256
import app.pristinepage.data.library.fingerprintClosedLibraryCatalog
import app.pristinepage.data.library.verifyStagedProjection
import app.pristinepage.data.library.withSelectedLibraryWriteLane
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.IngestResult
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceInspection
import app.pristinepage.data.model.TransactionId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.RecipeAdmission
import app.pristinepage.data.repository.SourceInput
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectedAtelierCopyAdmissionTest {
    @Test fun cameraReservationSucceedsAfterSixteenPublishedCopies() = inFixture {
        val first = save((1..8).toList())
        val second = save((9..16).toList())
        val saved = evidence()
        assertEquals(16, (first + second).distinct().size)
        assertEquals(16, destination.rootPath.resolve("objects").toFile().listFiles()!!.size)

        withDrafts { scope ->
            val draft = scope.create("Next scan")
            val camera = scope.reserve(draft, camera = true)
            assertEquals(camera.batch, scope.refresh(draft).pending)
        }

        assertEquals(saved, evidence())
    }

    @Test fun anArchivedAbandonedOriginalStillConsumesOneCopy() = inFixture {
        withDrafts { scope -> scope.abandon(acquire(scope, listOf(1))) }
        save(listOf(2))
        val saved = evidence()
        val (draft, issued) = withDrafts { scope ->
            scope.abandon(acquire(scope, (3..10).toList()))
            val draft = scope.create("Remaining capacity")
            draft to scope.reserve(draft)
        }
        val refusal = runCatching {
            withDrafts { scope -> deliver(scope, issued, (11..18).toList()) }
        }.exceptionOrNull()
        assertEquals("draft_staging_full", (refusal as? RepositoryFailure)?.error?.safeMessageKey)
        withDrafts { scope ->
            val reopened = checkNotNull(scope.pending())
            assertEquals(draft.id, reopened.id)
            assertEquals(issued.batch, reopened.pending)
            val cleared = scope.abandonBatch(reopened, issued.batch)
            val smaller = scope.reserve(cleared)
            assertEquals(7, deliver(scope, smaller, (11..17).toList()).pages.size)
        }
        assertEquals(saved, evidence())
    }

    @Test fun changedOriginalOrSealWithTheSameExtentAndTimestampRefusesAnotherReservation() = inFixture {
        save(listOf(1))
        val leaves = history.walkTopDown().filter { it.name == "original.bin" || it.name == "seal.json" }.toList()
        assertEquals(2, leaves.size)
        withDrafts { it.create("Next scan") }
        for (leaf in leaves) {
            val original = leaf.readBytes()
            val modified = Files.getLastModifiedTime(leaf.toPath())
            val changed = original.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            leaf.writeBytes(changed)
            Files.setLastModifiedTime(leaf.toPath(), modified)
            assertEquals(modified, Files.getLastModifiedTime(leaf.toPath()))
            assertEquals(original.size.toLong(), leaf.length())
            val refusal = runCatching {
                withDrafts { it.reserve(checkNotNull(it.pending()), camera = true) }
            }.exceptionOrNull()
            assertEquals("selected_atelier_storage_unavailable", (refusal as? RepositoryFailure)?.error?.safeMessageKey)
            assertArrayEquals(changed, leaf.readBytes())
            withDrafts { assertNull(checkNotNull(it.pending()).pending) }
            leaf.writeBytes(original)
            Files.setLastModifiedTime(leaf.toPath(), modified)
        }
    }

    @Test fun alteredClosedCatalogCannotUndercountAnArchive() = inFixture {
        assertCatalogMismatchRefusesAdmission(legacy = false)
    }

    @Test fun alteredClosedCatalogCannotUndercountALegacyArchive() = inFixture {
        assertCatalogMismatchRefusesAdmission(legacy = true)
    }

    private suspend fun Fixture.assertCatalogMismatchRefusesAdmission(legacy: Boolean) {
        save(listOf(1))
        if (legacy) {
            // Encode the historical v1 envelope around the same genuine receipt; it carries no node checkpoint.
            val seal = history.walkTopDown().single { it.name == "draft-settlement.seal" }
            val fields = seal.readLines(Charsets.US_ASCII)
            assertEquals(5, fields.size)
            assertEquals("pristinepage-selected-atelier-archived-v2", fields.first())
            seal.writeText((listOf("pristinepage-selected-atelier-archived-v1") + fields.subList(1, 4))
                .joinToString("\n", postfix = "\n"), Charsets.US_ASCII)
            withDrafts { scope ->
                val control = scope.create("Legacy archive control")
                val issued = scope.reserve(control, camera = true)
                scope.abandon(scope.abandonBatch(control, issued.batch))
            }
        }
        val catalog = history.walkTopDown().single { it.name == "atelier.sqlite" }
        val database = drafts.openRoom(catalog.toPath(), create = false)
        try {
            val sql = database.openHelper.writableDatabase
            sql.query("PRAGMA journal_mode=DELETE").use { assertTrue(it.moveToFirst()); assertEquals("delete", it.getString(0)) }
            sql.execSQL("DELETE FROM FileTransaction")
        } finally { database.close() }
        Files.setLastModifiedTime(catalog.toPath(), FileTime.fromMillis(1_500_000_000_000))
        reader.read(catalog) { sql ->
            sql.rawQuery("SELECT count(*) FROM FileTransaction", null).use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        }
        val before = evidence()
        val refusal = runCatching {
            withDrafts { scope -> scope.reserve(scope.create("Next scan"), camera = true) }
        }.exceptionOrNull()
        assertEquals("selected_atelier_storage_unavailable", (refusal as? RepositoryFailure)?.error?.safeMessageKey)
        assertEquals(before, evidence())
        withDrafts { assertNull(checkNotNull(it.pending()).pending) }
    }

    companion object {
        internal fun inFixture(block: suspend Fixture.() -> Unit) = runBlocking(Dispatchers.IO) {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
            val root = Files.createTempDirectory(app.cacheDir.toPath(), "selected-copy-admission-").toFile()
            try {
                val fixture = Fixture(root)
                fixture.initialize()
                fixture.block()
            } finally { assertTrue(root.deleteRecursively()); assertFalse(root.exists()) }
        }
    }

    internal class Fixture(root: File) {
        private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        private val files = File(root, "private").apply { check(mkdir()) }.canonicalFile
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = files
        }
        val history = File(files, "library-selected-atelier-acknowledged-v1")
        val destination = LocalLibraryDirectory(File(root, "published").apply { check(mkdir()) }.canonicalFile)
        val reader = RoomLibraryCatalogReader(context, RoomLibraryCatalogReader.MAX_PORTABLE_BYTES)
        val provider = SourceInput { byteArrayOf(it.substringAfterLast('/').toInt().toByte(), 40, 43).inputStream() }
        val inspector = SourceInspector { _, _ ->
            SourceInspection("image/png", PixelSize(2, 2), PixelSize(2, 2), 1, null, "fixture", "c".repeat(64))
        }
        val admission = RecipeAdmission { _, _ -> null }
        val drafts = SelectedAtelierDraftStore(context, provider, inspector, admission)
        val renderer = object : RenderCoordinator {
            override suspend fun render(request: RenderRequest): RenderResult {
                val (width, height) = request.output.size
                return RenderResult(request, RenderStatus.OK, RgbImage(width, height, width * 3, ByteArray(width * height * 3)),
                    emptyList(), emptyList())
            }
        }
        private val authority = LocalLibrarySettingsBootstrap(files).open()
        private var baseline = RoomLibrarySavedCatalog.Snapshot(emptyList(), emptyList(), emptyList(), emptyList())
        val selected: Folder get() = authority.read() as Folder

        suspend fun initialize() {
            val opening = File(files, "initial.sqlite")
            val schema = RoomLibraryCatalogStage(context).write(baseline, opening)
            val generation = LibraryGeneration(uuid(), uuid(), null, schema, fingerprintClosedLibraryCatalog(opening) {})
            destination.createCatalog(generation) { output -> opening.inputStream().use { it.copyTo(output) } }
            destination.createMarker(generation, generation.encode())
            val grant = LibraryFolderGrantRecord(uuid(), "content://com.android.externalstorage.documents/tree/primary%3ASelectedFixture", 3)
            val old = checkNotNull(authority.read()).selection
            val next = ActiveLibraryFence.Selection(ActiveLibraryFence.Location.Folder(grant.grantId, generation.id),
                ActiveLibraryFence.Identity(generation.libraryId, old.identity.activation + 1))
            authority.chooseFolder(old, next, grant, generation)
        }

        suspend fun <T> withDrafts(block: suspend (SelectedAtelierDraftStore.Scope) -> T): T {
            val selection = selected
            val identity = selection.selection.identity
            val activation = LibraryActivation(identity.libraryId, identity.activation)
            return checkNotNull(drafts.use(activation, selection.expectedGeneration.id, createIfMissing = true) { block(it) })
        }

        suspend fun deliver(scope: SelectedAtelierDraftStore.Scope, issued: SelectedAtelierDraftStore.IssuedAcquisition,
                            inputs: List<Int>): AtelierDraftView = scope.deliver(issued) { selections, sources, _ ->
            val references = inputs.map { "content://synthetic/$it" }
            val batch = selections.prepareSelection(issued.batch, references)
            for ((reference, child) in references.zip(batch.childIds)) {
                assertTrue(sources.ingestBoundProvider(reference, child) is IngestResult.Committed)
            }
        }

        suspend fun acquire(scope: SelectedAtelierDraftStore.Scope, inputs: List<Int>): AtelierDraftView {
            val draft = scope.create("Synthetic album")
            return deliver(scope, scope.reserve(draft), inputs)
        }

        suspend fun review(inputs: List<Int>): Pair<AtelierDraftView, List<EditablePage>> = withDrafts { scope ->
            val editing = scope.finish(acquire(scope, inputs))
            val selected = editing.pages.first().pageId
            val review = scope.navigate(scope.navigate(editing, selected, 1), selected, 2)
            review to review.pages.map { scope.load(review, it.pageId) }
        }

        /** The local closed-catalog target substitutes only for DocumentsUI/SAF. Ingest, receipt writers, adoption, archival and capacity use production code. */
        suspend fun save(inputs: List<Int>): List<String> {
            val (view, pages) = review(inputs)
            val issuing = selected
            val predecessor = issuing.expectedGeneration
            val attempts = androidRecipeAttempts(files.toPath()) {}
            withSelectedLibraryWriteLane(files.toPath()) { lease ->
                val intent = checkNotNull(drafts.withFrozenDraft(issuing, view, pages, { renderer }) { frozen ->
                    val attempt = attempts.requireNew(view.id)
                    Files.createDirectories(attempt)
                    val file = attempt.resolve("catalog.sqlite").toFile()
                    val candidate = RoomSelectedAtelierAcquisitionStage(context).stage(TransactionId(view.id), baseline,
                        frozen.snapshot, null, file, {}, destination::open, { frozen.openOriginal(it.value) })
                    assertEquals(view.pages.map { it.pageId }, candidate.addedPages)
                    val successor = LibraryGeneration(predecessor.libraryId, view.id, predecessor.id, candidate.schema, candidate.catalog)
                    val intent = LocalLibraryRecipeEditJournal.Intent(issuing, "b".repeat(64), successor,
                        LocalLibraryRecipeEditJournal.AcquisitionProof(view.id, frozen.receipt.generation,
                            frozen.reviewSha256, candidate.missingOriginals.keys))
                    val live = androidRecipeEditJournal(attempt.toFile()).start(intent) {}
                    val spends = live.acquisitionMoveAuthorization()
                    LocalLibraryDirectory(files).spendCatalogRevision(predecessor, successor) {}
                    var leaf = 0
                    fun spend(name: String, objectId: ObjectId) = spends.consume(backupSha256(name.toByteArray(Charsets.US_ASCII)),
                        "d".repeat(64), FileProof("4:${++leaf}", objectId.sha256, objectId.byteCount))
                    candidate.missingOriginals.forEach { (id, blob) ->
                        spend("objects/${id.sha256}", id)
                        destination.create(id) { output -> frozen.openOriginal(blob.value).use { it.copyTo(output) } }
                        assertEquals(id.sha256, destination.open(id)!!.use { backupSha256(it.readBytes()) })
                    }
                    spend(successor.catalogPath, successor.catalog)
                    destination.createCatalog(successor) { output -> file.inputStream().use { it.copyTo(output) } }
                    val marker = successor.encode()
                    spend("generations/${successor.id}.complete", ObjectId(backupSha256(marker), marker.size.toLong()))
                    destination.createMarker(successor, marker)
                    assertEquals(successor, destination.readTip())
                    val reopened = File(files, "reopen-${view.id}.sqlite")
                    destination.openCatalog(successor)!!.use { input -> reopened.outputStream().use { input.copyTo(it) } }
                    assertEquals(successor.catalog, fingerprintClosedLibraryCatalog(reopened) {})
                    reader.verifyStagedProjection(reopened, candidate.snapshot) {}
                    live.recordAfterProviderClosure(successor)
                    baseline = candidate.snapshot
                    intent
                })
                val adopted = authority.advanceVerifiedFolderGeneration(issuing, intent.successor) {
                    assertEquals(intent.successor, destination.readTip())
                }
                assertTrue(attempts.settleRecordedAdoption(intent, adopted, authority::read) { lease.requireCurrent(files.toPath()) })
                fun terminal() = attempts.requireTerminalAcquisition(intent, adopted) { assertEquals(adopted, authority.read()) }
                SelectedAtelierDraftStore.settleAdopted(context, issuing, adopted, terminal(), lease, ::terminal, archivedOnly = false)
            }
            return view.pages.map { it.pageId.value }
        }

        fun evidence(): Map<Path, String> = listOf(history, File(files, "catalog-recipe-acknowledged-v1"), destination.rootPath.toFile())
            .flatMap { tree ->
                tree.walkTopDown().filter { it.isFile && !it.name.endsWith(".lock") }.map {
                    it.toPath() to backupSha256(it.readBytes())
                }.toList()
            }.toMap()

        private fun uuid() = UUID.randomUUID().toString()
    }
}
