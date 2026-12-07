package app.pristinepage.editor

import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.pristinepage.PristinePageApplication
import app.pristinepage.R
import app.pristinepage.core.pipeline.PointPx
import app.pristinepage.core.pipeline.QuadPx
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.recipe.AutomaticGeometryChoice
import app.pristinepage.core.recipe.GeometryRecipe
import app.pristinepage.core.recipe.PaddleUvDoc
import app.pristinepage.image.preview.OriginalPreviewBitmap
import app.pristinepage.image.provider.NeuralPageDetection
import app.pristinepage.image.provider.NeuralPageDetection.Availability
import java.io.IOException
import kotlinx.coroutines.*

private data class FrameReview(val corners: QuadPx, val answer: CompletableDeferred<Boolean>)

internal data class CurveBudgetMiB(val required: Long, val available: Long, val total: Long)
internal data class CurveActionDisplay(val showAction: Boolean, val fits: Boolean, val budget: CurveBudgetMiB?)

internal fun curveActionDisplay(selected: Boolean, status: Availability, needed: Long?, available: Long, total: Long): CurveActionDisplay {
    val showAction = !selected || status == Availability.INSUFFICIENT_MEMORY
    val fits = needed != null && needed <= available && status == Availability.READY
    val budget = if (needed != null && (status == Availability.READY || needed > available || status == Availability.INSUFFICIENT_MEMORY))
        CurveBudgetMiB((needed + 1048575) shr 20, available shr 20, total shr 20) else null
    return CurveActionDisplay(showAction, fits, budget)
}

internal enum class NeuralPickerKind { DETECTION, CURVED, APPEARANCE }

internal class NeuralModelPicker(val service: NeuralPageDetection, val kind: NeuralPickerKind) {
    var imports by mutableIntStateOf(0)
    var importing by mutableStateOf(false)
    var failed by mutableStateOf(false)
    lateinit var launch: () -> Unit
}

/** Register at the editor screen, not on its preview bitmap: Android stops that preview while Files owns the foreground. */
@Composable internal fun rememberNeuralModelPicker(curved: Boolean = false): NeuralModelPicker? =
    rememberNeuralModelPicker(if (curved) NeuralPickerKind.CURVED else NeuralPickerKind.DETECTION)

@Composable internal fun rememberNeuralModelPicker(kind: NeuralPickerKind): NeuralModelPicker? {
    val context = LocalContext.current
    val app = context.applicationContext as? PristinePageApplication ?: return null
    val runtime = app.services.providerAppearanceRuntime()
    val model = remember(app, kind, runtime) {
        val service = if (runtime != null) NeuralPageDetection.open(app, app.services.budget, runtime)
            else NeuralPageDetection.openWithoutAppearance(app, app.services.budget)
        NeuralModelPicker(service, kind)
    }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) { model.failed = true; return@rememberLauncherForActivityResult }
        model.importing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    val source = { app.contentResolver.openInputStream(uri) ?: throw IOException() }
                    when (kind) {
                        NeuralPickerKind.CURVED -> model.service.importCurvedModel({ job.ensureActive() }, source)
                        NeuralPickerKind.APPEARANCE -> model.service.importAppearanceModel({ job.ensureActive() }, source)
                        NeuralPickerKind.DETECTION -> model.service.importModel({ job.ensureActive() }, source)
                    }
                }
                model.failed = false
            } catch (_: IOException) { model.failed = true }
            catch (_: SecurityException) { model.failed = true }
            finally { model.importing = false; model.imports++ }
        }
    }
    SideEffect { model.launch = { picker.launch(arrayOf("*/*")) } }
    return model
}

