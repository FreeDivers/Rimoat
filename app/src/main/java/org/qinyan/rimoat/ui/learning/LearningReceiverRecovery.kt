package org.qinyan.rimoat.ui.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing

internal val receiverTypes = setOf(TransmitterType.USB_TIQIAA, TransmitterType.USB_ELKSMART)

@Composable
internal fun LearningReceiverUnavailable(
    needsPermission: Boolean,
    onSelect: () -> Unit,
    onDemo: () -> Unit,
    onSkip: () -> Unit,
    docked: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val shape = if (docked) {
        RoundedCornerShape(
            topStart = ExpressiveShapeTokens.LargeContainerRadius,
            topEnd = ExpressiveShapeTokens.LargeContainerRadius
        )
    } else {
        ExpressiveShapeTokens.Card24
    }
    Surface(shape = shape, color = ExpressiveSurface.card) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (docked) Modifier.navigationBarsPadding() else Modifier)
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * .5f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (docked) Spacing.page else Spacing.medium, vertical = if (docked) Spacing.large else Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            Text(stringResource(if (needsPermission) R.string.learning_receiver_permission_required else R.string.screen_no_receiver),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            LearningActionBar(
                primaryLabel = stringResource(R.string.learning_select_receiver),
                secondaryLabel = stringResource(R.string.learning_use_demo),
                containerColor = Color.Transparent,
                secondary = { actionModifier ->
                    FilledTonalButton(onClick = { HapticHelper.performSelection(haptic, context); onDemo() },
                        shapes = ButtonDefaults.shapes(), modifier = actionModifier.heightIn(min = 52.dp)) {
                        Text(stringResource(R.string.learning_use_demo))
                    }
                },
                primary = { actionModifier ->
                    Button(onClick = { HapticHelper.performSelection(haptic, context); onSelect() },
                        shapes = ButtonDefaults.shapes(), modifier = actionModifier.heightIn(min = 52.dp)) {
                        Text(stringResource(R.string.learning_select_receiver))
                    }
                }
            )
            TextButton(onClick = { HapticHelper.performSelection(haptic, context); onSkip() },
                shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(stringResource(R.string.screen_skip))
            }
        }
    }
}

@Composable
internal fun LearningReceiverDialog(
    devices: List<UsbAccessState>, onPermission: (String) -> Unit, onUse: () -> Unit, onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.learning_select_receiver)) },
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
                    ) { Text(device.label) }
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
