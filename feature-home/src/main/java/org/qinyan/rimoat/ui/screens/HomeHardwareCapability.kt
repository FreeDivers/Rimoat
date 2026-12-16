package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import org.qinyan.rimoat.hardware.ChannelChoice
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.audio.AudioOutputState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.components.shortLabelRes
import org.qinyan.rimoat.ui.learning.receiverTypes

private val HOME_USB_TRANSMITTER_TYPES = setOf(
    TransmitterType.USB_TIQIAA,
    TransmitterType.USB_ELKSMART,
    TransmitterType.USB_SERIAL
)

sealed interface HomeTransmitCapability {
    data object Checking : HomeTransmitCapability
    data class Ready(val type: TransmitterType) : HomeTransmitCapability
    data object WaitingUsbPermission : HomeTransmitCapability
    data object UsbPermissionRequired : HomeTransmitCapability
    data object UsbPermissionDenied : HomeTransmitCapability
    data object SerialConfigurationRequired : HomeTransmitCapability
    data class AudioConfirmationRequired(val multipleOutputs: Boolean) : HomeTransmitCapability
    data class SelectedChannelDisconnected(val type: TransmitterType) : HomeTransmitCapability
    data object DemoSelected : HomeTransmitCapability
    data object DemoNoHardware : HomeTransmitCapability
}

sealed interface HomeReceiveCapability {
    data object Checking : HomeReceiveCapability
    data class Ready(val type: LearnerType) : HomeReceiveCapability
    data object WaitingUsbPermission : HomeReceiveCapability
    data object UsbPermissionRequired : HomeReceiveCapability
    data object UsbPermissionDenied : HomeReceiveCapability
    data object DemoSelected : HomeReceiveCapability
    data object DemoNoHardware : HomeReceiveCapability
}

internal val HomeReceiveCapability.isLearningHardwareReady: Boolean
    get() = this is HomeReceiveCapability.Ready

internal fun HomeReceiveCapability.learningUnavailableHint(): UiText? = when (this) {
    is HomeReceiveCapability.Ready -> null
    HomeReceiveCapability.WaitingUsbPermission,
    HomeReceiveCapability.UsbPermissionRequired,
    HomeReceiveCapability.UsbPermissionDenied ->
        UiText.Resource(R.string.home_learn_requires_receiver_usb_permission_hint)
    HomeReceiveCapability.Checking,
    HomeReceiveCapability.DemoSelected,
    HomeReceiveCapability.DemoNoHardware ->
        UiText.Resource(R.string.home_learn_requires_receiver_hint)
}

internal fun HomeReceiveCapability.learningUnavailableShortHint(): UiText? = when (this) {
    is HomeReceiveCapability.Ready -> null
    HomeReceiveCapability.WaitingUsbPermission,
    HomeReceiveCapability.UsbPermissionRequired,
    HomeReceiveCapability.UsbPermissionDenied ->
        UiText.Resource(R.string.home_learn_requires_receiver_usb_permission_short)
    HomeReceiveCapability.Checking,
    HomeReceiveCapability.DemoSelected,
    HomeReceiveCapability.DemoNoHardware ->
        UiText.Resource(R.string.home_learn_requires_receiver_short)
}

enum class HomeHardwareActionTarget {
    OPEN_CHANNEL_SHEET,
    OPEN_RECEIVER_DIALOG
}

data class HomeHardwareAction(
    val target: HomeHardwareActionTarget,
    val label: UiText,
    val enabled: Boolean = true
)

data class HomeHardwareState(
    val transmit: HomeTransmitCapability,
    val receive: HomeReceiveCapability,
    val nextStep: UiText,
    val action: HomeHardwareAction?
)

@StringRes
internal fun LearnerType.homeLabelRes(): Int = when (this) {
    LearnerType.USB_TIQIAA -> R.string.control_tiqiaa
    LearnerType.USB_ELKSMART -> R.string.control_elksmart
    LearnerType.HUAWEI_OEM -> R.string.screen_builtin_receiver
    LearnerType.MOCK -> R.string.screen_demo_mode
    LearnerType.NONE -> R.string.screen_no_receiver
}

