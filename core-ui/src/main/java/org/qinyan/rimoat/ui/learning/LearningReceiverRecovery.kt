package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing

val receiverTypes = setOf(TransmitterType.USB_TIQIAA, TransmitterType.USB_ELKSMART)

@Composable
fun LearningReceiverDialog(
    devices: List<UsbAccessState>, onPermission: (String) -> Unit, onUse: () -> Unit, onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            SilenceWindowClickSounds()
            Text(stringResource(R.string.learning_select_receiver))
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                if (devices.isEmpty()) Text(stringResource(R.string.screen_no_receiver))
                devices.forEach { device ->
                    FilledTonalButton(
                        onClick = {
                            HapticHelper.performSelection(haptic, context)
                            if (device.granted) onUse() else onPermission(device.deviceName)
                        },
                        enabled = devices.none { it.pending }, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(device.labelText.asString()) }
                    if (!device.granted) Text(stringResource(R.string.learning_receiver_permission_required),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.screen_close))
            }
        }
    )
}
