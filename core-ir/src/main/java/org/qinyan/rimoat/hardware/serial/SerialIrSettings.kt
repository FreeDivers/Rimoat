package org.qinyan.rimoat.hardware.serial

import kotlinx.serialization.Serializable
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText

@Serializable
enum class SerialIrModule(private val sourceLabel: String) {
    UNCONFIGURED("未配置"), YS_IRTM("YS-IRTM"), IR_TOY("USB IR Toy v2");

    val supportsLearning: Boolean
        get() = this == YS_IRTM || this == IR_TOY

    fun toUiText(): UiText =
        if (this == UNCONFIGURED) UiText.Resource(R.string.msg_serial_unconfigured)
        else UiText.Dynamic(sourceLabel)

    val label: String
        get() = AppStrings.resolve(toUiText())
}

sealed interface SerialTransmitterStatus {
    data object Loading : SerialTransmitterStatus
    data object LoadFailed : SerialTransmitterStatus
    data object Unconfigured : SerialTransmitterStatus
    data class ConnectToBind(val module: SerialIrModule) : SerialTransmitterStatus
    data object PermissionNeeded : SerialTransmitterStatus
    data object MatchMissing : SerialTransmitterStatus
    data class Ready(
        val module: SerialIrModule,
        val baudRate: Int,
        val portIndex: Int
    ) : SerialTransmitterStatus
    data object Unavailable : SerialTransmitterStatus

    fun toUiText(): UiText = when (this) {
        Loading -> UiText.Resource(R.string.msg_serial_settings_loading)
        LoadFailed -> UiText.Resource(R.string.msg_serial_settings_load_failed)
        Unconfigured -> UiText.Resource(R.string.msg_serial_select_module)
        is ConnectToBind -> UiText.resource(
            R.string.msg_serial_connect_bind,
            module.toUiText()
        )
        PermissionNeeded -> UiText.Resource(R.string.msg_serial_permission_needed)
        MatchMissing -> UiText.Resource(R.string.msg_serial_match_missing)
        is Ready -> UiText.resource(
            R.string.msg_serial_status,
            module.toUiText(),
            baudRate.toString(),
            portIndex.toString()
        )
        Unavailable -> UiText.Resource(R.string.msg_serial_status_unavailable)
    }
}

@Serializable
data class SerialIrSettings(
    val module: SerialIrModule = SerialIrModule.UNCONFIGURED,
    val vendorId: Int? = null,
    val productId: Int? = null,
    val serialNumber: String? = null,
    val portIndex: Int = 0,
    val baudRate: Int = 9600,
    val moduleAddress: Int = 0xA1
) {
    val isLearnCapableConfigured: Boolean
        get() = module.supportsLearning && vendorId != null && productId != null

    fun validate() {
        require((vendorId == null) == (productId == null)) { AppStrings.get(R.string.msg_usb_ids_incomplete) }
        require(vendorId == null || vendorId in 0..65535 && productId!! in 0..65535) { AppStrings.get(R.string.msg_usb_ids_invalid) }
        require(portIndex in 0..31) { AppStrings.get(R.string.msg_serial_port_range) }
        require(moduleAddress in 0..255 && moduleAddress != 0xFA) { AppStrings.get(R.string.msg_module_address_range) }
        require(if (module == SerialIrModule.IR_TOY) baudRate == 115200 else baudRate in listOf(4800, 9600, 19200, 57600)) {
            AppStrings.get(R.string.msg_serial_baud_rates)
        }
    }
}

data class SerialDeviceOption(
    val deviceName: String, val label: String, val vendorId: Int, val productId: Int,
    val portCount: Int, val granted: Boolean, val serialNumber: String?,
    /** In-memory connection identity; never written to serial_ir.json. */
    val connectionId: String = ""
)

/** No persisted Linux USB path: it can be reused for a different device after reconnecting. */
internal fun selectSerialDevice(settings: SerialIrSettings, devices: List<SerialDeviceOption>, selectedPath: String?): SerialDeviceOption? {
    if (settings.module == SerialIrModule.UNCONFIGURED) return null
    val matching = devices.filter {
        it.vendorId == settings.vendorId && it.productId == settings.productId &&
            settings.portIndex < it.portCount &&
            (settings.serialNumber == null || settings.serialNumber == it.serialNumber)
    }
    return matching.firstOrNull { it.deviceName == selectedPath } ?: matching.singleOrNull()
}


internal fun serialPermissionCandidates(settings: SerialIrSettings, devices: List<SerialDeviceOption>): List<SerialDeviceOption> =
    if (settings.module == SerialIrModule.UNCONFIGURED) emptyList() else devices.filter {
        !it.granted && it.vendorId == settings.vendorId && it.productId == settings.productId &&
            settings.portIndex < it.portCount
    }
