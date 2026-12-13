package app.pristinepage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.Process
import android.util.Log
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pristinepage.capture.AtelierCaptureScreen
import app.pristinepage.capture.AtelierCaptureViewModel
import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.core.ocr.OcrConfiguration
import app.pristinepage.core.ocr.OcrLayout
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentMutationResult
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.SavedOcrWork
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.image.BundledOcrRuntime
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.library.LibraryPhotoResult
import app.pristinepage.ocr.makePage
import app.pristinepage.testing.LibraryInterruptionPickerActivity
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val REUSE_WITNESS_TAG = "PristineReuseWitness"
private val REUSE_SHA256 = Regex("[a-f0-9]{64}")

private fun reuseSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/** The exact production configuration, encoded explicitly; no data-class toString enters evidence. */
private fun reuseConfigurationCanonical(configuration: OcrConfiguration): String = buildString {
    append("reuse-ocr-config-v1|")
    append(configuration.engineId).append('|')
    append(configuration.engineVersion).append('|')
    append(configuration.layout.name).append('|')
    val packs = configuration.languagePacks?.ordered.orEmpty()
    append(packs.size)
    for (pack in packs) append('|').append(pack.code).append(':').append(pack.sha256)
}

private fun reuseConfigurationDigest(configuration: OcrConfiguration): String =
    reuseSha256(reuseConfigurationCanonical(configuration).toByteArray(Charsets.UTF_8))

private fun reuseLook(look: EditorLookCard?): String = look?.id ?: "none"

/** Binds the host handoff to every durable identity, not just an arbitrary collection of IDs. */
private fun reuseHandoffDigest(
    runId: String, document: DocumentId, page: PageId, source: SourceId, sourceHash: String,
    revision: Long, recipeHash: String, job: String, generation: Long, inputDigest: String,
    configDigest: String, priorCorrection: String, documentRevision: Long, previousPid: Int,
): String = reuseSha256(listOf(
    "reuse-handoff-v1", runId, document.value, page.value, source.value, sourceHash,
    revision.toString(), recipeHash, job, generation.toString(), inputDigest, configDigest,
    priorCorrection, documentRevision.toString(), previousPid.toString(),
).joinToString("|").toByteArray(Charsets.UTF_8))

private fun reuseFixture(context: Context, word: String): Pair<File, String> {
    val directory = File(context.cacheDir, "editor-journey-fixtures")
    check(directory.isDirectory || directory.mkdirs()) { "Synthetic fixture directory unavailable" }
    val id = UUID.randomUUID().toString()
    val file = File(directory, "$id.png")
    try {
        makePage(file, word)
        check(file.isFile && file.length() in 1..1_048_576L) { "Synthetic fixture was not written safely" }
    } catch (failure: Throwable) {
        file.delete()
        throw failure
    }
    return file to "content://${context.packageName}.editor-fixtures/$id"
}

private fun reuseTap(compose: ComposeTestRule, tag: String) {
    compose.onNodeWithTag(tag).assertIsEnabled().performClick()
}

private fun reuseAwaitWizard(compose: ComposeTestRule, owner: AtelierCaptureViewModel, step: Int) {
    compose.waitUntil(20_000) {
        owner.state.value.let { it.draft?.step == step && it.editor?.state?.value?.loading == false }
    }
}

private fun reuseIsTargeted(arguments: Bundle, phase: String, className: String): Boolean {
    val requested = arguments.getString("reusePhase")
    if (requested == phase) return true
    if (requested != null) return false
    val filter = arguments.getString("class").orEmpty()
    check(!filter.contains(className)) {
        "Explicitly targeted $className requires reusePhase=$phase; refusing to skip an indistinguishable synthetic setup"
    }
    return false
}

private fun reuseOwner(
    compose: ComposeTestRule,
    activity: LibraryInterruptionPickerActivity,
    app: PristinePageApplication,
    models: ViewModelStore,
): AtelierCaptureViewModel {
    val services = app.services
    return compose.runOnUiThread {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AtelierCaptureViewModel(
                    activity.applicationContext,
                    services,
                    onPagesSaved = { _, _, _ -> },
                    automaticRecipes = app.automaticRecipes,
                ) as T
        }
        ViewModelProvider(models, factory)[AtelierCaptureViewModel::class.java]
    }
}

