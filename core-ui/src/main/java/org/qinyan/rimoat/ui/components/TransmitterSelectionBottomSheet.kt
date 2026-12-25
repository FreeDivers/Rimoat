package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.hardware.ChannelChoice
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.audio.AudioConnection
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransmitterSelectionBottomSheet(
    transmitterManager: IrTransmitterManager,
    sheetState: SheetState,
    onDismissRequest: () -> Unit
) {
    var showSerialSettings by rememberSaveable { mutableStateOf(false) }
    var showUnavailable by rememberSaveable { mutableStateOf(false) }
    var pendingAudio by remember(transmitterManager) { mutableStateOf<AudioConnection?>(null) }
    val audioOutput by transmitterManager.audioTransmitter.output.collectAsStateWithLifecycle()
    val currentActive by transmitterManager.transmitterType.collectAsStateWithLifecycle()
    val ready by transmitterManager.isReady.collectAsStateWithLifecycle()
    val channelChoice by transmitterManager.channelChoice.collectAsStateWithLifecycle()
    val manualSelection = (channelChoice as? ChannelChoice.Hardware)?.type
    val available by transmitterManager.availableTransmitters.collectAsStateWithLifecycle()
    val usbDevices by transmitterManager.usbDevices.collectAsStateWithLifecycle()
    val serialSettings by transmitterManager.serialSettings.collectAsStateWithLifecycle()
    val serialSettingsLoaded by transmitterManager.serialSettingsLoaded.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val demoSelected = channelChoice == ChannelChoice.Demo
    val automatic = channelChoice == ChannelChoice.Auto
    val availableTypes = remember(available, audioOutput) {
        // Derive both audio rows from the same connection snapshot during hot-plug changes.
        val types = available.map { it.type }.toSet() - TransmitterType.AUDIO
        if (audioOutput.confirmed) types + TransmitterType.AUDIO else types
    }
    val channels = remember(availableTypes, manualSelection, audioOutput, usbDevices, serialSettings, serialSettingsLoaded) {
        transmitterChannels(
            availableTypes, manualSelection.takeUnless { demoSelected },
            usbDevices, serialSettings, serialSettingsLoaded,
            audioDetected = audioOutput.connection != null, multipleAudioOutputs = audioOutput.multiple
        )
    }
    val usable = channels.filter { it.available }
    val audioPending = channels.find { it.status == ChannelStatus.AUDIO_CONFIRMATION_REQUIRED }
    val attention = channels.filter { it.needsAttention && it != audioPending }
    val unavailable = channels.filter { !it.available && !it.needsAttention }
    val inlineSerialSettings = attention.any { it.type == TransmitterType.USB_SERIAL }
    val select: (ChannelChoice) -> Unit = remember(transmitterManager, haptic, context) {
        { choice ->
            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
            transmitterManager.setChannelChoice(choice)
        }
    }
    val requestUsbPermission: (String) -> Unit = remember(transmitterManager, haptic, context) {
        { deviceName ->
            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
            transmitterManager.requestUsbPermission(deviceName)
        }
    }
    val openSerialSettings: () -> Unit = remember(haptic, context) {
        {
            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
            showSerialSettings = true
        }
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { transmitterManager.refreshHardware() }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = ExpressiveSurface.sheetContainer
    ) {
        ProvideExpressiveSheetSurface {
        SilenceWindowClickSounds()
        SoundEffectOnInteraction(enabled = false) {
            ExpressiveSheetHeader(
                title = stringResource(R.string.control_ir_channel),
                trailingAction = {
                    TextButton(
                        onClick = { scope.launch { sheetState.hide(); onDismissRequest() } },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) { Text(stringResource(R.string.control_done)) }
                }
            )
            val choices: @Composable () -> Unit = {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChannelChoice(stringResource(R.string.control_auto_select), Icons.Rounded.AutoMode, automatic, onClick = { select(ChannelChoice.Auto) })
                    if (usable.isNotEmpty()) {
                        SectionHeader(
                            text = stringResource(R.string.control_available_devices),
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                            usable.forEachIndexed { index, channel ->
                                HardwareChannelItem(channel, usbDevices.any { it.pending },
                                    index = index, count = usable.size,
                                    onSelect = { select(ChannelChoice.Hardware(channel.type)) },
                                    onPermission = requestUsbPermission)
                            }
                        }
                    }
                    if (audioPending != null) {
                        SectionHeader(
                            text = stringResource(R.string.audio_ir_pending_heading),
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                        )
                        ChannelChoice(
                            title = stringResource(audioPending.type.titleRes()),
                            icon = channelIcon(audioPending.type),
                            selected = audioPending.selected,
                            description = stringResource(audioPending.status.labelRes),
                            onClick = { pendingAudio = audioOutput.connection }
                        )
                    }
                    SectionHeader(
                        text = stringResource(R.string.control_demo_heading),
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                    )
                    ChannelChoice(stringResource(TransmitterType.MOCK.titleRes()), Icons.Rounded.SensorsOff, demoSelected,
                        onClick = { select(ChannelChoice.Demo) })
                    if (attention.isNotEmpty()) {
                        SectionHeader(
                            text = stringResource(R.string.control_pending_devices),
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                            attention.forEachIndexed { index, channel ->
                                HardwareChannelItem(channel, usbDevices.any { it.pending },
                                    index = index, count = attention.size,
                                    onSelect = { select(ChannelChoice.Hardware(channel.type)) },
                                    onPermission = requestUsbPermission,
                                    onConfigure = if (channel.type == TransmitterType.USB_SERIAL) {
                                        openSerialSettings
                                    } else null)
                            }
                        }
                    }
                    if (unavailable.isNotEmpty()) {
                        val expansionLabel = stringResource(if (showUnavailable) R.string.control_expanded else R.string.control_collapsed)
                        val unavailableAnchor = rememberExpandScrollAnchor()
                        // Keep the toggle and its expanding list in one child so spacedBy never jumps on mount/unmount.
                        Column(Modifier.fillMaxWidth()) {
                            // This row expands information; it never looks like a channel choice.
                            TextButton(
                                onClick = { showUnavailable = !showUnavailable },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).expandScrollAnchor(unavailableAnchor).semantics {
                                    heading()
                                    stateDescription = expansionLabel
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                contentPadding = PaddingValues(start = 4.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                val arrowRotation by animateFloatAsState(
                                    targetValue = if (showUnavailable) 180f else 0f,
                                    animationSpec = AppMotion.compactLayoutSpatialSpec(),
                                    label = "UnavailableArrowRotation"
                                )
                                Text(stringResource(R.string.control_unavailable_count, unavailable.size), Modifier.weight(1f))
                                Icon(
                                    Icons.Rounded.ExpandMore,
                                    null,
                                    modifier = Modifier.graphicsLayer { rotationZ = arrowRotation }
                                )
                            }
                            ExpandSection(visible = showUnavailable, revealOnExpand = true, anchor = unavailableAnchor) {
                                Column(
                                    Modifier.padding(top = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    unavailable.forEachIndexed { index, it -> UnavailableChannel(it, index, unavailable.size) }
                                }
                            }
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                if (maxWidth >= 480.dp) {
                    TwoPaneLayout(primaryFraction = .4f, primaryMaxWidth = 320.dp,
                        primary = {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                ActiveChannelSummary(currentActive, ready, automatic)
                            }
                        }, secondary = {
                            val secondaryScroll = rememberScrollState()
                            val secondaryHost = rememberExpandScrollHost(
                                secondaryScroll,
                                topMargin = 8.dp,
                                bottomMargin = if (inlineSerialSettings) 16.dp else 4.dp
                            )
                            Column(
                                Modifier.fillMaxSize().expandScrollViewport(secondaryHost).verticalScroll(secondaryScroll),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                ProvideExpandScrollHost(secondaryHost) { choices() }
                            }
                        })
                } else {
                    val portraitScroll = rememberScrollState()
                    val portraitHost = rememberExpandScrollHost(
                        portraitScroll,
                        topMargin = 8.dp,
                        bottomMargin = if (inlineSerialSettings) 24.dp else 4.dp
                    )
                    Column(
                        Modifier.expandScrollViewport(portraitHost).verticalScroll(portraitScroll)
                            .padding(horizontal = 20.dp).padding(bottom = if (inlineSerialSettings) 24.dp else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        ProvideExpandScrollHost(portraitHost) {
                            ActiveChannelSummary(currentActive, ready, automatic)
                            choices()
                        }
                    }
                }
            }
            if (!inlineSerialSettings) {
                FilledTonalButton(
                    onClick = openSerialSettings,
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp)
                        .heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(Icons.Rounded.Settings, null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.control_serial_config))
                }
            }
        }
        }
    }
    // Recreated windows follow composition order: keep the child dialog above its sheet.
    if (showSerialSettings) {
        SerialIrSettingsDialog(transmitterManager) { showSerialSettings = false }
    }
    pendingAudio?.let { connection ->
        AudioAccessoryDialog(
            valid = connection === audioOutput.connection,
            onConfirm = {
                org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
                transmitterManager.confirmAudioAccessory(connection)
            },
            onDismiss = { pendingAudio = null }
        )
    }
}

@Composable
private fun AudioAccessoryDialog(valid: Boolean, onConfirm: suspend () -> Boolean, onDismiss: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    val requestUsbPermission: (String) -> Unit = remember(transmitterManager, haptic, context) {
        { deviceName ->
            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
            transmitterManager.requestUsbPermission(deviceName)
        }
    }
    val openSerialSettings: () -> Unit = remember(haptic, context) {
        {
            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
            showSerialSettings = true
        }
    }
    val scope = rememberCoroutineScope()
    MotionAlertDialog(
        onDismissRequest = { if (!confirming) onDismiss() },
        title = {
            SilenceWindowClickSounds()
            Text(stringResource(R.string.audio_ir_title))
        },
        text = {
            StateSwap(
                target = valid,
                modifier = Modifier.verticalScroll(rememberScrollState()),
                enterSpec = AppMotion.current.fastEffectsSpec(),
                crossfade = false,
                compact = true
            ) { current ->
                Text(
                    stringResource(if (current) R.string.audio_ir_message else R.string.audio_ir_route_changed),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (!confirming && valid) {
                        confirming = true
                        scope.launch {
                            try { if (onConfirm()) onDismiss() } finally { confirming = false }
                        }
                    }
                },
                enabled = valid && !confirming,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.audio_ir_confirm)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !confirming,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.control_cancel)) }
        }
    )
}

