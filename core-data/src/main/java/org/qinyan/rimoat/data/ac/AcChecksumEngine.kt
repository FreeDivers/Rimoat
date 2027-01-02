package org.qinyan.rimoat.data.ac

/**
 * Frame checksum and multi-block redundancy engine for air-conditioner IR protocols.
 *
 * Portions of the multi-section checksum and byte-inversion rules (such as Kelvinator/Gree block
 * nibble sums, Coolix/Bosch144 inverted byte pairs, Whirlpool dual-section XOR, Fujitsu trailing
 * sub-frame sum, Samsung nibble sum, and Toshiba 9-byte XOR duplication) correspond to open-source
 * protocol definitions in `crankyoldgit/IRremoteESP8266` v2.9.0 (licensed under `LGPL-2.1-only`;
 * relicensed for compatibility with `GPL-3.0-or-later` under Section 3).
 */
internal object AcChecksumEngine {
    const val CS_NONE: Int = 0
    const val CS_NIB_SUM4_28: Int = 1
    const val CS_NIB_NEGSUM4_52: Int = 2
    const val CS_KELVINATOR_134: Int = 3
    const val CS_DAIKIN_157: Int = 4
    const val CS_LSB_SUM_LAST: Int = 5
    const val CS_LSB_SUM_ADD3: Int = 6
    const val CS_LSB_SUM_ADDE0: Int = 7
    const val CS_LSB_SUM_ADDC2: Int = 8
    const val CS_LSB_SUM_ADDF4: Int = 9
    const val CS_DUAL_14B_LSB_SUM: Int = 10
    const val CS_MITSUBISHI_5_18: Int = 11
    const val CS_LSB_SUM_XOR53: Int = 12
    const val CS_SHARP_669: Int = 13
    const val CS_LSB_FF_MINUS_SUM: Int = 14
    const val CS_FUJITSU_645: Int = 15
    const val CS_MIDEA_632: Int = 16
    const val CS_LSB_NIB8_B5: Int = 17
    const val CS_LSB_NIB8_F8: Int = 18
    const val CS_LSB_NIB8_00: Int = 19
    const val CS_LSB_NIB4_HI: Int = 20
    const val CS_MSB_SUM_LAST: Int = 21
    const val CS_HAIER_160_SUM: Int = 22
    const val CS_HAIER_136_SUM: Int = 23
    const val CS_SAMSUNG_638: Int = 24
    const val CS_BOSCH_676: Int = 25
    const val CS_WHIRLPOOL_21B: Int = 26
    const val CS_SUBBLOCK3_629: Int = 27
    const val CS_LSB_XOR_LAST: Int = 28
    const val CS_LSB_XOR_FROM3: Int = 29
    const val CS_HITACHI_PAIRS_3: Int = 30
    const val CS_COOLIX_BLOCKS: Int = 31
    const val CS_MSB_XOR_LAST: Int = 32
    const val CS_TOSHIBA_9BX2: Int = 33
    const val CS_FUJITSU_ARRAH2E: Int = 34
    const val CS_TECHNIBEL_56: Int = 35

