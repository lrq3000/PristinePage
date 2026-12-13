package app.pristinepage.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pristinepage.ApplicationServices
import app.pristinepage.R
import app.pristinepage.core.pipeline.Recipe
import app.pristinepage.core.pipeline.RenderRequest
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.DocumentOverview
import app.pristinepage.data.model.EditablePage
import app.pristinepage.data.model.PageId
import app.pristinepage.library.errorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun BatchEditScreen(
    host: BatchHost,
    owner: BatchEditViewModel,
    services: ApplicationServices,
    onReconcile: (LibraryActivation, DocumentOverview) -> Unit,
    onExport: (LibraryActivation, DocumentOverview, Set<PageId>) -> Unit = { _, _, _ -> },
) {
    val draft = host.draft
    val album = checkNotNull(host.album)
    val activation = checkNotNull(host.issuingActivation)
    val selected = draft?.selection.orEmpty()
    val recipes = draft?.recipes.orEmpty()
    val uncertain = host.saveBlock == BatchSaveBlock.UNCONFIRMED
    val canEdit = draft != null && !host.saving && !uncertain
    val canDone = draft?.canDone == true && !host.saving
    val canCheck = !host.saving && (host.saveBlock != null || draft == null && (host.error != null || host.rejection != null))
    val canSetStrength = draft?.canSetAppearanceStrength == true
    val strength = draft?.appearanceStrength()
    val permit = remember { Semaphore(1) }
    val ordinals = remember(album.pages) { album.pages.associate { it.pageId to it.ordinal + 1 } }
    var discard by rememberSaveable { mutableStateOf(false) }
    var correction by rememberSaveable { mutableStateOf(false) }
    var look by rememberSaveable { mutableStateOf<BatchLook?>(null) }
    var showStrength by rememberSaveable { mutableStateOf(false) }

    fun close() {
        if (host.saving) return
        if (uncertain || host.saveBlock != null || draft == null) onReconcile(activation, album)
        if (uncertain) owner.closeUnconfirmed() else owner.cancel()
    }

    fun exit() {
        if (host.saving) return
        if (draft?.dirty == true) discard = true else close()
    }

    BackHandler { exit() }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(stringResource(R.string.atelier_batch_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall)
        val columns = if (LocalDensity.current.fontScale >= 1.5f) GridCells.Fixed(1) else GridCells.Adaptive(140.dp)
        LazyVerticalGrid(columns, Modifier.weight(1f).testTag("atelier-batch-pages"),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (host.saving || draft == null && host.error == null && host.rejection == null && host.readback == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    BatchFeedback(host, ordinals)
                    if (canCheck) {
                        TextButton(owner::checkAlbum, modifier = Modifier.batchControl("check-album")) {
                            Text(stringResource(R.string.atelier_batch_check_album))
                        }
                    }
                    Text(stringResource(R.string.atelier_batch_selected, selected.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (draft != null) {
                        val count = draft.editedCount
                        Text(pluralStringResource(R.plurals.atelier_batch_edited_count, count, count))
                    }
                    FlowRow {
                        TextButton({ owner.edit { selectAll(); null } }, enabled = canEdit,
                            modifier = Modifier.batchControl("all")) { Text(stringResource(R.string.atelier_batch_all)) }
                        TextButton({ owner.edit { clearSelection(); null } }, enabled = canEdit && selected.isNotEmpty(),
                            modifier = Modifier.batchControl("clear")) { Text(stringResource(R.string.atelier_batch_clear)) }
                        TextButton({ owner.edit { rotateClockwise() } }, enabled = canEdit && selected.isNotEmpty(),
                            modifier = Modifier.batchControl("rotate")) { Text(stringResource(R.string.atelier_batch_rotate)) }
                        TextButton({ correction = true }, enabled = canEdit && selected.isNotEmpty(),
                            modifier = Modifier.batchControl("correction")) { Text(stringResource(R.string.atelier_batch_correction)) }
                        OutlinedButton(onClick = { onExport(activation, album, selected) },
                            enabled = canDone && selected.isNotEmpty() && draft?.dirty == false,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("album-export-selected")) {
                            Text(stringResource(R.string.album_export_selected))
                        }
                    }
                    when (val rotation = draft?.rotation()) {
                        is BatchValue.Shared -> Text(stringResource(R.string.atelier_batch_angle, rotation.value * 90))
                        BatchValue.Mixed -> Text(stringResource(R.string.atelier_batch_rotation_mixed))
                        else -> Unit
                    }
                    when (val method = draft?.correction()) {
                        is BatchValue.Shared -> Text(stringResource(R.string.atelier_batch_correction_value, method.value.label()))
                        BatchValue.Mixed -> Text(stringResource(R.string.atelier_batch_correction_mixed))
                        else -> Unit
                    }
                    StrengthSummary(strength)
                }
            }
            itemsIndexed(host.pages, key = { _, page -> page.pageId.value }) { index, page ->
                val session = checkNotNull(draft)
                val recipe = recipes.getValue(page.pageId)
                val isSelected = page.pageId in selected
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                ) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("atelier-batch-page-${page.pageId.value}")
                            .toggleable(isSelected, enabled = canEdit, role = Role.Checkbox,
                                onValueChange = { owner.edit { toggle(page.pageId); null } }).padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(isSelected, onCheckedChange = null)
                            Text(stringResource(R.string.page_number, index + 1))
                        }
                        BatchPreview(activation, page, recipe, session.previewGeneration(page.pageId), services, permit,
                            accepts = { request -> owner.state.value.draft === session && session.acceptsPreview(page, request) },
                            accept = { request, proof -> owner.acceptPreview(activation, session, page, request, proof) })
                        Text(stringResource(R.string.atelier_batch_angle, recipe.geometry.outputQuarterTurns * 90),
                            style = MaterialTheme.typography.labelMedium)
                        Text(recipe.batchCorrection().label(), style = MaterialTheme.typography.labelMedium)
                        recipe.batchStrength()?.let { value ->
                            Text(stringResource(R.string.atelier_batch_strength_value, (value * 100).roundToInt()),
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton({ owner.edit { undo(); null } }, enabled = canEdit && draft?.canUndo == true,
                modifier = Modifier.batchControl("undo")) { Text(stringResource(R.string.atelier_batch_undo)) }
            TextButton({ owner.edit { redo(); null } }, enabled = canEdit && draft?.canRedo == true,
                modifier = Modifier.batchControl("redo")) { Text(stringResource(R.string.atelier_batch_redo)) }
            TextButton(::exit, enabled = !host.saving, modifier = Modifier.batchControl("cancel")) {
                Text(stringResource(if (uncertain) R.string.atelier_batch_close else R.string.atelier_batch_cancel))
            }
            Button(owner::done, enabled = canDone, modifier = Modifier.batchControl("done")) {
                Text(stringResource(R.string.atelier_batch_done))
            }
        }
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text(stringResource(if (uncertain) R.string.atelier_batch_close else R.string.atelier_batch_discard_title)) },
            text = { Text(stringResource(if (uncertain) R.string.atelier_batch_close_unconfirmed else R.string.atelier_batch_discard_body)) },
            confirmButton = {
                if (!uncertain) TextButton(onClick = { discard = false; owner.done() },
                    enabled = canDone, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.atelier_batch_done))
                }
            },
            dismissButton = {
                FlowRow {
                    TextButton(onClick = { discard = false }, modifier = Modifier.batchControl("keep")) {
                        Text(stringResource(if (uncertain) R.string.atelier_batch_keep_open else R.string.atelier_batch_keep))
                    }
                    TextButton(onClick = { discard = false; close() }, enabled = !host.saving,
                        modifier = Modifier.batchControl("discard")) {
                        Text(stringResource(if (uncertain) R.string.atelier_batch_close else R.string.atelier_batch_discard))
                    }
                }
            },
        )
    }
    if (correction) {
        AlertDialog(
            onDismissRequest = { correction = false },
            title = { Text(stringResource(R.string.atelier_batch_correction)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (preset in BatchLook.entries) {
                        TextButton(onClick = { correction = false; look = preset }, enabled = canEdit && selected.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth().batchControl("look-${preset.recipeId}")) {
                            Text(stringResource(preset.card.label))
                        }
                    }
                    StrengthSummary(strength)
                    if (!canSetStrength) Text(stringResource(R.string.atelier_batch_strength_incompatible))
                    TextButton(onClick = { correction = false; showStrength = true }, enabled = canEdit && canSetStrength,
                        modifier = Modifier.batchControl("strength")) { Text(stringResource(R.string.atelier_batch_change_strength)) }
                }
            },
            confirmButton = {
                TextButton(onClick = { correction = false }, modifier = Modifier.batchControl("close-correction")) {
                    Text(stringResource(R.string.atelier_batch_keep))
                }
            },
        )
    }
    look?.let { preset ->
        val changes = draft?.lookChanges(preset).orEmpty().entries.groupBy { it.value }
        AlertDialog(
            onDismissRequest = { look = null },
            title = { Text(stringResource(preset.card.label)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    preset.card.description?.let { Text(stringResource(it)) }
                    if (changes.isEmpty()) Text(stringResource(R.string.atelier_batch_look_unchanged))
                    for ((fields, pages) in changes) {
                        val pageNumbers = pages.map { ordinals.getValue(it.key) }.sorted().joinToString(", ")
                        val names = fields.map { stringResource(it.label) }.joinToString(", ")
                        Text(stringResource(R.string.atelier_batch_look_effect, pageNumbers, names))
                    }
                    Text(stringResource(R.string.atelier_batch_look_preserved))
                }
            },
            confirmButton = {
                TextButton(onClick = { look = null; owner.edit { chooseLook(preset) } },
                    enabled = canEdit && changes.isNotEmpty(), modifier = Modifier.batchControl("apply-look")) {
                    Text(stringResource(R.string.atelier_batch_apply))
                }
            },
            dismissButton = {
                TextButton(onClick = { look = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.atelier_batch_cancel))
                }
            },
        )
    }
    if (showStrength) {
        val shared = (strength as? BatchValue.Shared)?.value
        var text by rememberSaveable { mutableStateOf(shared?.let { (it * 100).roundToInt().toString() }.orEmpty()) }
        val percent = text.toIntOrNull()?.takeIf { it in 0..100 }
        AlertDialog(
            onDismissRequest = { showStrength = false },
            title = { Text(stringResource(R.string.atelier_batch_change_strength)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StrengthSummary(strength)
                    OutlinedTextField(text, { if (it.length <= 3 && it.all { digit -> digit in '0'..'9' }) text = it },
                        modifier = Modifier.testTag("atelier-batch-strength-input"),
                        label = { Text(stringResource(R.string.atelier_batch_strength_percent)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    percent?.let { owner.edit { setAppearanceStrength(it) } }
                    showStrength = false
                }, enabled = canEdit && canSetStrength && percent != null, modifier = Modifier.batchControl("apply-strength")) {
                    Text(stringResource(R.string.atelier_batch_apply))
                }
            },
            dismissButton = {
                TextButton(onClick = { showStrength = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.atelier_batch_cancel))
                }
            },
        )
    }
}