private suspend fun reuseOpen(
    compose: ComposeTestRule,
    owner: AtelierCaptureViewModel,
    graph: ApplicationImports,
    title: String,
): AtelierDraftView {
    compose.runOnUiThread { owner.open(graph.activation, title, null) }
    withTimeout(20_000) { owner.state.first { it.open && !it.busy && it.draft != null } }
    check(!owner.state.value.selectedFolder) { "This witness must use the Default guided path" }
    check(!owner.state.value.resumeChoice) { "A retained draft makes the synthetic setup ambiguous" }
    val draft = checkNotNull(owner.state.value.draft)
    check(draft.pages.isEmpty()) { "The synthetic draft must start empty" }
    check(draft.pending == null) { "The synthetic draft already has a pending import" }
    return draft
}

/** Deliver before the real Screen exists; its request effect would otherwise claim and launch the system picker. */
private suspend fun reuseDeliver(
    compose: ComposeTestRule,
    owner: AtelierCaptureViewModel,
    uri: String,
    expectedDraft: AtelierDraftView,
): DocumentPage {
    compose.runOnUiThread { owner.reserve(PhotoImportKind.GALLERY) }
    withTimeout(20_000) {
        owner.state.first { !it.busy && it.request != null && it.draft?.id == expectedDraft.id }
    }
    val request = checkNotNull(owner.state.value.request) { "No settled guided import request" }
    compose.runOnUiThread {
        check(owner.claim(request)) { "The isolated host did not claim its settled request" }
        check(owner.delivered(request, LibraryPhotoResult.Selected(listOf(uri), 0))) {
            "The isolated host did not deliver its settled request"
        }
    }
    withTimeout(30_000) {
        owner.state.first { state ->
            !state.busy && state.request == null && state.error == null &&
                state.draft?.let { it.id == expectedDraft.id && it.pending == null && it.pages.size == 1 } == true
        }
    }
    val member = checkNotNull(owner.state.value.draft).pages.single()
    check(member.recipeRevision >= 1) { "The delivered member has no recipe revision" }
    check(owner.state.value.importIssues.isEmpty()) {
        "Import issues: ${owner.state.value.importIssues.map { it.error?.safeMessageKey }}"
    }
    return member
}

private suspend fun reuseAbandonIfSafe(
    compose: ComposeTestRule,
    owner: AtelierCaptureViewModel?,
    opened: AtelierDraftView?,
    staged: DocumentPage?,
    owned: ReuseOwnedDocument?,
) {
    val live = owner ?: return
    val state = live.state.value
    if (!state.open) return
    check(opened != null) { "Refusing to abandon an open owner without its exact opened draft identity" }
    val draft = checkNotNull(state.draft) { "Refusing to abandon an open owner without a draft" }
    check(draft.id == opened.id && draft.target == null && !state.selectedFolder && !state.resumeChoice) {
        "Refusing to abandon a foreign or recovered draft"
    }
    check(state.request == null && draft.pending == null && !state.saveNeedsCheck && !state.photoNeedsRefresh && !state.busy) {
        "Refusing to abandon an unsettled or ambiguous draft"
    }
    check(state.editor?.state?.value?.saving != true) { "Refusing to abandon a saving editor" }
    if (staged != null) {
        check(draft.pages.size == 1 && draft.pages.single().pageId == staged.pageId && draft.pages.single().sourceId == staged.sourceId) {
            "Refusing to abandon an unexpected draft membership"
        }
    } else {
        check(draft.pages.isEmpty()) { "Refusing to abandon an unexplained nonempty draft" }
    }
    check(owned == null) { "Refusing to abandon an open draft after a synthetic album was saved" }
    compose.runOnUiThread { live.leave(abandon = true) }
    withTimeout(20_000) { live.state.first { !it.open && !it.busy } }
}

