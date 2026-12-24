package org.qinyan.rimoat.hardware

import android.content.Context
import android.hardware.ConsumerIrManager
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(ConsumerIrManager::class)
class FakeConsumerIrManager {
    var hasEmitter: Boolean = false
    var hasEmitterFailure: RuntimeException? = null
    var carrierFrequencyRanges: Array<ConsumerIrManager.CarrierFrequencyRange>? = null
    var carrierFrequenciesFailure: RuntimeException? = null
    var transmitFailure: RuntimeException? = null
    var transmitCount: Int = 0
        private set
    val transmittedPatterns: MutableList<IntArray> = mutableListOf()
    var lastFrequency: Int? = null
        private set
    var lastPattern: IntArray? = null
        private set

    fun resetTransmissions() {
        transmitCount = 0
        transmittedPatterns.clear()
        lastFrequency = null
        lastPattern = null
        transmitFailure = null
        hasEmitterFailure = null
        carrierFrequencyRanges = null
        carrierFrequenciesFailure = null
    }

    @Implementation
    @Suppress("UNUSED_PARAMETER")
    protected fun __constructor__(context: Context) = Unit

    @Implementation
    protected fun hasIrEmitter(): Boolean {
        hasEmitterFailure?.let { throw it }
        return hasEmitter
    }

    @Implementation
    protected fun getCarrierFrequencies(): Array<ConsumerIrManager.CarrierFrequencyRange>? {
        carrierFrequenciesFailure?.let { throw it }
        return carrierFrequencyRanges
    }

    @Implementation
    protected fun transmit(carrierFrequency: Int, pattern: IntArray) {
        transmitFailure?.let { throw it }
        transmitCount += 1
        val copy = pattern.copyOf()
        transmittedPatterns += copy
        lastFrequency = carrierFrequency
        lastPattern = copy
    }
}
