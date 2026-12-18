package org.qinyan.rimoat.ui.learning

import java.text.NumberFormat
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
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
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
@androidx.annotation.VisibleForTesting
fun WizardAcQuickMatchDialog(
    state: AcQuickMatchState,
    learnerState: () -> LearningState,
    onStartCapture: () -> Unit,
    onCancelCapture: () -> Unit,
    onSelectCandidate: (Int) -> Unit,
    onTestCandidate: () -> Unit,
    onAdoptCandidate: () -> Unit,
    onProceedStaticLearning: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val percentFormatter = remember(locale) {
        NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 0 }
    }
    val busy = (state.phase as? AcQuickMatchPhase.Matched)?.isAdopting == true

    MotionBasicAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        animateSize = false
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            modifier = Modifier.testTag("wizard_ac_quick_match_dialog")
        ) {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(Spacing.extraLarge),
                verticalArrangement = Arrangement.spacedBy(Spacing.large)
            ) {
                val headingRes = when (state.phase) {
                    is AcQuickMatchPhase.Matched -> R.string.learning_ac_match_found_title
                    else -> R.string.learning_ac_match_title
                }
                val fastFadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                StateFade(target = headingRes, enterSpec = fastFadeSpec) { titleRes ->
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() }
                    )
                }

                StateSwap(
                    target = state.phase,
                    contentKey = { it::class },
                    enterSpec = fastFadeSpec,
                    crossfade = false
                ) { phase ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        when (phase) {
                            AcQuickMatchPhase.Prompt -> {
                                Button(
                                    onClick = {
                                        HapticHelper.performStartListening(haptic, context)
                                        onStartCapture()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("ac_quick_match_capture_button")
                                ) {
                                    Text(
                                        stringResource(R.string.learning_ac_match_capture_action),
                                        textAlign = TextAlign.Center
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onProceedStaticLearning()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("ac_quick_match_static_button")
                                ) {
                                    Text(
                                        stringResource(R.string.learning_ac_match_skip_to_static),
                                        textAlign = TextAlign.Center
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onDismiss()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.screen_cancel))
                                }
                            }

                            AcQuickMatchPhase.Listening -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.large)
                                ) {
                                    Text(
                                        text = stringResource(R.string.learning_ac_match_listening),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier
                                            .weight(1f)
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                    val listening = learnerState() as? LearningState.Listening
                                    if (listening != null) {
                                        IrListeningRipple(
                                            remainingSeconds = listening.remainingSeconds,
                                            totalSeconds = listening.totalSeconds
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier.size(72.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            ContainedLoadingIndicator(modifier = Modifier.size(48.dp))
                                        }
                                    }
                                }
                                FilledTonalButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onCancelCapture()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.screen_cancel_receive))
                                }
                            }

                            AcQuickMatchPhase.Matching -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.medium),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.large)
                                ) {
                                    ContainedLoadingIndicator(modifier = Modifier.size(48.dp))
                                    Text(
                                        text = stringResource(R.string.learning_ac_match_searching),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier
                                            .weight(1f)
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                            }

                            is AcQuickMatchPhase.Matched -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    phase.candidates.forEachIndexed { index, candidate ->
                                        val brandDisplay = IrBrand(
                                            brandIdx = candidate.model.brandIdx,
                                            nameCn = candidate.model.brandCn,
                                            nameEn = candidate.model.brandEn,
                                            pinyin = "",
                                            remoteCount = 0
                                        ).displayText.asString()
                                        val title = if (candidate.model.modelName.isNotBlank()) {
                                            "$brandDisplay ${candidate.model.modelName}"
                                        } else {
                                            stringResource(
                                                R.string.screen_default_remote_name,
                                                brandDisplay,
                                                stringResource(R.string.screen_category_ac)
                                            )
                                        }
                                        val scorePercent = percentFormatter.format(
                                            candidate.score.coerceIn(0f, 1f).times(100f).roundToInt() / 100.0
                                        )
                                        val protocolDetail = stringResource(
                                            if (candidate.acProtocolId != null) R.string.learning_ac_match_full_control
                                            else R.string.learning_ac_match_static_catalog
                                        )
                                        val subtitle = stringResource(
                                            R.string.learning_ac_match_candidate_summary,
                                            scorePercent,
                                            protocolDetail
                                        )
                                        ExpressiveSingleChoiceRow(
                                            selected = index == phase.selectedIndex,
                                            onClick = {
                                                HapticHelper.performSelection(haptic, context)
                                                onSelectCandidate(index)
                                            },
                                            title = title,
                                            description = subtitle,
                                            icon = Icons.Rounded.AcUnit,
                                            index = index,
                                            count = phase.candidates.size,
                                            enabled = !phase.isAdopting
                                        )
                                    }
                                }

                                InlineNotice(phase.feedbackMessage?.let { it to phase.feedbackIsError }) { (msg, isError) ->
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
                                        onTestCandidate()
                                    },
                                    enabled = !phase.isTesting && !phase.isAdopting,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("ac_quick_match_test_button")
                                ) {
                                    if (phase.isTesting) {
                                        ExpressiveButtonLoadingIndicator()
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                    }
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(
                                        stringResource(
                                            if (phase.isTesting) R.string.screen_sending else R.string.learning_ac_match_test
                                        )
                                    )
                                }

                                Button(
                                    onClick = {
                                        HapticHelper.performRemoteClick(haptic, context)
                                        onAdoptCandidate()
                                    },
                                    enabled = !phase.isTesting && !phase.isAdopting,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("ac_quick_match_adopt_button")
                                ) {
                                    if (phase.isAdopting) {
                                        ExpressiveButtonLoadingIndicator()
                                    } else {
                                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                                    }
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(
                                        stringResource(
                                            if (phase.isAdopting) R.string.screen_saving else R.string.learning_ac_match_adopt
                                        ),
                                        textAlign = TextAlign.Center
                                    )
                                }

                                TextButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onProceedStaticLearning()
                                    },
                                    enabled = !phase.isAdopting,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.learning_ac_match_skip_to_static),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }

                            is AcQuickMatchPhase.NoMatch -> {
                                phase.capturedSignal?.let { signal ->
                                    IrWaveformPreview(signal)
                                }
                                Text(
                                    text = phase.errorMessage?.asString()
                                        ?: stringResource(R.string.learning_ac_match_no_match),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (phase.errorMessage != null) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                                Button(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onProceedStaticLearning()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("ac_quick_match_fallback_static_button")
                                ) {
                                    Text(
                                        stringResource(R.string.learning_ac_match_skip_to_static),
                                        textAlign = TextAlign.Center
                                    )
                                }
                                FilledTonalButton(
                                    onClick = {
                                        HapticHelper.performStartListening(haptic, context)
                                        onStartCapture()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.screen_retry))
                                }
                                TextButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onDismiss()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.screen_cancel))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