private fun reuseShowScreen(
    compose: ComposeTestRule,
    activity: LibraryInterruptionPickerActivity,
    owner: AtelierCaptureViewModel,
    app: PristinePageApplication,
    graph: ApplicationImports,
) {
    val services = app.services
    compose.runOnUiThread {
        activity.setContent {
            MaterialTheme {
                val state by owner.state.collectAsState()
                AtelierCaptureScreen(
                    state,
                    owner,
                    activity.activityResultRegistry,
                    false,
                    activity.window,
                    { services.originalDefaultAtelier(graph.activation, checkNotNull(state.draft), it, 1024) },
                    { services.originalDefaultAtelier(graph.activation, checkNotNull(state.draft), it, 224) },
                )
            }
        }
    }
}

private data class ReuseOcrJob(val job: String, val generation: Long, val inputDigest: String)

/** Read-only durable oracle. Read the row before advancing the cursor, unlike the rejected private v2. */
private suspend fun readReuseJob(context: Context, page: PageId): ReuseOcrJob = withContext(Dispatchers.IO) {
    val path = context.getDatabasePath("pristinepage.db").path
    SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
        database.rawQuery(
            "SELECT jobId, generation, inputSha256 FROM OcrPageWork WHERE pageId=?",
            arrayOf(page.value),
        ).use { rows ->
            check(rows.count == 1) { "Expected one durable OCR job for $page, found ${rows.count}" }
            check(rows.moveToFirst()) { "No durable OCR job for $page" }
            val proof = ReuseOcrJob(
                checkNotNull(rows.getString(0)) { "Empty durable OCR job id" },
                rows.getLong(1),
                checkNotNull(rows.getString(2)) { "Empty durable OCR input digest" },
            )
            check(!rows.moveToNext()) { "Multiple durable OCR jobs for $page" }
            proof
        }
    }
}

/**
 * Queue one real generation through the application store and prove its exact identity. No worker, WorkManager or
 * signal is invoked, so the row stays QUEUED unless something outside this witness consumes it.
 */
private suspend fun reuseQueueSentinel(
    app: PristinePageApplication,
    graph: ApplicationImports,
    document: DocumentId,
    page: PageId,
): Pair<ReuseOcrJob, String> {
    val runtime = checkNotNull(BundledOcrRuntime.open(app, ImageAllocationBudget(32L * 1024 * 1024))) {
        "Bundled OCR runtime unavailable"
    }
    val configuration = checkNotNull(runtime.configurationFor(listOf("eng"), OcrLayout.AUTOMATIC)) {
        "No verified eng OCR configuration"
    }
    check(configuration.engineId == "tesseract-android") { "Unexpected OCR engine ${configuration.engineId}" }
    check(configuration.languagePacks != null) { "The production OCR configuration has no installed packs" }
    val target = checkNotNull(graph.store.savedOcr.reconcilePage(document, page, configuration)) {
        "The saved page did not admit a durable OCR job"
    }
    val status = checkNotNull(graph.store.savedOcr.readStatus(document, page)) { "No durable OCR status" }
    assertEquals(SavedOcrWork.PagePhase.QUEUED, status.phase)
    val digest = reuseConfigurationDigest(configuration)
    assertEquals(digest, reuseConfigurationDigest(checkNotNull(status.configurationOrNull) {
        "The queued OCR row has no configuration"
    }))
    val proof = readReuseJob(app, target.page)
    assertEquals(target.job.value, proof.job)
    check(proof.generation > 0) { "The queued OCR generation is not positive" }
    check(REUSE_SHA256.matches(proof.inputDigest)) { "The queued OCR input digest is not SHA-256" }
    return proof to digest
}

private data class ReuseOwnedDocument(
    val title: String, val document: DocumentId, val documentRevision: Long,
    val page: PageId, val source: SourceId, val recipeRevision: Long,
    val recipeHash: String, val sourceHash: String,
)

private fun reuseOwnedDocument(
    title: String, overview: DocumentOverview, page: EditablePage, sourceHash: String,
): ReuseOwnedDocument {
    check(overview.document.title == title) { "Synthetic album title changed" }
    check(overview.pages.size == 1) { "Synthetic album must have exactly one page" }
    val listed = overview.pages.single()
    check(listed.pageId == page.pageId && listed.sourceId == page.sourceId && listed.recipeRevision == page.recipeRevision) {
        "Synthetic album membership or revision changed"
    }
    check(page.recipeRevision > 0 && REUSE_SHA256.matches(page.recipeHash) && REUSE_SHA256.matches(sourceHash)) {
        "Synthetic page recipe or source hash is invalid"
    }
    return ReuseOwnedDocument(title, overview.document.documentId, overview.document.documentRevision,
        page.pageId, page.sourceId, page.recipeRevision, page.recipeHash, sourceHash)
}

