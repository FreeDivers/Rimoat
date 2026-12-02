@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

internal val EXTERNAL_USB_PERMISSION_TYPES = setOf(
    TransmitterType.USB_TIQIAA,
    TransmitterType.USB_ELKSMART,
    TransmitterType.USB_SERIAL
)

internal fun isExternalUsbPermissionDevice(device: UsbAccessState): Boolean =
    device.transmitterType in EXTERNAL_USB_PERMISSION_TYPES

internal sealed interface ExternalUsbPermissionAction {
    data object None : ExternalUsbPermissionAction
    data class AutoRequest(val device: UsbAccessState) : ExternalUsbPermissionAction
    data class ShowPrompt(val device: UsbAccessState) : ExternalUsbPermissionAction
}

internal fun resolveExternalUsbPermissionAction(
    isResumed: Boolean,
    usbDevices: List<UsbAccessState>,
    autoRequestPermission: Boolean,
    suppressPrompt: Boolean,
    handledDeviceNames: Set<String>,
    externalPromptBlocking: Boolean = false
): ExternalUsbPermissionAction {
    if (!isResumed) return ExternalUsbPermissionAction.None
    if (usbDevices.any { isExternalUsbPermissionDevice(it) && it.pending }) {
        return ExternalUsbPermissionAction.None
    }
    val nextDevice = usbDevices
        .filter(::isExternalUsbPermissionDevice)
        .sortedBy { it.deviceName }
        .firstOrNull { device ->
            !device.granted &&
                !device.pending &&
                !device.denied &&
                device.deviceName !in handledDeviceNames
        } ?: return ExternalUsbPermissionAction.None
    if (externalPromptBlocking) return ExternalUsbPermissionAction.None
    return when {
        autoRequestPermission -> ExternalUsbPermissionAction.AutoRequest(nextDevice)
        suppressPrompt -> ExternalUsbPermissionAction.None
        else -> ExternalUsbPermissionAction.ShowPrompt(nextDevice)
    }
}

private val StringSetSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() }
)

@Composable
fun ExternalUsbPermissionHost(
    themePreferences: ThemePreferences,
    transmitterManager: IrTransmitterManager,
    externalPromptBlocking: Boolean = false,
    content: @Composable (isUsbPromptActive: Boolean) -> Unit
) {
    val usbDevices by transmitterManager.usbDevices.collectAsStateWithLifecycle()
    val autoRequestPermission by themePreferences.autoRequestUsbPermission.collectAsStateWithLifecycle()
    val suppressPrompt by themePreferences.suppressUsbPermissionPrompt.collectAsStateWithLifecycle()

    ExternalUsbPermissionHostContent(
        usbDevices = usbDevices,
        autoRequestPermission = autoRequestPermission,
        suppressPrompt = suppressPrompt,
        onRequestPermission = transmitterManager::requestUsbPermission,
        onSetAutoRequestPermission = themePreferences::setAutoRequestUsbPermission,
        onSetSuppressPrompt = themePreferences::setSuppressUsbPermissionPrompt,
        externalPromptBlocking = externalPromptBlocking,
        content = content
    )
}

