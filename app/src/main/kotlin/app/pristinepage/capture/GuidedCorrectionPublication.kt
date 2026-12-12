package app.pristinepage.capture

import app.pristinepage.batch.AutomaticRecipePreferences
import app.pristinepage.batch.ShapeMethod
import app.pristinepage.core.pipeline.FallbackPolicy
import app.pristinepage.core.pipeline.RenderCoordinator
import app.pristinepage.core.pipeline.RenderPurpose
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.core.pipeline.RenderResult
import app.pristinepage.core.pipeline.RenderStatus
import app.pristinepage.core.recipe.AppearanceRecipe
import app.pristinepage.data.model.DocumentId
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.editor.EditorLookCard
import app.pristinepage.editor.EditorLooks
import java.util.concurrent.atomic.AtomicBoolean

/** One direct album publication can learn from its own final render and delivery, not a prior preview or receipt replay. */
internal open class GuidedAlbumPublication(
    private val page: EditablePage,
    private val generation: Long,
    private val methods: List<Method>,
) {
    class Method(val proves: (RenderRequest, RenderResult) -> Boolean, val remember: () -> Unit)

    fun with(method: Method) = GuidedAlbumPublication(page, generation, methods + method)

    private val rendered = java.util.concurrent.atomic.AtomicReference<List<Method>>(emptyList())
    private val freshDefaultPublication = AtomicBoolean(false)

    fun recordFreshDefaultPublication() { freshDefaultPublication.set(true) }

    fun acceptDefault(document: DocumentId, pageIds: List<PageId>) {
        if (freshDefaultPublication.get()) accept(document, pageIds)
    }

    fun observe(renderer: RenderCoordinator): RenderCoordinator = object : RenderCoordinator {
        override suspend fun render(request: RenderRequest): RenderResult =
            renderer.render(request).also { result ->
                rendered.set(if (matchesReview(request, result)) methods.filter { it.proves(request, result) } else emptyList())
            }
    }

    fun accept(document: DocumentId, pageIds: List<PageId>) {
        if (document == page.documentId && pageIds.singleOrNull() == page.pageId)
            rendered.getAndSet(emptyList()).forEach { it.remember() }
    }

    private fun matchesReview(request: RenderRequest, result: RenderResult): Boolean {
        // The repository checks the exact sizing, raster liveness and immutable recipe again before committing.
        return result.request == request && result.status == RenderStatus.OK && request.fallback == FallbackPolicy.FAIL &&
            request.generation == generation && request.output.purpose == RenderPurpose.PREVIEW &&
            request.pageId == page.pageId.value && request.sourceId == page.sourceId.value &&
            request.sourcePixelHash == page.recipe.geometry.source.sourcePixelHash &&
            request.recipeRevision == page.recipeRevision && request.recipe == page.recipe
    }
}

internal class GuidedCorrectionPublication(
    preferences: AutomaticRecipePreferences, look: EditorLookCard, page: EditablePage, generation: Long, confirmation: Long,
) : GuidedAlbumPublication(page, generation, listOf(GuidedAlbumPublication.Method({ request, result -> provesCorrection(look, request, result) }) {
    preferences.rememberCorrection(confirmation, look)
}))

private fun provesCorrection(look: EditorLookCard, request: RenderRequest, result: RenderResult): Boolean {
    if (!EditorLooks.isMethod(request.recipe, look)) return false
    val stageId = when (look) {
        EditorLookCard.NONE -> "none_v1"
        EditorLookCard.PAPER -> "paper_gain_v1"
        EditorLookCard.NATURAL -> "natural_l_v1"
        EditorLookCard.DOCUMENT_COLOR -> "document_color_v1"
        EditorLookCard.PAPER_SHADOW -> "paper_shadow_v1"
        EditorLookCard.COLOR_BOOST -> "color_boost_v1"
        EditorLookCard.GRAY -> "grayscale_v1"
        EditorLookCard.BINARY -> "sauvola_v1"
        EditorLookCard.NEURAL_LIGHT, EditorLookCard.NEURAL_MEDIUM -> "gcdr_gc"
    }
    val stage = result.stages.singleOrNull { it.stageId == stageId } ?: return false
    if (stage.version != 1 || stage.outputSize != request.output.size) return false
    if (look.neural) {
        val method = request.recipe.appearance as? AppearanceRecipe.ProviderAppearanceV1 ?: return false
        val provider = stage.provider ?: return false
        return stage.outcome == "OK" && provider.id == method.providerId &&
            provider.contractVersion == method.contractVersion && provider.assetSha256 == method.assetSha256
    }
    // Existing classical exact-identity outcomes (including the explicit bypass) are successful executions.
    return stage.provider == null && (stage.outcome == "OK" || stage.outcome == "EXACT_IDENTITY")
}

internal fun guidedShapePublicationMethod(
    preferences: AutomaticRecipePreferences, method: ShapeMethod, confirmation: Long,
) = GuidedAlbumPublication.Method({ request, result ->
    val stageId = when (method) {
        ShapeMethod.PERSPECTIVE -> "perspective_v1"
        ShapeMethod.CLASSICAL_CURVE -> "manual_four_sides_v1"
    }
    val stage = result.stages.singleOrNull { it.stageId == stageId }
    val image = result.image
    method.matches(request.recipe.geometry) && image != null && image.width == request.output.size.width &&
        image.height == request.output.size.height && stage != null && stage.version == 1 && stage.provider == null &&
        stage.inputSize == request.recipe.geometry.source.sourceSize && stage.outputSize == request.output.size &&
        when (method) {
            ShapeMethod.PERSPECTIVE -> stage.outcome == "OK" || stage.outcome == "EXACT_PERMUTATION"
            ShapeMethod.CLASSICAL_CURVE -> stage.outcome == "OK" && "MANUAL_STRAIGHT_PERSPECTIVE" !in stage.warningCodes
        }
}) { preferences.rememberShape(confirmation, method) }
