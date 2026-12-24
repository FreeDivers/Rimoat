package org.qinyan.rimoat.hardware

import android.app.Application
import android.content.Context
import android.hardware.ConsumerIrManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeConsumerIrManager::class])
class BuiltInIrCarrierRangeTest {
    private lateinit var app: Application
    private lateinit var irManager: ConsumerIrManager
    private lateinit var hardware: FakeConsumerIrManager

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        irManager = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        hardware = Shadow.extract(irManager)
        hardware.resetTransmissions()
        hardware.hasEmitter = true
    }

    private fun range(minHz: Int, maxHz: Int): ConsumerIrManager.CarrierFrequencyRange =
        irManager.CarrierFrequencyRange(minHz, maxHz)

    private fun sampleSignal(freqHz: Int) = IrSignal.Raw(freqHz, intArrayOf(9000, 4500, 560, 560))

    @Test
    fun transmitsExactFrequencyWhenInsideSupportedRange() = runBlocking {
        hardware.carrierFrequencyRanges = arrayOf(range(30_000, 40_000), range(54_000, 58_000))
        val transmitter = BuiltInIrTransmitter(app)

        transmitter.transmit(sampleSignal(38_000)).getOrThrow()
        assertEquals(38_000, hardware.lastFrequency)
        assertArrayEquals(intArrayOf(9000, 4500, 560, 560), hardware.lastPattern)

        transmitter.transmit(sampleSignal(56_000)).getOrThrow()
        assertEquals(56_000, hardware.lastFrequency)
        assertEquals(2, hardware.transmitCount)
    }

    @Test
    fun clampsNearbyOutOfRangeFrequencyToClosestSupportedBoundary() = runBlocking {
        hardware.carrierFrequencyRanges = arrayOf(range(38_000, 38_000))
        val transmitter = BuiltInIrTransmitter(app)

        // 36 kHz and 40 kHz are within 10% tolerance of a fixed 38 kHz emitter.
        transmitter.transmit(sampleSignal(36_000)).getOrThrow()
        assertEquals(38_000, hardware.lastFrequency)

        transmitter.transmit(sampleSignal(40_000)).getOrThrow()
        assertEquals(38_000, hardware.lastFrequency)

        // Multi-range hardware: 41.5 kHz clamps to 40 kHz (1.5 kHz away), 52 kHz clamps to 54 kHz (2 kHz away).
        hardware.carrierFrequencyRanges = arrayOf(range(30_000, 40_000), range(54_000, 58_000))
        transmitter.transmit(sampleSignal(41_500)).getOrThrow()
        assertEquals(40_000, hardware.lastFrequency)

        transmitter.transmit(sampleSignal(52_000)).getOrThrow()
        assertEquals(54_000, hardware.lastFrequency)
    }

    @Test
    fun rejectsSeverelyOutOfRangeCarrierBeforeCallingHal() = runBlocking {
        hardware.carrierFrequencyRanges = arrayOf(range(30_000, 40_000))
        val transmitter = BuiltInIrTransmitter(app)

        val result56k = transmitter.transmit(sampleSignal(56_000))
        assertTrue(result56k.isFailure)
        assertTrue(result56k.exceptionOrNull() is IllegalArgumentException)
        assertEquals(
            app.getString(R.string.msg_builtin_carrier_unsupported, "56", "30–40"),
            result56k.exceptionOrNull()?.message
        )

        val result455k = transmitter.transmit(sampleSignal(455_000))
        assertTrue(result455k.isFailure)
        assertEquals(
            app.getString(R.string.msg_builtin_carrier_unsupported, "455", "30–40"),
            result455k.exceptionOrNull()?.message
        )

        val result20k = transmitter.transmit(sampleSignal(20_000))
        assertTrue(result20k.isFailure)
        assertEquals(0, hardware.transmitCount)
    }

    @Test
    fun fallsBackSafelyWhenCarrierFrequenciesIsNullEmptyOrThrows() = runBlocking {
        val transmitter = BuiltInIrTransmitter(app)

        hardware.carrierFrequencyRanges = null
        transmitter.transmit(sampleSignal(38_000)).getOrThrow()
        assertEquals(38_000, hardware.lastFrequency)

        hardware.carrierFrequencyRanges = emptyArray()
        transmitter.transmit(sampleSignal(56_000)).getOrThrow()
        assertEquals(56_000, hardware.lastFrequency)

        hardware.carrierFrequenciesFailure = UnsupportedOperationException("ROM HAL error")
        transmitter.transmit(sampleSignal(40_000)).getOrThrow()
        assertEquals(40_000, hardware.lastFrequency)
        assertEquals(3, hardware.transmitCount)
    }

    @Test
    fun resolveCarrierFrequencyNormalizesReversedAndIgnoresInvalidRanges() {
        val resolved = BuiltInIrTransmitter.resolveCarrierFrequency(
            targetFrequencyHz = 36_000,
            supportedRanges = listOf(-10..0, 40_000..36_000)
        ).getOrThrow()
        assertEquals(36_000, resolved)

        val onlyInvalid = BuiltInIrTransmitter.resolveCarrierFrequency(
            targetFrequencyHz = 56_000,
            supportedRanges = listOf(0..0, -500..-100)
        ).getOrThrow()
        assertEquals(56_000, onlyInvalid)
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun outOfRangeErrorUsesLocalizedChineseString() = runBlocking {
        hardware.carrierFrequencyRanges = arrayOf(range(30_000, 40_000), range(54_000, 58_000))
        val transmitter = BuiltInIrTransmitter(app)
        val result = transmitter.transmit(sampleSignal(48_000))
        assertTrue(result.isFailure)
        assertEquals(
            app.getString(R.string.msg_builtin_carrier_unsupported, "48", "30–40, 54–58"),
            result.exceptionOrNull()?.message
        )
    }

    @Test
    fun returnsFailureWhenHasIrEmitterThrows() = runBlocking {
        val failure = SecurityException("IR permission denied")
        hardware.hasEmitterFailure = failure
        val transmitter = BuiltInIrTransmitter(app)

        val result = transmitter.transmit(sampleSignal(38_000))
        assertTrue(result.isFailure)
        assertEquals(failure, result.exceptionOrNull())
        assertEquals(0, hardware.transmitCount)
    }
}
