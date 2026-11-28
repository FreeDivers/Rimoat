package org.qinyan.rimoat.ui.components

import androidx.annotation.StringRes
import org.qinyan.rimoat.R
import org.qinyan.rimoat.hardware.TransmitterType

@StringRes
internal fun TransmitterType.shortLabelRes(): Int = when (this) {
    TransmitterType.USB_TIQIAA -> R.string.control_tiqiaa
    TransmitterType.USB_ELKSMART -> R.string.control_elksmart
    TransmitterType.USB_SERIAL -> R.string.control_serial_ir
    TransmitterType.USB -> R.string.control_usb
    TransmitterType.AUDIO -> R.string.control_audio_ir
    TransmitterType.BUILT_IN -> R.string.control_builtin_ir
    TransmitterType.MOCK -> R.string.control_demo_mode
    TransmitterType.NONE -> R.string.control_no_hardware
}

@StringRes
internal fun TransmitterType.titleRes(): Int = shortLabelRes()
