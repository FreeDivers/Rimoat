@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import org.qinyan.rimoat.i18n.localizedButtonLabel
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.AcUnavailableReason
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.data.RemoteButton

@Composable
internal fun RemoteUnavailableDialog(
    detail: UnavailableControl,
    onDismiss: () -> Unit,
    onLearn: (RemoteButton) -> Unit
) {
    val missingSignal = detail.reason == AcUnavailableReason.MISSING_SIGNAL
    val temperatureLimit = detail.reason == AcUnavailableReason.TEMPERATURE_MINIMUM ||
        detail.reason == AcUnavailableReason.TEMPERATURE_MAXIMUM
    val stateRestricted = detail.reason == AcUnavailableReason.STATE_RESTRICTED
    val infoOnly = temperatureLimit || stateRestricted
    MotionAlertDialog(onDismissRequest = onDismiss,
        title = { Text(localizedButtonLabel(detail.button)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (missingSignal) {
                Text(
                    detail.customMessage ?: stringResource(R.string.control_reason_missing_signal_details),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (infoOnly) {
                Text(
                    detail.customMessage ?: stringResource(detail.reason.messageResource()),
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                Text(
                    detail.customMessage ?: stringResource(detail.reason.messageResource()),
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    stringResource(R.string.control_learning_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } },
        confirmButton = {
            if (infoOnly) {
                FilledTonalButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.screen_close))
                }
            } else {
                FilledTonalButton(
                    onClick = {
                        onDismiss()
                        onLearn(detail.button)
                    },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.control_enter_learning), textAlign = TextAlign.Center)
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