    fun apply(kind: Int, bits: ByteArray, actionOrdinal: Int, modeNative: Int): ByteArray {
        val nb = bits.size
        return when (kind) {
            CS_NONE -> bits
            CS_NIB_SUM4_28 -> {
                val out = bits.clone()
                var sum = 0
                var i = 0
                while (i < 24) {
                    sum += ((out[i].toInt() shl 3) or (out[i + 1].toInt() shl 2) or (out[i + 2].toInt() shl 1) or out[i + 3].toInt())
                    i += 4
                }
                val nib = sum and 0x0F
                for (k in 0 until 4) {
                    out[24 + k] = ((nib ushr (3 - k)) and 1).toByte()
                }
                out
            }
            CS_NIB_NEGSUM4_52 -> {
                val out = bits.clone()
                var sum = 0
                var i = 0
                while (i < 48) {
                    sum += ((out[i].toInt() shl 3) or (out[i + 1].toInt() shl 2) or (out[i + 2].toInt() shl 1) or out[i + 3].toInt())
                    i += 4
                }
                val nib = (15 - sum) and 0x0F
                for (k in 0 until 4) {
                    out[48 + k] = ((nib ushr (3 - k)) and 1).toByte()
                }
                out
            }
            CS_KELVINATOR_134 -> {
                val out = bits.clone()
                val blockBits = ByteArray(64)
                for (off in intArrayOf(0, 67)) {
                    System.arraycopy(out, off, blockBits, 0, 32)
                    System.arraycopy(out, off + 35, blockBits, 32, 32)
                    val blk = AcPhysicalModulator.bitsToBytesLsb(blockBits)
                    var cs = 10
                    for (i in 0 until 4) cs += blk[i] and 0x0F
                    for (i in 4 until 7) cs += (blk[i] ushr 4) and 0x0F
                    blk[7] = (blk[7] and 0x0F) or ((cs and 0x0F) shl 4)
                    AcPhysicalModulator.bytesLsbToBits(blk, 64, blockBits, 0)
                    System.arraycopy(blockBits, 0, out, off, 32)
                    System.arraycopy(blockBits, 32, out, off + 35, 32)
                }
                out
            }
            CS_DAIKIN_157 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits, offset = 5, length = 152)
                bs[18] = sumRange(bs, 0, 18) and 0xFF
                val out = bits.clone()
                AcPhysicalModulator.bytesLsbToBits(bs, 152, out, 5)
                out
            }
            CS_LSB_SUM_LAST -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[bs.lastIndex] = sumRange(bs, 0, bs.lastIndex) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_SUM_ADD3 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[4] = (sumRange(bs, 0, 4) + 3) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_SUM_ADDE0 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[19] = (sumRange(bs, 0, 19) + 0xE0) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_SUM_ADDC2 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[19] = (sumRange(bs, 0, 19) + 0xC2) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_SUM_ADDF4 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[26] = (sumRange(bs, 0, 26) + 0xF4) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_DUAL_14B_LSB_SUM -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[13] = (sumRange(bs, 0, 13) + 15) and 0xFF
                bs[27] = sumRange(bs, 14, 27) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_MITSUBISHI_5_18 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[22] = sumRange(bs, 5, 22) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_SUM_XOR53 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[6] = (sumRange(bs, 0, 6) and 0xFF) xor 0x53
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_SHARP_669 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[12] = when (actionOrdinal) {
                    0 -> 0xA2
                    1 -> 0x82
                    else -> sumRange(bs, 0, 12) and 0xFF
                }
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_FF_MINUS_SUM -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[3] = (0xFF - sumRange(bs, 0, 3)) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_FUJITSU_645 -> {
                if (nb != 120) return bits
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[14] = (-sumRange(bs, 7, 14)) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_MIDEA_632 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[5] = (-sumRange(bs, 0, 5)) and 0xFF
                for (i in 0 until 6) bs[6 + i] = bs[i] xor 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_NIB8_B5 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[12] = (nibbleSumRange(bs, 0, 12) + 0xB5) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_NIB8_F8 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[16] = (nibbleSumRange(bs, 0, 16) + 0xF8) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_NIB8_00 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[bs.lastIndex] = nibbleSumRange(bs, 0, bs.lastIndex) and 0xFF
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_NIB4_HI -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                val s = (nibbleSumRange(bs, 0, 5) + (bs[5] and 0x0F)) and 0x0F
                bs[5] = (bs[5] and 0x0F) or (s shl 4)
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_MSB_SUM_LAST -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                bs[bs.lastIndex] = sumRange(bs, 0, bs.lastIndex) and 0xFF
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_HAIER_160_SUM -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                bs[13] = sumRange(bs, 0, 13) and 0xFF
                bs[19] = sumRange(bs, 14, 19) and 0xFF
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_HAIER_136_SUM -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                bs[13] = sumRange(bs, 0, 13) and 0xFF
                bs[16] = sumRange(bs, 14, 16) and 0xFF
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_SAMSUNG_638 -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                bs[11] = nibbleSumRange(bs, 2, 11) and 0xFF
                for (i in 0 until 12) bs[12 + i] = bs[i]
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_BOSCH_676 -> {
                if (nb != 144 || actionOrdinal < 2) return bits
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                var i = 0
                while (i < 6) {
                    bs[i + 1] = bs[i] xor 0xFF
                    i += 2
                }
                for (k in 0 until 6) bs[6 + k] = bs[k]
                bs[17] = sumRange(bs, 12, 17) and 0xFF
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_WHIRLPOOL_21B -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[13] = xorRange(bs, 2, 13)
                bs[20] = xorRange(bs, 14, 20)
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_SUBBLOCK3_629 -> {
                val m = AcPhysicalModulator.bitsToBytesMsb(bits)
                val s0 = if (actionOrdinal >= 2 && modeNative == 3) {
                    (-(m[1] and 0x0F)) and 0x0F
                } else {
                    (-(nibbleSumRange(m, 0, 5) + (m[5] and 0x07))) and 0x0F
                }
                m[5] = (s0 shl 4) or (m[5] and 0x0F)
                val s1Low = if (actionOrdinal >= 2 && modeNative == 3 && (m[5] and 0x08) == 0) {
                    1
                } else {
                    m[5] and 0x0F
                }
                val s1 = (-(s1Low + (m[6] ushr 4) + (m[6] and 0x0F) + (m[7] ushr 4))) and 0x0F
                m[7] = (m[7] and 0xF0) or s1
                val s2 = (-(nibbleSumRange(m, 0, 5) + s0 + (m[5] and 0x07) + nibbleSumRange(m, 8, 11) + (m[11] ushr 4))) and 0x0F
                m[11] = (m[11] and 0xF0) or s2
                AcPhysicalModulator.bytesMsbToBits(m, nb)
            }
            CS_LSB_XOR_LAST -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[bs.lastIndex] = xorRange(bs, 0, bs.lastIndex)
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_LSB_XOR_FROM3 -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                bs[bs.lastIndex] = xorRange(bs, 3, bs.lastIndex)
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_HITACHI_PAIRS_3 -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                var i = 3
                while (i < bs.size - 1) {
                    bs[i + 1] = bs[i] xor 0xFF
                    i += 2
                }
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_COOLIX_BLOCKS -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                var off = 0
                while (off + 12 <= bs.size) {
                    bs[off + 1] = bs[off] xor 0xFF
                    bs[off + 3] = bs[off + 2] xor 0xFF
                    bs[off + 5] = bs[off + 4] xor 0xFF
                    for (k in 0 until 6) bs[off + 6 + k] = bs[off + k]
                    off += 12
                }
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_MSB_XOR_LAST -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                bs[bs.lastIndex] = xorRange(bs, 0, bs.lastIndex)
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_TOSHIBA_9BX2 -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                if (bs.size == 18) {
                    bs[8] = bs[4] xor bs[5] xor bs[6] xor bs[7]
                    for (k in 0 until 9) bs[9 + k] = bs[k]
                }
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            CS_FUJITSU_ARRAH2E -> {
                val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
                when (nb) {
                    128 -> bs[15] = (-sumRange(bs, 7, 15)) and 0xFF
                    56 -> bs[6] = bs[5] xor 0xFF
                }
                AcPhysicalModulator.bytesLsbToBits(bs, nb)
            }
            CS_TECHNIBEL_56 -> {
                val bs = AcPhysicalModulator.bitsToBytesMsb(bits)
                if (bs.size == 7) {
                    bs[6] = ((sumRange(bs, 1, 6).inv()) + 1) and 0xFF
                }
                AcPhysicalModulator.bytesMsbToBits(bs, nb)
            }
            else -> error("Unsupported AC checksum kind: $kind")
        }
    }

    private fun sumRange(bytes: IntArray, fromInclusive: Int, toExclusive: Int): Int {
        var sum = 0
        for (i in fromInclusive until toExclusive) sum += bytes[i] and 0xFF
        return sum
    }

    private fun xorRange(bytes: IntArray, fromInclusive: Int, toExclusive: Int): Int {
        var acc = 0
        for (i in fromInclusive until toExclusive) acc = acc xor (bytes[i] and 0xFF)
        return acc
    }

    private fun nibbleSumRange(bytes: IntArray, fromInclusive: Int, toExclusive: Int): Int {
        var sum = 0
        for (i in fromInclusive until toExclusive) {
            val v = bytes[i] and 0xFF
            sum += (v ushr 4) + (v and 0x0F)
        }
        return sum
    }
}