/** Candidate card for the protected GC-only look. It never substitutes a classical result when unavailable. */
@Composable internal fun NeuralIlluminationPanel(
    model: NeuralModelPicker,
    draft: Recipe?,
    enabled: Boolean,
    choose: (String) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(model) { mutableStateOf<Availability?>(null) }
    LaunchedEffect(model, model.imports, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            status = withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                model.service.appearanceAvailability { context.ensureActive() }
            }
        }
    }
    Text(stringResource(R.string.neural_illumination_title), style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.neural_illumination_description), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
    val appearance = draft?.appearance as? app.pristinepage.core.recipe.AppearanceRecipe.ProviderAppearanceV1
    when (status) {
        Availability.READY -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, label, strength) in listOf(
                    Triple("neural-light", R.string.neural_illumination_light, app.pristinepage.core.recipe.GcdrNetGc.LIGHT),
                    Triple("neural-medium", R.string.neural_illumination_medium, app.pristinepage.core.recipe.GcdrNetGc.MEDIUM),
                )) {
                    androidx.compose.material3.FilterChip(
                        selected = appearance != null && appearance.strength == strength && app.pristinepage.core.recipe.GcdrNetGc.supports(appearance),
                        onClick = { choose(id) },
                        enabled = enabled && !model.importing,
                        label = { Text(stringResource(label)) },
                        modifier = Modifier.testTag("editor-look-$id"),
                    )
                }
            }
            if (appearance != null && app.pristinepage.core.recipe.GcdrNetGc.supports(appearance)) {
                Text(stringResource(R.string.neural_illumination_selected,
                    if (appearance.strength == app.pristinepage.core.recipe.GcdrNetGc.LIGHT) stringResource(R.string.neural_illumination_light)
                    else stringResource(R.string.neural_illumination_medium)))
            } else Text(stringResource(R.string.neural_illumination_off), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        }
        Availability.NEEDS_MODEL, Availability.INVALID_MODEL -> {
            Text(stringResource(R.string.neural_illumination_needs_model), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            TextButton(onClick = model.launch, enabled = enabled && !model.importing) {
                Text(stringResource(if (status == Availability.INVALID_MODEL) R.string.neural_illumination_repair else R.string.neural_illumination_import))
            }
        }
        Availability.UNSUPPORTED, Availability.INSUFFICIENT_MEMORY, Availability.UNAVAILABLE ->
            Text(stringResource(R.string.neural_illumination_unavailable), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        null -> Unit
    }
    if (model.failed) Text(stringResource(R.string.neural_illumination_refused), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
}

@Composable internal fun NeuralCurveAction(model: NeuralModelPicker, draft: Recipe, encodedBytes: Long?, enabled: Boolean, choose: () -> Unit) {
    val geometry = draft.geometry
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(model) { mutableStateOf<Availability?>(null) }
    LaunchedEffect(model, model.imports, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            status = withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                model.service.curvedAvailability { context.ensureActive() }
            }
        }
    }
    val provider = (geometry as? GeometryRecipe.RoughCropDewarp)?.provider
    val selected = provider == PaddleUvDoc.reference
    val legacy = provider == PaddleUvDoc.nativeReference
    val availability = status ?: return
    if (availability == Availability.UNSUPPORTED && !selected && !legacy) return
    val headroom by model.service.availableBytes.collectAsStateWithLifecycle()
    val needed = remember(model, draft, encodedBytes) { model.service.curvedPreviewRequirement(draft, encodedBytes) }
    val display = curveActionDisplay(selected, availability, needed, headroom, model.service.capacityBytes)
    Text(stringResource(when {
        selected -> R.string.neural_curve_selected
        legacy -> R.string.neural_curve_native_selected
        else -> R.string.neural_curve_source
    }))
    when (availability) {
        Availability.NEEDS_MODEL, Availability.INVALID_MODEL -> TextButton(onClick = model.launch, enabled = enabled && !model.importing) {
            Text(stringResource(if (availability == Availability.INVALID_MODEL) R.string.neural_curve_repair else R.string.neural_curve_import))
        }
        Availability.READY, Availability.INSUFFICIENT_MEMORY -> {
            if (display.showAction) {
                Button(onClick = choose, enabled = enabled && geometry.outputQuarterTurns == 0 && display.fits, modifier = Modifier.testTag("editor-neural-curved")) {
                    Text(stringResource(R.string.neural_curve_action))
                }
                if (geometry.outputQuarterTurns != 0) Text(stringResource(R.string.neural_curve_rotation))
                if (needed == null) Text(stringResource(R.string.neural_curve_size))
            }
        }
        else -> Text(stringResource(R.string.neural_curve_unavailable))
    }
    display.budget?.let {
        Text(stringResource(R.string.neural_curve_budget, it.required, it.available, it.total))
        if (!display.fits) Text(stringResource(R.string.neural_curve_budget_shortfall))
    }
    if (model.failed) Text(stringResource(R.string.neural_curve_refused))
}

