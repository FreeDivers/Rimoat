package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.theme.Spacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LearningReviewActions(
    errorMessage: UiText?,
    effectiveSaving: Boolean,
    canSave: Boolean,
    onContinue: () -> Unit,
    onSave: () -> Unit
) {
    val continueLabel = stringResource(R.string.screen_continue_learning)
    val saveLabel = stringResource(R.string.screen_save)
    val savingLabel = stringResource(R.string.screen_saving)
    val measurer = rememberTextMeasurer()
    val buttonLabelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val (continueMinWidth, saveMinWidth) = remember(
        continueLabel,
        saveLabel,
        savingLabel,
        buttonLabelStyle,
        density,
        measurer
    ) {
        val continuePx = measurer.measure(continueLabel, buttonLabelStyle, softWrap = false).size.width
        val savePx = maxOf(
            measurer.measure(saveLabel, buttonLabelStyle, softWrap = false).size.width,
            measurer.measure(savingLabel, buttonLabelStyle, softWrap = false).size.width
        )
        with(density) {
            (continuePx.toDp() + 48.dp) to (savePx.toDp() + 26.dp + 48.dp)
        }
    }

    InlineNotice(errorMessage) { error ->
        Text(
            error.asString(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    val continueButton: @Composable (Modifier) -> Unit = { btnModifier ->
        FilledTonalButton(
            onClick = onContinue,
            shapes = ButtonDefaults.shapes(),
            enabled = !effectiveSaving,
            modifier = btnModifier.heightIn(min = 52.dp)
        ) {
            Text(continueLabel, style = MaterialTheme.typography.labelLarge)
        }
    }
    val saveButton: @Composable (Modifier) -> Unit = { btnModifier ->
        Button(
            onClick = onSave,
            shapes = ButtonDefaults.shapes(),
            enabled = canSave,
            modifier = btnModifier.heightIn(min = 52.dp)
        ) {
            val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
            StateFade(effectiveSaving, enterSpec = fadeSpec, exitSpec = fadeSpec) { saving ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (saving) {
                        ExpressiveButtonLoadingIndicator()
                        Spacer(modifier = Modifier.width(Spacing.small))
                        Text(savingLabel, style = MaterialTheme.typography.labelLarge)
                    } else {
                        Icon(Icons.Rounded.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(Spacing.small))
                        Text(saveLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val sideBySideMin = continueMinWidth + saveMinWidth + Spacing.small
        val equalSplitMin = maxOf(continueMinWidth, saveMinWidth) * 2 + Spacing.small
        if (availableWidth >= sideBySideMin) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (availableWidth >= equalSplitMin) {
                    continueButton(Modifier.weight(1f))
                    saveButton(Modifier.weight(1f))
                } else {
                    continueButton(Modifier)
                    saveButton(Modifier.weight(1f))
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                continueButton(Modifier.fillMaxWidth())
                saveButton(Modifier.fillMaxWidth())
            }
        }
    }
}