@Composable private fun BatchFeedback(host: BatchHost, ordinals: Map<PageId, Int>) {
    val message = when (host.readback) {
        BatchReadback.CAN_RETRY -> R.string.atelier_batch_retry_ready
        BatchReadback.ALBUM_CHANGED -> R.string.atelier_batch_changed
        BatchReadback.MATCHES_DRAFT -> R.string.atelier_batch_matches
        null -> when (host.saveBlock) {
            BatchSaveBlock.CONFLICT -> R.string.atelier_batch_conflict
            BatchSaveBlock.UNCONFIRMED -> R.string.atelier_batch_uncertain
            null -> null
        }
    }
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        message?.let { Text(stringResource(it)) }
        host.error?.let { Text(errorText(it), color = MaterialTheme.colorScheme.error) }
        val issues = host.rejection?.issues.orEmpty()
        if (issues.isNotEmpty()) {
            Text(stringResource(R.string.atelier_batch_refused), color = MaterialTheme.colorScheme.error)
            for ((code, pages) in issues.entries.groupBy { it.value.code }) {
                val numbers = pages.mapNotNull { ordinals[it.key] }.sorted().joinToString(", ")
                Text(stringResource(R.string.atelier_batch_page_error, numbers, errorText(code)),
                    color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable private fun StrengthSummary(strength: BatchValue<Double?>?) {
    when (strength) {
        BatchValue.Mixed -> Text(stringResource(R.string.atelier_batch_strength_mixed))
        is BatchValue.Shared -> strength.value?.let {
            Text(stringResource(R.string.atelier_batch_strength_value, (it * 100).roundToInt()))
        }
        else -> Unit
    }
}

@Composable private fun BatchPreview(
    issuedAt: LibraryActivation, page: EditablePage, recipe: Recipe, generation: Long,
    services: ApplicationServices, permit: Semaphore, accepts: (RenderRequest) -> Boolean,
    accept: (RenderRequest, BatchCorrectionProof) -> Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentAccepts by rememberUpdatedState(accepts)
    var image by remember(issuedAt, page, recipe, generation) { mutableStateOf<BatchPreviewDelivery?>(null) }
    var failed by remember(issuedAt, page, recipe, generation) { mutableStateOf(false) }
    LaunchedEffect(issuedAt, page, recipe, generation, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var owned: BatchPreviewDelivery? = null
            try {
                failed = false
                permit.withPermit {
                    val request = batchPreviewRequest(page, recipe, generation)
                    if (!currentAccepts(request)) return@repeatOnLifecycle
                    val delivered = services.renderDefaultBatchPreview(issuedAt, page, request)
                    owned = delivered
                    coroutineContext.ensureActive()
                    if (!currentAccepts(request)) return@repeatOnLifecycle
                    check(delivered.request == request)
                    image = delivered
                    accept(request, delivered.proof)
                }
                awaitCancellation()
            } catch (canceled: CancellationException) { throw canceled }
            catch (_: Exception) { failed = true }
            finally { image = null; owned?.close() }
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(max = 180.dp).aspectRatio(1.18f), contentAlignment = Alignment.Center) {
        val delivery = image
        if (delivery != null) {
            Image(delivery.bitmap.asImageBitmap(), stringResource(R.string.atelier_batch_preview_ready),
                Modifier.fillMaxSize().testTag("atelier-batch-preview-ready-${page.pageId.value}"), contentScale = ContentScale.Fit)
        } else {
            Text(stringResource(if (failed) R.string.atelier_batch_preview_failed else R.string.atelier_batch_preview_pending),
                Modifier.padding(4.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable private fun BatchCorrection.label(): String = stringResource(when {
    finishingOnly -> R.string.atelier_batch_finishing_only
    else -> look?.card?.label ?: R.string.atelier_batch_other_correction
})

private val BatchLookField.label: Int get() = when (this) {
    BatchLookField.APPEARANCE -> R.string.atelier_batch_field_appearance
    BatchLookField.DENOISE -> R.string.atelier_batch_field_denoise
    BatchLookField.DETAIL -> R.string.atelier_batch_field_detail
    BatchLookField.CONVERSION -> R.string.atelier_batch_field_conversion
}

private fun Modifier.batchControl(action: String): Modifier = heightIn(min = 48.dp).testTag("atelier-batch-$action")
