package org.qinyan.rimoat.ui.learning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WizardCatalogFallbackDialog(
    state: CatalogFallbackState,
    applianceType: ApplianceType,
    onSelectModel: (Int) -> Unit,
    onTestModel: () -> Unit,
    onAdoptModel: () -> Unit,
    onChangeBrand: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val brandDisplay = state.brand.displayText.asString()
    val icon = getCategoryIcon(applianceType.catalogCode)

    MotionBasicAlertDialog(
        onDismissRequest = { if (!state.isAdopting) onDismiss() },
        animateSize = false
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            modifier = Modifier.testTag("wizard_catalog_fallback_dialog")
        ) {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(Spacing.extraLarge),
                verticalArrangement = Arrangement.spacedBy(Spacing.large)
            ) {
                Text(
                    text = stringResource(R.string.learning_catalog_fallback_title),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() }
                )
                StateSwap(
                    target = state.isLoading to state.models.isEmpty(),
                    enterSpec = AppMotion.current.fastEffectsSpec(),
                    crossfade = false
                ) { (loading, empty) ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        when {
                            loading -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.large),
                                    contentAlignment = Alignment.Center
                                ) {
                                    ContainedLoadingIndicator(modifier = Modifier.size(48.dp))
                                }
                            }
                            empty -> {
                                Text(
                                    text = stringResource(R.string.learning_catalog_fallback_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FilledTonalButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onChangeBrand()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.screen_choose_brand))
                                }
                            }
                            else -> {
                                val shown = state.models.take(5)
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    shown.forEachIndexed { index, model ->
                                        val hasModelName = model.modelName.isNotBlank()
                                        val positionLabel = stringResource(R.string.screen_code_position, index + 1, shown.size)
                                        val title = if (hasModelName) {
                                            "$brandDisplay ${model.modelName}"
                                        } else {
                                            positionLabel
                                        }
                                        ExpressiveSingleChoiceRow(
                                            selected = index == state.selectedIndex,
                                            onClick = {
                                                HapticHelper.performSelection(haptic, context)
                                                onSelectModel(index)
                                            },
                                            title = title,
                                            description = if (hasModelName) positionLabel else null,
                                            icon = icon,
                                            index = index,
                                            count = shown.size,
                                            enabled = !state.isAdopting
                                        )
                                    }
                                }
                                InlineNotice(state.feedbackMessage?.let { it to state.feedbackIsError }) { (msg, isError) ->
                                    Text(
                                        text = msg.asString(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isError) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        HapticHelper.performTestEmit(haptic, context)
                                        onTestModel()
                                    },
                                    enabled = !state.isTesting && !state.isAdopting,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    if (state.isTesting) {
                                        ExpressiveButtonLoadingIndicator()
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    }
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(
                                        stringResource(
                                            if (state.isTesting) R.string.screen_sending else R.string.screen_test_transmit
                                        )
                                    )
                                }
                                Button(
                                    onClick = {
                                        HapticHelper.performRemoteClick(haptic, context)
                                        onAdoptModel()
                                    },
                                    enabled = !state.isTesting && !state.isAdopting,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    if (state.isAdopting) {
                                        ExpressiveButtonLoadingIndicator()
                                    } else {
                                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                                    }
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(
                                        stringResource(if (state.isAdopting) R.string.screen_saving else R.string.screen_use_code),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                onDismiss()
                            },
                            enabled = !state.isAdopting,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.screen_close))
                        }
                    }
                }
            }
        }
    }
}
