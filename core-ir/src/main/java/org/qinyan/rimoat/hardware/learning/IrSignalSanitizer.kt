package org.qinyan.rimoat.hardware.learning

import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import java.util.UUID
import kotlin.math.abs

/**
 * Defensive cleaning, validation, multi-frame deduplication, and protocol normalization
 * for learned IR pulse streams.
 *
 * Ensures all signals comply with Android ConsumerIrManager transmission constraints:
 * - Positive non-zero alternating on/off durations in microseconds
 * - Odd-length parity padding with trailing space (40,000 µs)
 * - Minimum pulse count threshold (>= 6) to reject spurious optical noise
 * - Minimum total duration threshold (>= 1,000 µs)
 * - Maximum framework duration limit (< 2,000,000 µs)
 * - Carrier frequency clamping within standard infrared range [15 kHz, 60 kHz]
 * - Multi-frame repeat splitting (stripping NEC repeats & isomorphic hold bursts while preserving Sony SIRC 3-frame bursts)
 * - RC5 / RC5X / RC6 Mode 0 Manchester toggle-bit detection and dual-state waveform reconstruction
 */
object IrSignalSanitizer {
    const val DEFAULT_FREQUENCY_HZ = 38000
    const val MIN_FREQUENCY_HZ = 15000
    const val MAX_FREQUENCY_HZ = 60000

    const val MIN_PULSE_COUNT = 6
    const val MIN_TOTAL_DURATION_US = 1000L
    const val MAX_TOTAL_DURATION_US = 2_000_000L // 2 seconds Android framework limit
    const val NOISE_GLITCH_THRESHOLD_US = 150
    const val TRAILING_SPACE_PADDING_US = 40000 // 40ms trailing silence for parity
    const val INTER_FRAME_GAP_MIN_US = 15_000 // Minimum inter-frame silence for repeat splitting
    const val SIRC_STANDARD_FRAME_COUNT = 3

    enum class DetectedToggleProtocol {
        RC5,
        RC5X,
        RC6_MODE_0
    }

    data class DecodedToggleSignal(
        val protocol: DetectedToggleProtocol,
        val address: Int,
        val command: Int,
        val capturedToggle: Int,
        val standardFrequencyHz: Int
    )

    data class DualCaptureResult(
        val primarySignal: IrSignal.Raw,
        val alternateSignal: IrSignal.Raw? = null,
        val detectedToggle: DecodedToggleSignal? = null
    ) {
        val hasTogglePair: Boolean get() = alternateSignal != null

        /** Applies this capture (including optional toggle-bit alternate waveform) to [button]. */
        fun applyTo(button: RemoteButton): RemoteButton = button.copy(
            signalType = SignalType.RAW,
            frequencyHz = primarySignal.frequencyHz,
            rawPattern = primarySignal.patternMicros.toList(),
            alternateRawPattern = alternateSignal?.patternMicros?.toList().orEmpty(),
            alternateFrequencyHz = alternateSignal?.frequencyHz ?: primarySignal.frequencyHz,
            captureSource = primarySignal.captureSource,
            necAddress = null,
            necCommand = null,
            necExtended = false,
            isLearned = true,
            matchConclusion = null
        )
    }

    private data class FrameSlice(
        val start: Int,
        val endExclusive: Int
    ) {
        val length: Int get() = endExclusive - start
        /** Mark-to-mark odd pulse count, ignoring a trailing idle space at the very end of the stream. */
        val activeLength: Int get() = if (length > 0 && length % 2 == 0) length - 1 else length
    }