private suspend fun verifyReuseOwnership(graph: ApplicationImports, owned: ReuseOwnedDocument, overview: DocumentOverview) {
    check(overview.document.documentId == owned.document) { "Synthetic document identity changed" }
    check(overview.document.title == owned.title) { "Synthetic document title changed" }
    check(overview.document.documentRevision == owned.documentRevision) { "Synthetic document revision changed" }
    check(overview.pages.size == 1) { "Synthetic document membership changed" }
    val listed = overview.pages.single()
    check(listed.pageId == owned.page && listed.sourceId == owned.source && listed.recipeRevision == owned.recipeRevision) {
        "Synthetic page membership or revision changed"
    }
    val page = graph.store.editablePages.load(owned.document, owned.page)
    check(page.sourceId == owned.source && page.recipeRevision == owned.recipeRevision && page.recipeHash == owned.recipeHash) {
        "Synthetic page recipe changed"
    }
    check(reuseSha256(graph.store.committedSources.load(page.sourceId).file.readBytes()) == owned.sourceHash) {
        "Synthetic source bytes changed"
    }
}

private suspend fun deleteReuseDocument(graph: ApplicationImports, owned: ReuseOwnedDocument) {
    val overview = try {
        graph.store.catalog.load(owned.document)
    } catch (failure: RepositoryFailure) {
        if (failure.error.code == OperationErrorCode.SOURCE_UNAVAILABLE && failure.error.safeMessageKey == "document_unavailable") {
            check(graph.store.documents.readDocumentDeletion(owned.document) != null) {
                "Synthetic document ${owned.document} is absent without an exact deletion receipt"
            }
            return
        }
        throw failure
    }
    verifyReuseOwnership(graph, owned, overview)
    val review = graph.store.documents.prepareDocumentDeletion(owned.document, overview.document.documentRevision)
    val result = graph.store.documents.deleteDocument(owned.document, overview.document.documentRevision, review.confirmationId)
    check(result is DocumentMutationResult.Applied) { "Synthetic document deletion was not applied: $result" }
    check(graph.store.documents.readDocumentDeletion(owned.document, review.confirmationId) != null) {
        "Synthetic document deletion receipt is missing"
    }
    val absent = try {
        graph.store.catalog.load(owned.document)
        false
    } catch (failure: RepositoryFailure) {
        if (failure.error.code == OperationErrorCode.SOURCE_UNAVAILABLE && failure.error.safeMessageKey == "document_unavailable") true else throw failure
    }
    check(absent) { "Synthetic document is still readable after deletion" }
}

private suspend fun cleanupReuse(
    graph: ApplicationImports, fixture: File, documents: List<ReuseOwnedDocument>,
) {
    val failures = mutableListOf<Throwable>()
    for (document in documents.distinctBy { it.document }) {
        runCatching { deleteReuseDocument(graph, document) }.onFailure { failures.add(it) }
    }
    runCatching { if (fixture.exists()) check(fixture.delete()) { "Synthetic fixture cleanup failed" } }
        .onFailure { failures.add(it) }
    failures.firstOrNull()?.let { first ->
        failures.drop(1).forEach(first::addSuppressed)
        throw first
    }
}

/**
 * Phase one is targeted by `reusePhase=one`. It imports one synthetic page through the real Default guided owner,
 * applies a 180-degree page edit, deliberately chooses Gray, saves, and leaves the production preference and a real
 * QUEUED OCR generation for phase two.
 */
@RunWith(AndroidJUnit4::class)
class ReuseWitnessPhaseOneTest {
    @get:Rule val compose = createAndroidComposeRule<LibraryInterruptionPickerActivity>()

