package app.pristinepage.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.pristinepage.R
import app.pristinepage.core.pipeline.Recipe

internal enum class EditorLookCard(val id: String, val label: Int, val sample: Int?, val description: Int? = null) {
    NONE("none", R.string.editor_look_none, R.drawable.editor_look_sample_none),
    PAPER("paper", R.string.editor_look_paper, R.drawable.editor_look_sample_paper),
    NATURAL("natural", R.string.editor_look_natural, R.drawable.editor_look_sample_natural),
    GRAY("gray", R.string.editor_look_gray, R.drawable.editor_look_sample_gray),
    BINARY("binary", R.string.editor_look_binary, R.drawable.editor_look_sample_binary),
    DOCUMENT_COLOR("document-color", R.string.editor_look_document_color, null, R.string.editor_look_document_color_description),
    PAPER_SHADOW("paper-shadow", R.string.editor_look_paper_shadow, null, R.string.editor_look_paper_shadow_description),
    COLOR_BOOST("color-boost", R.string.editor_look_color_boost, null, R.string.editor_look_color_boost_description),
    NEURAL_LIGHT("neural-light", R.string.editor_look_neural_light, null, R.string.editor_look_neural_light_description),
    NEURAL_MEDIUM("neural-medium", R.string.editor_look_neural_medium, null, R.string.editor_look_neural_medium_description);

    val neural: Boolean get() = this == NEURAL_LIGHT || this == NEURAL_MEDIUM
}

internal fun adjacentLook(selected: EditorLookCard?, delta: Int, showNeural: Boolean = false): EditorLookCard? {
    require(delta == -1 || delta == 1)
    val visible = EditorLookCard.entries.filter { showNeural || !it.neural }
    val current = visible.indexOf(selected)
    if (current >= 0) return visible.getOrNull(current + delta)
    // A neural recipe selected in the dedicated panel has no generic card. Leave
    // the forward arrow disabled and the backward arrow at the last visible card.
    if (selected != null && selected.neural) return if (delta < 0) visible.lastOrNull() else null
    return visible.getOrNull(if (delta > 0) 0 else visible.lastIndex)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EditorLookCarousel(selected: EditorLookCard?, enabled: Boolean, onChooseLook: (String) -> Unit, showNeural: Boolean = false) {
    val previous = adjacentLook(selected, -1, showNeural)
    val next = adjacentLook(selected, 1, showNeural)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { previous?.let { onChooseLook(it.id) } }, enabled = enabled && previous != null) {
            Text(stringResource(R.string.atelier_look_previous))
        }
        TextButton(onClick = { next?.let { onChooseLook(it.id) } }, enabled = enabled && next != null) {
            Text(stringResource(R.string.atelier_look_next))
        }
    }
    // Only the selected recipe renders the user's page. These bundled examples are inert and never part of a preview request.
    Row(
        modifier = Modifier.fillMaxWidth().testTag("editor-looks-row").horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (card in EditorLookCard.entries.filter { showNeural || !it.neural }) {
            val isSelected = selected == card
            val request = remember(card) { BringIntoViewRequester() }
            LaunchedEffect(isSelected) { if (isSelected) request.bringIntoView() }
            val colors = MaterialTheme.colorScheme
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = if (isSelected) colors.secondaryContainer else colors.surfaceVariant,
                border = BorderStroke(if (isSelected) 2.dp else 1.dp, if (isSelected) colors.primary else colors.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.width(124.dp)
                        .bringIntoViewRequester(request)
                        .testTag("editor-look-${card.id}")
                        .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton, onClick = { onChooseLook(card.id) })
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val sample = card.sample
                    if (sample != null) Image(painterResource(sample), contentDescription = null, modifier = Modifier.fillMaxWidth().height(84.dp))
                    else card.description?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
                    Text(stringResource(card.label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

internal fun Recipe.matchingLook(): EditorLookCard? =
    EditorLookCard.entries.firstOrNull { EditorLooks.select(this, it.id) == this }