    /**
     * Sanitizes and validates carrier frequency and raw microsecond pulses,
     * including leading glitch removal and multi-frame repeat deduplication.
     */
    fun sanitize(
        frequencyHz: Int,
        patternMicros: IntArray,
        captureSource: CaptureSource? = null
    ): Result<IrSignal.Raw> {
        if (patternMicros.isEmpty()) {
            return Result.failure(IllegalArgumentException("Pulse pattern is empty"))
        }

        // Clamp carrier frequency
        val freq = if (frequencyHz <= 0) {
            DEFAULT_FREQUENCY_HZ
        } else {
            frequencyHz.coerceIn(MIN_FREQUENCY_HZ, MAX_FREQUENCY_HZ)
        }

        // Removing one duration would invert every subsequent mark/space.
        val positivePulses = ArrayList<Int>(patternMicros.size + 1)
        for (p in patternMicros) {
            val dur = abs(p)
            if (dur <= 0) return Result.failure(IllegalArgumentException("Invalid pulse duration: $p"))
            positivePulses.add(dur)
        }

        // 2. Glitch filtering: if leading pulse is a transient optical spike (< 150 µs),
        // drop leading glitch pair [mark, space] provided enough pulses remain.
        var startIndex = 0
        while (startIndex < positivePulses.size && positivePulses[startIndex] < NOISE_GLITCH_THRESHOLD_US) {
            if (positivePulses.size - startIndex >= 8) {
                startIndex += 2
            } else {
                break
            }
        }

        val glitchFiltered = if (startIndex > 0 && startIndex < positivePulses.size) {
            positivePulses.subList(startIndex, positivePulses.size)
        } else {
            positivePulses
        }

        // 3. Multi-frame repeat splitting and deduplication
        val deduplicated = deduplicateRepeatedFrames(glitchFiltered)

        // 4. Minimum pulse count check (>= 6)
        if (deduplicated.size < MIN_PULSE_COUNT) {
            return Result.failure(
                IllegalArgumentException("Pulse count ${deduplicated.size} is below minimum threshold of $MIN_PULSE_COUNT")
            )
        }

        // 5. Parity check: Android ConsumerIrManager requires even length (alternating mark/space)
        val finalPulses = ArrayList<Int>(deduplicated.size + 1)
        finalPulses.addAll(deduplicated)
        if (finalPulses.size % 2 != 0) {
            finalPulses.add(TRAILING_SPACE_PADDING_US)
        }

        // 6. Total duration checks
        var totalDurationUs = 0L
        for (dur in finalPulses) {
            totalDurationUs += dur
        }

        if (totalDurationUs < MIN_TOTAL_DURATION_US) {
            return Result.failure(
                IllegalArgumentException("Total pulse duration $totalDurationUs µs is below minimum threshold of $MIN_TOTAL_DURATION_US µs")
            )
        }

        if (totalDurationUs >= MAX_TOTAL_DURATION_US) {
            return Result.failure(
                IllegalArgumentException("Total pulse duration $totalDurationUs µs exceeds framework limit of $MAX_TOTAL_DURATION_US µs")
            )
        }

        return Result.success(IrSignal.Raw(freq, finalPulses.toIntArray(), captureSource))
    }

    /**
     * Sanitizes a captured pulse stream and, when it matches Philips RC5, RC5X, or RC6 Mode 0,
     * reconstructs canonical toggle=0 ([DualCaptureResult.primarySignal]) and toggle=1
     * ([DualCaptureResult.alternateSignal]) waveforms at the standard 36 kHz carrier frequency.
     */
    fun sanitizeDual(
        frequencyHz: Int,
        patternMicros: IntArray,
        captureSource: CaptureSource? = null
    ): Result<DualCaptureResult> {
        val sanitized = sanitize(frequencyHz, patternMicros, captureSource).getOrElse {
            return Result.failure(it)
        }
        val detected = detectToggleProtocol(sanitized.patternMicros)
            ?: return Result.success(DualCaptureResult(primarySignal = sanitized))

        val encoded = when (detected.protocol) {
            DetectedToggleProtocol.RC5 -> IrProtocolEncoder.encodeRc5(
                address = detected.address,
                command = detected.command,
                extended = false,
                frequencyHz = detected.standardFrequencyHz
            )
            DetectedToggleProtocol.RC5X -> IrProtocolEncoder.encodeRc5(
                address = detected.address,
                command = detected.command,
                extended = true,
                frequencyHz = detected.standardFrequencyHz
            )
            DetectedToggleProtocol.RC6_MODE_0 -> IrProtocolEncoder.encodeRc6(
                address = detected.address,
                command = detected.command,
                frequencyHz = detected.standardFrequencyHz
            )
        }

        val primary = ensureEvenTrailingSpace(encoded.primary, captureSource)
        val alternate = ensureEvenTrailingSpace(encoded.alternate, captureSource)
        return Result.success(
            DualCaptureResult(
                primarySignal = primary,
                alternateSignal = alternate,
                detectedToggle = detected
            )
        )
    }