    @Test fun phaseOneLearnsGrayAndWritesQueuedHandoff() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        Assume.assumeTrue("Targeted phase-one handoff only", reuseIsTargeted(arguments, "one", "ReuseWitnessPhaseOneTest"))
        val runId = requireNotNull(arguments.getString("reuseRunId")) { "Targeted phase one requires reuseRunId" }
        require(UUID.fromString(runId).toString() == runId) { "reuseRunId must be a canonical UUID" }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as PristinePageApplication
        val previousCorrection = app.automaticRecipes.correction()
        check(previousCorrection != EditorLookCard.GRAY) {
            "Non-distinguishing synthetic setup: the durable Correction is already Gray"
        }
        val graph = app.services.imports()
        val priorId = reuseLook(previousCorrection)
        val title = "Reuse witness one $runId"
        val (fixtureFile, uri) = reuseFixture(context, "PHASEONE$runId")
        val fixtureHash = reuseSha256(fixtureFile.readBytes())
        val models = ViewModelStore()
        val activity = compose.activity
        var savedOwned: ReuseOwnedDocument? = null
        var owner: AtelierCaptureViewModel? = null
        var opened: AtelierDraftView? = null
        var stagedPage: DocumentPage? = null
        var completed = false
        var failure: Throwable? = null
        try {
            val created = reuseOwner(compose, activity, app, models)
            owner = created
            val openedDraft = reuseOpen(compose, created, graph, title)
            opened = openedDraft
            stagedPage = reuseDeliver(compose, created, uri, openedDraft)
            reuseShowScreen(compose, activity, created, app, graph)
            val owner = created

            reuseTap(compose, "atelier-review-import")
            reuseTap(compose, "atelier-finish-import")
            reuseAwaitWizard(compose, owner, 0)
            reuseTap(compose, "atelier-wizard-skip-frame")
            reuseTap(compose, "atelier-wizard-confirm-skip")
            reuseAwaitWizard(compose, owner, 1)

            // The page-specific edit is deliberately nondefault: two quarter turns.
            reuseTap(compose, "editor-rotate")
            reuseTap(compose, "editor-rotate")
            compose.waitUntil(10_000) {
                owner.state.value.editor?.state?.value?.draft?.geometry?.outputQuarterTurns == 2
            }
            reuseTap(compose, "atelier-wizard-next")
            reuseAwaitWizard(compose, owner, 2)

            compose.onNodeWithTag("editor-look-gray")
                .performScrollTo().assertIsDisplayed().assertIsEnabled().assertIsNotSelected()
            compose.onNodeWithTag("editor-look-gray").performClick().assertIsSelected()
            compose.onNodeWithTag("editor-look-natural").assertIsNotSelected()
            reuseTap(compose, "atelier-wizard-next")
            compose.waitUntil(30_000) { owner.state.value.saved != null }

            val document = checkNotNull(owner.state.value.saved)
            val overview = graph.store.catalog.load(document)
            assertEquals(title, overview.document.title)
            assertEquals(1, overview.pages.size)
            val page = overview.pages.single().pageId
            val saved = graph.store.editablePages.load(document, page)
            assertEquals(page, saved.pageId)
            val sourceHash = reuseSha256(graph.store.committedSources.load(saved.sourceId).file.readBytes())
            assertEquals("Saved source does not match the exact synthetic fixture bytes", fixtureHash, sourceHash)
            val documentRevision = overview.document.documentRevision
            savedOwned = reuseOwnedDocument(title, overview, saved, sourceHash)
            assertEquals(2, saved.recipe.geometry.outputQuarterTurns)
            assertEquals(BinaryRecipe.GrayscaleV1, saved.recipe.binary)
            assertEquals(EditorLookCard.GRAY, app.automaticRecipes.correction())

            val (proof, configHash) = reuseQueueSentinel(app, graph, document, page)
            val handoff = reuseHandoffDigest(
                runId, document, page, saved.sourceId, sourceHash, saved.recipeRevision, saved.recipeHash,
                proof.job, proof.generation, proof.inputDigest, configHash, priorId, documentRevision, Process.myPid(),
            )
            Log.i(REUSE_WITNESS_TAG, listOf(
                "phase1", runId, document.value, page.value, saved.sourceId.value, sourceHash,
                saved.recipeRevision.toString(), saved.recipeHash, proof.job, proof.generation.toString(),
                proof.inputDigest, configHash, priorId, documentRevision.toString(), Process.myPid().toString(), handoff,
            ).joinToString("|"))
            instrumentation.addResults(Bundle().apply {
                putString("reusePhase", "one")
                putString("reuseRunId", runId)
                putString("reuseDocument", document.value)
                putString("reusePage", page.value)
                putString("reuseSource", saved.sourceId.value)
                putString("reuseSourceHash", sourceHash)
                putString("reuseRecipeHash", saved.recipeHash)
                putLong("reuseRevision", saved.recipeRevision)
                putLong("reuseDocumentRevision", documentRevision)
                putString("reuseOcrJob", proof.job)
                putLong("reuseOcrGeneration", proof.generation)
                putString("reuseOcrInputDigest", proof.inputDigest)
                putString("reuseOcrConfigDigest", configHash)
                putString("reusePriorCorrection", priorId)
                putString("reuseHandoff", handoff)
                putInt("reusePreviousPid", Process.myPid())
            })
            completed = true
        } catch (caught: Throwable) {
            failure = caught
            throw caught
        } finally {
            val cleanup = runCatching {
                compose.runOnUiThread { activity.setContent {} }
                reuseAbandonIfSafe(compose, owner, opened, stagedPage, savedOwned)
                compose.runOnUiThread { models.clear() }
                cleanupReuse(graph, fixtureFile, if (completed) emptyList() else listOfNotNull(savedOwned))
            }
            val original = failure
            if (original == null) cleanup.getOrThrow() else cleanup.exceptionOrNull()?.let(original::addSuppressed)
        }
    }
}

