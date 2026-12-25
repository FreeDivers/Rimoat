package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextStateSaver
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.toAppError
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.hardware.serial.SerialDeviceOption
import kotlinx.coroutines.launch
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SerialIrSettingsDialog(manager: IrTransmitterManager, onDismiss: () -> Unit) {
    val saved by manager.serialSettings.collectAsStateWithLifecycle()
    val devices by manager.serialDevices.collectAsStateWithLifecycle()
    val loaded by manager.serialSettingsLoaded.collectAsStateWithLifecycle()
    SerialIrSettingsForm(saved, devices, manager::requestUsbPermission, manager::saveSerialSettings, onDismiss,
        loaded = loaded)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
@androidx.annotation.VisibleForTesting
fun SerialIrSettingsForm(
    saved: SerialIrSettings,
    devices: List<SerialDeviceOption>,
    onRequestPermission: (String) -> Unit,
    onSave: suspend (SerialIrSettings, String?) -> Result<Unit>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    loaded: Boolean = true
) {
    val motion = AppMotion.current
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var module by rememberSaveable(loaded) { mutableStateOf(saved.module) }
    var parameterModule by rememberSaveable(loaded) { mutableStateOf(saved.module) }
    var baud by rememberSaveable(loaded) {
        mutableStateOf(if (saved.module == SerialIrModule.IR_TOY) "9600" else saved.baudRate.toString())
    }
    var address by rememberSaveable(loaded) { mutableStateOf(saved.moduleAddress.toString(16).uppercase()) }
    var port by rememberSaveable(loaded) { mutableStateOf(saved.portIndex.toString()) }
    var selectedConnectionId by rememberSaveable(loaded) { mutableStateOf<String?>(null) }
    var selectedLabel by rememberSaveable(loaded) { mutableStateOf("") }
    val selectedDevice = devices.singleOrNull { it.connectionId == selectedConnectionId }
    val selectionMissing = selectedConnectionId != null && selectedDevice == null
    var deviceMenu by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable(stateSaver = UiTextStateSaver) { mutableStateOf<UiText?>(null) }
    val errorField = when ((error as? UiText.Resource)?.id) {
        R.string.control_invalid_port,
        R.string.msg_serial_port_range,
        R.string.msg_serial_port_unavailable -> SerialInputField.PORT
        R.string.control_invalid_baud, R.string.msg_serial_baud_rates -> SerialInputField.BAUD
        R.string.control_invalid_address, R.string.msg_module_address_range -> SerialInputField.ADDRESS
        else -> null
    }
    val scope = rememberCoroutineScope()
    val wide = rememberWideLayout()
    val fastFadeSpec = motion.fastEffectsSpec<Float>()
    MotionAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        modifier = if (wide) modifier.widthIn(max = 680.dp).fillMaxWidth(.96f) else modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !wide),
        title = { Text(stringResource(R.string.control_serial_config)) },
        text = {
            StateSwap(
                loaded, Modifier.fillMaxWidth(), enterSpec = fastFadeSpec, crossfade = false, compact = true
            ) { ready ->
                if (!ready) {
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    val moduleEntries = SerialIrModule.entries
                    val modulesAnchor = rememberExpandScrollAnchor()
                    val modules: @Composable () -> Unit = {
                        Column(Modifier.expandScrollAnchor(modulesAnchor), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SectionHeader(
                                stringResource(R.string.control_serial_module),
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                            Column(
                                modifier = Modifier.selectableGroup(),
                                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                            ) {
                                moduleEntries.forEachIndexed { index, option ->
                                    ExpressiveSingleChoiceRow(
                                        title = option.label,
                                        selected = module == option,
                                        enabled = !saving,
                                        index = index,
                                        count = moduleEntries.size,
                                        onClick = {
                                            // Reselecting the current module must not overwrite typed values.
                                            module = option
                                            if (option != SerialIrModule.UNCONFIGURED) parameterModule = option
                                            deviceMenu = false
                                            error = null
                                        }
                                    )
                                }
                            }
                        }
                    }
                    val parameters: @Composable (Dp) -> Unit = { topPadding ->
                        ExpandSection(
                            visible = module != SerialIrModule.UNCONFIGURED,
                            revealOnExpand = true,
                            anchor = modulesAnchor,
                            revealKey = module.takeIf { it != SerialIrModule.UNCONFIGURED }
                        ) {
                            Column(Modifier.fillMaxWidth().padding(top = topPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                SectionHeader(
                                    stringResource(R.string.control_serial_parameters),
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                                val hasDevices = devices.isNotEmpty()
                                val selectorInteractive = hasDevices && !saving
                                val deviceLabel = selectedDevice?.label ?: if (selectionMissing) selectedLabel
                                    else if (saved.vendorId == null) stringResource(R.string.control_select_serial)
                                    else stringResource(R.string.control_keep_serial)
                                val deviceSupport = when {
                                    selectionMissing -> stringResource(R.string.control_select_again)
                                    !hasDevices -> stringResource(R.string.control_no_serial_usb)
                                    selectedDevice != null -> stringResource(R.string.control_port_count, selectedDevice.portCount)
                                    else -> null
                                }
                                val dropdownOpen = deviceMenu && selectorInteractive
                                val arrowRotation by animateFloatAsState(
                                    targetValue = if (dropdownOpen) 180f else 0f,
                                    animationSpec = AppMotion.compactLayoutSpatialSpec(),
                                    label = "SerialDeviceDropdownArrow"
                                )
                                Box(Modifier.fillMaxWidth()) {
                                    ExpressiveTextField(
                                        value = deviceLabel,
                                        onValueChange = {},
                                        readOnly = true,
                                        enabled = selectorInteractive,
                                        leadingIcon = { Icon(Icons.Rounded.Usb, null) },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Filled.ArrowDropDown,
                                                contentDescription = null,
                                                modifier = Modifier.graphicsLayer { rotationZ = arrowRotation }
                                            )
                                        },
                                        supportingText = deviceSupport?.let { support -> {
                                            Text(support, Modifier.semantics {
                                                if (selectionMissing) liveRegion = LiveRegionMode.Polite
                                            })
                                        } },
                                        isError = selectionMissing,
                                        modifier = Modifier.fillMaxWidth()
                                            .then(
                                                if (selectorInteractive) {
                                                    Modifier.pointerInput(Unit) {
                                                        awaitEachGesture {
                                                            val down = awaitFirstDown(pass = PointerEventPass.Initial)
                                                            if (down.type == PointerType.Touch ||
                                                                down.type == PointerType.Stylus ||
                                                                down.type == PointerType.Mouse
                                                            ) {
                                                                val touchSlop = viewConfiguration.touchSlop
                                                                var dragged = false
                                                                var released = false
                                                                while (true) {
                                                                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                                    if (change.isConsumed || (change.position - down.position).getDistance() > touchSlop) {
                                                                        dragged = true
                                                                        break
                                                                    }
                                                                    if (!change.pressed) {
                                                                        released = true
                                                                        break
                                                                    }
                                                                }
                                                                if (!dragged && released) {
                                                                    HapticHelper.performSelection(haptic, context)
                                                                    deviceMenu = !deviceMenu
                                                                }
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .semantics {
                                                role = Role.DropdownList
                                                stateDescription = deviceLabel
                                                if (selectorInteractive) {
                                                    onClick {
                                                        HapticHelper.performSelection(haptic, context)
                                                        deviceMenu = !deviceMenu
                                                        true
                                                    }
                                                }
                                            }
                                    )
                                    ExpressiveDropdownMenu(
                                        expanded = dropdownOpen,
                                        onDismissRequest = { deviceMenu = false },
                                        selectable = true
                                    ) {
                                        devices.forEachIndexed { index, device ->
                                            val chosen = device.connectionId == selectedConnectionId
                                            ExpressiveSelectableMenuItem(
                                                selected = chosen,
                                                onClick = {
                                                    HapticHelper.performSelection(haptic, context)
                                                    if (!chosen) port = "0"
                                                    selectedConnectionId = device.connectionId
                                                    selectedLabel = device.label
                                                    error = null
                                                    deviceMenu = false
                                                },
                                                text = { Text(device.label) },
                                                supportingText = {
                                                    Column {
                                                        Text(stringResource(R.string.control_port_count, device.portCount))
                                                        if (devices.count { it.label == device.label } > 1) {
                                                            Text(device.deviceName)
                                                        }
                                                    }
                                                },
                                                index = index,
                                                count = devices.size
                                            )
                                        }
                                    }
                                }
                                SerialFormSection(visible = selectedDevice?.granted == false, topPadding = 0.dp) {
                                    FilledTonalButton(
                                        onClick = {
                                            selectedDevice?.takeUnless { it.granted }?.let { onRequestPermission(it.deviceName) }
                                        },
                                        enabled = !saving && selectedDevice?.granted == false,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        shapes = ButtonDefaults.shapes()
                                    ) {
                                        Text(stringResource(R.string.control_authorize_usb))
                                    }
                                }
                                ExpressiveTextField(
                                    value = port,
                                    onValueChange = { port = it.filter(Char::isDigit).take(2); error = null },
                                    label = { Text(stringResource(R.string.control_port_index)) },
                                    isError = errorField == SerialInputField.PORT,
                                    supportingText = if (errorField == SerialInputField.PORT) {
                                        { SerialInputSupport(error) }
                                    } else null,
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    enabled = !saving,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                )
                                ExpandSection(
                                    visible = parameterModule == SerialIrModule.YS_IRTM,
                                    compact = true
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        ExpressiveTextField(
                                            value = baud,
                                            onValueChange = { baud = it; error = null },
                                            label = { Text(stringResource(R.string.control_baud_rate)) },
                                            isError = errorField == SerialInputField.BAUD,
                                            supportingText = if (errorField == SerialInputField.BAUD) {
                                                { SerialInputSupport(error) }
                                            } else null,
                                            modifier = Modifier.fillMaxWidth(),
                                            singleLine = true,
                                            enabled = !saving,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                        )
                                        ExpressiveTextField(
                                            value = address,
                                            onValueChange = { address = it; error = null },
                                            label = { Text(stringResource(R.string.control_module_address)) },
                                            isError = errorField == SerialInputField.ADDRESS,
                                            supportingText = if (errorField == SerialInputField.ADDRESS) {
                                                { SerialInputSupport(error) }
                                            } else null,
                                            modifier = Modifier.fillMaxWidth(),
                                            singleLine = true,
                                            enabled = !saving
                                        )
                                    }
                                }
                                InlineNotice(error.takeIf { errorField == null }) { message ->
                                    Text(message.asString(), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                        color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (wide && maxWidth >= 480.dp) {
                            val spacing = if (maxWidth < 600.dp) 8.dp else 16.dp
                            val secondaryScroll = rememberScrollState()
                            val secondaryHost = rememberExpandScrollHost(secondaryScroll, topMargin = 4.dp, bottomMargin = 8.dp)
                            Row(horizontalArrangement = Arrangement.spacedBy(spacing)) {
                                Column(
                                    Modifier.weight(.4f).testTag("two_pane_primary")
                                        .semantics { isTraversalGroup = true }
                                        .verticalScroll(rememberScrollState())
                                ) { modules() }
                                Column(
                                    Modifier.weight(.6f).testTag("two_pane_secondary")
                                        .semantics { isTraversalGroup = true }
                                        .expandScrollViewport(secondaryHost)
                                        .verticalScroll(secondaryScroll)
                                ) { ProvideExpandScrollHost(secondaryHost) { parameters(0.dp) } }
                            }
                        } else {
                            val singleScroll = rememberScrollState()
                            val singleHost = rememberExpandScrollHost(singleScroll, topMargin = 4.dp, bottomMargin = 8.dp)
                            Column(
                                Modifier.fillMaxWidth()
                                    .expandScrollViewport(singleHost)
                                    .verticalScroll(singleScroll)
                            ) {
                                ProvideExpandScrollHost(singleHost) {
                                    modules()
                                    parameters(16.dp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (loaded) Button(
                enabled = !saving && (module == SerialIrModule.UNCONFIGURED || !selectionMissing),
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    val config = try {
                        serialSettingsFromDraft(saved, module, port, baud, address, selectedDevice?.portCount)
                    } catch (invalid: SerialValidationException) {
                        error = UiText.Resource(invalid.messageRes)
                        return@Button
                    } catch (_: IllegalArgumentException) {
                        error = UiText.Resource(R.string.control_config_save_failed)
                        return@Button
                    }
                    saving = true
                    scope.launch {
                        try {
                            onSave(config, selectedConnectionId.takeUnless { module == SerialIrModule.UNCONFIGURED })
                                .onSuccess { onDismiss() }
                                .onFailure { error = it.toAppError(R.string.control_config_save_failed).message }
                        } finally { saving = false }
                    }
                },
                shapes = ButtonDefaults.shapes()
            ) {
                val fadeSpec = motion.fastEffectsSpec<Float>()
                StateFade(saving, enterSpec = fadeSpec, exitSpec = fadeSpec) { active ->
                    Text(if (active) stringResource(R.string.control_saving) else stringResource(R.string.control_save))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !saving,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.control_cancel)) }
        }
    )
}

private enum class SerialInputField { PORT, BAUD, ADDRESS }

@Composable
private fun SerialInputSupport(error: UiText?) {
    if (error != null) {
        Text(error.asString(), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Include spacing in the transition so hidden sections leave no blank rows. */
@Composable
private fun SerialFormSection(
    visible: Boolean,
    topPadding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    ExpandSection(visible) {
        Column(Modifier.padding(top = topPadding), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

internal class SerialValidationException(@param:StringRes val messageRes: Int) : IllegalArgumentException()

/** Only validate the inputs used by the selected module; hidden drafts remain editable. */
internal fun serialSettingsFromDraft(
    saved: SerialIrSettings,
    module: SerialIrModule,
    port: String,
    baud: String,
    address: String,
    maxPorts: Int? = null
): SerialIrSettings {
    if (module == SerialIrModule.UNCONFIGURED) return SerialIrSettings()
    val portValue = port.toIntOrNull()
        ?: throw SerialValidationException(R.string.control_invalid_port)
    if (portValue !in 0..31) {
        throw SerialValidationException(R.string.msg_serial_port_range)
    }
    if (maxPorts != null && maxPorts > 0 && portValue >= maxPorts) {
        throw SerialValidationException(R.string.msg_serial_port_unavailable)
    }
    val baudValue = if (module == SerialIrModule.IR_TOY) {
        115200
    } else {
        baud.toIntOrNull() ?: throw SerialValidationException(R.string.control_invalid_baud)
    }
    if (module != SerialIrModule.IR_TOY && baudValue !in listOf(4800, 9600, 19200, 57600)) {
        throw SerialValidationException(R.string.msg_serial_baud_rates)
    }
    val addressValue = if (module == SerialIrModule.IR_TOY) {
        saved.moduleAddress
    } else {
        address.removePrefix("0x").removePrefix("0X").toIntOrNull(16)
            ?: throw SerialValidationException(R.string.control_invalid_address)
    }
    if (addressValue !in 0..255 || addressValue == 0xFA) {
        throw SerialValidationException(R.string.msg_module_address_range)
    }
    if ((saved.vendorId == null) != (saved.productId == null)) {
        throw SerialValidationException(R.string.msg_usb_ids_incomplete)
    }
    val vendorId = saved.vendorId
    if (vendorId != null && (vendorId !in 0..65535 || saved.productId!! !in 0..65535)) {
        throw SerialValidationException(R.string.msg_usb_ids_invalid)
    }
    return saved.copy(module = module, portIndex = portValue, baudRate = baudValue, moduleAddress = addressValue)
        .also { it.validate() }
}
