package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface

/**
 * Keeps receiver status separate from capture status and recording actions.
 * Unavailable hardware only exposes real receiver selection/authorization rather than demo capture traps.
 */
@Composable
fun HardwareStatusBanner(
    learnerType: LearnerType,
    isAvailable: Boolean,
    onEnableMockMode: () -> Unit = {},
    modifier: Modifier = Modifier,
    receiveConfirmed: Boolean = false,
    onDisableMockMode: (() -> Unit)? = null,
    enabled: Boolean = true,
    receiverNeedsPermission: Boolean = false,
    onSelectReceiver: (() -> Unit)? = null,
    allowDemoFallback: Boolean = false
) {
    val unavailable = learnerType == LearnerType.NONE || !isAvailable
    val active = isLifecycleResumed()
    val inDialog = LocalExpressiveDialogSurface.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(active, enabled) { if (!active || !enabled) expanded = false }
    val showUnavailableSelect = unavailable && onSelectReceiver != null
    val showUnavailableDemo = unavailable && allowDemoFallback
    val showExitDemo = !unavailable && learnerType == LearnerType.MOCK && onDisableMockMode != null
    val showMenu = showUnavailableSelect || showUnavailableDemo || showExitDemo
    val containerColor = when {
        unavailable -> MaterialTheme.colorScheme.errorContainer
        inDialog -> ExpressiveSurface.dialogCard
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = if (unavailable) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier.fillMaxWidth().animateContentSize(AppMotion.current.defaultSpatialSpec()),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = if (showMenu) 4.dp else 12.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        Icon(when {
            unavailable -> Icons.Rounded.SensorsOff
            learnerType == LearnerType.MOCK -> Icons.Rounded.Science
            else -> Icons.Rounded.Sensors
        }, null, Modifier.size(20.dp), tint = contentColor)
        val statusText = when {
            unavailable && receiverNeedsPermission -> stringResource(R.string.learning_receiver_permission_required)
            unavailable -> stringResource(R.string.screen_no_receiver)
            learnerType == LearnerType.MOCK -> stringResource(R.string.screen_demo_mode)
            learnerType == LearnerType.USB_TIQIAA -> stringResource(R.string.control_tiqiaa)
            learnerType == LearnerType.USB_ELKSMART -> stringResource(R.string.control_elksmart)
            learnerType == LearnerType.USB_SERIAL -> stringResource(R.string.control_serial_ir)
            else -> stringResource(R.string.screen_builtin_receiver)
        }
        Text(
            statusText,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor
        )
        if (showMenu) Box {
            ActionIconButton(stringResource(R.string.screen_receive_settings), { expanded = true }, enabled = enabled) {
                Icon(Icons.Rounded.MoreVert, contentDescription = null)
            }
            ExpressiveDropdownMenu(
                expanded = active && expanded,
                onDismissRequest = { expanded = false }
            ) {
                if (unavailable) {
                    val menuCount = (if (showUnavailableSelect) 1 else 0) + (if (showUnavailableDemo) 1 else 0)
                    var itemIndex = 0
                    if (showUnavailableSelect) {
                        ExpressiveMenuItem(
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                expanded = false
                                onSelectReceiver?.invoke()
                            },
                            text = { Text(stringResource(R.string.learning_select_receiver)) },
                            index = itemIndex++,
                            count = menuCount
                        )
                    }
                    if (showUnavailableDemo) {
                        ExpressiveMenuItem(
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                expanded = false
                                onEnableMockMode()
                            },
                            text = { Text(stringResource(R.string.screen_demo_mode)) },
                            index = itemIndex,
                            count = menuCount
                        )
                    }
                } else {
                    ExpressiveMenuItem(
                        onClick = {
                            HapticHelper.performSelection(haptic, context)
                            expanded = false
                            onDisableMockMode?.invoke()
                        },
                        text = { Text(stringResource(R.string.screen_exit_demo)) },
                        index = 0,
                        count = 1
                    )
                }
            }
        }
        }
    }
}