internal fun HomeTransmitCapability.statusUiText(): UiText = when (this) {
    HomeTransmitCapability.Checking ->
        UiText.Resource(R.string.home_hardware_status_checking)
    is HomeTransmitCapability.Ready ->
        UiText.resource(R.string.home_hardware_tx_ready_channel, UiText.Resource(type.shortLabelRes()))
    HomeTransmitCapability.WaitingUsbPermission ->
        UiText.Resource(R.string.home_hardware_tx_waiting_permission)
    HomeTransmitCapability.UsbPermissionRequired ->
        UiText.Resource(R.string.home_hardware_tx_permission_required)
    HomeTransmitCapability.UsbPermissionDenied ->
        UiText.Resource(R.string.home_hardware_tx_permission_denied)
    HomeTransmitCapability.SerialConfigurationRequired ->
        UiText.Resource(R.string.home_hardware_tx_serial_config_required)
    is HomeTransmitCapability.AudioConfirmationRequired ->
        UiText.Resource(
            if (multipleOutputs) R.string.home_hardware_tx_audio_multiple
            else R.string.home_hardware_tx_audio_unconfirmed
        )
    is HomeTransmitCapability.SelectedChannelDisconnected ->
        UiText.Resource(R.string.home_hardware_tx_selected_disconnected)
    HomeTransmitCapability.DemoSelected ->
        UiText.Resource(R.string.home_hardware_tx_demo_selected)
    HomeTransmitCapability.DemoNoHardware ->
        UiText.Resource(R.string.home_hardware_tx_demo_no_hardware)
}

internal fun HomeReceiveCapability.statusUiText(): UiText = when (this) {
    HomeReceiveCapability.Checking ->
        UiText.Resource(R.string.home_hardware_status_checking)
    is HomeReceiveCapability.Ready ->
        UiText.resource(R.string.home_hardware_rx_ready_channel, UiText.Resource(type.homeLabelRes()))
    HomeReceiveCapability.WaitingUsbPermission ->
        UiText.Resource(R.string.home_hardware_rx_waiting_permission)
    HomeReceiveCapability.UsbPermissionRequired ->
        UiText.Resource(R.string.home_hardware_rx_permission_required)
    HomeReceiveCapability.UsbPermissionDenied ->
        UiText.Resource(R.string.home_hardware_rx_permission_denied)
    HomeReceiveCapability.DemoSelected ->
        UiText.Resource(R.string.home_hardware_rx_demo_selected)
    HomeReceiveCapability.DemoNoHardware ->
        UiText.Resource(R.string.home_hardware_rx_demo_no_hardware)
}

internal fun resolveHomeHardwareState(
    transmitterCheckComplete: Boolean,
    channelChoice: ChannelChoice,
    activeTransmitterType: TransmitterType,
    isActiveTransmitterReady: Boolean,
    availableTransmitterTypes: Set<TransmitterType>,
    usbDevices: List<UsbAccessState>,
    audioOutput: AudioOutputState,
    serialSettings: SerialIrSettings,
    serialSettingsLoaded: Boolean,
    learnerCheckComplete: Boolean,
    hasLearnerManager: Boolean,
    learnerType: LearnerType,
    isLearnerAvailable: Boolean,
    learnerForceMock: Boolean
): HomeHardwareState {
    val transmit = resolveTransmitCapability(
        transmitterCheckComplete = transmitterCheckComplete,
        channelChoice = channelChoice,
        activeTransmitterType = activeTransmitterType,
        isActiveTransmitterReady = isActiveTransmitterReady,
        availableTransmitterTypes = availableTransmitterTypes,
        usbDevices = usbDevices,
        audioOutput = audioOutput,
        serialSettings = serialSettings,
        serialSettingsLoaded = serialSettingsLoaded
    )
    val receive = resolveReceiveCapability(
        learnerCheckComplete = learnerCheckComplete,
        hasLearnerManager = hasLearnerManager,
        learnerType = learnerType,
        isLearnerAvailable = isLearnerAvailable,
        learnerForceMock = learnerForceMock,
        availableTransmitterTypes = availableTransmitterTypes,
        usbDevices = usbDevices
    )
    val (nextStep, action) = resolveGuidanceAndAction(transmit, receive)
    return HomeHardwareState(
        transmit = transmit,
        receive = receive,
        nextStep = nextStep,
        action = action
    )
}

