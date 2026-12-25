package org.qinyan.rimoat.hardware

/** Dual-state raw IR signal for protocols with a hardware toggle bit (e.g. RC5, RC5X, RC6). */
data class DualRawSignal(
    val primary: IrSignal.Raw,
    val alternate: IrSignal.Raw
)

/**
 * Encodes structured protocol signals (NEC, NECext, NEC42, Samsung32, SIRC, RC5/RC5X, RC6, Kaseikyo)
 * into raw microsecond pulse patterns.
 */
object IrProtocolEncoder {

    const val MIN_FREQUENCY_HZ = 1_000
    const val MAX_FREQUENCY_HZ = 1_000_000

    const val DEFAULT_NEC_FREQUENCY_HZ = 38_000
    const val DEFAULT_SAMSUNG32_FREQUENCY_HZ = 38_000
    const val DEFAULT_SIRC_FREQUENCY_HZ = 40_000
    const val DEFAULT_RC5_FREQUENCY_HZ = 36_000
    const val DEFAULT_RC6_FREQUENCY_HZ = 36_000
    const val DEFAULT_KASEIKYO_FREQUENCY_HZ = 37_000

    private const val NEC_HDR_MARK = 9000
    private const val NEC_HDR_SPACE = 4500
    private const val NEC_BIT_MARK = 560
    private const val NEC_ONE_SPACE = 1690
    private const val NEC_ZERO_SPACE = 560
    private const val NEC_STOP_MARK = 560

    private const val SAMSUNG_HDR_MARK = 4500
    private const val SAMSUNG_HDR_SPACE = 4500
    private const val SAMSUNG_BIT_MARK = 550
    private const val SAMSUNG_ONE_SPACE = 1650
    private const val SAMSUNG_ZERO_SPACE = 550
    private const val SAMSUNG_STOP_MARK = 550

    private const val SIRC_HDR_MARK = 2400
    private const val SIRC_HDR_SPACE = 600
    private const val SIRC_ONE_MARK = 1200
    private const val SIRC_ZERO_MARK = 600
    private const val SIRC_BIT_SPACE = 600
    private const val SIRC_FRAME_PERIOD_US = 45_000
    private const val SIRC_FRAME_COUNT = 3

    private const val RC5_HALF_BIT_US = 889

    private const val RC6_HDR_MARK = 2666
    private const val RC6_HDR_SPACE = 889
    private const val RC6_HALF_BIT_US = 444
    private const val RC6_TRAILER_HALF_BIT_US = 889

    private const val KASEIKYO_HDR_MARK = 3456
    private const val KASEIKYO_HDR_SPACE = 1728
    private const val KASEIKYO_BIT_MARK = 432
    private const val KASEIKYO_ONE_SPACE = 1296
    private const val KASEIKYO_ZERO_SPACE = 432
    private const val KASEIKYO_STOP_MARK = 432