@Composable
private fun ActiveChannelSummary(active: TransmitterType, ready: Boolean, automatic: Boolean) {
    val simulated = !active.isPhysical
    val unavailable = !simulated && !ready
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (unavailable) colors.errorContainer else ExpressiveSurface.sheetCard,
            contentColor = if (unavailable) colors.onErrorContainer else colors.onSurface
        ),
        modifier = Modifier.fillMaxWidth().animateLayoutChange().semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = CircleShape,
                color = if (unavailable) colors.error else if (simulated) colors.surfaceContainerHigh else colors.primaryContainer,
                contentColor = if (unavailable) colors.onError else if (simulated) colors.onSurfaceVariant else colors.onPrimaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(when {
                        unavailable -> Icons.Rounded.Info
                        simulated -> Icons.Rounded.SensorsOff
                        else -> Icons.Rounded.CheckCircle
                    }, null, Modifier.size(22.dp))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(if (unavailable) R.string.control_current_not_ready else R.string.control_current_output),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (unavailable) colors.onErrorContainer else colors.onSurfaceVariant)
                Text(when {
                    unavailable -> stringResource(active.titleRes())
                    simulated -> stringResource(R.string.control_demo_mode)
                    else -> stringResource(active.titleRes())
                }, style = MaterialTheme.typography.titleMedium)
                ExpandSection(visible = automatic && simulated) {
                    Text(
                        stringResource(R.string.control_auto_demo_fallback),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HardwareChannelItem(
    channel: TransmitterChannelState,
    permissionPending: Boolean,
    index: Int = 0,
    count: Int = 1,
    onSelect: () -> Unit,
    onPermission: (String) -> Unit,
    onConfigure: (() -> Unit)? = null
) {
    val needsPermission = channel.devices.filter { !it.granted }
    val showActions = needsPermission.isNotEmpty() || onConfigure != null
    var lastDevices by remember { mutableStateOf(needsPermission) }
    if (needsPermission.isNotEmpty()) lastDevices = needsPermission
    val displayDevices = if (showActions) needsPermission else lastDevices
    val footerContent: (@Composable ColumnScope.() -> Unit)? = if (showActions || lastDevices.isNotEmpty() || onConfigure != null) {
        {
            ExpandSection(visible = showActions) {
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                    )
                    Column(
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        displayDevices.forEach { device ->
                            // Distinguish devices when more than one accessory needs authorization.
                            if (channel.devices.size > 1) Text(
                                device.labelText.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FilledTonalButton(
                                onClick = { onPermission(device.deviceName) },
                                enabled = !permissionPending,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(when {
                                    device.pending -> stringResource(R.string.control_waiting_permission)
                                    device.denied -> stringResource(R.string.control_reauthorize)
                                    else -> stringResource(R.string.control_authorize_device)
                                })
                            }
                        }
                        if (onConfigure != null) FilledTonalButton(
                            onClick = onConfigure,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.control_configure_module))
                        }
                    }
                }
            }
        }
    } else null

    if (channel.available) {
        ChannelChoice(
            stringResource(channel.type.titleRes()),
            channelIcon(channel.type),
            channel.selected,
            description = if (channel.status == ChannelStatus.AVAILABLE) null else stringResource(channel.status.labelRes),
            index = index,
            count = count,
            onClick = onSelect,
            footer = footerContent
        )
    } else {
        UnavailableChannel(channel, index, count, footer = footerContent)
    }
}

