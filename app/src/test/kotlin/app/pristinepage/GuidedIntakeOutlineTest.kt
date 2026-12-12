package app.pristinepage

import app.pristinepage.EditorAutomaticChoiceTest.PreferenceFile
import app.pristinepage.batch.BatchPreviewAnalyzer
import app.pristinepage.batch.OrientationMethod
import app.pristinepage.batch.OutlineMethod
import app.pristinepage.batch.RecipeCheckpoint
import app.pristinepage.core.image.RgbImage
import app.pristinepage.core.ocr.OcrError
import app.pristinepage.core.pipeline.PixelSize
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.AutomaticOrientationChoice
import app.pristinepage.core.recipe.AutomaticRecipe
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.core.recipe.SourceBinding
import app.pristinepage.capture.GuidedIntakeOwner
import app.pristinepage.capture.GuidedOutlineHint
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.DocumentPage
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.OperationError
import app.pristinepage.data.model.OperationErrorCode
import app.pristinepage.data.model.PageId
import app.pristinepage.data.model.RepositoryFailure
import app.pristinepage.data.model.SaveRecipeResult
import app.pristinepage.data.model.SourceId
import app.pristinepage.data.repository.AtelierDraftView
import app.pristinepage.data.repository.SavedOcrWork
import app.pristinepage.design.BatchMethodDefaultSettings
import app.pristinepage.design.CorrectionDefaultSettings
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorSession
import app.pristinepage.editor.GuidedEditorActions
import app.pristinepage.image.decode.ImageAllocationBudget
import app.pristinepage.ocr.SavedOcrScheduling
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuidedIntakeOutlineTest {
    private val size = PixelSize(320, 400)
    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"
    private val activation = LibraryActivation(id(52), 7)
    private fun page(number: Int, turns: Int = 0, sourceSize: PixelSize = size): EditablePage {
        val source = SourceBinding(number.toString().repeat(64), sourceSize, "guided-outline-fixture")
        val recipe = Recipe(geometry = GeometryRecipe.None(source, outputQuarterTurns = turns))
        return EditablePage(DocumentId(id(50)), 10, PageId(id(number)), SourceId(id(number + 20)), 1, RecipeCodec.hash(recipe), recipe)
    }

    private val edgesOnly = AutomaticRecipe.DEFAULT.withGeometry(AutomaticGeometryChoice.CLASSICAL_EDGES)
        .withOrientation(AutomaticOrientationChoice.EXIF_ONLY)

    private fun paperRaster(left: Int?): RgbImage {
        val pixels = ByteArray(size.width * size.height * 3) { 40 }
        if (left != null) {
            for (y in 42 until 352) for (x in left until left + 225) {
                val index = (y * size.width + x) * 3
                repeat(3) { pixels[index + it] = 230.toByte() }
            }
        }
        return RgbImage(size.width, size.height, size.width * 3, pixels)
    }

    private fun textPageOnDarkTable(sideways: Boolean): RgbImage {
        val width = if (sideways) 400 else 320
        val height = if (sideways) 320 else 400
        val pixels = ByteArray(width * height * 3) { 40 }
        for (y in 0 until 320) for (x in 0 until 240) {
            val line = (y - 40) / 28
            val ink = y in 40 until 300 && (y - 40) % 28 < 12 + (x / 3) % 3 && x in 60 until 210 - (line % 3) * 20
            val i = if (sideways) ((x + 40) * width + 359 - y) * 3 else ((y + 40) * width + x + 40) * 3
            repeat(3) { pixels[i + it] = if (ink) 0 else 255.toByte() }
        }
        return RgbImage(width, height, width * 3, pixels)
    }

    private inner class Intake(
        file: PreferenceFile, val target: DocumentId? = null, budgetBytes: Long = 32L * 1024 * 1024, fresh: Boolean = true,
    ) {
        val preferences = file.reopen()
        val owner = GuidedIntakeOwner(preferences).also { if (fresh) it.startFresh() }
        val wizard get() = checkNotNull(owner.defaults)
        val pages = linkedMapOf<PageId, EditablePage>()
        val sampled = mutableListOf<SourceId>()
        val checkpointed = mutableListOf<Pair<PageId, Recipe>>()
        val budget = ImageAllocationBudget(budgetBytes)
        var stalePreview = false
        var renderStatus = RenderStatus.OK
        var sourceRaster: ((EditablePage) -> RgbImage)? = null
        var checkpointResponse: ((EditablePage, Recipe) -> SaveRecipeResult?)? = null
        var generation = 2L
        val analyzer = BatchPreviewAnalyzer(render = { current, request ->
            assertEquals(current.sourceId.value, request.sourceId)
            assertEquals(current.pageId.value, request.pageId)
            assertEquals(current.recipe.geometry.source.sourcePixelHash, request.sourcePixelHash)
            sampled += current.sourceId
            val left = when (current.sourceId) { SourceId(id(21)) -> 28; SourceId(id(22)) -> 68; else -> null }
            RenderResult(if (stalePreview) request.copy(generation = request.generation + 1) else request,
                renderStatus, if (renderStatus == RenderStatus.OK) sourceRaster?.invoke(current) ?: paperRaster(left) else null,
                emptyList(), emptyList())
        }, guidedFrameBudget = budget)

        fun add(page: EditablePage) { pages[page.pageId] = page }

        fun view(): AtelierDraftView = AtelierDraftView(id(51), generation, target, true, 0, pages.keys.first(), null,
            pages.values.mapIndexed { index, page -> DocumentPage(page.pageId, page.sourceId, page.recipeRevision, index) })

        private fun checkpoint(old: EditablePage, recipe: Recipe): SaveRecipeResult {
            assertEquals(pages.getValue(old.pageId), old)
            checkpointed += old.pageId to recipe
            checkpointResponse?.invoke(old, recipe)?.let { return it }
            val next = old.copy(recipe = recipe, recipeHash = RecipeCodec.hash(recipe),
                recipeRevision = old.recipeRevision + 1, documentRevision = old.documentRevision + 1)
            add(next)
            return SaveRecipeResult.Saved(next.pageId, next.recipeRevision, next.documentRevision, next.recipeHash)
        }

        suspend fun finish(load: suspend (PageId) -> EditablePage = { pages.getValue(it) }): AtelierDraftView =
            owner.finish(activation, view(), load, RecipeCheckpoint { old, recipe -> checkpoint(old, recipe) },
                refresh = ::view, analyzer = analyzer)

        fun TestScope.editor(id: PageId, draft: AtelierDraftView = view(), allowCheckpoint: Boolean = false): EditorSession {
            val page = pages.getValue(id)
            return EditorSession(page.documentId.value, id.value, object : GuidedEditorActions {
                override val retainGuidedCorrection = owner.defaults != null && target == null && pages.size == 1
                override val initialGuidedCorrection = null
                override val allowAutomaticFrame = owner.frameGate(activation, draft)
                override suspend fun load(documentId: DocumentId, pageId: PageId) = pages.getValue(pageId)
                override suspend fun save(pageId: PageId, expectedRevision: Long, recipe: Recipe): SaveRecipeResult {
                    check(allowCheckpoint) { "Opening the editor must not checkpoint" }
                    val old = pages.getValue(pageId)
                    assertEquals(expectedRevision, old.recipeRevision)
                    return checkpoint(old, recipe)
                }
            }, object : RenderCoordinator {
                override suspend fun render(request: app.pristinepage.core.pipeline.RenderRequest): RenderResult {
                    val size = request.output.size
                    return RenderResult(request, RenderStatus.OK, RgbImage(size.width, size.height, size.width * 3,
                        ByteArray(size.width * size.height * 3)), emptyList(), emptyList())
                }
            }, this).also { runCurrent() }
        }

        suspend fun seedAsEditor(session: EditorSession, draft: AtelierDraftView = view()): GeometryRecipe {
            val state = session.state.value
            val page = checkNotNull(state.page)
            val frame = checkNotNull(state.draft).geometry
            if (session.maySeedGuidedFrame(page, frame, owner.correctionSeedRevision(activation, draft, page))) {
                val ticket = checkNotNull(session.beginFrameAnalysis(frame))
                val quad = checkNotNull(analyzer.analyze(page, edgesOnly)?.classicalQuad)
                assertTrue(session.useDetectedFrame(ticket, quad))
            }
            return checkNotNull(session.state.value.draft).geometry
        }
    }

    @Test fun guidedAppendChecksEachFreshPageWithoutCroppingOrGuessingATurn() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file, target = DocumentId(id(54)))
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOrientation(OrientationMethod.TEXT_LINES))
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val before = file.values.toMap()
        val previous = page(1, turns = 1).copy(recipeRevision = 3)
        val sideways = page(2, sourceSize = PixelSize(400, 320))
        val upright = page(3, sourceSize = PixelSize(320, 400))
        intake.add(previous)
        intake.add(sideways)
        intake.add(upright)
        intake.sourceRaster = { source ->
            when (source.pageId) {
                sideways.pageId -> textPageOnDarkTable(sideways = true)
                upright.pageId -> textPageOnDarkTable(sideways = false)
                else -> error("Finish must not analyze a previously edited page")
            }
        }
        val finished = intake.finish()
        assertEquals("Finish must check each fresh page under explicit text-line orientation",
            listOf(sideways.sourceId, upright.sourceId), intake.sampled)
        assertEquals(listOf(previous.pageId, sideways.pageId, upright.pageId), finished.pages.map { it.pageId })
        assertEquals(previous, intake.pages.getValue(previous.pageId))
        assertEquals(sideways, intake.pages.getValue(sideways.pageId))
        assertEquals(upright, intake.pages.getValue(upright.pageId))
        assertTrue(intake.checkpointed.isEmpty())
        assertEquals(before, file.values)

        assertTrue(intake.owner.needsOrientationReview(activation, finished, sideways))
        assertFalse(intake.owner.needsOrientationReview(activation, finished, upright))
        assertFalse(intake.owner.needsOrientationReview(activation, finished, previous))
        assertFalse(intake.owner.needsOrientationReview(activation.copy(number = activation.number + 1), finished, sideways))
        assertFalse(intake.owner.needsOrientationReview(activation, finished, sideways.copy(sourceId = upright.sourceId)))

        intake.owner.keep(activation, finished)
        assertTrue(settings.selectOrientation(OrientationMethod.PHOTO_ONLY))
        val changedSettings = file.values.toMap()
        intake.owner.resetActive()
        val resumed = intake.owner.resume(activation) { finished }
        assertNull(intake.owner.defaults)
        assertTrue(intake.owner.needsOrientationReview(activation, resumed, sideways))
        val save = resumed.copy(step = 2, selected = sideways.pageId)
        val input = freezeGuidedAtelierReview(activation, save, sideways,
            { intake.owner.needsOrientationReview(activation, save, it) }, intake.pages::getValue)
        assertEquals(setOf(sideways.pageId), input.ocrReviewPageIds)
        assertEquals(listOf(previous, sideways, upright), input.reviewed)

        val priorAlbumPage = PageId(id(60))
        val savedPrevious = PageId(id(61))
        val savedSideways = PageId(id(62))
        val savedUpright = PageId(id(63))
        val saved = listOf(savedPrevious, savedSideways, savedUpright)
        val mapping = mapOf(previous.pageId to savedPrevious, sideways.pageId to savedSideways, upright.pageId to savedUpright)
        assertEquals(listOf(savedPrevious, savedUpright), input.publishedGuidedOcrPages(saved, mapping::get))
        assertEquals(listOf(savedPrevious, savedUpright),
            input.publishedGuidedOcrPages(saved + priorAlbumPage, mapping::get))
        assertEquals(listOf(savedUpright),
            input.publishedGuidedOcrPages(saved, (mapping + (previous.pageId to priorAlbumPage))::get))
        assertEquals(listOf(savedUpright),
            input.publishedGuidedOcrPages(saved, (mapping + (previous.pageId to savedSideways))::get))
        val selected = freezeGuidedAtelierReview(activation, save, sideways, load = intake.pages::getValue)
        assertTrue(selected.ocrReviewPageIds.isEmpty())

        // A later accepted crop or Correction never supplies a turn; an exact accepted rotation does.
        val gray = sideways.recipe.copy(binary = BinaryRecipe.GrayscaleV1)
        val appearanceEdit = sideways.copy(recipe = gray, recipeRevision = 2, recipeHash = RecipeCodec.hash(gray))
        val rotatedRecipe = gray.copy(geometry = gray.geometry.withOutputQuarterTurns(1))
        val rotated = appearanceEdit.copy(recipe = rotatedRecipe, recipeRevision = 3, recipeHash = RecipeCodec.hash(rotatedRecipe))
        intake.add(appearanceEdit)
        val edited = freezeGuidedAtelierReview(activation, save, appearanceEdit,
            { intake.owner.needsOrientationReview(activation, save, it) }, intake.pages::getValue)
        assertEquals(setOf(sideways.pageId), edited.ocrReviewPageIds)
        intake.add(rotated)
        val corrected = freezeGuidedAtelierReview(activation, save, rotated,
            { intake.owner.needsOrientationReview(activation, save, it) }, intake.pages::getValue)
        assertTrue(corrected.ocrReviewPageIds.isEmpty())
        assertEquals(setOf(sideways.pageId), input.ocrReviewPageIds)
        assertEquals(changedSettings, file.values)
        assertEquals(listOf(sideways.sourceId, upright.sourceId), intake.sampled)
    }

    @Test fun guidedExifOnlyAndUnsetDoNotReadOrientationOrInferColdIntent() = runTest {
        for (explicit in listOf(null, OrientationMethod.PHOTO_ONLY)) {
            val intake = Intake(PreferenceFile())
            val settings = BatchMethodDefaultSettings(intake.preferences)
            assertTrue(settings.selectOrientation(explicit))
            assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
            val first = page(1)
            intake.add(first)
            val finished = intake.finish()
            assertFalse(intake.owner.needsOrientationReview(activation, finished, first))
            assertTrue(intake.sampled.isEmpty())
        }

        val file = PreferenceFile()
        val cold = Intake(file, fresh = false)
        assertTrue(BatchMethodDefaultSettings(cold.preferences).selectOrientation(OrientationMethod.TEXT_LINES))
        val first = page(1)
        cold.add(first)
        val resumed = cold.owner.resume(activation) { cold.view() }
        assertFalse(cold.owner.needsOrientationReview(activation, resumed, first))
        cold.finish()
        assertTrue(cold.sampled.isEmpty())
    }

    @Test fun directGuidedSaveDoesNotSendALateRefusalAfterRotation() = runTest {
        verifyDelayedGuidedOcrDelivery(recovered = false)
    }

    @Test fun recoveredGuidedSaveDoesNotSendALateRefusalAfterRotation() = runTest {
        verifyDelayedGuidedOcrDelivery(recovered = true)
    }

    private suspend fun TestScope.verifyDelayedGuidedOcrDelivery(recovered: Boolean) {
        val target = if (recovered) DocumentId(id(54)) else null
        val intake = Intake(PreferenceFile(), target = target)
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOrientation(OrientationMethod.TEXT_LINES))
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val sideways = page(2, sourceSize = PixelSize(400, 320))
        val upright = page(3)
        intake.add(sideways)
        intake.add(upright)
        intake.sourceRaster = { textPageOnDarkTable(sideways = it.pageId == sideways.pageId) }
        val review = intake.finish().copy(step = 2)
        val input = freezeGuidedAtelierReview(activation, review, sideways,
            { intake.owner.needsOrientationReview(activation, review, it) }, intake.pages::getValue)
        assertEquals(setOf(sideways.pageId), input.ocrReviewPageIds)
        assertEquals(0, input.reviewed.first().recipe.geometry.outputQuarterTurns)

        // Supply the publication/inspection receipt. Append assigns new destination IDs, just as the real receipt does.
        val document = target ?: sideways.documentId
        val savedSideways = if (recovered) PageId(id(62)) else sideways.pageId
        val savedUpright = if (recovered) PageId(id(63)) else upright.pageId
        val saved = listOf(savedSideways, savedUpright)
        val mapping = mapOf(sideways.pageId to savedSideways, upright.pageId to savedUpright)
        intake.add(sideways.copy(documentId = document, pageId = savedSideways))
        val reconcile = mutableListOf<PageId>()
        val refusalTurns = mutableListOf<Int>()
        val startDelivery = CompletableDeferred<Unit>()
        val scheduler = SavedOcrScheduling(resolve = {
            startDelivery.await()
            object : SavedOcrScheduling.QualifiedSession {
                override val activation = input.issuedAt
                override val canCreateJobs = true
                override suspend fun reconcilePage(document: DocumentId, page: PageId): SavedOcrWork.Target? {
                    reconcile += page
                    return null
                }
                override suspend fun refusePage(document: DocumentId, page: PageId, error: OcrError): Boolean {
                    assertEquals(OcrError.ORIENTATION_UNRESOLVED, error)
                    // This is the supplied Room port boundary; the scheduler has only an ID and requests a refusal
                    // against the recipe visible now, which the real SavedOcrWork resolves on delivery.
                    refusalTurns += intake.pages.getValue(page).recipe.geometry.outputQuarterTurns
                    return true
                }
                override fun pendingPages(): Flow<SavedOcrWork.Target> = error("Save must not run a library scan")
            }
        }) { error("The controlled port supplied no job to enroll") }
        suspend fun rotateSavedPage() {
            val editor = with(intake) { editor(savedSideways, allowCheckpoint = true) }
            try {
                editor.rotateClockwise()
                advanceUntilIdle()
                assertTrue(editor.checkpointForNavigation())
                assertEquals(1, intake.pages.getValue(savedSideways).recipe.geometry.outputQuarterTurns)
            } finally { editor.close() }
        }

        // The recovered receipt can arrive after Apply. In direct Save the queued notification may instead wait.
        if (recovered) rotateSavedPage()
        val eligible = input.publishedGuidedOcrPages(saved, mapping::get)
        val delivery = async { scheduler.onPagesSaved(input.issuedAt, document, eligible) }
        runCurrent()
        if (!recovered) rotateSavedPage()
        startDelivery.complete(Unit)
        assertTrue(delivery.await())
        assertEquals(listOf(savedUpright), reconcile)
        assertTrue("An old guided Save must never refuse the already-rotated saved recipe; refusal turns: $refusalTurns",
            refusalTurns.isEmpty())
    }

    @Test fun interruptedGuidedFinishKeepsUncheckedFreshPagesInOrientationReviewOnSameLiveResume() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file)
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOrientation(OrientationMethod.TEXT_LINES))
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val first = page(1)
        val second = page(2, sourceSize = PixelSize(400, 320))
        val third = page(3)
        listOf(first, second, third).forEach(intake::add)
        intake.sourceRaster = { textPageOnDarkTable(sideways = it.pageId == second.pageId) }
        val offline = RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "draft_fixture_read_failed", second.pageId.value))
        val loaded = mutableListOf<PageId>()
        val failure = runCatching {
            intake.finish { id ->
                loaded += id
                if (id == second.pageId && loaded.count { it == id } == 1) throw offline
                intake.pages.getValue(id)
            }
        }.exceptionOrNull()
        assertSame(offline, failure)
        assertEquals(listOf(first.pageId, second.pageId), loaded)
        assertEquals(listOf(first.sourceId), intake.sampled)

        assertTrue(settings.selectOrientation(OrientationMethod.PHOTO_ONLY))
        val afterSettings = file.values.toMap()
        val resumed = intake.owner.resume(activation) { intake.view() }
        val review = resumed.copy(step = 2)
        val input = freezeGuidedAtelierReview(activation, review, first,
            { intake.owner.needsOrientationReview(activation, review, it) }, intake.pages::getValue)
        assertEquals("Resume must freeze orientation review for both unchecked fresh pages",
            setOf(second.pageId, third.pageId), input.ocrReviewPageIds)
        assertFalse(intake.owner.needsOrientationReview(activation, resumed, first))
        assertTrue(intake.owner.needsOrientationReview(activation, resumed, second))
        assertTrue(intake.owner.needsOrientationReview(activation, resumed, third))
        assertEquals(listOf(first, second, third), input.reviewed)
        assertEquals(listOf(first.pageId), input.publishedGuidedOcrPages(input.reviewed.map { it.pageId }) { it })
        assertTrue(intake.checkpointed.isEmpty())
        assertEquals(listOf(first.sourceId), intake.sampled)

        val gray = second.recipe.copy(binary = BinaryRecipe.GrayscaleV1)
        val appearanceEdit = second.copy(recipe = gray, recipeRevision = second.recipeRevision + 1, recipeHash = RecipeCodec.hash(gray))
        intake.add(appearanceEdit)
        intake.owner.keep(activation, intake.view())
        val reopened = intake.owner.resume(activation) { intake.view() }
        assertTrue(intake.owner.needsOrientationReview(activation, reopened, appearanceEdit))
        assertTrue(intake.owner.needsOrientationReview(activation, reopened, third))
        assertFalse(intake.owner.needsOrientationReview(activation, reopened, first))
        assertFalse(intake.owner.needsOrientationReview(activation, reopened, third.copy(sourceId = first.sourceId)))
        assertEquals(appearanceEdit, intake.pages.getValue(second.pageId))
        assertEquals(afterSettings, file.values)
    }

    @Test fun aLaterInterruptedFinishKeepsBothNewPagesOutOfOcr() = runTest {
        verifySecondFinish(interrupted = true, initial = OrientationMethod.TEXT_LINES)
    }

    @Test fun aLaterSuccessfulFinishResolvesNewPagesWithTheOriginalOrientationChoice() = runTest {
        verifySecondFinish(interrupted = false, initial = OrientationMethod.TEXT_LINES)
        verifySecondFinish(interrupted = false, initial = OrientationMethod.PHOTO_ONLY)
    }

    private suspend fun TestScope.verifySecondFinish(interrupted: Boolean, initial: OrientationMethod) {
        val file = PreferenceFile()
        val intake = Intake(file)
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOrientation(initial))
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val first = page(1)
        val second = page(2, sourceSize = PixelSize(400, 320))
        val third = page(3)
        intake.add(first)
        intake.sourceRaster = { textPageOnDarkTable(sideways = it.pageId == second.pageId) }
        val firstFinish = intake.finish()
        val checkedFirst = if (initial == OrientationMethod.TEXT_LINES) listOf(first.sourceId) else emptyList()
        assertEquals(checkedFirst, intake.sampled)
        assertFalse(intake.owner.needsOrientationReview(activation, firstFinish, first))

        // Verify a real earlier edit survives the interrupted path. Leave revision 1 in the success control so an
        // accidental reset of the previous upright assessment would resample it and fail the source trace.
        if (interrupted) {
            val editor = with(intake) { editor(first.pageId, firstFinish, allowCheckpoint = true) }
            try {
                editor.chooseLook("gray")
                advanceUntilIdle()
                assertTrue(editor.checkpointForNavigation())
            } finally { editor.close() }
        }
        val priorEdit = intake.pages.getValue(first.pageId)
        assertEquals(if (interrupted) BinaryRecipe.GrayscaleV1 else first.recipe.binary, priorEdit.recipe.binary)
        val earlierCheckpoints = intake.checkpointed.toList()
        assertEquals(if (interrupted) listOf(first.pageId) else emptyList(), earlierCheckpoints.map { it.first })

        val changed = if (initial == OrientationMethod.TEXT_LINES) OrientationMethod.PHOTO_ONLY else OrientationMethod.TEXT_LINES
        assertTrue(settings.selectOrientation(changed))
        val afterSettings = file.values.toMap()
        // The repository's Add pages and Finish each advance generation. This owner remains live.
        intake.generation++
        intake.add(second)
        intake.add(third)
        intake.generation++
        val loadFailure = RepositoryFailure(OperationError(OperationErrorCode.STORAGE_FAILED, true, "draft_fixture_read_failed", second.pageId.value))
        val loaded = mutableListOf<PageId>()
        val secondFinish = runCatching {
            intake.finish { id ->
                loaded += id
                if (interrupted && id == second.pageId && loaded.size == 1) throw loadFailure
                intake.pages.getValue(id)
            }
        }
        val editing = if (interrupted) {
            assertSame(loadFailure, secondFinish.exceptionOrNull())
            assertEquals(listOf(second.pageId), loaded)
            intake.owner.resume(activation) { intake.view() }
        } else secondFinish.getOrThrow()
        val review = editing.copy(step = 2)
        val input = freezeGuidedAtelierReview(activation, review, priorEdit,
            { intake.owner.needsOrientationReview(activation, review, it) }, intake.pages::getValue)
        val expectedHeld = when {
            interrupted -> setOf(second.pageId, third.pageId)
            initial == OrientationMethod.TEXT_LINES -> setOf(second.pageId)
            else -> emptySet()
        }
        assertEquals("A later Finish must hold every unchecked new page through Save", expectedHeld, input.ocrReviewPageIds)
        assertEquals(listOf(priorEdit, second, third), input.reviewed)
        assertTrue(input.reviewed.all { it.recipe.geometry.outputQuarterTurns == 0 })
        val published = input.reviewed.map { it.pageId }
        val expectedEligible = when {
            interrupted -> listOf(first.pageId)
            initial == OrientationMethod.TEXT_LINES -> listOf(first.pageId, third.pageId)
            else -> published
        }
        assertEquals(expectedEligible, input.publishedGuidedOcrPages(published + PageId(id(60))) { it })
        assertEquals(if (interrupted || initial == OrientationMethod.PHOTO_ONLY) checkedFirst
            else checkedFirst + listOf(second.sourceId, third.sourceId), intake.sampled)
        assertFalse(intake.owner.needsOrientationReview(activation, editing, third.copy(sourceId = first.sourceId)))
        assertEquals(earlierCheckpoints, intake.checkpointed)
        assertEquals(afterSettings, file.values)
    }

    @Test fun guidedOrientationDoesNotTrustAStaleUprightPreview() = runTest {
        val intake = Intake(PreferenceFile())
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOrientation(OrientationMethod.TEXT_LINES))
        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val page = page(1)
        intake.add(page)
        intake.stalePreview = true
        intake.sourceRaster = { textPageOnDarkTable(sideways = false) }
        val finished = intake.finish()
        assertTrue(intake.owner.needsOrientationReview(activation, finished, page))
        assertEquals(page, intake.pages.getValue(page.pageId))
        assertTrue(intake.checkpointed.isEmpty())
    }

    @Test fun explicitWholeImageSuppressesTheDetectableRevisionOneSeedWhileUnsetKeepsIt() = runTest {
        val fresh = page(1)
        for (explicit in listOf(false, true)) {
            val file = PreferenceFile()
            val settingsOwner = file.reopen()
            settingsOwner.rememberGeometry(AutomaticGeometryChoice.WHOLE_IMAGE)
            if (explicit) assertTrue(BatchMethodDefaultSettings(settingsOwner).selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
            val before = file.values.toMap()
            val intake = Intake(file)
            intake.add(fresh)
            assertEquals(1L, intake.finish().pages.single().recipeRevision)
            with(intake) { editor(fresh.pageId) }.use { session ->
                val shape = intake.seedAsEditor(session)
                if (explicit) {
                    assertEquals(fresh.recipe.geometry, shape)
                    assertFalse(session.state.value.dirty)
                } else assertTrue(shape is GeometryRecipe.Perspective)
            }
            assertEquals(if (explicit) emptyList() else listOf(fresh.sourceId), intake.sampled)
            assertTrue(intake.checkpointed.isEmpty())
            assertEquals(before, file.values)
        }
    }

    @Test fun warmResumeUsesTheOutlineFromFinishForTheFirstVisitToPageTwo() = runTest {
        for (original in listOf(OutlineMethod.WHOLE_IMAGE, null)) {
            val intake = Intake(PreferenceFile())
            val settings = BatchMethodDefaultSettings(intake.preferences)
            assertTrue(settings.selectOutline(original, neuralReady = false))
            val first = page(1)
            val second = page(2)
            intake.add(first)
            intake.add(second)
            val finished = intake.finish()
            assertEquals(first.pageId, finished.selected)
            val firstFrame = with(intake) { editor(first.pageId, finished) }.use { session ->
                intake.seedAsEditor(session).also { assertEquals(original == null, it is GeometryRecipe.Perspective) }
            }
            if (firstFrame != first.recipe.geometry) {
                val checkpoint = first.recipe.copy(geometry = firstFrame)
                intake.add(first.copy(recipe = checkpoint, recipeRevision = 2L, recipeHash = RecipeCodec.hash(checkpoint)))
            }
            val kept = intake.view()

            intake.owner.keep(activation, kept)
            val opposite = if (original == null) OutlineMethod.WHOLE_IMAGE else null
            assertTrue(settings.selectOutline(opposite, neuralReady = false))
            intake.owner.resetActive()
            val resumed = intake.owner.resume(activation) { kept }
            assertNull(intake.owner.defaults)
            with(intake) { editor(first.pageId, resumed) }.use { session ->
                assertEquals(firstFrame, intake.seedAsEditor(session))
            }
            val next = resumed.copy(selected = second.pageId)
            with(intake) { editor(second.pageId, next) }.use { session ->
                val frame = intake.seedAsEditor(session)
                if (original == null) {
                    assertTrue("The original unset choice must offer a frame on page two", frame is GeometryRecipe.Perspective)
                } else {
                    assertEquals(second.recipe.geometry, frame)
                }
            }
            assertEquals(if (original == null) listOf(first.sourceId, second.sourceId) else emptyList(), intake.sampled)
        }
    }

    @Test fun warmResumeOffersFirstFrameOnThePageCheckpointedByGrayscale() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file)
        assertTrue(CorrectionDefaultSettings(intake.preferences).select(EditorLookCard.GRAY, neuralReady = false))
        assertNull(intake.preferences.outlineSetting.value)
        val first = page(1)
        val second = page(2)
        intake.add(first)
        intake.add(second)
        val finished = intake.finish()
        assertEquals(first.pageId, finished.selected)
        val seeded = intake.pages.getValue(second.pageId)
        val gray = second.recipe.copy(binary = BinaryRecipe.GrayscaleV1)
        assertEquals(gray, seeded.recipe)
        assertEquals(second.recipeRevision + 1, seeded.recipeRevision)
        assertEquals(seeded.recipeRevision, finished.pages.single { it.pageId == second.pageId }.recipeRevision)
        assertEquals(seeded.recipeRevision, intake.wizard.correction.seededRevision(second.pageId))
        assertEquals(listOf(first.pageId, second.pageId), intake.checkpointed.map { it.first })
        assertTrue(intake.sampled.isEmpty())

        val acceptedFirst = with(intake) { editor(first.pageId, finished, allowCheckpoint = true) }.use { session ->
            assertTrue(intake.seedAsEditor(session, finished) is GeometryRecipe.Perspective)
            advanceUntilIdle()
            assertTrue(session.checkpointForNavigation())
            checkNotNull(session.state.value.page)
        }
        val kept = intake.view()
        intake.owner.keep(activation, kept)
        assertTrue(BatchMethodDefaultSettings(intake.preferences).selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val settingsAfterChange = file.values.toMap()
        intake.owner.resetActive()
        val resumed = intake.owner.resume(activation) { kept }
        assertNull(intake.owner.defaults)
        with(intake) { editor(first.pageId, resumed) }.use { session ->
            assertEquals(acceptedFirst.recipe.geometry, intake.seedAsEditor(session, resumed))
        }
        val next = resumed.copy(selected = second.pageId)
        with(intake) { editor(second.pageId, next) }.use { session ->
            assertEquals(seeded, session.state.value.page)
            val frame = intake.seedAsEditor(session, next)
            assertTrue("The original unset Outline must offer a frame on the Grayscale-checkpointed page", frame is GeometryRecipe.Perspective)
            assertEquals(gray.copy(geometry = frame), session.state.value.draft)
            assertNull(session.deliberateCorrectionForPublication())
        }
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)
        assertEquals(listOf(first.pageId, second.pageId, first.pageId), intake.checkpointed.map { it.first })
        assertEquals(listOf(EditorLookCard.GRAY.id), file.correctionWrites)
        assertEquals(settingsAfterChange, file.values)

        with(intake) { editor(second.pageId, next, allowCheckpoint = true) }.use { session ->
            session.rotateClockwise()
            assertTrue(session.checkpointForNavigation())
        }
        val revised = intake.view().copy(selected = second.pageId)
        with(intake) { editor(second.pageId, revised) }.use { session ->
            val accepted = checkNotNull(session.state.value.page)
            assertEquals(seeded.recipeRevision + 1, accepted.recipeRevision)
            assertEquals(gray.geometry.withOutputQuarterTurns(1), accepted.recipe.geometry)
            assertEquals(accepted.recipe.geometry, intake.seedAsEditor(session, revised))
        }
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)
    }

    @Test fun keptRevisionOneWholeImageSurvivesOwnerlessResumeOnADetectablePage() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file)
        assertTrue(BatchMethodDefaultSettings(intake.preferences).selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val first = page(1)
        intake.add(first)
        val finished = intake.finish()
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        assertEquals(1L, finished.pages.single().recipeRevision)
        assertTrue(intake.checkpointed.isEmpty())

        intake.owner.keep(activation, finished)
        assertTrue(BatchMethodDefaultSettings(intake.preferences).selectOutline(null, neuralReady = false))
        // A new capture owner can read the durable pages and current Settings, but has no Finish policy.
        val cold = Intake(file, fresh = false).apply { add(first) }
        assertNull(cold.owner.defaults)
        assertEquals(finished, cold.owner.resume(activation) { issued ->
            assertEquals(activation, issued)
            cold.view()
        })
        with(cold) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, cold.seedAsEditor(session))
            assertFalse(session.state.value.dirty)
            session.selectPerspective()
            assertTrue(session.state.value.draft?.geometry is GeometryRecipe.Perspective)
        }
        assertTrue(cold.sampled.isEmpty())
        assertEquals(first, cold.pages[first.pageId])
    }

    @Test fun keptUnsetOutlineCannotAuthorizeAnotherDraftActivationGenerationOrSource() = runTest {
        val first = page(1)
        val otherSource = page(2).sourceId
        val intake = Intake(PreferenceFile()).apply { add(first) }
        val finished = intake.finish()
        val replacement = first.copy(sourceId = otherSource)
        val replaced = finished.copy(pages = listOf(finished.pages.single().copy(sourceId = otherSource)))
        for ((issued, resumed) in listOf(
            activation.copy(number = activation.number + 1) to finished,
            LibraryActivation(id(53), activation.number) to finished,
            activation to finished.copy(id = id(91)),
            activation to finished.copy(generation = finished.generation + 2),
            activation to replaced,
        )) {
            val owner = GuidedIntakeOwner(intake.preferences).also { it.startFresh() }
            owner.defaults!!.finish(finished, { first }, RecipeCheckpoint { _, _ -> error("Unexpected checkpoint") },
                { finished }, intake.analyzer)
            owner.keep(activation, finished)
            owner.resetActive()
            owner.resume(issued) { resumed }
            val page = if (resumed == replaced) replacement else first
            assertFalse(checkNotNull(owner.frameGate(issued, resumed))(page))
        }
    }

    @Test fun recoveredEditingMembershipSurvivesNavigationAndFinishWithoutEnrollingNewPages() = runTest {
        val intake = Intake(PreferenceFile())
        val first = page(1)
        val retained = page(2)
        intake.add(first)
        intake.add(retained)
        intake.owner.clear()
        val resumed = intake.owner.resume(activation) { intake.view() }
        val next = resumed.copy(selected = retained.pageId)
        with(intake) { editor(retained.pageId, next) }.use { session ->
            assertEquals(retained.recipe.geometry, intake.seedAsEditor(session))
        }
        assertNull(intake.owner.frameGate(activation.copy(number = activation.number + 1), resumed))
        assertNull(intake.owner.frameGate(activation, resumed.copy(id = id(91))))
        assertNull(intake.owner.frameGate(activation, resumed.copy(generation = resumed.generation - 1)))
        assertTrue(checkNotNull(intake.owner.frameGate(activation, resumed))(first.copy(sourceId = retained.sourceId)))

        // This synthetic new page deliberately shares a detectable source fixture with the first page.
        val appended = first.copy(pageId = PageId(id(3)))
        intake.add(appended)
        intake.generation += 2
        val finished = intake.finish()
        with(intake) { editor(first.pageId, finished) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        with(intake) { editor(appended.pageId, finished) }.use { session ->
            assertTrue(intake.seedAsEditor(session) is GeometryRecipe.Perspective)
        }
        assertEquals(listOf(appended.sourceId), intake.sampled)
        assertNull(intake.owner.defaults)
        assertTrue(intake.checkpointed.isEmpty())
        intake.owner.clear()
        assertNull(intake.owner.frameGate(activation, finished))
    }

    @Test fun ownerlessAcquiringMembershipDoesNotPretendToKnowWhichPagesWereAlreadyEdited() = runTest {
        val intake = Intake(PreferenceFile())
        val first = page(1)
        intake.add(first)
        intake.owner.clear()
        val acquiring = intake.view().copy(editing = false)
        assertEquals(acquiring, intake.owner.resume(activation) { acquiring })
        intake.generation++
        val firstEntry = intake.finish()
        with(intake) { editor(first.pageId, firstEntry) }.use { session ->
            assertTrue(intake.seedAsEditor(session) is GeometryRecipe.Perspective)
        }
        assertNull(intake.owner.defaults)
    }

    @Test fun exactPrewriteProviderRefusalKeepsNeuralCorrectionAndContinuesToTheNextOutline() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file)
        assertTrue(BatchMethodDefaultSettings(intake.preferences).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        assertTrue(CorrectionDefaultSettings(intake.preferences).select(EditorLookCard.NEURAL_MEDIUM, neuralReady = true))
        val before = file.values.toMap()
        val first = page(1, turns = 1)
        val second = page(2)
        intake.add(first)
        intake.add(second)
        intake.checkpointResponse = { old, candidate ->
            if (old.pageId == first.pageId && candidate.geometry is GeometryRecipe.Perspective) {
                assertTrue(old.recipe.appearance is AppearanceRecipe.ProviderAppearanceV1)
                assertEquals(old.recipe.appearance, candidate.appearance)
                SaveRecipeResult.Rejected(OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "draft_render_failed", old.pageId.value))
            } else null
        }

        val finished = intake.finish()
        assertEquals(listOf(2L, 3L), finished.pages.map { it.recipeRevision })
        val retained = intake.pages.getValue(first.pageId)
        val placed = intake.pages.getValue(second.pageId)
        assertEquals(first.recipe.geometry, retained.recipe.geometry)
        assertTrue(retained.recipe.appearance is AppearanceRecipe.ProviderAppearanceV1)
        assertEquals(retained.recipe.appearance, placed.recipe.appearance)
        assertTrue(placed.recipe.geometry is GeometryRecipe.Perspective)
        assertEquals(GuidedOutlineHint.UNAVAILABLE, intake.wizard.outlineHint(retained))
        assertNull(intake.wizard.outlineHint(placed))
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)
        assertEquals(listOf(first.pageId, second.pageId, first.pageId, second.pageId), intake.checkpointed.map { it.first })
        assertEquals(before, file.values)
        val attemptCount = intake.checkpointed.size
        intake.generation += 2
        assertEquals(finished.pages, intake.finish().pages)
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)
        assertEquals(attemptCount, intake.checkpointed.size)
    }

    @Test fun unprovenOutlineCheckpointOutcomesDoNotApplyFallbackOrTryTheNextPage() = runTest {
        val first = page(1)
        val second = page(2)
        val provider = OperationError(OperationErrorCode.PROVIDER_UNAVAILABLE, false, "draft_render_failed", first.pageId.value)
        val failures = listOf(
            SaveRecipeResult.Rejected(provider.copy(retryable = true)),
            SaveRecipeResult.Rejected(provider.copy(affectedId = second.pageId.value)),
            SaveRecipeResult.Rejected(provider.copy(affectedId = null)),
            SaveRecipeResult.Rejected(provider.copy(safeMessageKey = "unconfirmed_checkpoint")),
            SaveRecipeResult.Rejected(provider.copy(code = OperationErrorCode.STORAGE_FAILED)),
            SaveRecipeResult.Rejected(provider.copy(code = OperationErrorCode.INTEGRITY_FAILED)),
            SaveRecipeResult.Rejected(provider.copy(code = OperationErrorCode.CANCELED)),
            SaveRecipeResult.Conflict(5),
            SaveRecipeResult.Saved(second.pageId, 3, 12, first.recipeHash),
        )
        for (outcome in failures) {
            val file = PreferenceFile()
            val intake = Intake(file)
            assertTrue(BatchMethodDefaultSettings(intake.preferences).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
            assertTrue(CorrectionDefaultSettings(intake.preferences).select(EditorLookCard.NEURAL_MEDIUM, neuralReady = true))
            val before = file.values.toMap()
            intake.add(first)
            intake.add(second)
            intake.checkpointResponse = { _, candidate -> outcome.takeIf { candidate.geometry is GeometryRecipe.Perspective } }

            val failure = runCatching { intake.finish() }.exceptionOrNull()
            when (outcome) {
                is SaveRecipeResult.Rejected -> if (outcome.error.code == OperationErrorCode.CANCELED) {
                    assertTrue(failure is CancellationException)
                } else assertEquals(outcome.error, (failure as? RepositoryFailure)?.error)
                is SaveRecipeResult.Conflict -> assertEquals(OperationErrorCode.REVISION_CONFLICT, (failure as? RepositoryFailure)?.error?.code)
                is SaveRecipeResult.Saved -> assertEquals(OperationErrorCode.INTEGRITY_FAILED, (failure as? RepositoryFailure)?.error?.code)
            }
            assertEquals(listOf(first.sourceId), intake.sampled)
            assertEquals(listOf(first.pageId, second.pageId, first.pageId), intake.checkpointed.map { it.first })
            assertTrue(intake.pages.values.all { it.recipeRevision == 2L && it.recipe.geometry is GeometryRecipe.None &&
                it.recipe.appearance is AppearanceRecipe.ProviderAppearanceV1 })
            assertNull(intake.wizard.outlineHint(intake.pages.getValue(first.pageId)))
            assertEquals(before, file.values)
        }
    }

    @Test fun classicalFinishPlacesEachFreshAppendPageAndPreservesCorrectionAndAcceptedEdits() = runTest {
        val file = PreferenceFile()
        val intake = Intake(file, target = DocumentId(id(91)))
        val settings = BatchMethodDefaultSettings(intake.preferences)
        assertTrue(settings.selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        assertTrue(CorrectionDefaultSettings(intake.preferences).select(EditorLookCard.GRAY, neuralReady = false))
        val first = page(1, turns = 1)
        val second = page(2)
        val untouched = page(4).copy(recipeRevision = 3)
        intake.add(first)
        intake.add(second)
        intake.add(untouched)
        intake.finish()
        val a = intake.pages.getValue(first.pageId).recipe
        val b = intake.pages.getValue(second.pageId).recipe
        assertTrue("Finish must place the first page before the editor", a.geometry is GeometryRecipe.Perspective)
        assertTrue("An unvisited page must use its own source", b.geometry is GeometryRecipe.Perspective)
        assertNotEquals((a.geometry as GeometryRecipe.Perspective).quad, (b.geometry as GeometryRecipe.Perspective).quad)
        assertEquals(1, a.geometry.outputQuarterTurns)
        assertEquals(first.recipe.geometry.source, a.geometry.source)
        assertEquals(second.recipe.geometry.source, b.geometry.source)
        assertEquals(BinaryRecipe.GrayscaleV1, a.binary)
        assertEquals(BinaryRecipe.GrayscaleV1, b.binary)
        assertEquals(untouched, intake.pages.getValue(untouched.pageId))
        assertEquals(listOf(first.sourceId, second.sourceId), intake.sampled)

        assertTrue(settings.selectOutline(OutlineMethod.WHOLE_IMAGE, neuralReady = false))
        val blank = page(3)
        intake.add(blank)
        intake.generation += 2
        intake.finish()
        assertEquals(listOf(first.sourceId, second.sourceId, blank.sourceId), intake.sampled)
        assertEquals(GuidedOutlineHint.NO_EDGES, intake.wizard.outlineHint(intake.pages.getValue(blank.pageId)))
        with(intake) { editor(blank.pageId) }.use { session ->
            assertEquals(blank.recipe.geometry, intake.seedAsEditor(session))
        }
        intake.finish()
        assertEquals(listOf(first.sourceId, second.sourceId, blank.sourceId), intake.sampled)

        val nextDraft = Intake(file)
        nextDraft.add(first)
        nextDraft.finish()
        with(nextDraft) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, nextDraft.seedAsEditor(session))
        }
        assertTrue(nextDraft.sampled.isEmpty())
    }

    @Test fun staleOrOverBudgetClassicalPreviewKeepsWholeImageWithoutARetry() = runTest {
        val first = page(1)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        for (stale in listOf(false, true)) {
            val intake = Intake(file, budgetBytes = if (stale) 32L * 1024 * 1024 else 1)
            intake.stalePreview = stale
            intake.add(first)
            intake.finish()
            assertEquals(GuidedOutlineHint.UNAVAILABLE, intake.wizard.outlineHint(first))
            with(intake) { editor(first.pageId) }.use { session ->
                assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
            }
            intake.finish()
            assertEquals(first, intake.pages[first.pageId])
            assertEquals(listOf(first.sourceId), intake.sampled)
            assertTrue(intake.checkpointed.isEmpty())
            assertEquals(0L, intake.budget.usedBytes)
        }
    }

    @Test fun canceledPreviewCannotCheckpointOrTriggerLegacyDetectionWhenRevisited() = runTest {
        val first = page(1, turns = 2)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.CLASSICAL_EDGES, neuralReady = false))
        val intake = Intake(file)
        intake.add(first)
        intake.renderStatus = RenderStatus.CANCELED
        assertTrue(runCatching { intake.finish() }.exceptionOrNull() is CancellationException)
        intake.renderStatus = RenderStatus.OK
        intake.finish()
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        assertEquals(listOf(first.sourceId), intake.sampled)
        assertTrue(intake.checkpointed.isEmpty())
    }

    @Test fun neuralChoiceKeepsTheOriginalUntilAnExactCurrentProposalIsAccepted() = runTest {
        val first = page(1)
        val file = PreferenceFile()
        assertTrue(BatchMethodDefaultSettings(file.reopen()).selectOutline(OutlineMethod.DOC_QUAD, neuralReady = true))
        val intake = Intake(file)
        intake.add(first)
        intake.finish()
        assertEquals(GuidedOutlineHint.NEURAL_REVIEW, intake.wizard.outlineHint(first))
        assertNull(intake.wizard.outlineHint(first.copy(recipeRevision = 2)))
        assertNull(intake.wizard.outlineHint(first.copy(sourceId = page(2).sourceId)))
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
            val quad = QuadPx(PointPx(.1, .1), PointPx(.9, .1), PointPx(.9, .9), PointPx(.1, .9))
            val staleReview = checkNotNull(session.beginFrameAnalysis(first.recipe.geometry))
            session.rotateClockwise()
            assertFalse(session.useDetectedFrame(staleReview, quad))
            assertTrue(session.state.value.draft?.geometry is GeometryRecipe.None)
            val freshReview = checkNotNull(session.beginFrameAnalysis(checkNotNull(session.state.value.draft).geometry))
            assertTrue(session.useDetectedFrame(freshReview, quad))
            val accepted = session.state.value.draft?.geometry as GeometryRecipe.Perspective
            assertEquals(quad, accepted.quad)
            assertEquals(1, accepted.outputQuarterTurns)
        }
        assertEquals("doc-quad", intake.preferences.outlineSetting.value)
        assertTrue(intake.sampled.isEmpty())
        assertTrue(intake.checkpointed.isEmpty())
    }

    @Test fun unrecognizedExplicitOutlineKeepsWholeImageAndLeavesTheSettingIntact() = runTest {
        val first = page(1)
        val file = PreferenceFile(mutableMapOf("confirmed-outline-v1" to "future-outline"))
        val intake = Intake(file)
        intake.add(first)
        intake.finish()
        assertEquals(GuidedOutlineHint.UNKNOWN, intake.wizard.outlineHint(first))
        with(intake) { editor(first.pageId) }.use { session ->
            assertEquals(first.recipe.geometry, intake.seedAsEditor(session))
        }
        assertEquals("future-outline", intake.preferences.outlineSetting.value)
        assertTrue(intake.sampled.isEmpty())
        assertTrue(intake.checkpointed.isEmpty())
    }
}