/**
 * Phase two is targeted by `reusePhase=two` and must run in a new process after the host proved the phase-one PID
 * absent. It proves the durable preference, the exact first page and QUEUED OCR, then performs a fresh Default scan
 * with no look tap and a fresh rotation.
 */
@RunWith(AndroidJUnit4::class)
class ReuseWitnessPhaseTwoTest {
    @get:Rule val compose = createAndroidComposeRule<LibraryInterruptionPickerActivity>()

    @Test fun phaseTwoReusesGrayOnFreshPageAndPreservesFirst() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        Assume.assumeTrue("Targeted phase-two handoff only", reuseIsTargeted(arguments, "two", "ReuseWitnessPhaseTwoTest"))
        val runId = requireNotNull(arguments.getString("reuseRunId")) { "Targeted phase two requires reuseRunId" }
        require(UUID.fromString(runId).toString() == runId) { "reuseRunId must be a canonical UUID" }
        val previousPid = requireNotNull(arguments.getString("reusePreviousPid")?.toIntOrNull()) {
            "Targeted phase two requires reusePreviousPid"
        }
        require(previousPid > 0 && Process.myPid() != previousPid) {
            "Phase two must run in a fresh OS process; the host must verify the old PID is absent"
        }
        val document = DocumentId(requireNotNull(arguments.getString("reuseDocument")))
        val page = PageId(requireNotNull(arguments.getString("reusePage")))
        val sourceId = SourceId(requireNotNull(arguments.getString("reuseSource")))
        val sourceHash = requireNotNull(arguments.getString("reuseSourceHash")).also { require(REUSE_SHA256.matches(it)) }
        val recipeHash = requireNotNull(arguments.getString("reuseRecipeHash")).also { require(REUSE_SHA256.matches(it)) }
        val revision = requireNotNull(arguments.getString("reuseRevision")?.toLongOrNull()).also { require(it > 0) }
        val documentRevision = requireNotNull(arguments.getString("reuseDocumentRevision")?.toLongOrNull())
            .also { require(it > 0) }
        val expectedJob = requireNotNull(arguments.getString("reuseOcrJob"))
        val expectedGeneration = requireNotNull(arguments.getString("reuseOcrGeneration")?.toLongOrNull())
            .also { require(it > 0) }
        val expectedInput = requireNotNull(arguments.getString("reuseOcrInputDigest"))
            .also { require(REUSE_SHA256.matches(it)) }
        val expectedConfig = requireNotNull(arguments.getString("reuseOcrConfigDigest"))
            .also { require(REUSE_SHA256.matches(it)) }
        val priorCorrection = requireNotNull(arguments.getString("reusePriorCorrection"))
        check(priorCorrection != EditorLookCard.GRAY.id) { "The phase-one prior Correction was already Gray" }
        val handoff = requireNotNull(arguments.getString("reuseHandoff")).also { require(REUSE_SHA256.matches(it)) }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as PristinePageApplication
        val graph = app.services.imports()
        assertEquals(EditorLookCard.GRAY, app.automaticRecipes.correction())