    /** Convenience overload for promoting an already-captured [IrSignal.Raw] into a [DualCaptureResult]. */
    fun sanitizeDual(signal: IrSignal.Raw): Result<DualCaptureResult> =
        sanitizeDual(signal.frequencyHz, signal.patternMicros, signal.captureSource)

    /**
     * Attempts to decode Philips RC5, RC5X, or RC6 Mode 0 from a single-frame pulse pattern.
     */
    fun detectToggleProtocol(patternMicros: IntArray): DecodedToggleSignal? =
        decodeRc6Mode0(patternMicros) ?: decodeRc5(patternMicros)

    /**
     * Decodes a Philips RC5 (6-bit command) or RC5X (7-bit command) Manchester frame.
     *
     * Accepts raw unpadded (odd) or padded (even, trailing silence) frames with realistic IR timing jitter.
     */
    fun decodeRc5(patternMicros: IntArray): DecodedToggleSignal? {
        if (patternMicros.size < 12 || patternMicros.size > 30) return null
        val halfBits = ArrayList<Boolean>(28)
        // S1=1 always begins with an unobserved leading 889 us space before pulses[0] (mark).
        halfBits.add(false)

        var classifiedTotalUs = 0L
        var classifiedUnits = 0

        for (i in patternMicros.indices) {
            val dur = abs(patternMicros[i])
            if (dur <= 0) return null
            val isMark = (i % 2 == 0)

            if (i == patternMicros.lastIndex && !isMark && dur > 2250) {
                when (halfBits.size) {
                    27 -> halfBits.add(false)
                    28 -> Unit
                    else -> return null
                }
                break
            }

            val count = when (dur) {
                in 550..1250 -> 1
                in 1350..2250 -> 2
                else -> return null
            }
            if (halfBits.size + count > 28) return null
            classifiedTotalUs += dur
            classifiedUnits += count
            repeat(count) { halfBits.add(isMark) }
        }

        if (halfBits.size == 27) {
            // Final bit=0 ends in a trailing 889 us space that receivers omit.
            halfBits.add(false)
        }
        if (halfBits.size != 28 || classifiedUnits == 0) return null

        val avgHalfBitUs = classifiedTotalUs.toDouble() / classifiedUnits.toDouble()
        if (avgHalfBitUs !in 710.0..1070.0) return null

        var frameBits = 0
        for (bitIndex in 0 until 14) {
            val first = halfBits[bitIndex * 2]
            val second = halfBits[bitIndex * 2 + 1]
            if (first == second) return null
            // RC5 Manchester: space->mark = 1, mark->space = 0
            val bit = if (!first && second) 1 else 0
            frameBits = (frameBits shl 1) or bit
        }

        val start1 = (frameBits ushr 13) and 1
        if (start1 != 1) return null

        val start2 = (frameBits ushr 12) and 1
        val toggle = (frameBits ushr 11) and 1
        val address = (frameBits ushr 6) and 0x1F
        val cmdLow = frameBits and 0x3F
        val extended = start2 == 0
        val command = if (extended) (cmdLow or 0x40) else cmdLow

        return DecodedToggleSignal(
            protocol = if (extended) DetectedToggleProtocol.RC5X else DetectedToggleProtocol.RC5,
            address = address,
            command = command,
            capturedToggle = toggle,
            standardFrequencyHz = IrProtocolEncoder.DEFAULT_RC5_FREQUENCY_HZ
        )
    }

