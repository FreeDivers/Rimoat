package org.qinyan.rimoat.testing

import kotlinx.coroutines.flow.MutableStateFlow
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState

/** Feed the hardware path without going through the demo receiver. */
internal fun IrLearnerManager.attachTestReceiver(signal: IrSignal.Raw) {
    val receiver = object : IrLearner {
        override val type = LearnerType.USB_TIQIAA
        override val isAvailable = MutableStateFlow(true)
        override val state = MutableStateFlow<LearningState>(LearningState.Idle)

        override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
            state.value = LearningState.Captured(signal)
            return Result.success(signal)
        }

        override fun cancel() {
            state.value = LearningState.Idle
        }
    }
    val field = IrLearnerManager::class.java.getDeclaredField("_usbLearner").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    val usb = field.get(this) as MutableStateFlow<IrLearner?>
    usb.value = receiver
}