        var firstOwned: ReuseOwnedDocument? = null
        val firstOverview = graph.store.catalog.load(document)
        assertEquals("Reuse witness one $runId", firstOverview.document.title)
        assertEquals(documentRevision, firstOverview.document.documentRevision)
        assertEquals(1, firstOverview.pages.size)
        val first = graph.store.editablePages.load(document, page)
        assertEquals(page, first.pageId)
        assertEquals(sourceId, first.sourceId)
        assertEquals(revision, first.recipeRevision)
        assertEquals(recipeHash, first.recipeHash)
        val firstSourceHash = reuseSha256(graph.store.committedSources.load(first.sourceId).file.readBytes())
        assertEquals(sourceHash, firstSourceHash)
        firstOwned = reuseOwnedDocument("Reuse witness one $runId", firstOverview, first, firstSourceHash)
        assertEquals(2, first.recipe.geometry.outputQuarterTurns)
        assertEquals(BinaryRecipe.GrayscaleV1, first.recipe.binary)

        val firstStatus = checkNotNull(graph.store.savedOcr.readStatus(document, page)) {
            "The durable OCR sentinel disappeared across the process boundary"
        }
        assertEquals(SavedOcrWork.PagePhase.QUEUED, firstStatus.phase)
        assertEquals(expectedConfig, reuseConfigurationDigest(checkNotNull(firstStatus.configurationOrNull)))
        val firstProof = readReuseJob(context, page)
        assertEquals(expectedJob, firstProof.job)
        assertEquals(expectedGeneration, firstProof.generation)
        assertEquals(expectedInput, firstProof.inputDigest)
        assertEquals(handoff, reuseHandoffDigest(
            runId, document, page, sourceId, sourceHash, revision, recipeHash, expectedJob, expectedGeneration,
            expectedInput, expectedConfig, priorCorrection, documentRevision, previousPid,
        ))

