package org.qinyan.rimoat.data.ac

import org.qinyan.rimoat.hardware.IrSignal

/**
 * Stateless physical waveform modulator and bit-order codec for air-conditioner IR protocols.
 *
 * Supported physical modulations:
 * - [KIND_PULSE_DISTANCE]: Pulse-distance encoding with configurable carrier, fixed odd-index
 *   framing gaps (leaders, inter-packet gaps, trailing spaces), fixed or space-correlated marks,
 *   and special even-index marks (leaders, section headers, stop marks).
 * - [KIND_MANCHESTER_AIRWELL_34]: 33 kHz 3-frame repeated IEEE Manchester modulation (34 bits per
 *   frame, 970 us half-bit period, 3000 us leader mark/space, 4000 us final stop mark) with
 *   adjacent same-polarity intervals coalesced into alternating mark/space durations.
 * - [KIND_FOUR_PPM_96]: 38 kHz 4-position pulse-position modulation (48 2-bit symbols over 96 bits
 *   with `{340, 850, 1440, 2180}` us symbol spaces and `640` us marks).
 */
internal object AcPhysicalModulator {
    const val KIND_PULSE_DISTANCE: Int = 0
    const val KIND_MANCHESTER_AIRWELL_34: Int = 1
    const val KIND_FOUR_PPM_96: Int = 2

    const val MARK_DEP_NONE: Int = 0
    const val MARK_DEP_PREV_SPACE: Int = 1
    const val MARK_DEP_NEXT_SPACE: Int = 2

    private val FOUR_PPM_SPACES = intArrayOf(340, 850, 1440, 2_180)

    class PhysicalTemplate(
        val kind: Int,
        val pulseCount: Int,
        val bitCount: Int,
        val zeroSpaceMicros: Int = 0,
        val oneSpaceMicros: Int = 0,
        val defaultMarkMicros: Int = 0,
        val markDependency: Int = MARK_DEP_NONE,
        val markForZeroMicros: Int = 0,
        val markForOneMicros: Int = 0,
        val fixedOddIndices: IntArray = EMPTY_INT_ARRAY,
        val fixedOddValues: IntArray = EMPTY_INT_ARRAY,
        val specialEvenIndices: IntArray = EMPTY_INT_ARRAY,
        val specialEvenValues: IntArray = EMPTY_INT_ARRAY
    )

    private val EMPTY_INT_ARRAY = IntArray(0)

    fun modulate(frequencyHz: Int, template: PhysicalTemplate, bits: ByteArray): IrSignal.Raw {
        require(bits.size == template.bitCount) {
            "Expected ${template.bitCount} bits, got ${bits.size}"
        }
        val pulses = when (template.kind) {
            KIND_MANCHESTER_AIRWELL_34 -> modulateManchesterAirwell34(bits)
            KIND_FOUR_PPM_96 -> modulateFourPpm96(bits)
            else -> modulatePulseDistance(template, bits)
        }
        return IrSignal.Raw(frequencyHz, pulses)
    }

    private fun modulatePulseDistance(template: PhysicalTemplate, bits: ByteArray): IntArray {
        val len = template.pulseCount
        val out = IntArray(len)
        val s0 = template.zeroSpaceMicros
        val s1 = template.oneSpaceMicros

        val fixedOddIdx = template.fixedOddIndices
        val fixedOddVal = template.fixedOddValues
        var fixedOddCursor = 0
        var bitCursor = 0
        var odd = 1
        while (odd < len) {
            if (fixedOddCursor < fixedOddIdx.size && fixedOddIdx[fixedOddCursor] == odd) {
                out[odd] = fixedOddVal[fixedOddCursor]
                fixedOddCursor++
            } else {
                out[odd] = if (bits[bitCursor++].toInt() != 0) s1 else s0
            }
            odd += 2
        }

        val specialEvenIdx = template.specialEvenIndices
        val specialEvenVal = template.specialEvenValues
        var specialEvenCursor = 0
        when (template.markDependency) {
            MARK_DEP_NONE -> {
                val defaultMark = template.defaultMarkMicros
                var even = 0
                while (even < len) {
                    if (specialEvenCursor < specialEvenIdx.size && specialEvenIdx[specialEvenCursor] == even) {
                        out[even] = specialEvenVal[specialEvenCursor]
                        specialEvenCursor++
                    } else {
                        out[even] = defaultMark
                    }
                    even += 2
                }
            }
            MARK_DEP_PREV_SPACE -> {
                val m0 = template.markForZeroMicros
                val m1 = template.markForOneMicros
                var even = 0
                while (even < len) {
                    if (specialEvenCursor < specialEvenIdx.size && specialEvenIdx[specialEvenCursor] == even) {
                        out[even] = specialEvenVal[specialEvenCursor]
                        specialEvenCursor++
                    } else {
                        out[even] = if (out[even - 1] == s1) m1 else m0
                    }
                    even += 2
                }
            }
            else -> {
                val m0 = template.markForZeroMicros
                val m1 = template.markForOneMicros
                var even = 0
                while (even < len) {
                    if (specialEvenCursor < specialEvenIdx.size && specialEvenIdx[specialEvenCursor] == even) {
                        out[even] = specialEvenVal[specialEvenCursor]
                        specialEvenCursor++
                    } else {
                        out[even] = if (out[even + 1] == s1) m1 else m0
                    }
                    even += 2
                }
            }
        }
        return out
    }