@Composable
internal fun ExternalUsbPermissionHostContent(
    usbDevices: List<UsbAccessState>,
    autoRequestPermission: Boolean,
    suppressPrompt: Boolean,
    onRequestPermission: (String) -> Unit,
    onSetAutoRequestPermission: (Boolean) -> Unit,
    onSetSuppressPrompt: (Boolean) -> Unit,
    externalPromptBlocking: Boolean = false,
    content: @Composable (isUsbPromptActive: Boolean) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { source, _ ->
            isResumed = source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var handledDeviceNames by rememberSaveable(stateSaver = StringSetSaver) {
        mutableStateOf(emptySet())
    }

    val connectedNames = remember(usbDevices) {
        usbDevices.filter(::isExternalUsbPermissionDevice).mapTo(HashSet()) { it.deviceName }
    }

    LaunchedEffect(connectedNames) {
        val retained = handledDeviceNames.intersect(connectedNames)
        if (retained != handledDeviceNames) {
            handledDeviceNames = retained
        }
    }

    val activeHandled = remember(handledDeviceNames, connectedNames) {
        handledDeviceNames.intersect(connectedNames)
    }

    val action = remember(
        isResumed,
        usbDevices,
        autoRequestPermission,
        suppressPrompt,
        activeHandled,
        externalPromptBlocking
    ) {
        resolveExternalUsbPermissionAction(
            isResumed = isResumed,
            usbDevices = usbDevices,
            autoRequestPermission = autoRequestPermission,
            suppressPrompt = suppressPrompt,
            handledDeviceNames = activeHandled,
            externalPromptBlocking = externalPromptBlocking
        )
    }

    LaunchedEffect(action, isResumed) {
        if (isResumed && action is ExternalUsbPermissionAction.AutoRequest) {
            val deviceName = action.device.deviceName
            handledDeviceNames = activeHandled + deviceName
            onRequestPermission(deviceName)
        }
    }

    val promptDevice = (action as? ExternalUsbPermissionAction.ShowPrompt)
        ?.takeIf { LocalMotionActive.current }
        ?.device
    val hasPendingUsbPermission = usbDevices.any { isExternalUsbPermissionDevice(it) && it.pending }
    val usbPromptActive = promptDevice != null ||
        action is ExternalUsbPermissionAction.AutoRequest ||
        hasPendingUsbPermission

    content(usbPromptActive)

    if (promptDevice != null) {
        key(promptDevice.deviceName) {
            ExternalUsbPermissionDialog(
                device = promptDevice,
                onConfirmAuthorize = { rememberChoice ->
                    handledDeviceNames = activeHandled + promptDevice.deviceName
                    if (rememberChoice) {
                        onSetAutoRequestPermission(true)
                    }
                    onRequestPermission(promptDevice.deviceName)
                },
                onDismissPrompt = { rememberChoice ->
                    handledDeviceNames = activeHandled + promptDevice.deviceName
                    if (rememberChoice) {
                        onSetSuppressPrompt(true)
                    }
                }
            )
        }
    }
}

@Composable
internal fun formatExternalUsbDeviceName(device: UsbAccessState): String {
    val typeName = stringResource(device.transmitterType.titleRes())
    val genericUsbLabel = stringResource(R.string.msg_usb_ir_device)
    val product = (device.productName ?: device.label)
        .trim()
        .takeIf {
            it.isNotEmpty() &&
                !it.equals(typeName, ignoreCase = true) &&
                !it.equals(genericUsbLabel, ignoreCase = true)
        }
    return if (product != null) {
        stringResource(R.string.usb_permission_device_with_product, typeName, product)
    } else {
        typeName
    }
}

@Composable
fun ExternalUsbPermissionDialog(
    device: UsbAccessState,
    onConfirmAuthorize: (rememberChoice: Boolean) -> Unit,
    onDismissPrompt: (rememberChoice: Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var rememberChoice by rememberSaveable(device.deviceName) { mutableStateOf(false) }
    val deviceDisplayName = formatExternalUsbDeviceName(device)

    MotionAlertDialog(
        onDismissRequest = { onDismissPrompt(rememberChoice) },
        title = {
            SilenceWindowClickSounds()
            Text(
                text = stringResource(R.string.usb_permission_prompt_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.usb_permission_prompt_message, deviceDisplayName),
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .toggleable(
                            value = rememberChoice,
                            role = Role.Checkbox,
                            onValueChange = {
                                HapticHelper.performSelection(haptic, context)
                                rememberChoice = it
                            }
                        )
                        .heightIn(min = 48.dp)
                        .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = rememberChoice,
                        onCheckedChange = null
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.usb_permission_prompt_remember),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    HapticHelper.performRemoteClick(haptic, context)
                    onConfirmAuthorize(rememberChoice)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.usb_permission_prompt_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    HapticHelper.performSelection(haptic, context)
                    onDismissPrompt(rememberChoice)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.usb_permission_prompt_cancel))
            }
        }
    )
}