    /**
     * Decodes a Philips RC6 Mode 0 Manchester frame (leader 2666/889 us, start=1, mode=000,
     * double-width trailer/toggle bit, 8-bit address, 8-bit command).
     */
    fun decodeRc6Mode0(patternMicros: IntArray): DecodedToggleSignal? {
        if (patternMicros.size < 16 || patternMicros.size > 48) return null
        val leaderMark = abs(patternMicros[0])
        val leaderSpace = abs(patternMicros[1])
        if (leaderMark !in 2000..3400 || leaderSpace !in 600..1200) return null

        val units = ArrayList<Boolean>(44)
        var classifiedTotalUs = 0L
        var classifiedUnitCount = 0

        for (i in 2 until patternMicros.size) {
            val dur = abs(patternMicros[i])
            if (dur <= 0) return null
            val isMark = (i % 2 == 0)

            if (i == patternMicros.lastIndex && !isMark && dur > 1650) {
                when (units.size) {
                    43 -> units.add(false)
                    44 -> Unit
                    else -> return null
                }
                break
            }

            val count = when (dur) {
                in 260..660 -> 1
                in 661..1115 -> 2
                in 1116..1650 -> 3
                else -> return null
            }
            if (units.size + count > 44) return null
            classifiedTotalUs += dur
            classifiedUnitCount += count
            repeat(count) { units.add(isMark) }
        }

        if (units.size == 43) {
            // Final bit=1 ends in a trailing 444 us space that receivers omit.
            units.add(false)
        }
        if (units.size != 44 || classifiedUnitCount == 0) return null

        val avgUnitUs = classifiedTotalUs.toDouble() / classifiedUnitCount.toDouble()
        if (avgUnitUs !in 355.0..535.0) return null

        // Start bit (1): mark then space
        if (!units[0] || units[1]) return null

        // Mode bits (000): three bits of space then mark
        for (modeBit in 0 until 3) {
            val first = units[2 + modeBit * 2]
            val second = units[3 + modeBit * 2]
            if (first || !second) return null
        }

        // Double-width trailer / toggle bit (4 units)
        val toggle = when {
            units[8] && units[9] && !units[10] && !units[11] -> 1
            !units[8] && !units[9] && units[10] && units[11] -> 0
            else -> return null
        }

        // 8-bit address (units 12..27), RC6 Manchester: mark->space = 1, space->mark = 0
        var address = 0
        for (bitIndex in 0 until 8) {
            val first = units[12 + bitIndex * 2]
            val second = units[13 + bitIndex * 2]
            if (first == second) return null
            address = (address shl 1) or if (first) 1 else 0
        }

        // 8-bit command (units 28..43)
        var command = 0
        for (bitIndex in 0 until 8) {
            val first = units[28 + bitIndex * 2]
            val second = units[29 + bitIndex * 2]
            if (first == second) return null
            command = (command shl 1) or if (first) 1 else 0
        }

        return DecodedToggleSignal(
            protocol = DetectedToggleProtocol.RC6_MODE_0,
            address = address,
            command = command,
            capturedToggle = toggle,
            standardFrequencyHz = IrProtocolEncoder.DEFAULT_RC6_FREQUENCY_HZ
        )
    }

    private fun ensureEvenTrailingSpace(signal: IrSignal.Raw, captureSource: CaptureSource?): IrSignal.Raw {
        val pattern = if (signal.patternMicros.size % 2 != 0) {
            IntArray(signal.patternMicros.size + 1) { index ->
                if (index < signal.patternMicros.size) signal.patternMicros[index]
                else TRAILING_SPACE_PADDING_US
            }
        } else {
            signal.patternMicros.copyOf()
        }
        return IrSignal.Raw(signal.frequencyHz, pattern, captureSource)
    }