    /**
     * Encodes an [IrSignal.Nec] into an [IrSignal.Raw] containing alternating mark/space microsecond durations.
     *
     * - Standard NEC sends an 8-bit address followed by its inverse.
     * - Extended NEC sends both bytes of the 16-bit address, including a zero high byte.
     * - Command is 8-bit, followed by inverted 8-bit command.
     */
    fun encodeNec(nec: IrSignal.Nec, frequencyHz: Int = DEFAULT_NEC_FREQUENCY_HZ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        require(nec.address in 0..0xFFFF) { "NEC address out of range: ${nec.address}" }
        require(nec.command in 0..0xFF) { "NEC command out of range: ${nec.command}" }

        val pattern = ArrayList<Int>(67)

        // 1. Leader pulse
        pattern.add(NEC_HDR_MARK)
        pattern.add(NEC_HDR_SPACE)

        // 2. Address bytes (LSB first)
        val addr = nec.address
        val byte0 = addr and 0xFF
        val byte1 = if (nec.extended) {
            (addr shr 8) and 0xFF
        } else {
            byte0.inv() and 0xFF
        }

        // 3. Command bytes (LSB first)
        val cmd = nec.command
        val byte2 = cmd and 0xFF
        val byte3 = byte2.inv() and 0xFF

        encodeByte(byte0, pattern)
        encodeByte(byte1, pattern)
        encodeByte(byte2, pattern)
        encodeByte(byte3, pattern)

        // 4. Stop mark
        pattern.add(NEC_STOP_MARK)

        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    /**
     * Encodes NECext (16-bit address + 16-bit command, LSB first).
     */
    fun encodeNecExt(
        address: Int,
        command: Int,
        frequencyHz: Int = DEFAULT_NEC_FREQUENCY_HZ
    ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        require(address in 0..0xFFFF) { "NECext address out of range: $address" }
        require(command in 0..0xFFFF) { "NECext command out of range: $command" }

        val pattern = ArrayList<Int>(67)
        pattern.add(NEC_HDR_MARK)
        pattern.add(NEC_HDR_SPACE)
        encodeLsbBits(address.toLong(), 16, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
        encodeLsbBits(command.toLong(), 16, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
        pattern.add(NEC_STOP_MARK)
        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    /**
     * Encodes NEC42 (13-bit address + inverted 13-bit address + 8-bit command + inverted 8-bit command)
     * or NEC42ext (26-bit address + 16-bit command), LSB first.
     */
    fun encodeNec42(
        address: Int,
        command: Int,
        extended: Boolean,
        frequencyHz: Int = DEFAULT_NEC_FREQUENCY_HZ
    ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        val pattern = ArrayList<Int>(87)
        pattern.add(NEC_HDR_MARK)
        pattern.add(NEC_HDR_SPACE)

        if (extended) {
            require(address in 0..0x03FF_FFFF) { "NEC42ext address out of range: $address" }
            require(command in 0..0xFFFF) { "NEC42ext command out of range: $command" }
            encodeLsbBits(address.toLong(), 26, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
            encodeLsbBits(command.toLong(), 16, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
        } else {
            require(address in 0..0x1FFF) { "NEC42 address out of range: $address" }
            require(command in 0..0xFF) { "NEC42 command out of range: $command" }
            val invertedAddr = address.inv() and 0x1FFF
            val invertedCmd = command.inv() and 0xFF
            encodeLsbBits(address.toLong(), 13, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
            encodeLsbBits(invertedAddr.toLong(), 13, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
            encodeLsbBits(command.toLong(), 8, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
            encodeLsbBits(invertedCmd.toLong(), 8, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, pattern)
        }

        pattern.add(NEC_STOP_MARK)
        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    /**
     * Encodes Samsung32 ([addr, addr, cmd, ~cmd], LSB first).
     */
    fun encodeSamsung32(
        address: Int,
        command: Int,
        frequencyHz: Int = DEFAULT_SAMSUNG32_FREQUENCY_HZ
    ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        require(address in 0..0xFF) { "Samsung32 address out of range: $address" }
        require(command in 0..0xFF) { "Samsung32 command out of range: $command" }

        val pattern = ArrayList<Int>(67)
        pattern.add(SAMSUNG_HDR_MARK)
        pattern.add(SAMSUNG_HDR_SPACE)

        val invCmd = command.inv() and 0xFF
        encodeLsbBits(address.toLong(), 8, SAMSUNG_BIT_MARK, SAMSUNG_ONE_SPACE, SAMSUNG_ZERO_SPACE, pattern)
        encodeLsbBits(address.toLong(), 8, SAMSUNG_BIT_MARK, SAMSUNG_ONE_SPACE, SAMSUNG_ZERO_SPACE, pattern)
        encodeLsbBits(command.toLong(), 8, SAMSUNG_BIT_MARK, SAMSUNG_ONE_SPACE, SAMSUNG_ZERO_SPACE, pattern)
        encodeLsbBits(invCmd.toLong(), 8, SAMSUNG_BIT_MARK, SAMSUNG_ONE_SPACE, SAMSUNG_ZERO_SPACE, pattern)

        pattern.add(SAMSUNG_STOP_MARK)
        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    /**
     * Encodes Sony SIRC (12 / 15 / 20 bits): 7-bit command + 5/8/13-bit address (LSB first),
     * repeated 3 frames with each inter-frame period padded to 45000 us.
     */
    fun encodeSirc(
        address: Int,
        command: Int,
        bits: Int,
        frequencyHz: Int = DEFAULT_SIRC_FREQUENCY_HZ
    ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        require(bits == 12 || bits == 15 || bits == 20) { "Unsupported SIRC bit width: $bits" }
        val addressBits = bits - 7
        val maxAddress = (1 shl addressBits) - 1
        require(command in 0..0x7F) { "SIRC command out of range: $command" }
        require(address in 0..maxAddress) { "SIRC$bits address out of range: $address" }

        val payload = (command.toLong() and 0x7FL) or (address.toLong() shl 7)
        val pattern = ArrayList<Int>((2 + bits * 2) * SIRC_FRAME_COUNT)

        repeat(SIRC_FRAME_COUNT) { frameIndex ->
            var frameDuration = 0
            pattern.add(SIRC_HDR_MARK)
            frameDuration += SIRC_HDR_MARK
            pattern.add(SIRC_HDR_SPACE)
            frameDuration += SIRC_HDR_SPACE

            for (bitIndex in 0 until bits) {
                val mark = if (((payload ushr bitIndex) and 1L) != 0L) SIRC_ONE_MARK else SIRC_ZERO_MARK
                pattern.add(mark)
                frameDuration += mark
                if (bitIndex < bits - 1) {
                    pattern.add(SIRC_BIT_SPACE)
                    frameDuration += SIRC_BIT_SPACE
                }
            }

            if (frameIndex < SIRC_FRAME_COUNT - 1) {
                val gap = (SIRC_FRAME_PERIOD_US - frameDuration).coerceAtLeast(SIRC_BIT_SPACE)
                pattern.add(gap)
            }
        }

        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    /**
     * Encodes Philips RC5 (6-bit command) or RC5X (7-bit command) using Manchester bi-phase encoding
     * (889 us half-bit period) with merged adjacent same-level pulses for both toggle=0 and toggle=1.
     */
    fun encodeRc5(
        address: Int,
        command: Int,
        extended: Boolean = false,
        frequencyHz: Int = DEFAULT_RC5_FREQUENCY_HZ
    ): DualRawSignal {
        requireFrequency(frequencyHz)
        require(address in 0..0x1F) { "RC5 address out of range: $address" }
        val maxCommand = if (extended) 0x7F else 0x3F
        require(command in 0..maxCommand) { "RC5 command out of range: $command" }

        val start2 = if (extended) {
            if ((command and 0x40) != 0) 0 else 1
        } else {
            1
        }

        fun buildFrame(toggle: Int): IrSignal.Raw {
            val builder = LevelPulseBuilder()
            val frameBits = (1 shl 13) or
                (start2 shl 12) or
                ((toggle and 1) shl 11) or
                ((address and 0x1F) shl 6) or
                (command and 0x3F)

            // RC5 Manchester: bit 1 = space then mark, bit 0 = mark then space (MSB first).
            for (bitIndex in 13 downTo 0) {
                val bit = (frameBits ushr bitIndex) and 1
                if (bit == 1) {
                    builder.add(isMark = false, durationUs = RC5_HALF_BIT_US)
                    builder.add(isMark = true, durationUs = RC5_HALF_BIT_US)
                } else {
                    builder.add(isMark = true, durationUs = RC5_HALF_BIT_US)
                    builder.add(isMark = false, durationUs = RC5_HALF_BIT_US)
                }
            }
            return IrSignal.Raw(frequencyHz, builder.build())
        }

        return DualRawSignal(primary = buildFrame(toggle = 0), alternate = buildFrame(toggle = 1))
    }

    /**
     * Encodes Philips RC6 Mode 0: Leader 2666/889 us + Start(1) + Mode(000) +
     * double-width Trailer/Toggle (889 us half-bit) + 8-bit address + 8-bit command (MSB first, 444 us half-bit),
     * merging adjacent same-level pulses for both toggle=0 and toggle=1.
     */
    fun encodeRc6(
        address: Int,
        command: Int,
        frequencyHz: Int = DEFAULT_RC6_FREQUENCY_HZ
    ): DualRawSignal {
        requireFrequency(frequencyHz)
        require(address in 0..0xFF) { "RC6 address out of range: $address" }
        require(command in 0..0xFF) { "RC6 command out of range: $command" }

        fun LevelPulseBuilder.addRc6Bit(bit: Int, halfBitUs: Int) {
            // RC6 Manchester: bit 1 = mark then space, bit 0 = space then mark.
            if (bit == 1) {
                add(isMark = true, durationUs = halfBitUs)
                add(isMark = false, durationUs = halfBitUs)
            } else {
                add(isMark = false, durationUs = halfBitUs)
                add(isMark = true, durationUs = halfBitUs)
            }
        }

        fun buildFrame(toggle: Int): IrSignal.Raw {
            val builder = LevelPulseBuilder()
            builder.add(isMark = true, durationUs = RC6_HDR_MARK)
            builder.add(isMark = false, durationUs = RC6_HDR_SPACE)

            // Start bit (1) + Mode 0 (000)
            builder.addRc6Bit(1, RC6_HALF_BIT_US)
            builder.addRc6Bit(0, RC6_HALF_BIT_US)
            builder.addRc6Bit(0, RC6_HALF_BIT_US)
            builder.addRc6Bit(0, RC6_HALF_BIT_US)

            // Double-width trailer / toggle bit
            builder.addRc6Bit(toggle and 1, RC6_TRAILER_HALF_BIT_US)

            // 8-bit address + 8-bit command (MSB first)
            for (bitIndex in 7 downTo 0) {
                builder.addRc6Bit((address ushr bitIndex) and 1, RC6_HALF_BIT_US)
            }
            for (bitIndex in 7 downTo 0) {
                builder.addRc6Bit((command ushr bitIndex) and 1, RC6_HALF_BIT_US)
            }

            return IrSignal.Raw(frequencyHz, builder.build())
        }

        return DualRawSignal(primary = buildFrame(toggle = 0), alternate = buildFrame(toggle = 1))
    }

    /**
     * Encodes Kaseikyo 48-bit frames using the Flipper .ir address (26-bit) and command (10-bit) byte layout:
     * - bytes 0..1: 16-bit vendor ID (`(address >>> 8) & 0xFFFF`)
     * - byte 2: low nibble = 4-bit vendor parity, high nibble = genre1 (`(address >>> 4) & 0x0F`)
     * - byte 3: low nibble = genre2 (`address & 0x0F`), high nibble = command bits 0..3
     * - byte 4: bits 0..5 = command bits 4..9, bits 6..7 = 2-bit ID (`(address >>> 24) & 0x03`)
     * - byte 5: XOR checksum (`byte2 ^ byte3 ^ byte4`)
     */
    fun encodeKaseikyo(
        address: Int,
        command: Int,
        frequencyHz: Int = DEFAULT_KASEIKYO_FREQUENCY_HZ
    ): IrSignal.Raw {
        requireFrequency(frequencyHz)
        require(address in 0..0x03FF_FFFF) { "Kaseikyo address out of range: $address" }
        require(command in 0..0x03FF) { "Kaseikyo command out of range: $command" }

        val vendorLo = (address ushr 8) and 0xFF
        val vendorHi = (address ushr 16) and 0xFF
        val vendorXor = vendorLo xor vendorHi
        val vendorParity = (vendorXor xor (vendorXor ushr 4)) and 0x0F
        val genre1 = (address ushr 4) and 0x0F
        val genre2 = address and 0x0F
        val id = (address ushr 24) and 0x03

        val data0 = vendorLo
        val data1 = vendorHi
        val data2 = vendorParity or (genre1 shl 4)
        val data3 = genre2 or ((command and 0x0F) shl 4)
        val data4 = ((command ushr 4) and 0x3F) or (id shl 6)
        val data5 = (data2 xor data3 xor data4) and 0xFF

        val pattern = ArrayList<Int>(99)
        pattern.add(KASEIKYO_HDR_MARK)
        pattern.add(KASEIKYO_HDR_SPACE)
        for (byte in intArrayOf(data0, data1, data2, data3, data4, data5)) {
            encodeLsbBits(byte.toLong(), 8, KASEIKYO_BIT_MARK, KASEIKYO_ONE_SPACE, KASEIKYO_ZERO_SPACE, pattern)
        }
        pattern.add(KASEIKYO_STOP_MARK)
        return IrSignal.Raw(frequencyHz, pattern.toIntArray())
    }

    private fun requireFrequency(frequencyHz: Int) {
        require(frequencyHz in MIN_FREQUENCY_HZ..MAX_FREQUENCY_HZ) {
            "Carrier frequency out of range: $frequencyHz"
        }
    }

    private fun encodeByte(dataByte: Int, out: ArrayList<Int>) {
        encodeLsbBits(dataByte.toLong(), 8, NEC_BIT_MARK, NEC_ONE_SPACE, NEC_ZERO_SPACE, out)
    }

    private fun encodeLsbBits(
        value: Long,
        bitCount: Int,
        bitMark: Int,
        oneSpace: Int,
        zeroSpace: Int,
        out: ArrayList<Int>
    ) {
        for (i in 0 until bitCount) {
            val bit = (value ushr i) and 1L
            out.add(bitMark)
            out.add(if (bit == 1L) oneSpace else zeroSpace)
        }
    }

    /** Accumulates mark/space segments, dropping leading/trailing spaces and merging adjacent identical levels. */
    private class LevelPulseBuilder {
        private val pulses = ArrayList<Int>(64)
        private var lastIsMark = false

        fun add(isMark: Boolean, durationUs: Int) {
            if (durationUs <= 0) return
            if (pulses.isEmpty()) {
                if (!isMark) return
                pulses.add(durationUs)
                lastIsMark = true
                return
            }
            if (isMark == lastIsMark) {
                pulses[pulses.lastIndex] = pulses[pulses.lastIndex] + durationUs
            } else {
                pulses.add(durationUs)
                lastIsMark = isMark
            }
        }

        fun build(): IntArray {
            if (pulses.isNotEmpty() && !lastIsMark) {
                pulses.removeAt(pulses.lastIndex)
            }
            return pulses.toIntArray()
        }
    }
}