    private fun modulateManchesterAirwell34(bits: ByteArray): IntArray {
        val polarities = IntArray(211)
        val durations = IntArray(211)
        var size = 0

        fun append(polarity: Int, durationMicros: Int) {
            if (size > 0 && polarities[size - 1] == polarity) {
                durations[size - 1] += durationMicros
            } else {
                polarities[size] = polarity
                durations[size] = durationMicros
                size++
            }
        }

        repeat(3) {
            append(1, 3_000)
            append(0, 3_000)
            for (bit in bits) {
                if (bit.toInt() != 0) {
                    append(1, 970)
                    append(0, 970)
                } else {
                    append(0, 970)
                    append(1, 970)
                }
            }
        }
        append(1, 4_000)
        return durations.copyOf(size)
    }

    private fun modulateFourPpm96(bits: ByteArray): IntArray {
        val out = IntArray(99)
        out[0] = 1_100
        out[1] = 550
        var cursor = 2
        var bitIndex = 0
        while (bitIndex < 96) {
            val symbol = ((bits[bitIndex].toInt() and 1) shl 1) or (bits[bitIndex + 1].toInt() and 1)
            out[cursor++] = 640
            out[cursor++] = FOUR_PPM_SPACES[symbol]
            bitIndex += 2
        }
        out[cursor] = 640
        return out
    }

    fun bitsToBytesMsb(bits: ByteArray, offset: Int = 0, length: Int = bits.size - offset): IntArray {
        val byteCount = (length + 7) ushr 3
        val out = IntArray(byteCount)
        for (i in 0 until length) {
            if (bits[offset + i].toInt() != 0) {
                out[i ushr 3] = out[i ushr 3] or (1 shl (7 - (i and 7)))
            }
        }
        return out
    }

    fun bytesMsbToBits(bytes: IntArray, bitCount: Int): ByteArray {
        val out = ByteArray(bitCount)
        for (i in 0 until bitCount) {
            out[i] = ((bytes[i ushr 3] ushr (7 - (i and 7))) and 1).toByte()
        }
        return out
    }

    fun packedBytesMsbToBits(packed: ByteArray, bitCount: Int): ByteArray {
        val out = ByteArray(bitCount)
        for (i in 0 until bitCount) {
            out[i] = (((packed[i ushr 3].toInt() and 0xFF) ushr (7 - (i and 7))) and 1).toByte()
        }
        return out
    }

    fun bitsToBytesLsb(bits: ByteArray, offset: Int = 0, length: Int = bits.size - offset): IntArray {
        val byteCount = (length + 7) ushr 3
        val out = IntArray(byteCount)
        for (i in 0 until length) {
            if (bits[offset + i].toInt() != 0) {
                out[i ushr 3] = out[i ushr 3] or (1 shl (i and 7))
            }
        }
        return out
    }

    fun bytesLsbToBits(bytes: IntArray, bitCount: Int, dest: ByteArray = ByteArray(bitCount), destOffset: Int = 0): ByteArray {
        for (i in 0 until bitCount) {
            dest[destOffset + i] = ((bytes[i ushr 3] ushr (i and 7)) and 1).toByte()
        }
        return dest
    }
}