    private fun deduplicateRepeatedFrames(pulses: List<Int>): List<Int> {
        val slices = splitFramesByLongSpace(pulses)
        if (slices.size < 2) return pulses
        val first = slices[0]
        if (first.activeLength < MIN_PULSE_COUNT) return pulses

        // 1. Sony SIRC requires 3 frames per button press: preserve up to 3 frames and trim excess repeats.
        val firstToggle = decodeToggleSlice(pulses, first)
        if (firstToggle == null && isSircFrame(pulses, first)) {
            var fullFrames = 1
            var allRepeats = true
            for (i in 1 until slices.size) {
                val slice = slices[i]
                if (areFramesIsomorphic(pulses, first, slice)) {
                    fullFrames++
                } else if (i == slices.lastIndex && isTruncatedPrefix(pulses, first, slice)) {
                    // Trailing incomplete repeat fragment when the user released the button.
                } else {
                    allRepeats = false
                    break
                }
            }
            if (allRepeats) {
                val keepCount = minOf(fullFrames, SIRC_STANDARD_FRAME_COUNT)
                if (keepCount == slices.size) return pulses
                return pulses.subList(first.start, slices[keepCount - 1].endExclusive)
            }
            return pulses
        }

        // 2. NEC repeats (9ms + 2.25ms + 560us), isomorphic repeats, and same-command RC5/RC6 repeats.
        val firstIsNecFamily = isNecLikeMainFrame(pulses, first)

        for (i in 1 until slices.size) {
            val slice = slices[i]
            val isRepeat = when {
                firstIsNecFamily && isNecRepeatFrame(pulses, slice) -> true
                areFramesIsomorphic(pulses, first, slice) -> true
                firstToggle != null && matchesSameToggleKey(firstToggle, decodeToggleSlice(pulses, slice)) -> true
                i == slices.lastIndex && (isTruncatedPrefix(pulses, first, slice) ||
                    (firstIsNecFamily && isTruncatedNecRepeat(pulses, slice))) -> true
                else -> false
            }
            if (!isRepeat) return pulses
        }

        return pulses.subList(first.start, first.endExclusive)
    }

    private fun splitFramesByLongSpace(pulses: List<Int>): List<FrameSlice> {
        val slices = ArrayList<FrameSlice>(4)
        var start = 0
        var i = 1
        while (i < pulses.lastIndex) {
            if (pulses[i] >= INTER_FRAME_GAP_MIN_US) {
                slices.add(FrameSlice(start = start, endExclusive = i))
                start = i + 1
                i = start + 1
            } else {
                i += 2
            }
        }
        if (start < pulses.size) {
            slices.add(FrameSlice(start = start, endExclusive = pulses.size))
        }
        return slices
    }

    private fun isSircFrame(pulses: List<Int>, slice: FrameSlice): Boolean {
        val len = slice.activeLength
        if (len != 25 && len != 31 && len != 41) return false
        val start = slice.start
        if (pulses[start] !in 1800..3000 || pulses[start + 1] !in 420..780) return false
        var idx = start + 2
        val end = start + len
        while (idx < end) {
            val mark = pulses[idx]
            if (mark !in 420..780 && mark !in 900..1550) return false
            if (idx + 1 < end && pulses[idx + 1] !in 420..780) return false
            idx += 2
        }
        return true
    }

    private fun isNecLikeMainFrame(pulses: List<Int>, slice: FrameSlice): Boolean {
        if (slice.activeLength < MIN_PULSE_COUNT) return false
        val leaderMark = pulses[slice.start]
        val leaderSpace = pulses[slice.start + 1]
        return leaderMark in 7000..11000 && leaderSpace in 3500..5500
    }

    private fun isNecRepeatFrame(pulses: List<Int>, slice: FrameSlice): Boolean {
        if (slice.activeLength != 3) return false
        val s = slice.start
        return pulses[s] in 7000..11000 &&
            pulses[s + 1] in 1500..3000 &&
            pulses[s + 2] in 300..900
    }

    private fun isTruncatedNecRepeat(pulses: List<Int>, slice: FrameSlice): Boolean {
        val len = slice.length
        if (len !in 1..2) return false
        val s = slice.start
        if (pulses[s] !in 7000..11000) return false
        return len == 1 || pulses[s + 1] in 1500..3000
    }

    private fun areFramesIsomorphic(pulses: List<Int>, a: FrameSlice, b: FrameSlice): Boolean {
        val len = a.activeLength
        if (len < MIN_PULSE_COUNT || len != b.activeLength) return false
        for (offset in 0 until len) {
            if (!pulsesApproximatelyEqual(pulses[a.start + offset], pulses[b.start + offset])) {
                return false
            }
        }
        return true
    }

