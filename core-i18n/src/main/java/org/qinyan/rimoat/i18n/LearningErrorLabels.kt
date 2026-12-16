package org.qinyan.rimoat.i18n

import androidx.annotation.StringRes
import org.qinyan.rimoat.hardware.learning.LearningErrorReason
import org.qinyan.rimoat.hardware.learning.LearningState

@get:StringRes
val LearningErrorReason.messageRes: Int
    get() = when (this) {
        LearningErrorReason.HARDWARE_MISSING -> R.string.msg_learning_hardware_missing
        LearningErrorReason.USB_DISCONNECTED -> R.string.msg_usb_disconnected
        LearningErrorReason.USB_BUSY -> R.string.msg_usb_busy_retry
        LearningErrorReason.USB_RECEIVER_OPEN_FAILED -> R.string.msg_usb_receiver_open_failed
        LearningErrorReason.USB_LEARNING_FAILED -> R.string.msg_usb_learning_failed
        LearningErrorReason.ELKSMART_CLOSED -> R.string.msg_elksmart_closed
        LearningErrorReason.ELKSMART_HANDSHAKE_FAILED -> R.string.msg_elksmart_handshake_failed
        LearningErrorReason.ELKSMART_LEARN_START_FAILED -> R.string.msg_elksmart_learn_start_failed
        LearningErrorReason.TIQIAA_CLOSED -> R.string.msg_tiqiaa_closed
        LearningErrorReason.TVIEW_STALE_DATA -> R.string.msg_tview_stale_data
        LearningErrorReason.TIQIAA_LEARN_START_FAILED -> R.string.msg_tiqiaa_learn_start_failed
        LearningErrorReason.HUAWEI_UNAVAILABLE -> R.string.msg_huawei_learning_unavailable
        LearningErrorReason.HUAWEI_LEARN_START_FAILED -> R.string.msg_huawei_learn_start_failed
        LearningErrorReason.HUAWEI_READ_FAILED -> R.string.msg_huawei_learning_read_failed
        LearningErrorReason.MOCK_FAILURE -> R.string.msg_mock_failure
        LearningErrorReason.UNKNOWN -> R.string.screen_learn_failed
    }

fun LearningState.Error.toUiText(): UiText = when {
    !customMessage.isNullOrBlank() -> UiText.Dynamic(customMessage!!)
    reason != LearningErrorReason.UNKNOWN -> UiText.Resource(reason.messageRes)
    else -> UiText.Resource(R.string.screen_learn_failed)
}