@Composable
private fun UnavailableChannel(
    channel: TransmitterChannelState,
    index: Int = 0,
    count: Int = 1,
    footer: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val statusText = stringResource(channel.status.labelRes)
    val redundantWithFooter = !channel.selected && footer != null && channel.status in setOf(
        ChannelStatus.USB_PERMISSION_REQUIRED,
        ChannelStatus.WAITING_PERMISSION,
        ChannelStatus.MODULE_CONFIG_REQUIRED
    )
    val supportingText = when {
        channel.selected -> stringResource(R.string.control_selected_status, statusText)
        redundantWithFooter -> null
        else -> statusText
    }
    val unavailableStateText = stringResource(if (channel.selected) R.string.control_selected_unavailable else R.string.control_unavailable)
    val containerColor = if (ExpressiveSurface.isDark) {
        ExpressiveSurface.sheetCard.copy(alpha = 0.55f)
    } else {
        colors.surfaceContainerLow
    }
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        containerColor = containerColor
    ) {
        Column(Modifier.fillMaxWidth()) {
            ListItem(
                modifier = Modifier
                    .heightIn(min = if (supportingText != null) 64.dp else 56.dp)
                    .semantics(mergeDescendants = true) {
                        disabled()
                        stateDescription = unavailableStateText
                    },
                headlineContent = { Text(stringResource(channel.type.titleRes())) },
                supportingContent = supportingText?.let { text -> { Text(text) } },
                leadingContent = { Icon(channelIcon(channel.type), null, Modifier.size(24.dp)) },
                colors = ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    headlineColor = colors.onSurfaceVariant,
                    supportingColor = colors.onSurfaceVariant,
                    leadingIconColor = colors.onSurface.copy(alpha = 0.38f)
                )
            )
            footer?.invoke(this)
        }
    }
}

@Composable
private fun ChannelChoice(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    description: String? = null,
    index: Int = 0,
    count: Int = 1,
    onClick: () -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null
) {
    ExpressiveSingleChoiceRow(
        title = title,
        selected = selected,
        onClick = onClick,
        description = description,
        icon = icon,
        index = index,
        count = count,
        footer = footer
    )
}

private fun channelIcon(type: TransmitterType): ImageVector = when (type) {
    TransmitterType.AUDIO -> Icons.Rounded.Headphones
    TransmitterType.BUILT_IN -> Icons.Rounded.Sensors
    else -> Icons.Rounded.Usb
}
