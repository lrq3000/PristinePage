package app.pristinepage.editor

import app.pristinepage.core.geometry.GeometrySizing
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.StageRecord
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.core.recipe.BinaryRecipe
import app.pristinepage.core.recipe.GcdrNetGc
import app.pristinepage.core.recipe.RecipeCodec
import app.pristinepage.data.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class BatchLook(val card: EditorLookCard) {
    NONE(EditorLookCard.NONE), PAPER(EditorLookCard.PAPER), NATURAL(EditorLookCard.NATURAL),
    GRAY(EditorLookCard.GRAY), BINARY(EditorLookCard.BINARY), DOCUMENT_COLOR(EditorLookCard.DOCUMENT_COLOR),
    PAPER_SHADOW(EditorLookCard.PAPER_SHADOW), COLOR_BOOST(EditorLookCard.COLOR_BOOST),
    NEURAL_LIGHT(EditorLookCard.NEURAL_LIGHT), NEURAL_MEDIUM(EditorLookCard.NEURAL_MEDIUM);

    val recipeId: String get() = card.id
}

internal data class BatchCorrection(val look: BatchLook?, val finishingOnly: Boolean = false)
internal enum class BatchLookField { APPEARANCE, DENOISE, DETAIL, CONVERSION }

internal data class BatchEditRejection(val issues: Map<PageId, OperationError>)

internal enum class BatchSaveBlock { CONFLICT, UNCONFIRMED }
internal enum class BatchReadback { CAN_RETRY, ALBUM_CHANGED, MATCHES_DRAFT }

internal sealed interface BatchValue<out T> {
    data object Empty : BatchValue<Nothing>
    data object Mixed : BatchValue<Nothing>
    data class Shared<T>(val value: T) : BatchValue<T>
}

internal sealed interface BatchEditOutcome {
    data object Unchanged : BatchEditOutcome
    data object Busy : BatchEditOutcome
    data object NeedsRefresh : BatchEditOutcome
    data class Saved(val undo: UndoId, val pageIds: List<PageId>) : BatchEditOutcome
    data class Conflict(val revision: Long) : BatchEditOutcome
    data class Refused(val rejection: BatchEditRejection) : BatchEditOutcome
    data class Failed(val error: OperationError) : BatchEditOutcome
}

/** The exact execution the UI accepted for one live batch preview. Geometry sizing is never repeated at Done. */
internal data class BatchCorrectionProof(val request: RenderRequest, val stages: List<StageRecord>) {
    fun proves(look: BatchLook): Boolean {
        if (!EditorLooks.isMethod(request.recipe, look.card)) return false
        val stageId = when (look) {
            BatchLook.NONE -> "none_v1"
            BatchLook.PAPER -> "paper_gain_v1"
            BatchLook.NATURAL -> "natural_l_v1"
            BatchLook.DOCUMENT_COLOR -> "document_color_v1"
            BatchLook.PAPER_SHADOW -> "paper_shadow_v1"
            BatchLook.COLOR_BOOST -> "color_boost_v1"
            BatchLook.GRAY -> "grayscale_v1"
            BatchLook.BINARY -> "sauvola_v1"
            BatchLook.NEURAL_LIGHT, BatchLook.NEURAL_MEDIUM -> "gcdr_gc"
        }
        val stage = stages.singleOrNull { it.stageId == stageId } ?: return false
        if (stage.version != 1 || stage.outputSize != request.output.size) return false
        if (look.card.neural) {
            val method = request.recipe.appearance as? AppearanceRecipe.ProviderAppearanceV1 ?: return false
            val provider = stage.provider ?: return false
            return stage.outcome == "OK" && provider.id == method.providerId &&
                provider.contractVersion == method.contractVersion && provider.assetSha256 == method.assetSha256
        }
        return stage.provider == null && (stage.outcome == "OK" || stage.outcome == "EXACT_IDENTITY")
    }
}

internal data class BatchCorrectionApplication(
    val pageId: PageId,
    val look: BatchLook,
    val confirmation: Long,
    val proof: BatchCorrectionProof,
)

