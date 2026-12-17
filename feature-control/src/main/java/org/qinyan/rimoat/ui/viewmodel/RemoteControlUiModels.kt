package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.UiText

typealias AcMode = org.qinyan.rimoat.data.AcMode
typealias AcFanSpeed = org.qinyan.rimoat.data.AcFanSpeed
typealias AcControlState = org.qinyan.rimoat.data.AcSettings

enum class MatchReverifyPhase {
    IDLE,
    SENDING,
    AWAITING_CONFIRMATION,
    DEMO_BLOCKED,
    SEND_FAILED,
    SAVING
}

data class MatchReverifyUiState(
    val buttonId: String? = null,
    val phase: MatchReverifyPhase = MatchReverifyPhase.IDLE,
    val notice: UiText? = null
)

data class ActiveChannelMacroState(
    val macroId: String,
    val name: String,
    val digits: String,
    val currentDigitIndex: Int = 0,
    val totalDigits: Int = digits.length
)

fun hasPhysicalIrReceiver(learnerType: LearnerType, isAvailable: Boolean): Boolean =
    isAvailable && learnerType in setOf(
        LearnerType.USB_TIQIAA,
        LearnerType.USB_ELKSMART,
        LearnerType.USB_SERIAL,
        LearnerType.HUAWEI_OEM
    )