/** Deliberately separate from the automatic seed and classical buttons. The analysis ticket stays live until the review dialog is answered or the editor invalidates the job. */
@Composable internal fun NeuralFrameAction(model: NeuralModelPicker, image: OriginalPreviewBitmap, geometry: GeometryRecipe.Perspective, session: EditorSession, enabled: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Availability?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }
    var review by remember { mutableStateOf<FrameReview?>(null) }
    LaunchedEffect(model, lifecycle, model.imports, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            status = withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                model.service.availability { context.ensureActive() }
            }
        }
    }
    when (status) {
        Availability.NEEDS_MODEL -> TextButton(enabled = enabled && !model.importing, onClick = { model.launch() }) {
            Text(stringResource(R.string.neural_import_model))
        }
        Availability.INVALID_MODEL -> TextButton(enabled = enabled && !model.importing, onClick = { model.launch() }) {
            Text(stringResource(R.string.neural_repair_model))
        }
        Availability.INSUFFICIENT_MEMORY -> Text(stringResource(R.string.neural_detection_memory))
        Availability.UNAVAILABLE -> Text(stringResource(R.string.neural_unavailable))
        Availability.READY -> Button(enabled = enabled && !busy, modifier = Modifier.testTag("editor-detect-neural"), onClick = {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                busy = true
                message = 0
                val ticket = session.beginFrameAnalysis(geometry, coroutineContext[Job])
                if (ticket == null) {
                    message = R.string.neural_busy
                    busy = false
                    return@launch
                }
                try {
                    val bitmap = image.bitmap
                    val proposal = withContext(Dispatchers.Default) {
                        val job = currentCoroutineContext()
                        model.service.detect(bitmap) { job.ensureActive() }
                    }
                    val quad = proposal.quad
                    if (!proposal.detected || quad == null) {
                        message = when (proposal.reason) {
                            "RESOURCE_LIMIT" -> R.string.atelier_frame_resources
                            "DETECTOR_UNAVAILABLE", "STORAGE_FAILED" -> R.string.neural_unavailable
                            "LOW_CONFIDENCE", "INVALID_GEOMETRY" -> R.string.neural_no_page
                            else -> R.string.neural_inference_failed
                        }
                        refresh++
                        return@launch
                    }
                    val source = geometry.source.sourceSize
                    // This is the inverse of the preview's half-pixel resize, followed by the editor's source-center normalization.
                    fun point(p: PointPx) = PointPx(((p.x + .5) * source.width / bitmap.width - .5) / (source.width - 1),
                        ((p.y + .5) * source.height / bitmap.height - .5) / (source.height - 1))
                    val normalized = QuadPx(point(quad.tl), point(quad.tr), point(quad.br), point(quad.bl))
                    val result = FrameReview(normalized, CompletableDeferred())
                    review = result
                    if (result.answer.await() && !session.useDetectedFrame(ticket, normalized, AutomaticGeometryChoice.NEURAL_DOC_QUAD)) message = R.string.atelier_frame_not_replaced
                } finally {
                    review = null
                    busy = false
                    session.endFrameAnalysis(ticket)
                }
            }
        }) { Text(stringResource(R.string.neural_detect_page)) }
        null, Availability.UNSUPPORTED -> Unit
    }
    if (model.failed) Text(stringResource(R.string.neural_model_refused))
    if (message != 0) Text(stringResource(message))
    review?.let { proposal ->
        AlertDialog(onDismissRequest = { proposal.answer.complete(false) },
            title = { Text(stringResource(R.string.neural_review_corners)) },
            text = {
                val bitmap = image.bitmap
                Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).testTag("neural-corner-proposal")) {
                    Image(bitmap.asImageBitmap(), stringResource(R.string.editor_original_description), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    Canvas(Modifier.fillMaxSize()) {
                        val scale = minOf(size.width / bitmap.width, size.height / bitmap.height)
                        val w = bitmap.width * scale
                        val h = bitmap.height * scale
                        val points = proposal.corners.points().map { Offset((size.width - w) / 2 + it.x.toFloat() * w, (size.height - h) / 2 + it.y.toFloat() * h) }
                        points.forEachIndexed { index, p ->
                            val next = points[(index + 1) % points.size]
                            drawLine(Color.Black, p, next, 4.dp.toPx()); drawLine(Color.White, p, next, 2.dp.toPx())
                            drawCircle(Color.Black, 5.dp.toPx(), p); drawCircle(Color.White, 3.dp.toPx(), p)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { proposal.answer.complete(true) }) { Text(stringResource(R.string.neural_accept)) } },
            dismissButton = { TextButton(onClick = { proposal.answer.complete(false) }) { Text(stringResource(R.string.neural_discard)) } })
    }
}
