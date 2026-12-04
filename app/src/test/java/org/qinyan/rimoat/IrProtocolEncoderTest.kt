package org.qinyan.rimoat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal

class IrProtocolEncoderTest {

    @Test
    fun extendedNecPreservesZeroHighAddressByte() {
        val raw = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x00FE, 0x45, extended = true))

        assertFrameBytes(raw, 0xFE, 0x00, 0x45, 0xBA)
    }

    @Test
    fun standardAndExtendedFormatsCoverAllLowAddresses() {
        for (address in 0..0xFF) {
            val standard = IrSignal.Nec(address, 0x01)
            assertFrameBytes(IrProtocolEncoder.encodeNec(standard), address, address xor 0xFF, 0x01, 0xFE)
            assertFrameBytes(IrProtocolEncoder.encodeNec(standard.copy(extended = true)), address, 0x00, 0x01, 0xFE)
        }
    }

    @Test
    fun omittedFormatPreservesExtendedAddressEncoding() {
        for (address in listOf(0x0100, 0x01FE, 0x1234, 0xFFFF)) {
            val signal = IrSignal.Nec(address, 0xA5)
            assertTrue(signal.extended)
            assertFrameBytes(IrProtocolEncoder.encodeNec(signal), address and 0xFF, address ushr 8, 0xA5, 0x5A)
        }
    }

    @Test
    fun explicitStandardFormatUsesInvertedLowAddressByte() {
        val raw = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x1234, 0x00, extended = false), frequencyHz = 40000)

        assertEquals(40000, raw.frequencyHz)
        assertFrameBytes(raw, 0x34, 0xCB, 0x00, 0xFF)
    }

    @Test
    fun necExtEncodesSixteenBitAddressAndCommandLsbFirst() {
        val raw = IrProtocolEncoder.encodeNecExt(address = 0x1234, command = 0x5678)

        assertEquals(38000, raw.frequencyHz)
        assertFrameBytes(raw, 0x34, 0x12, 0x78, 0x56)
    }

    @Test
    fun nec42EncodesStandardAndExtended42BitFrames() {
        val standard = IrProtocolEncoder.encodeNec42(address = 0x15A3, command = 0x4C, extended = false)
        assertEquals(38000, standard.frequencyHz)
        assertEquals(87, standard.patternMicros.size)
        assertEquals(9000, standard.patternMicros[0])
        assertEquals(4500, standard.patternMicros[1])
        assertEquals(560, standard.patternMicros[86])

        val stdBits = decodePulseDistanceLsb(standard.patternMicros, bitCount = 42, bitMark = 560, oneSpace = 1690, zeroSpace = 560)
        assertEquals(0x15A3L, stdBits and 0x1FFFL)
        assertEquals((0x15A3.inv() and 0x1FFF).toLong(), (stdBits ushr 13) and 0x1FFFL)
        assertEquals(0x4CL, (stdBits ushr 26) and 0xFFL)
        assertEquals((0x4C.inv() and 0xFF).toLong(), (stdBits ushr 34) and 0xFFL)

        val extended = IrProtocolEncoder.encodeNec42(address = 0x02AB_CDEF, command = 0x89AB, extended = true)
        assertEquals(87, extended.patternMicros.size)
        val extBits = decodePulseDistanceLsb(extended.patternMicros, bitCount = 42, bitMark = 560, oneSpace = 1690, zeroSpace = 560)
        assertEquals(0x02AB_CDEFL, extBits and 0x03FF_FFFFL)
        assertEquals(0x89ABL, (extBits ushr 26) and 0xFFFFL)
    }

    @Test
    fun samsung32EncodesLeaderRepeatedAddressAndInvertedCommand() {
        val raw = IrProtocolEncoder.encodeSamsung32(address = 0x07, command = 0x02)

        assertEquals(38000, raw.frequencyHz)
        assertEquals(67, raw.patternMicros.size)
        assertEquals(4500, raw.patternMicros[0])
        assertEquals(4500, raw.patternMicros[1])
        assertEquals(550, raw.patternMicros[66])

        val bits = decodePulseDistanceLsb(raw.patternMicros, bitCount = 32, bitMark = 550, oneSpace = 1650, zeroSpace = 550)
        assertEquals(0x07L, bits and 0xFFL)
        assertEquals(0x07L, (bits ushr 8) and 0xFFL)
        assertEquals(0x02L, (bits ushr 16) and 0xFFL)
        assertEquals(0xFDL, (bits ushr 24) and 0xFFL)
    }

    @Test
    fun sircEncodes12_15_20BitsWithThreeFramesPaddedTo45Ms() {
        data class Case(val bits: Int, val address: Int, val command: Int, val expectedPulses: Int)
        val cases = listOf(
            Case(12, 0x01, 0x15, 77),
            Case(15, 0x90, 0x12, 95),
            Case(20, 0x1234, 0x5A, 125)
        )
        for (case in cases) {
            val raw = IrProtocolEncoder.encodeSirc(case.address, case.command, case.bits)
            assertEquals(40000, raw.frequencyHz)
            assertEquals("SIRC${case.bits} pulse count", case.expectedPulses, raw.patternMicros.size)
            assertTrue(raw.patternMicros.all { it > 0 })

            val frameStride = 2 + case.bits * 2
            val expectedPayload = (case.command.toLong() and 0x7FL) or (case.address.toLong() shl 7)
            for (frame in 0 until 3) {
                val base = frame * frameStride
                assertEquals(2400, raw.patternMicros[base])
                assertEquals(600, raw.patternMicros[base + 1])
                var decoded = 0L
                var frameDuration = 3000
                for (bit in 0 until case.bits) {
                    val mark = raw.patternMicros[base + 2 + bit * 2]
                    assertTrue(mark == 1200 || mark == 600)
                    if (mark == 1200) decoded = decoded or (1L shl bit)
                    frameDuration += mark
                    if (bit < case.bits - 1) {
                        assertEquals(600, raw.patternMicros[base + 2 + bit * 2 + 1])
                        frameDuration += 600
                    }
                }
                assertEquals("SIRC${case.bits} frame $frame payload", expectedPayload, decoded)
                if (frame < 2) {
                    val gap = raw.patternMicros[base + frameStride - 1]
                    assertEquals("SIRC${case.bits} frame $frame period", 45000, frameDuration + gap)
                }
            }
        }
    }

    @Test
    fun rc5AndRc5xEncodeManchesterWithMergedPulsesAndTogglePair() {
        val rc5 = IrProtocolEncoder.encodeRc5(address = 0x05, command = 0x0C, extended = false)
        assertEquals(36000, rc5.primary.frequencyHz)
        assertEquals(36000, rc5.alternate.frequencyHz)
        assertTrue(rc5.primary.patternMicros.all { it == 889 || it == 1778 })
        assertTrue(rc5.alternate.patternMicros.all { it == 889 || it == 1778 })
        assertEquals(1, rc5.primary.patternMicros.size % 2)
        assertEquals(1, rc5.alternate.patternMicros.size % 2)
        assertFalse(rc5.primary.patternMicros.contentEquals(rc5.alternate.patternMicros))
        // S1=1 (mark 889), S2=1 (space 889, mark 889), T=0 merges mark to 1778; T=1 starts with space 889.
        assertEquals(889, rc5.primary.patternMicros[0])
        assertEquals(889, rc5.primary.patternMicros[1])
        assertEquals(1778, rc5.primary.patternMicros[2])
        assertEquals(889, rc5.alternate.patternMicros[0])
        assertEquals(889, rc5.alternate.patternMicros[1])
        assertEquals(889, rc5.alternate.patternMicros[2])

        // RC5X command < 64 matches standard RC5 (S2=1); command >= 64 flips S2 to 0.
        val rc5xCompat = IrProtocolEncoder.encodeRc5(address = 0x05, command = 0x0C, extended = true)
        assertArrayEquals(rc5.primary.patternMicros, rc5xCompat.primary.patternMicros)
        assertArrayEquals(rc5.alternate.patternMicros, rc5xCompat.alternate.patternMicros)

        val rc5xHigh = IrProtocolEncoder.encodeRc5(address = 0x05, command = 0x4C, extended = true)
        // S1=1 (mark 889), S2=0 (mark 889, space 889) -> first mark merges to 1778.
        assertEquals(1778, rc5xHigh.primary.patternMicros[0])
        assertFalse(rc5xHigh.primary.patternMicros.contentEquals(rc5xHigh.alternate.patternMicros))
    }

    @Test
    fun rc6EncodesLeaderModeDoubleWidthTrailerAndTogglePair() {
        val rc6 = IrProtocolEncoder.encodeRc6(address = 0x04, command = 0x0C)
        assertEquals(36000, rc6.primary.frequencyHz)
        assertEquals(36000, rc6.alternate.frequencyHz)
        assertEquals(2666, rc6.primary.patternMicros[0])
        assertEquals(889, rc6.primary.patternMicros[1])
        assertEquals(2666, rc6.alternate.patternMicros[0])
        assertEquals(889, rc6.alternate.patternMicros[1])
        assertEquals(1, rc6.primary.patternMicros.size % 2)
        assertEquals(1, rc6.alternate.patternMicros.size % 2)
        assertFalse(rc6.primary.patternMicros.contentEquals(rc6.alternate.patternMicros))
        // After Leader(2666,889) + SB(1: M444,S444) + Mode(000: S444+M444 x3):
        // SB trailing S444 merges with M2 leading S444 = S888; M0 ends with M444.
        // Trailer T=0 starts with S889; Trailer T=1 merges M444+M889 = M1333.
        assertEquals(444, rc6.primary.patternMicros[2])
        assertEquals(888, rc6.primary.patternMicros[3])
        assertEquals(444, rc6.primary.patternMicros[4])
        assertEquals(444, rc6.primary.patternMicros[5])
        assertEquals(444, rc6.primary.patternMicros[6])
        assertEquals(444, rc6.primary.patternMicros[7])
        assertEquals(444, rc6.primary.patternMicros[8])
        assertEquals(889, rc6.primary.patternMicros[9])
        assertEquals(1333, rc6.alternate.patternMicros[8])
    }

    @Test
    fun kaseikyoEncodes48BitFrameWithVendorParityAndXorChecksum() {
        // Panasonic TV Power example: address 80 02 20 00 (0x00200280), command D0 03 00 00 (0x03D0)
        val raw = IrProtocolEncoder.encodeKaseikyo(address = 0x00200280, command = 0x03D0)
        assertEquals(37000, raw.frequencyHz)
        assertEquals(99, raw.patternMicros.size)
        assertEquals(3456, raw.patternMicros[0])
        assertEquals(1728, raw.patternMicros[1])
        assertEquals(432, raw.patternMicros[98])

        val bits = decodePulseDistanceLsb(raw.patternMicros, bitCount = 48, bitMark = 432, oneSpace = 1296, zeroSpace = 432)
        assertEquals(0x02L, bits and 0xFFL)
        assertEquals(0x20L, (bits ushr 8) and 0xFFL)
        assertEquals(0x80L, (bits ushr 16) and 0xFFL)
        assertEquals(0x00L, (bits ushr 24) and 0xFFL)
        assertEquals(0x3DL, (bits ushr 32) and 0xFFL)
        assertEquals(0xBDL, (bits ushr 40) and 0xFFL)
    }

    @Test
    fun encodersRejectOutOfRangeParametersAndFrequencies() {
        val invalidCalls = listOf<() -> Any>(
            { IrProtocolEncoder.encodeNecExt(-1, 0) },
            { IrProtocolEncoder.encodeNecExt(0x10000, 0) },
            { IrProtocolEncoder.encodeNecExt(0, 0x10000) },
            { IrProtocolEncoder.encodeNecExt(0, 0, frequencyHz = 999) },
            { IrProtocolEncoder.encodeNecExt(0, 0, frequencyHz = 1_000_001) },
            { IrProtocolEncoder.encodeNec42(0x2000, 0, extended = false) },
            { IrProtocolEncoder.encodeNec42(0, 0x100, extended = false) },
            { IrProtocolEncoder.encodeNec42(0x0400_0000, 0, extended = true) },
            { IrProtocolEncoder.encodeSamsung32(0x100, 0) },
            { IrProtocolEncoder.encodeSamsung32(0, 0x100) },
            { IrProtocolEncoder.encodeSirc(0, 0, bits = 16) },
            { IrProtocolEncoder.encodeSirc(0x20, 0, bits = 12) },
            { IrProtocolEncoder.encodeSirc(0, 0x80, bits = 12) },
            { IrProtocolEncoder.encodeRc5(0x20, 0) },
            { IrProtocolEncoder.encodeRc5(0, 0x40, extended = false) },
            { IrProtocolEncoder.encodeRc5(0, 0x80, extended = true) },
            { IrProtocolEncoder.encodeRc6(0x100, 0) },
            { IrProtocolEncoder.encodeRc6(0, 0x100) },
            { IrProtocolEncoder.encodeKaseikyo(0x0400_0000, 0) },
            { IrProtocolEncoder.encodeKaseikyo(0, 0x400) }
        )
        invalidCalls.forEachIndexed { index, call ->
            assertTrue("Expected failure for invalid call #$index", runCatching { call() }.isFailure)
        }
    }

    private fun decodePulseDistanceLsb(
        pulses: IntArray,
        bitCount: Int,
        bitMark: Int,
        oneSpace: Int,
        zeroSpace: Int
    ): Long {
        var result = 0L
        for (bit in 0 until bitCount) {
            val idx = 2 + bit * 2
            assertEquals("Bit $bit mark", bitMark, pulses[idx])
            val space = pulses[idx + 1]
            assertTrue("Bit $bit space $space", space == oneSpace || space == zeroSpace)
            if (space == oneSpace) {
                result = result or (1L shl bit)
            }
        }
        return result
    }

    private fun assertFrameBytes(raw: IrSignal.Raw, vararg bytes: Int) {
        assertEquals(67, raw.patternMicros.size)
        assertEquals(9000, raw.patternMicros[0])
        assertEquals(4500, raw.patternMicros[1])
        assertEquals(560, raw.patternMicros[66])
        bytes.forEachIndexed { byteIndex, value ->
            for (bit in 0 until 8) {
                val index = 2 + (byteIndex * 8 + bit) * 2
                assertEquals("Byte $byteIndex bit $bit mark", 560, raw.patternMicros[index])
                val space = if (value and (1 shl bit) == 0) 560 else 1690
                assertEquals("Byte $byteIndex bit $bit space", space, raw.patternMicros[index + 1])
            }
        }
    }

    @Test
    fun testNecEncodingStructure() {
        val necSignal = IrSignal.Nec(address = 0x00FF, command = 0x45)
        val raw = IrProtocolEncoder.encodeNec(necSignal)

        assertEquals(38000, raw.frequencyHz)
        assertEquals(67, raw.patternMicros.size)
        assertEquals(9000, raw.patternMicros[0])
        assertEquals(4500, raw.patternMicros[1])
        assertEquals(560, raw.patternMicros[66])
    }

    @Test
    fun testNecBitEncoding() {
        val necSignal = IrSignal.Nec(address = 0x00, command = 0x01)
        val raw = IrProtocolEncoder.encodeNec(necSignal)

        for (i in 2 until 66 step 2) {
            assertEquals("Mark at index $i", 560, raw.patternMicros[i])
        }

        for (i in 3 until 66 step 2) {
            val space = raw.patternMicros[i]
            assertTrue("Space at index $i should be 560 or 1690, was $space", space == 560 || space == 1690)
        }
    }
}
