package org.qinyan.rimoat.learning

import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.BuiltInIrTransmitter
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrSignalSanitizerTest {

    @Test
    fun testEmptyPatternFails() {
        val result = IrSignalSanitizer.sanitize(38000, intArrayOf())
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("empty") == true)
    }

    @Test
    fun testAllZeroPatternFails() {
        val result = IrSignalSanitizer.sanitize(38000, intArrayOf(0, 0, 0, 0, 0, 0))
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("Invalid pulse duration") == true)
    }

    @Test
    fun testNegativePulsesConvertedToPositive() {
        val input = intArrayOf(-9000, -4500, -560, -560, -560, -1690)
        val result = IrSignalSanitizer.sanitize(38000, input)
        assertTrue(result.isSuccess)
        val signal = result.getOrThrow()
        assertArrayEquals(intArrayOf(9000, 4500, 560, 560, 560, 1690), signal.patternMicros)
    }

    @Test
    fun testGlitchFilterDropsLeadingOpticalNoiseSpike() {
        // Glitch of 80µs mark and 100µs space followed by true NEC leader (9000µs, 4500µs)
        val input = intArrayOf(80, 100, 9000, 4500, 560, 560, 560, 1690)
        val result = IrSignalSanitizer.sanitize(38000, input)
        assertTrue(result.isSuccess)
        val signal = result.getOrThrow()
        assertEquals(9000, signal.patternMicros[0])
        assertEquals(4500, signal.patternMicros[1])
        assertEquals(6, signal.patternMicros.size)
    }

    @Test
    fun testMinimumPulseCountThreshold() {
        // Less than 6 pulses must be rejected as spurious trigger
        val shortNoise = intArrayOf(500, 500, 500, 500)
        val result = IrSignalSanitizer.sanitize(38000, shortNoise)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("below minimum threshold") == true)
    }

    @Test
    fun testMinimumTotalDurationThreshold() {
        // 6 pulses each 100 µs = 600 µs (< 1000 µs threshold)
        val subMillisecond = intArrayOf(160, 160, 160, 160, 160, 160)
        val result = IrSignalSanitizer.sanitize(38000, subMillisecond)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("Total pulse duration") == true)
    }

    @Test
    fun testOddLengthParityPadding() {
        // 7 pulses (odd) should be padded with 40,000 µs trailing space to make 8
        val oddPattern = intArrayOf(9000, 4500, 560, 560, 560, 560, 560)
        val result = IrSignalSanitizer.sanitize(38000, oddPattern)
        assertTrue(result.isSuccess)
        val signal = result.getOrThrow()
        assertEquals(8, signal.patternMicros.size)
        assertEquals(IrSignalSanitizer.TRAILING_SPACE_PADDING_US, signal.patternMicros.last())
        assertEquals(40000, signal.patternMicros.last())
    }

    @Test
    fun testEvenLengthNotPadded() {
        val evenPattern = intArrayOf(9000, 4500, 560, 560, 560, 1690)
        val result = IrSignalSanitizer.sanitize(38000, evenPattern)
        assertTrue(result.isSuccess)
        val signal = result.getOrThrow()
        assertEquals(6, signal.patternMicros.size)
        assertEquals(1690, signal.patternMicros.last())
    }

    @Test
    fun testCarrierFrequencyClamping() {
        // <= 0 defaults to 38000
        val resZero = IrSignalSanitizer.sanitize(0, intArrayOf(9000, 4500, 560, 560, 560, 1690)).getOrThrow()
        assertEquals(38000, resZero.frequencyHz)

        // Below 15000 clamped to 15000
        val resLow = IrSignalSanitizer.sanitize(10000, intArrayOf(9000, 4500, 560, 560, 560, 1690)).getOrThrow()
        assertEquals(15000, resLow.frequencyHz)

        // Above 60000 clamped to 60000
        val resHigh = IrSignalSanitizer.sanitize(75000, intArrayOf(9000, 4500, 560, 560, 560, 1690)).getOrThrow()
        assertEquals(60000, resHigh.frequencyHz)

        // Valid preserved
        val resValid = IrSignalSanitizer.sanitize(40000, intArrayOf(9000, 4500, 560, 560, 560, 1690)).getOrThrow()
        assertEquals(40000, resValid.frequencyHz)
    }

    @Test
    fun testMaximumDurationLimitFails() {
        // Exceeds 2,000,000 µs
        val hugePattern = intArrayOf(1_000_000, 1_000_000, 500, 500, 500, 500)
        val result = IrSignalSanitizer.sanitize(38000, hugePattern)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("exceeds framework limit") == true)
    }

    @Test
    fun testToRemoteButtonConversion() {
        val pattern = intArrayOf(9000, 4500, 560, 560, 560, 1690)
        val raw = IrSignalSanitizer.sanitize(38000, pattern).getOrThrow()
        val button = IrSignalSanitizer.toRemoteButton(
            signal = raw,
            label = "Power",
            id = "btn_power_1"
        )
        assertEquals("btn_power_1", button.id)
        assertEquals("Power", button.label)
        assertEquals(SignalType.RAW, button.signalType)
        assertEquals(38000, button.frequencyHz)
        assertEquals(6, button.rawPattern.size)
        assertEquals(9000, button.rawPattern[0])
    }

    @Test
    fun testProtocolGuess() {
        val necPattern = IntArray(68) { if (it == 0) 9000 else if (it == 1) 4500 else 560 }
        assertEquals("NEC (38kHz)", IrSignalSanitizer.guessProtocol(necPattern))

        val sonyPattern = IntArray(26) { if (it == 0) 2400 else if (it == 1) 600 else 600 }
        assertEquals("SONY (40kHz)", IrSignalSanitizer.guessProtocol(sonyPattern))

        val acPattern = IntArray(120) { 500 }
        assertEquals("AC/HVAC (Raw)", IrSignalSanitizer.guessProtocol(acPattern))

        val genericPattern = intArrayOf(1000, 1000, 1000, 1000, 1000, 1000)
        assertEquals("RAW", IrSignalSanitizer.guessProtocol(genericPattern))
    }

    @Test
    fun deduplicatesNecMainFrameFollowedByRepeatFramesAndTruncatedRepeat() {
        val necMain = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x00FF, 0x45)).patternMicros
        val repeat = intArrayOf(9000, 2250, 560)
        val burst = necMain + intArrayOf(40_000) + repeat + intArrayOf(96_000) + repeat + intArrayOf(96_000, 9020, 2240)

        val cleaned = IrSignalSanitizer.sanitize(38_000, burst, CaptureSource.HARDWARE).getOrThrow()
        assertEquals(38_000, cleaned.frequencyHz)
        assertEquals(68, cleaned.patternMicros.size)
        assertArrayEquals(necMain + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US), cleaned.patternMicros)
    }

    @Test
    fun deduplicatesRepeatedIsomorphicGenericFramesWithJitter() {
        val samsung = IrProtocolEncoder.encodeSamsung32(address = 0x07, command = 0x02).patternMicros
        val jitteredRepeat1 = IntArray(samsung.size) { i -> samsung[i] + if (i % 2 == 0) 48 else -48 }
        val jitteredRepeat2 = IntArray(samsung.size) { i -> samsung[i] + if (i % 2 == 0) -32 else 32 }
        val burst = samsung + intArrayOf(46_000) + jitteredRepeat1 + intArrayOf(46_000) + jitteredRepeat2

        val cleaned = IrSignalSanitizer.sanitize(38_000, burst).getOrThrow()
        assertEquals(68, cleaned.patternMicros.size)
        assertArrayEquals(samsung + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US), cleaned.patternMicros)
    }

    @Test
    fun sonySircPreservesStandardThreeFramesAndTrimsExcessHoldRepeats() {
        for (bits in listOf(12, 15, 20)) {
            val sirc3 = IrProtocolEncoder.encodeSirc(address = 0x01, command = 0x15, bits = bits)
            val cleaned3 = IrSignalSanitizer.sanitize(40_000, sirc3.patternMicros).getOrThrow()
            assertEquals("SIRC$bits 3-frame burst must stay intact", sirc3.patternMicros.size + 1, cleaned3.patternMicros.size)
            assertArrayEquals(
                sirc3.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                cleaned3.patternMicros
            )

            // Build a 5-frame hold burst by appending two extra repeats of frame 0.
            val frameStride = 2 + bits * 2
            val singleFrame = sirc3.patternMicros.copyOfRange(0, frameStride - 1)
            val gap = sirc3.patternMicros[frameStride - 1]
            val burst5 = sirc3.patternMicros + intArrayOf(gap) + singleFrame + intArrayOf(gap) + singleFrame
            val cleaned5 = IrSignalSanitizer.sanitize(40_000, burst5).getOrThrow()
            assertEquals("SIRC$bits 5-frame hold burst must trim to standard 3 frames", sirc3.patternMicros.size + 1, cleaned5.patternMicros.size)
            assertArrayEquals(
                sirc3.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                cleaned5.patternMicros
            )
        }
    }

    @Test
    fun preservesNonRepeatDualPartAcFrameAcrossLongGap() {
        val part1 = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x10, 0x20)).patternMicros
        val part2 = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x10, 0x77)).patternMicros
        val acFrame = part1 + intArrayOf(20_000) + part2

        val cleaned = IrSignalSanitizer.sanitize(38_000, acFrame).getOrThrow()
        assertEquals(acFrame.size + 1, cleaned.patternMicros.size)
        assertArrayEquals(acFrame + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US), cleaned.patternMicros)
    }

    @Test
    fun sanitizeDualDetectsRc5AndRc5xToggleStatesWithJitterAndRepeats() {
        val testCases = listOf(
            Triple(0x05, 0x0C, false), // even command (bit0 = 0), standard RC5
            Triple(0x05, 0x0D, false), // odd command (bit0 = 1), standard RC5
            Triple(0x1F, 0x3F, false), // max address & standard command
            Triple(0x00, 0x00, false), // all zeros
            Triple(0x05, 0x4C, true),  // RC5X command >= 64 (S2 = 0), bit0 = 0
            Triple(0x12, 0x7F, true)   // RC5X max command, bit0 = 1
        )
        for ((address, command, extended) in testCases) {
            val expectedDual = IrProtocolEncoder.encodeRc5(address, command, extended)
            for ((capturedToggle, sourceSignal) in listOf(0 to expectedDual.primary, 1 to expectedDual.alternate)) {
                // Simulate hardware receiver jitter (+/- 64 us) and 2 held repeat frames at guessed 38 kHz.
                val jittered = IntArray(sourceSignal.patternMicros.size) { i ->
                    sourceSignal.patternMicros[i] + if (i % 2 == 0) 64 else -64
                }
                val burst = jittered + intArrayOf(89_000) + jittered + intArrayOf(89_000) + jittered

                val result = IrSignalSanitizer.sanitizeDual(38_000, burst, CaptureSource.HARDWARE).getOrThrow()
                assertTrue("Expected toggle pair for RC5($address,$command,$extended)", result.hasTogglePair)
                val detected = requireNotNull(result.detectedToggle)
                assertEquals(
                    if (extended) IrSignalSanitizer.DetectedToggleProtocol.RC5X
                    else IrSignalSanitizer.DetectedToggleProtocol.RC5,
                    detected.protocol
                )
                assertEquals(address, detected.address)
                assertEquals(command, detected.command)
                assertEquals(capturedToggle, detected.capturedToggle)
                assertEquals(36_000, detected.standardFrequencyHz)

                assertEquals(36_000, result.primarySignal.frequencyHz)
                assertEquals(36_000, result.alternateSignal!!.frequencyHz)
                assertEquals(CaptureSource.HARDWARE, result.primarySignal.captureSource)
                assertEquals(CaptureSource.HARDWARE, result.alternateSignal!!.captureSource)
                assertEquals(0, result.primarySignal.patternMicros.size % 2)
                assertEquals(0, result.alternateSignal!!.patternMicros.size % 2)
                assertFalse(result.primarySignal.patternMicros.contentEquals(result.alternateSignal!!.patternMicros))
                assertArrayEquals(
                    expectedDual.primary.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                    result.primarySignal.patternMicros
                )
                assertArrayEquals(
                    expectedDual.alternate.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                    result.alternateSignal!!.patternMicros
                )
                assertTrue(BuiltInIrTransmitter.sanitizeAndValidate(result.primarySignal.frequencyHz, result.primarySignal.patternMicros).isSuccess)
                assertTrue(BuiltInIrTransmitter.sanitizeAndValidate(result.alternateSignal!!.frequencyHz, result.alternateSignal!!.patternMicros).isSuccess)
            }
        }
    }

    @Test
    fun sanitizeDualDetectsRc6Mode0AndPersistsAlternatingButtonSignals() {
        val cases = listOf(
            0x04 to 0x0C, // bit0 = 0
            0x04 to 0x0D, // bit0 = 1
            0x00 to 0x00,
            0xFF to 0xFF,
            0x55 to 0xAA,
            0xAA to 0x55
        )
        for ((address, command) in cases) {
            val expectedDual = IrProtocolEncoder.encodeRc6(address, command)
            for ((capturedToggle, sourceSignal) in listOf(0 to expectedDual.primary, 1 to expectedDual.alternate)) {
                val jittered = IntArray(sourceSignal.patternMicros.size) { i ->
                    sourceSignal.patternMicros[i] + if (i % 2 == 0) 48 else -48
                }
                val burst = jittered + intArrayOf(75_000) + jittered

                val dual = IrSignalSanitizer.sanitizeDual(38_000, burst, CaptureSource.HARDWARE).getOrThrow()
                assertTrue("Expected toggle pair for RC6($address,$command)", dual.hasTogglePair)
                val detected = requireNotNull(dual.detectedToggle)
                assertEquals(IrSignalSanitizer.DetectedToggleProtocol.RC6_MODE_0, detected.protocol)
                assertEquals(address, detected.address)
                assertEquals(command, detected.command)
                assertEquals(capturedToggle, detected.capturedToggle)
                assertEquals(36_000, dual.primarySignal.frequencyHz)
                assertEquals(36_000, dual.alternateSignal!!.frequencyHz)
                assertArrayEquals(
                    expectedDual.primary.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                    dual.primarySignal.patternMicros
                )
                assertArrayEquals(
                    expectedDual.alternate.patternMicros + intArrayOf(IrSignalSanitizer.TRAILING_SPACE_PADDING_US),
                    dual.alternateSignal!!.patternMicros
                )
            }
        }

        // Verify persistence and press-index alternation on RemoteButton.
        val rc6Capture = IrSignalSanitizer.sanitizeDual(
            38_000,
            IrProtocolEncoder.encodeRc6(0x04, 0x0C).alternate.patternMicros,
            CaptureSource.HARDWARE
        ).getOrThrow()
        val button = rc6Capture.applyTo(RemoteButton(id = "power", label = "Power"))
        assertEquals(36_000, button.frequencyHz)
        assertEquals(36_000, button.alternateFrequencyHz)
        assertTrue(button.alternateRawPattern.isNotEmpty())
        val firstPress = button.toIrSignal(pressIndex = 0) as IrSignal.Raw
        val secondPress = button.toIrSignal(pressIndex = 1) as IrSignal.Raw
        assertEquals(36_000, firstPress.frequencyHz)
        assertEquals(36_000, secondPress.frequencyHz)
        assertArrayEquals(rc6Capture.primarySignal.patternMicros, firstPress.patternMicros)
        assertArrayEquals(rc6Capture.alternateSignal!!.patternMicros, secondPress.patternMicros)
        assertFalse(firstPress.patternMicros.contentEquals(secondPress.patternMicros))
        assertEquals("RC6 (36kHz)", IrSignalSanitizer.guessProtocol(firstPress.patternMicros))
    }

    @Test
    fun sanitizeDualLeavesNonToggleProtocolsWithoutAlternateSignal() {
        val nec = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x00FF, 0x45))
        val necResult = IrSignalSanitizer.sanitizeDual(nec.frequencyHz, nec.patternMicros, CaptureSource.HARDWARE).getOrThrow()
        assertFalse(necResult.hasTogglePair)
        assertNull(necResult.alternateSignal)
        assertNull(necResult.detectedToggle)
        assertEquals(38_000, necResult.primarySignal.frequencyHz)

        val sirc = IrProtocolEncoder.encodeSirc(0x01, 0x15, 12)
        val sircResult = IrSignalSanitizer.sanitizeDual(sirc).getOrThrow()
        assertFalse(sircResult.hasTogglePair)
        assertNull(sircResult.alternateSignal)
        assertEquals(40_000, sircResult.primarySignal.frequencyHz)
    }
}