/** Main-confined draft owner. Each history entry captures exact affected IDs; changing the selection never mutates those commands. */
internal class BatchEditSession(pages: List<EditablePage>,
    private val admit: (PageId, Recipe) -> OperationError?,
    private val save: suspend (DocumentId, Long, List<BatchRecipeChange>) -> DocumentMutationResult,
    initialSelection: Set<PageId> = emptySet(),
) {
    private data class Change(val before: Map<PageId, Recipe>, val after: Map<PageId, Recipe>,
        val look: BatchLook? = null, var confirmation: Long? = null)
    private var entries = pages.associateBy { it.pageId }
    private val document = pages.first().documentId
    private var revision = pages.first().documentRevision
    private val accepted = entries.mapValues { it.value.recipe }
    private val selected = LinkedHashSet(initialSelection)
    private val history = ArrayDeque<Change>()
    private val future = ArrayDeque<Change>()
    private val current = LinkedHashMap(accepted)
    private val generations = HashMap<PageId, Long>()
    private val proofs = HashMap<PageId, BatchCorrectionProof>()
    private var lastLookChange: BatchLook? = null
    private var closed = false
    var saveBlock: BatchSaveBlock? = null
        private set
    var saving = false
        private set
    val selection: Set<PageId> get() = selected.toSet()
    val recipes: Map<PageId, Recipe> get() = current.toMap()
    private val canEdit get() = !saving && !closed && saveBlock != BatchSaveBlock.UNCONFIRMED
    val canUndo: Boolean get() = canEdit && history.isNotEmpty()
    val canRedo: Boolean get() = canEdit && future.isNotEmpty()
    val canDone: Boolean get() = canEdit && saveBlock == null
    val dirty: Boolean get() = current != accepted
    val editedCount: Int get() = current.count { (page, recipe) -> recipe != accepted.getValue(page) }
    fun previewGeneration(page: PageId): Long = generations[page] ?: 1L

    init {
        require(pages.size in 1..100 && entries.size == pages.size)
        require(pages.all { it.documentId == document && it.documentRevision == revision && RecipeCodec.hash(it.recipe) == it.recipeHash })
        require(selected.all { it in accepted })
    }

    fun toggle(page: PageId) {
        if (!canEdit || page !in accepted) return
        if (!selected.remove(page)) selected.add(page)
    }
    fun selectAll() { if (canEdit) selected.addAll(accepted.keys) }
    fun clearSelection() { if (canEdit) selected.clear() }

    fun rotateClockwise(): BatchEditRejection? = change { recipe ->
        recipe.copy(geometry = recipe.geometry.withOutputQuarterTurns((recipe.geometry.outputQuarterTurns + 1) % 4))
    }
    fun chooseLook(look: BatchLook): BatchEditRejection? {
        if (!canEdit || selected.isEmpty()) return null
        val before = selected.associateWith { current.getValue(it) }
        val deliberate = before.any { (_, recipe) -> !EditorLooks.isMethod(recipe, look.card) }
        return change(if (deliberate) look else null) { EditorLooks.select(it, look.recipeId) }
    }

    fun lookChanges(look: BatchLook): Map<PageId, List<BatchLookField>> =
        selected.associateWith { id ->
            val before = current.getValue(id)
            val after = EditorLooks.select(before, look.recipeId)
            buildList {
                if (before.appearance != after.appearance) add(BatchLookField.APPEARANCE)
                if (before.denoise != after.denoise) add(BatchLookField.DENOISE)
                if (before.detail != after.detail) add(BatchLookField.DETAIL)
                if (before.binary != after.binary) add(BatchLookField.CONVERSION)
            }
        }.filterValues { it.isNotEmpty() }

    fun rotation(): BatchValue<Int> = selectedValue { it.geometry.outputQuarterTurns }
    fun correction(): BatchValue<BatchCorrection> = selectedValue(Recipe::batchCorrection)
    fun appearanceStrength(): BatchValue<Double?> = selectedValue(Recipe::batchStrength)
    val canSetAppearanceStrength: Boolean get() {
        val first = selected.firstOrNull()?.let(current::getValue) ?: return false
        if (first.appearance is AppearanceRecipe.ProviderAppearanceV1) return false
        return selected.all {
            val recipe = current.getValue(it)
            recipe.appearance !is AppearanceRecipe.ProviderAppearanceV1 &&
                recipe.batchStrength() != null && recipe.appearance::class == first.appearance::class
        }
    }

    private inline fun <T> selectedValue(read: (Recipe) -> T): BatchValue<T> {
        val first = selected.firstOrNull() ?: return BatchValue.Empty
        val value = read(current.getValue(first))
        return if (selected.all { read(current.getValue(it)) == value }) BatchValue.Shared(value) else BatchValue.Mixed
    }

    fun setAppearanceStrength(percent: Int): BatchEditRejection? {
        if (!canEdit || selected.isEmpty()) return null
        if (!canSetAppearanceStrength || percent !in 0..100) {
            return BatchEditRejection(selected.associateWith {
                OperationError(OperationErrorCode.INVALID_INPUT, false, "batch_strength_unavailable", it.value)
            })
        }
        return change { recipe ->
            val strength = percent / 100.0
            val next = when (val appearance = recipe.appearance) {
                is AppearanceRecipe.PaperGainV1 -> appearance.copy(strength = strength)
                is AppearanceRecipe.NaturalLV1 -> appearance.copy(strength = strength)
                is AppearanceRecipe.DocumentColorV1 -> appearance.copy(strength = strength)
                is AppearanceRecipe.PaperShadowV1 -> appearance.copy(strength = strength)
                is AppearanceRecipe.ColorBoostV1 -> appearance.copy(strength = strength)
                else -> error("Strength command was not preflighted")
            }
            recipe.copy(appearance = next)
        }
    }

    private fun change(look: BatchLook? = null, build: (Recipe) -> Recipe): BatchEditRejection? {
        if (!canEdit || selected.isEmpty()) return null
        val before = LinkedHashMap<PageId, Recipe>()
        val after = LinkedHashMap<PageId, Recipe>()
        for (id in selected) {
            val previous = current.getValue(id)
            val next = build(previous)
            before[id] = previous
            after[id] = next
        }
        validate(after)?.let { return it }
        after.entries.removeAll { (id, recipe) -> recipe == before.getValue(id) }
        if (after.isNotEmpty()) {
            before.keys.retainAll(after.keys)
            replace(after)
            history.addLast(Change(before, after, look))
            if (look != null) lastLookChange = look
            if (history.size > 32) history.removeFirst()
            future.clear()
        }
        return null
    }

    private fun validate(candidates: Map<PageId, Recipe>): BatchEditRejection? {
        val issues = candidates.mapNotNull { (id, recipe) -> admit(id, recipe)?.let { id to it } }.toMap()
        return if (issues.isEmpty()) null else BatchEditRejection(issues)
    }

    private fun replace(changes: Map<PageId, Recipe>) {
        changes.keys.forEach {
            generations[it] = Math.addExact(previewGeneration(it), 1L)
            proofs.remove(it)
        }
        current.putAll(changes)
    }

    fun undo() { if (canUndo) history.removeLast().let { replace(it.before); future.addLast(it) } }
    fun redo() { if (canRedo) future.removeLast().let { replace(it.after); history.addLast(it) } }

    fun cancel(): Boolean {
        if (!canEdit) return false
        current.clear()
        current.putAll(accepted)
        closed = true
        return true
    }

    suspend fun done(): BatchEditOutcome {
        if (saving || closed) return BatchEditOutcome.Busy
        if (!canDone) return BatchEditOutcome.NeedsRefresh
        val changes = entries.values.mapNotNull { entry ->
            val recipe = current.getValue(entry.pageId)
            if (RecipeCodec.hash(recipe) == entry.recipeHash) null else BatchRecipeChange(entry.pageId, entry.recipeRevision, recipe)
        }
        if (changes.isEmpty()) { closed = true; return BatchEditOutcome.Unchanged }
        validate(changes.associate { it.pageId to it.recipe })?.let { return BatchEditOutcome.Refused(it) }
        saving = true
        try {
            return when (val result = save(document, revision, changes).also { currentCoroutineContext().ensureActive() }) {
                is DocumentMutationResult.Applied -> {
                    val undo = result.undoId
                    if (undo == null || result.documentRevision <= revision || result.documentRevision - revision != 1L ||
                        result.affectedPageIds != changes.map { it.pageId }) {
                        saveBlock = BatchSaveBlock.UNCONFIRMED
                        BatchEditOutcome.NeedsRefresh
                    } else { closed = true; BatchEditOutcome.Saved(undo, result.affectedPageIds.toList()) }
                }
                is DocumentMutationResult.Conflict -> {
                    saveBlock = BatchSaveBlock.CONFLICT
                    BatchEditOutcome.Conflict(result.actualRevision)
                }
                is DocumentMutationResult.Rejected -> {
                    if (result.error.code == OperationErrorCode.REVISION_CONFLICT) saveBlock = BatchSaveBlock.CONFLICT
                    BatchEditOutcome.Failed(result.error)
                }
            }
        } catch (canceled: CancellationException) {
            saveBlock = BatchSaveBlock.UNCONFIRMED
            throw canceled
        } catch (_: Exception) {
            saveBlock = BatchSaveBlock.UNCONFIRMED
            return BatchEditOutcome.NeedsRefresh
        } finally { saving = false }
    }

    /** A readback may authorize a new explicit Done. It never writes, relabels another writer's result, or replays an unconfirmed save. */
    fun reconcile(live: List<EditablePage>): BatchReadback {
        val block = saveBlock ?: return BatchReadback.ALBUM_CHANGED
        val liveRevision = live.firstOrNull()?.documentRevision ?: return BatchReadback.ALBUM_CHANGED
        if (saving || closed || liveRevision < revision || live.map { it.pageId } != entries.keys.toList() ||
            live.any { it.documentRevision != liveRevision || it.documentId != document || it.sourceId != entries.getValue(it.pageId).sourceId }) {
            return BatchReadback.ALBUM_CHANGED
        }
        val unchanged = live.all { it == entries.getValue(it.pageId).copy(documentRevision = liveRevision) }
        // A known conflict may be only a metadata change (for example a rename). An uncertain write is retryable only against its exact unchanged baseline.
        if (unchanged && (block == BatchSaveBlock.CONFLICT || liveRevision == revision)) {
            entries = live.associateBy { it.pageId }
            revision = liveRevision
            saveBlock = null
            return BatchReadback.CAN_RETRY
        }
        if (block == BatchSaveBlock.UNCONFIRMED && liveRevision > revision &&
            live.all { it.recipe == current.getValue(it.pageId) && it.recipeHash == RecipeCodec.hash(it.recipe) }) {
            return BatchReadback.MATCHES_DRAFT
        }
        return BatchReadback.ALBUM_CHANGED
    }

    fun acceptsPreview(page: EditablePage, request: RenderRequest): Boolean =
        !closed && entries[page.pageId] == page &&
            request == batchPreviewRequest(page, current.getValue(page.pageId), previewGeneration(page.pageId))

    fun acceptPreview(page: EditablePage, request: RenderRequest, proof: BatchCorrectionProof): Boolean {
        if (!acceptsPreview(page, request) || proof.request != request) return false
        proofs[page.pageId] = proof
        return true
    }

    fun takeLastLookChange(): BatchLook? {
        val look = lastLookChange
        lastLookChange = null
        return look
    }

    fun attachConfirmation(confirmation: Long) {
        val change = history.lastOrNull() ?: return
        if (change.look != null) change.confirmation = confirmation
    }

    /** Latest surviving deliberate method action for a page in the confirmed changed set; no request is rebuilt. */
    fun latestCorrection(changed: Set<PageId>): BatchCorrectionApplication? {
        for (change in history.asReversed()) {
            val look = change.look ?: continue
            val confirmation = change.confirmation ?: return null
            // A command survives only if at least one saved page actually changed method. A command
            // containing only tuning-only or restored-page members did not survive into this save, so
            // it must not hide an older deliberate method action. Once a command survives, every saved
            // method-changing member is considered; a missing or mismatched proof blocks fallback to
            // older actions rather than reviving an earlier choice.
            val eligible = change.after.keys.filter { pageId ->
                pageId in changed && !EditorLooks.isMethod(change.before.getValue(pageId), look.card)
            }
            if (eligible.isEmpty()) continue
            for (pageId in eligible) {
                val proof = proofs[pageId] ?: continue
                val page = entries.getValue(pageId)
                if (proof.request.pageId != page.pageId.value || proof.request.sourceId != page.sourceId.value ||
                    proof.request.recipeRevision != page.recipeRevision || proof.request.recipe != current.getValue(pageId) ||
                    proof.request.generation != previewGeneration(pageId) || !proof.proves(look)) continue
                return BatchCorrectionApplication(pageId, look, confirmation, proof)
            }
            return null
        }
        return null
    }
}