        val title = "Reuse witness two $runId"
        val (fixtureFile, uri) = reuseFixture(context, "PHASETWO$runId")
        val fixtureHash = reuseSha256(fixtureFile.readBytes())
        val models = ViewModelStore()
        val activity = compose.activity
        var secondOwned: ReuseOwnedDocument? = null
        var owner: AtelierCaptureViewModel? = null
        var opened: AtelierDraftView? = null
        var stagedPage: DocumentPage? = null
        var completed = false
        var failure: Throwable? = null
        try {
            val created = reuseOwner(compose, activity, app, models)
            owner = created
            val openedDraft = reuseOpen(compose, created, graph, title)
            opened = openedDraft
            stagedPage = reuseDeliver(compose, created, uri, openedDraft)
            reuseShowScreen(compose, activity, created, app, graph)
            val owner = created

            reuseTap(compose, "atelier-review-import")
            reuseTap(compose, "atelier-finish-import")
            reuseAwaitWizard(compose, owner, 0)
            reuseTap(compose, "atelier-wizard-skip-frame")
            reuseTap(compose, "atelier-wizard-confirm-skip")
            reuseAwaitWizard(compose, owner, 1)
            compose.waitUntil(10_000) {
                owner.state.value.editor?.state?.value?.draft?.geometry?.outputQuarterTurns == 0
            }
            reuseTap(compose, "atelier-wizard-next")
            reuseAwaitWizard(compose, owner, 2)

            // No look tap: the durable production Correction must already have selected Gray on this fresh page.
            compose.onNodeWithTag("editor-look-gray")
                .performScrollTo().assertIsDisplayed().assertIsEnabled().assertIsSelected()
            compose.onNodeWithTag("editor-look-natural").assertIsNotSelected()
            assertEquals(
                BinaryRecipe.GrayscaleV1,
                checkNotNull(owner.state.value.editor?.state?.value?.draft).binary,
            )
            reuseTap(compose, "atelier-wizard-next")
            compose.waitUntil(30_000) { owner.state.value.saved != null }

            val savedSecond = checkNotNull(owner.state.value.saved)
            assertNotEquals(document, savedSecond)
            val secondOverview = graph.store.catalog.load(savedSecond)
            assertEquals(title, secondOverview.document.title)
            assertEquals(1, secondOverview.pages.size)
            val secondPage = secondOverview.pages.single()
            val second = graph.store.editablePages.load(savedSecond, secondPage.pageId)
            val secondHash = reuseSha256(graph.store.committedSources.load(second.sourceId).file.readBytes())
            assertEquals("Saved second source does not match the exact synthetic fixture bytes", fixtureHash, secondHash)
            secondOwned = reuseOwnedDocument(title, secondOverview, second, secondHash)
            assertEquals(BinaryRecipe.GrayscaleV1, second.recipe.binary)
            assertEquals(0, second.recipe.geometry.outputQuarterTurns)
            assertNotEquals(sourceId, second.sourceId)
            assertNotEquals(sourceHash, secondHash)

            val firstAfter = graph.store.editablePages.load(document, page)
            assertEquals(first.pageId, firstAfter.pageId)
            assertEquals(first.recipeRevision, firstAfter.recipeRevision)
            assertEquals(first.recipeHash, firstAfter.recipeHash)
            assertEquals(first.sourceId, firstAfter.sourceId)
            val firstOverviewAfter = graph.store.catalog.load(document)
            assertEquals(documentRevision, firstOverviewAfter.document.documentRevision)
            assertEquals(1, firstOverviewAfter.pages.size)
            verifyReuseOwnership(graph, checkNotNull(firstOwned), firstOverviewAfter)
            val statusAfter = checkNotNull(graph.store.savedOcr.readStatus(document, page))
            assertEquals(SavedOcrWork.PagePhase.QUEUED, statusAfter.phase)
            assertEquals(expectedConfig, reuseConfigurationDigest(checkNotNull(statusAfter.configurationOrNull)))
            val proofAfter = readReuseJob(context, page)
            assertEquals(expectedJob, proofAfter.job)
            assertEquals(expectedGeneration, proofAfter.generation)
            assertEquals(expectedInput, proofAfter.inputDigest)
            assertEquals(EditorLookCard.GRAY, app.automaticRecipes.correction())

            Log.i(REUSE_WITNESS_TAG, listOf(
                "phase2", runId, document.value, page.value, sourceId.value, sourceHash,
                first.recipeRevision.toString(), first.recipeHash, savedSecond.value,
                secondPage.pageId.value, second.sourceId.value, Process.myPid().toString(),
            ).joinToString("|"))
            instrumentation.addResults(Bundle().apply {
                putString("reusePhase", "two")
                putString("reuseSecondDocument", savedSecond.value)
                putString("reuseSecondPage", secondPage.pageId.value)
                putString("reuseSecondSource", second.sourceId.value)
                putBoolean("reuseFirstUnchanged", true)
                putBoolean("reuseSecondGrayBeforeChoice", true)
                putBoolean("reuseFirstOcrQueued", true)
                putInt("reuseNewPid", Process.myPid())
            })
            completed = true
        } catch (caught: Throwable) {
            failure = caught
            throw caught
        } finally {
            val cleanup = runCatching {
                if (!completed) firstOwned?.let {
                    Log.w(REUSE_WITNESS_TAG, "phase2-preserved-first|${it.document.value}|${it.page.value}|${it.source.value}|${it.recipeRevision}|${it.recipeHash}|${it.sourceHash}")
                }
                compose.runOnUiThread { activity.setContent {} }
                reuseAbandonIfSafe(compose, owner, opened, stagedPage, secondOwned)
                compose.runOnUiThread { models.clear() }
                cleanupReuse(graph, fixtureFile, listOfNotNull(secondOwned))
                if (completed) deleteReuseDocument(graph, checkNotNull(firstOwned))
            }
            val original = failure
            if (original == null) cleanup.getOrThrow() else cleanup.exceptionOrNull()?.let(original::addSuppressed)
        }
    }
}