private fun resolveTransmitCapability(
    transmitterCheckComplete: Boolean,
    channelChoice: ChannelChoice,
    activeTransmitterType: TransmitterType,
    isActiveTransmitterReady: Boolean,
    availableTransmitterTypes: Set<TransmitterType>,
    usbDevices: List<UsbAccessState>,
    audioOutput: AudioOutputState,
    serialSettings: SerialIrSettings,
    serialSettingsLoaded: Boolean
): HomeTransmitCapability {
    if (!transmitterCheckComplete) return HomeTransmitCapability.Checking
    if (channelChoice == ChannelChoice.Demo) return HomeTransmitCapability.DemoSelected

    val externalUsb = usbDevices.filter { it.transmitterType in HOME_USB_TRANSMITTER_TYPES }
    val hasGrantedSerial = externalUsb.any { it.transmitterType == TransmitterType.USB_SERIAL && it.granted }
    val serialUnconfigured = serialSettings.module == SerialIrModule.UNCONFIGURED || serialSettings.vendorId == null

    if (channelChoice is ChannelChoice.Hardware) {
        val selectedType = channelChoice.type
        val selectedReady = selectedType in availableTransmitterTypes &&
            isActiveTransmitterReady &&
            (selectedType != TransmitterType.AUDIO || audioOutput.confirmed)
        if (selectedReady) {
            return HomeTransmitCapability.Ready(selectedType)
        }
        return when (selectedType) {
            TransmitterType.AUDIO -> when {
                audioOutput.multiple -> HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = true)
                audioOutput.connection != null && !audioOutput.confirmed ->
                    HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = false)
                else -> HomeTransmitCapability.SelectedChannelDisconnected(TransmitterType.AUDIO)
            }
            TransmitterType.USB_TIQIAA,
            TransmitterType.USB_ELKSMART,
            TransmitterType.USB_SERIAL -> {
                val matching = externalUsb.filter { it.transmitterType == selectedType }
                when {
                    matching.any { !it.granted && it.pending } -> HomeTransmitCapability.WaitingUsbPermission
                    matching.any { !it.granted && it.denied } -> HomeTransmitCapability.UsbPermissionDenied
                    matching.any { !it.granted } -> HomeTransmitCapability.UsbPermissionRequired
                    selectedType == TransmitterType.USB_SERIAL && matching.isNotEmpty() && !serialSettingsLoaded ->
                        HomeTransmitCapability.Checking
                    selectedType == TransmitterType.USB_SERIAL && matching.isNotEmpty() && serialUnconfigured ->
                        HomeTransmitCapability.SerialConfigurationRequired
                    else -> HomeTransmitCapability.SelectedChannelDisconnected(selectedType)
                }
            }
            else -> HomeTransmitCapability.SelectedChannelDisconnected(selectedType)
        }
    }

    // Automatic selection: check if a physical transmitter is actively ready.
    val autoPhysicalReady = activeTransmitterType.isPhysical &&
        isActiveTransmitterReady &&
        activeTransmitterType in availableTransmitterTypes &&
        (activeTransmitterType != TransmitterType.AUDIO || audioOutput.confirmed)
    if (autoPhysicalReady) {
        return HomeTransmitCapability.Ready(activeTransmitterType)
    }

    if (hasGrantedSerial && !serialSettingsLoaded) {
        return HomeTransmitCapability.Checking
    }

    return when {
        externalUsb.any { !it.granted && it.pending } -> HomeTransmitCapability.WaitingUsbPermission
        externalUsb.any { !it.granted && it.denied } -> HomeTransmitCapability.UsbPermissionDenied
        externalUsb.any { !it.granted } -> HomeTransmitCapability.UsbPermissionRequired
        hasGrantedSerial && serialUnconfigured -> HomeTransmitCapability.SerialConfigurationRequired
        audioOutput.multiple -> HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = true)
        audioOutput.connection != null && !audioOutput.confirmed ->
            HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = false)
        else -> HomeTransmitCapability.DemoNoHardware
    }
}

