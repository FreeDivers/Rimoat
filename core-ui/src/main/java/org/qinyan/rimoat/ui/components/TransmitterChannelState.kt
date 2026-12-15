package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.annotation.StringRes
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings

internal enum class ChannelStatus(@param:StringRes val labelRes: Int) {
    AUDIO_CONNECTED(R.string.audio_ir_confirmed),
    AUDIO_CONFIRMATION_REQUIRED(R.string.audio_ir_pending),
    AUDIO_MULTIPLE_OUTPUTS(R.string.audio_ir_multiple_outputs),
    AVAILABLE(R.string.control_available),
    WAITING_PERMISSION(R.string.control_waiting_system_permission),
    PERMISSION_DENIED(R.string.control_permission_denied),
    USB_PERMISSION_REQUIRED(R.string.control_usb_permission_required),
    NO_BUILTIN_IR(R.string.control_no_builtin_ir),
    DEVICE_DISCONNECTED(R.string.control_device_disconnected),
    NOT_CONNECTED(R.string.control_not_connected),
    LOADING_CONFIG(R.string.control_loading_config),
    MODULE_CONFIG_REQUIRED(R.string.control_module_config_required),
    DEVICE_NOT_READY(R.string.control_device_not_ready)
}

internal data class TransmitterChannelState(
    val type: TransmitterType,
    val available: Boolean,
    val selected: Boolean,
    val status: ChannelStatus,
    val devices: List<UsbAccessState>
) {
    // An unplugged manual selection must remain visible so the user can recover.
    val needsAttention: Boolean get() = !available && (
        selected || devices.isNotEmpty() || status == ChannelStatus.AUDIO_CONFIRMATION_REQUIRED ||
            status == ChannelStatus.AUDIO_MULTIPLE_OUTPUTS
        )
}

internal fun transmitterChannels(
    availableTypes: Set<TransmitterType>,
    selectedType: TransmitterType?,
    usbDevices: List<UsbAccessState>,
    serialSettings: SerialIrSettings,
    serialSettingsLoaded: Boolean,
    audioDetected: Boolean = false,
    multipleAudioOutputs: Boolean = false
): List<TransmitterChannelState> = listOf(
    TransmitterType.USB_TIQIAA,
    TransmitterType.USB_ELKSMART,
    TransmitterType.USB_SERIAL,
    TransmitterType.AUDIO,
    TransmitterType.BUILT_IN
).map { type ->
    val available = type in availableTypes
    val selected = type == selectedType
    val devices = usbDevices.filter { it.transmitterType == type }
    val status = when {
        available && type == TransmitterType.AUDIO -> ChannelStatus.AUDIO_CONNECTED
        type == TransmitterType.AUDIO && multipleAudioOutputs -> ChannelStatus.AUDIO_MULTIPLE_OUTPUTS
        type == TransmitterType.AUDIO && audioDetected -> ChannelStatus.AUDIO_CONFIRMATION_REQUIRED
        available -> ChannelStatus.AVAILABLE
        devices.any { it.pending } -> ChannelStatus.WAITING_PERMISSION
        devices.any { it.denied } -> ChannelStatus.PERMISSION_DENIED
        devices.any { !it.granted } -> ChannelStatus.USB_PERMISSION_REQUIRED
        type == TransmitterType.BUILT_IN -> ChannelStatus.NO_BUILTIN_IR
        devices.isEmpty() -> if (selected) ChannelStatus.DEVICE_DISCONNECTED else ChannelStatus.NOT_CONNECTED
        type == TransmitterType.USB_SERIAL && !serialSettingsLoaded -> ChannelStatus.LOADING_CONFIG
        type == TransmitterType.USB_SERIAL &&
            (serialSettings.module == SerialIrModule.UNCONFIGURED || serialSettings.vendorId == null) -> ChannelStatus.MODULE_CONFIG_REQUIRED
        else -> ChannelStatus.DEVICE_NOT_READY
    }
    TransmitterChannelState(type, available, selected, status, devices)
}
