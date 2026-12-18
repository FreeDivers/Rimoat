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

@StringRes
internal fun HomeTransmitCapability.firstUseHintRes(): Int? = when (this) {
    HomeTransmitCapability.DemoNoHardware -> R.string.home_empty_connect_transmitter
    HomeTransmitCapability.UsbPermissionRequired,
    HomeTransmitCapability.UsbPermissionDenied -> R.string.home_empty_allow_usb
    else -> null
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

data class HomeHardwareState(
    val transmit: HomeTransmitCapability,
    val receive: HomeReceiveCapability
)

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
        usbDevices = usbDevices,
        serialSettings = serialSettings,
        serialSettingsLoaded = serialSettingsLoaded
    )
    return HomeHardwareState(
        transmit = transmit,
        receive = receive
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
    usbDevices: List<UsbAccessState>,
    serialSettings: SerialIrSettings,
    serialSettingsLoaded: Boolean
): HomeReceiveCapability {
    if (!learnerCheckComplete) return HomeReceiveCapability.Checking
    if (learnerForceMock) return HomeReceiveCapability.DemoSelected

    val serialLearnConfigured = serialSettingsLoaded && serialSettings.isLearnCapableConfigured

    if (hasLearnerManager) {
        val physicalLearnerReady = isLearnerAvailable && learnerType in setOf(
            LearnerType.USB_TIQIAA,
            LearnerType.USB_ELKSMART,
            LearnerType.USB_SERIAL,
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
        if (serialLearnConfigured && TransmitterType.USB_SERIAL in availableTransmitterTypes) {
            return HomeReceiveCapability.Ready(LearnerType.USB_SERIAL)
        }
    }

    val receiverUsb = usbDevices.filter {
        it.transmitterType in receiverTypes ||
            (serialLearnConfigured && it.transmitterType == TransmitterType.USB_SERIAL)
    }
    return when {
        receiverUsb.any { !it.granted && it.pending } -> HomeReceiveCapability.WaitingUsbPermission
        receiverUsb.any { !it.granted && it.denied } -> HomeReceiveCapability.UsbPermissionDenied
        receiverUsb.any { !it.granted } -> HomeReceiveCapability.UsbPermissionRequired
        else -> HomeReceiveCapability.DemoNoHardware
    }
}
