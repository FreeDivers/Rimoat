@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import org.qinyan.rimoat.i18n.localizedButtonLabel
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import org.qinyan.rimoat.data.AcUnavailableReason
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.data.RemoteButton

@Composable
internal fun RemoteUnavailableDialog(
    detail: UnavailableControl,
    onDismiss: () -> Unit,
    onLearn: (RemoteButton) -> Unit,
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: ControlDisabledLearningFeedback? = null
) {
    val missingSignal = detail.reason == AcUnavailableReason.MISSING_SIGNAL
    val temperatureLimit = detail.reason == AcUnavailableReason.TEMPERATURE_MINIMUM ||
        detail.reason == AcUnavailableReason.TEMPERATURE_MAXIMUM
    val stateRestricted = detail.reason == AcUnavailableReason.STATE_RESTRICTED
    val hardwareUnavailable = detail.reason == AcUnavailableReason.HARDWARE_UNAVAILABLE
    val infoOnly = temperatureLimit || stateRestricted || hardwareUnavailable
    val reasonText = detail.customMessage ?: stringResource(
        if (missingSignal) R.string.control_reason_missing_signal_details
        else detail.reason.messageResource()
    )
    MotionAlertDialog(onDismissRequest = onDismiss,
        title = { Text(localizedButtonLabel(detail.button)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = reasonText,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            if (infoOnly) {
                FilledTonalButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.screen_close))
                }
            } else {
                val reasonActionLabel = stringResource(R.string.control_show_reason)
                val disabledByHardware = !learningHardwareReady
                val baseColors = ButtonDefaults.filledTonalButtonColors()
                val learnColors = if (disabledByHardware) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = baseColors.disabledContainerColor,
                        contentColor = baseColors.disabledContentColor,
                        disabledContainerColor = baseColors.disabledContainerColor,
                        disabledContentColor = baseColors.disabledContentColor
                    )
                } else {
                    baseColors
                }
                val restingShape = ButtonDefaults.filledTonalShape
                val learnShapes = if (disabledByHardware) {
                    ButtonDefaults.shapes(shape = restingShape, pressedShape = restingShape)
                } else {
                    ButtonDefaults.shapes()
                }
                val currentRipple = LocalRippleConfiguration.current
                CompositionLocalProvider(
                    LocalRippleConfiguration provides if (disabledByHardware) null else currentRipple
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (learningHardwareReady) {
                                onDismiss()
                                onLearn(detail.button)
                            } else if (disabledLearningFeedback?.onDisabledTap() == true) {
                                onDismiss()
                            }
                        },
                        enabled = learningHardwareReady || disabledLearningFeedback != null,
                        colors = learnColors,
                        elevation = if (disabledByHardware) null else ButtonDefaults.filledTonalButtonElevation(),
                        shapes = learnShapes,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .then(
                                if (disabledByHardware) {
                                    Modifier
                                        .focusProperties { canFocus = false }
                                        .semantics {
                                            disabled()
                                            if (disabledLearningFeedback != null) {
                                                customActions = listOf(
                                                    CustomAccessibilityAction(reasonActionLabel) {
                                                        val shown = disabledLearningFeedback.onShowReasonNow()
                                                        if (shown) onDismiss()
                                                        shown
                                                    }
                                                )
                                            }
                                        }
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        if (disabledByHardware) {
                            Icon(
                                imageVector = Icons.Rounded.SensorsOff,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize)
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        }
                        Text(stringResource(R.string.control_enter_learning), textAlign = TextAlign.Center)
                    }
                }
            }
        },
        dismissButton = if (infoOnly) null else {
            {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.screen_close))
                }
            }
        }
    )
}

internal fun AcUnavailableReason.messageResource(): Int = when (this) {
    AcUnavailableReason.MISSING_SIGNAL -> R.string.control_reason_missing_signal
    AcUnavailableReason.ENCODER_UNAVAILABLE -> R.string.control_reason_encoder
    AcUnavailableReason.STATE_RESTRICTED -> R.string.control_reason_state
    AcUnavailableReason.HARDWARE_UNAVAILABLE -> R.string.control_reason_hardware
    AcUnavailableReason.CAPABILITY_UNAVAILABLE -> R.string.control_reason_unknown
    AcUnavailableReason.TEMPERATURE_MINIMUM -> R.string.control_reason_temperature_minimum
    AcUnavailableReason.TEMPERATURE_MAXIMUM -> R.string.control_reason_temperature_maximum
}

internal data class UnavailableControl(
    val button: RemoteButton,
    val reason: AcUnavailableReason,
    val customMessage: String? = null
)