private fun resolveReceiveCapability(
    learnerCheckComplete: Boolean,
    hasLearnerManager: Boolean,
    learnerType: LearnerType,
    isLearnerAvailable: Boolean,
    learnerForceMock: Boolean,
    availableTransmitterTypes: Set<TransmitterType>,
    usbDevices: List<UsbAccessState>
): HomeReceiveCapability {
    if (!learnerCheckComplete) return HomeReceiveCapability.Checking
    if (learnerForceMock) return HomeReceiveCapability.DemoSelected

    if (hasLearnerManager) {
        val physicalLearnerReady = isLearnerAvailable && learnerType in setOf(
            LearnerType.USB_TIQIAA,
            LearnerType.USB_ELKSMART,
            LearnerType.HUAWEI_OEM
        )
        if (physicalLearnerReady) {
            return HomeReceiveCapability.Ready(learnerType)
        }
    } else {
        if (TransmitterType.USB_TIQIAA in availableTransmitterTypes) {
            return HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        if (TransmitterType.USB_ELKSMART in availableTransmitterTypes) {
            return HomeReceiveCapability.Ready(LearnerType.USB_ELKSMART)
        }
    }

    val receiverUsb = usbDevices.filter { it.transmitterType in receiverTypes }
    return when {
        receiverUsb.any { !it.granted && it.pending } -> HomeReceiveCapability.WaitingUsbPermission
        receiverUsb.any { !it.granted && it.denied } -> HomeReceiveCapability.UsbPermissionDenied
        receiverUsb.any { !it.granted } -> HomeReceiveCapability.UsbPermissionRequired
        else -> HomeReceiveCapability.DemoNoHardware
    }
}

private fun resolveGuidanceAndAction(
    transmit: HomeTransmitCapability,
    receive: HomeReceiveCapability
): Pair<UiText, HomeHardwareAction?> {
    if (transmit is HomeTransmitCapability.Checking || receive is HomeReceiveCapability.Checking) {
        return UiText.Resource(R.string.home_hardware_next_checking) to null
    }

    if (transmit is HomeTransmitCapability.WaitingUsbPermission ||
        receive is HomeReceiveCapability.WaitingUsbPermission
    ) {
        return UiText.Resource(R.string.home_hardware_next_usb_waiting) to null
    }

    if (transmit is HomeTransmitCapability.UsbPermissionDenied ||
        receive is HomeReceiveCapability.UsbPermissionDenied
    ) {
        val target = if (transmit is HomeTransmitCapability.Ready) {
            HomeHardwareActionTarget.OPEN_RECEIVER_DIALOG
        } else {
            HomeHardwareActionTarget.OPEN_CHANNEL_SHEET
        }
        return UiText.Resource(R.string.home_hardware_next_usb_denied) to HomeHardwareAction(
            target = target,
            label = UiText.Resource(R.string.home_hardware_action_reauthorize_usb)
        )
    }

    if (transmit is HomeTransmitCapability.UsbPermissionRequired ||
        receive is HomeReceiveCapability.UsbPermissionRequired
    ) {
        val target = if (transmit is HomeTransmitCapability.Ready) {
            HomeHardwareActionTarget.OPEN_RECEIVER_DIALOG
        } else {
            HomeHardwareActionTarget.OPEN_CHANNEL_SHEET
        }
        return UiText.Resource(R.string.home_hardware_next_usb_permission) to HomeHardwareAction(
            target = target,
            label = UiText.Resource(R.string.home_hardware_action_authorize_usb)
        )
    }

    if (transmit is HomeTransmitCapability.SerialConfigurationRequired) {
        return UiText.Resource(R.string.home_hardware_next_serial_setup) to HomeHardwareAction(
            target = HomeHardwareActionTarget.OPEN_CHANNEL_SHEET,
            label = UiText.Resource(R.string.home_hardware_action_channel)
        )
    }

    if (transmit is HomeTransmitCapability.SelectedChannelDisconnected) {
        return UiText.Resource(R.string.home_hardware_next_channel_disconnected) to HomeHardwareAction(
            target = HomeHardwareActionTarget.OPEN_CHANNEL_SHEET,
            label = UiText.Resource(R.string.home_hardware_action_channel)
        )
    }

    if (transmit is HomeTransmitCapability.AudioConfirmationRequired) {
        return UiText.Resource(R.string.home_hardware_next_audio_unconfirmed) to HomeHardwareAction(
            target = HomeHardwareActionTarget.OPEN_CHANNEL_SHEET,
            label = UiText.Resource(R.string.home_hardware_action_confirm_audio)
        )
    }

    if (transmit is HomeTransmitCapability.DemoSelected || receive is HomeReceiveCapability.DemoSelected) {
        val target = if (transmit is HomeTransmitCapability.DemoSelected) {
            HomeHardwareActionTarget.OPEN_CHANNEL_SHEET
        } else {
            HomeHardwareActionTarget.OPEN_RECEIVER_DIALOG
        }
        val labelRes = if (transmit is HomeTransmitCapability.DemoSelected) {
            R.string.home_hardware_action_channel
        } else {
            R.string.home_hardware_action_select_receiver
        }
        return UiText.Resource(R.string.home_hardware_next_demo_manual) to HomeHardwareAction(
            target = target,
            label = UiText.Resource(labelRes)
        )
    }

    val txReady = transmit is HomeTransmitCapability.Ready
    val rxReady = receive is HomeReceiveCapability.Ready
    return when {
        txReady && rxReady -> UiText.Resource(R.string.home_hardware_next_both_ready) to null
        txReady -> UiText.Resource(R.string.home_hardware_next_tx_only) to null
        rxReady -> UiText.Resource(R.string.home_hardware_next_rx_only) to null
        else -> UiText.Resource(R.string.home_hardware_next_no_hardware) to null
    }
}