    private fun isTruncatedPrefix(pulses: List<Int>, base: FrameSlice, tail: FrameSlice): Boolean {
        val tailLen = tail.activeLength
        if (tailLen < 2 || tailLen >= base.activeLength) return false
        for (offset in 0 until tailLen) {
            if (!pulsesApproximatelyEqual(pulses[base.start + offset], pulses[tail.start + offset])) {
                return false
            }
        }
        return true
    }

    private fun pulsesApproximatelyEqual(a: Int, b: Int): Boolean {
        val diff = abs(a.toLong() - b.toLong())
        val tolerance = maxOf(250L, (maxOf(a.toLong(), b.toLong()) * 28L) / 100L)
        return diff <= tolerance
    }

    private fun decodeToggleSlice(pulses: List<Int>, slice: FrameSlice): DecodedToggleSignal? {
        if (slice.activeLength < 12 || slice.activeLength > 48) return null
        val copy = IntArray(slice.activeLength) { index -> pulses[slice.start + index] }
        return detectToggleProtocol(copy)
    }

    private fun matchesSameToggleKey(a: DecodedToggleSignal, b: DecodedToggleSignal?): Boolean =
        b != null && a.protocol == b.protocol && a.address == b.address && a.command == b.command

    /**
     * Converts a sanitized Raw signal into a RemoteButton for local JSON persistence.
     */
    fun toRemoteButton(
        signal: IrSignal.Raw,
        label: String,
        id: String = UUID.randomUUID().toString(),
        row: Int = 0,
        col: Int = 0,
        spanCol: Int = 1,
        iconName: String? = null
    ): RemoteButton {
        return RemoteButton(
            id = id,
            label = label,
            iconName = iconName,
            row = row,
            col = col,
            spanCol = spanCol,
            signalType = SignalType.RAW,
            frequencyHz = signal.frequencyHz,
            rawPattern = signal.patternMicros.toList(),
            captureSource = signal.captureSource,
            necAddress = null,
            necCommand = null
        )
    }

    /**
     * Converts a [DualCaptureResult] into a [RemoteButton], persisting both primary and
     * alternate toggle-bit waveforms when present.
     */
    fun toRemoteButton(
        capture: DualCaptureResult,
        label: String,
        id: String = UUID.randomUUID().toString(),
        row: Int = 0,
        col: Int = 0,
        spanCol: Int = 1,
        iconName: String? = null
    ): RemoteButton {
        return RemoteButton(
            id = id,
            label = label,
            iconName = iconName,
            row = row,
            col = col,
            spanCol = spanCol,
            signalType = SignalType.RAW,
            frequencyHz = capture.primarySignal.frequencyHz,
            rawPattern = capture.primarySignal.patternMicros.toList(),
            alternateRawPattern = capture.alternateSignal?.patternMicros?.toList().orEmpty(),
            alternateFrequencyHz = capture.alternateSignal?.frequencyHz ?: capture.primarySignal.frequencyHz,
            isLearned = true,
            captureSource = capture.primarySignal.captureSource,
            necAddress = null,
            necCommand = null
        )
    }

    /**
     * Infer IR protocol type name from pulse pattern timing.
     */
    fun guessProtocol(pattern: IntArray): String {
        if (pattern.size >= 66) {
            val leaderMark = pattern[0]
            val leaderSpace = pattern[1]
            if (leaderMark in 7500..10500 && leaderSpace in 3500..5500) {
                return "NEC (38kHz)"
            }
        }
        if (pattern.size in 24..26) {
            val leaderMark = pattern[0]
            val leaderSpace = pattern[1]
            if (leaderMark in 1800..3000 && leaderSpace in 400..800) {
                return "SONY (40kHz)"
            }
        }
        detectToggleProtocol(pattern)?.let { detected ->
            return when (detected.protocol) {
                DetectedToggleProtocol.RC5 -> "RC5 (36kHz)"
                DetectedToggleProtocol.RC5X -> "RC5X (36kHz)"
                DetectedToggleProtocol.RC6_MODE_0 -> "RC6 (36kHz)"
            }
        }
        if (pattern.size >= 80) {
            return "AC/HVAC (Raw)"
        }
        return "RAW"
    }
}