internal fun batchPreviewRequest(page: EditablePage, recipe: Recipe, generation: Long): RenderRequest =
    RenderRequest(page.sourceId.value, recipe.geometry.source.sourcePixelHash, page.pageId.value, page.recipeRevision,
        recipe, GeometrySizing.output(recipe.geometry, RenderPurpose.PREVIEW, 192), generation, null, FallbackPolicy.FAIL)

internal fun Recipe.batchCorrection(): BatchCorrection = when (binary) {
    BinaryRecipe.GrayscaleV1 -> BatchCorrection(BatchLook.GRAY)
    is BinaryRecipe.SauvolaV1 -> BatchCorrection(BatchLook.BINARY)
    null -> when (appearance) {
        AppearanceRecipe.NoneV1 -> BatchCorrection(BatchLook.NONE, denoise != null || detail != null)
        is AppearanceRecipe.PaperGainV1 -> BatchCorrection(BatchLook.PAPER)
        is AppearanceRecipe.NaturalLV1 -> BatchCorrection(BatchLook.NATURAL)
        is AppearanceRecipe.DocumentColorV1 -> BatchCorrection(BatchLook.DOCUMENT_COLOR)
        is AppearanceRecipe.PaperShadowV1 -> BatchCorrection(BatchLook.PAPER_SHADOW)
        is AppearanceRecipe.ColorBoostV1 -> BatchCorrection(BatchLook.COLOR_BOOST)
        is AppearanceRecipe.ProviderAppearanceV1 -> {
            val provider = appearance as AppearanceRecipe.ProviderAppearanceV1
            when {
                !GcdrNetGc.supports(provider) -> BatchCorrection(null)
                provider.strength == GcdrNetGc.LIGHT -> BatchCorrection(BatchLook.NEURAL_LIGHT)
                provider.strength == GcdrNetGc.MEDIUM -> BatchCorrection(BatchLook.NEURAL_MEDIUM)
                else -> BatchCorrection(null)
            }
        }
        else -> BatchCorrection(null)
    }
}

internal fun Recipe.batchStrength(): Double? = if (binary is BinaryRecipe.SauvolaV1) null else when (val method = appearance) {
    is AppearanceRecipe.PaperGainV1 -> method.strength
    is AppearanceRecipe.NaturalLV1 -> method.strength
    is AppearanceRecipe.DocumentColorV1 -> method.strength
    is AppearanceRecipe.PaperShadowV1 -> method.strength
    is AppearanceRecipe.ColorBoostV1 -> method.strength
    is AppearanceRecipe.ProviderAppearanceV1 -> if (GcdrNetGc.supports(method)) method.strength else null
    else -> null
}
