package org.qinyan.rimoat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.qinyan.rimoat.hardware.IrSignal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Evidence tier distinguishing independent protocol rules, offline store behavior snapshots,
 * and internal consistency checks when external hardware waveform captures are unavailable.
 */
internal enum class AcSampleEvidenceKind {
    /**
     * Expected fields come from an independent protocol specification or standalone codec rule
     * outside the bundled `ac_states.db` lookup table (e.g., `SkyworthTimer670` hour restoration,
     * `AcTimerOptions` duration bounds, and 112-bit pulse-distance modulo-256 checksum framing).
     */
    INDEPENDENT_REFERENCE,

    /**
     * Expected frames capture the deterministic behavior of `AcSignalStore` and the bundled
     * `ac_states.db` table generated from the SHA-256-pinned native encoder binary.
     */
    BEHAVIOR_SNAPSHOT,

    /**
     * Expected invariants verify internal state transitions, 20-byte `nativeState()` layout,
     * defensive frame cloning, or cross-asset catalog agreement without an external waveform oracle.
     */
    INTERNAL_CONSISTENCY
}

/**
 * Carrier and mark/space pulse width tolerances for comparing encoded or captured IR frames.
 */
internal data class PulseTimingTolerance(
    val carrierToleranceHz: Int,
    val relativePulseTolerance: Double,
    val minPulseToleranceMicros: Int,
    val basis: String
) {
    fun matchesCarrier(expectedHz: Int, actualHz: Int): Boolean =
        abs(expectedHz - actualHz) <= carrierToleranceHz

    fun allowedDeltaMicros(nominalMicros: Int): Int =
        max(minPulseToleranceMicros, (nominalMicros * relativePulseTolerance).roundToInt())

    fun matchesPulse(nominalMicros: Int, actualMicros: Int): Boolean =
        abs(nominalMicros - actualMicros) <= allowedDeltaMicros(nominalMicros)

    companion object {
        /** Exact 0 µs / 0 Hz tolerance for deterministic digital output from software/database encoders. */
        val EXACT_DIGITAL = PulseTimingTolerance(
            carrierToleranceHz = 0,
            relativePulseTolerance = 0.0,
            minPulseToleranceMicros = 0,
            basis = "Deterministic software encoder and offline state table output must match nominal integer values exactly."
        )

        /**
         * Standard consumer 38 kHz IR receiver demodulation window (±1 kHz carrier passband, ±10% mark/space
         * with 30 µs floor), keeping logic-0 space (554 ± 55 µs) and logic-1 space (1662 ± 166 µs) separated
         * by an 887 µs noise margin around the 1108 µs midpoint.
         */
        val RECEIVER_CAPTURE_10_PERCENT = PulseTimingTolerance(
            carrierToleranceHz = 1_000,
            relativePulseTolerance = 0.10,
            minPulseToleranceMicros = 30,
            basis = "38 kHz IR receiver demodulator tolerance (±1 kHz carrier, ±10% pulse width with 30 µs floor)."
        )
    }
}

/** Named byte/bit fields within a 14-byte (112-bit) MSB-first Protocol 670 frame. */
internal enum class FrameField670(val byteIndex: Int, val mask: Int = 0xFF, val shift: Int = 0) {
    /** Fixed protocol sync byte (`0xB9`). */
    SYNC_BYTE(0),

    /** Temperature code (`0x40 | (celsius - 16)` on state frames; `0x49` template on wake/shutdown frames). */
    TEMPERATURE_BYTE(1),

    /** Power template marker (`0xE0` on wake/shutdown command frames; `0x00` on state/timer frames). */
    TEMPLATE_MARKER_BYTE(2),

    /** Timer mode flags (`0x00` off, `0x20` scheduled shutdown while on, `0x40` scheduled startup while off). */
    TIMER_MODE_FLAGS(3, mask = 0x60),

    /** Power state byte (`0x50` wake-on, `0x40` active state, `0x10` power-off with bit `0x40` cleared). */
    POWER_STATE_BYTE(4),

    /** Power-on bit (`1` when bit `0x40` of byte 4 is set, `0` when cleared). */
    POWER_ON_BIT(4, mask = 0x40, shift = 6),

    /** Fan speed byte (`0x5A` auto, `0x51` low, `0x54` medium, `0x57` high). */
    FAN_SPEED_BYTE(5),

    /** Mode code (`0x65` auto, `0x6A` fan, `0x69` dry, `0x61` heat, `0x62` cool) or timer hours (`0..24`). */
    MODE_OR_TIMER_HOURS_BYTE(7),

    /** Timer active bit in byte 8 (`1` when bit `0x80` is set on timer command frames). */
    TIMER_ACTIVE_BIT(8, mask = 0x80, shift = 7),

    /** Timer minute remainder (`0..59`) in the low 6 bits of byte 8. */
    TIMER_MINUTE_REMAINDER(8, mask = 0x3F),

    /** Active state flag byte (`0x40` on state frames, `0x00` on power template and timer frames). */
    ACTIVE_STATE_FLAG_BYTE(9),

    /** Command code (`0x00` temp-up/fan, `0x01` temp-down, `0x02` swing slot, `0x05` power, `0x06` mode, `0x0D` timer). */
    COMMAND_BYTE(12),

    /** Modulo-256 additive checksum over `bytes[0..12]`. */
    CHECKSUM_BYTE(13);

    fun extract(bytes: IntArray): Int = (bytes[byteIndex] and mask) ushr shift
}

/** Decoded 14-byte representation of one Protocol 670 IR burst. */
internal data class DecodedFrame670(
    val carrierHz: Int,
    val bytes: IntArray
) {
    val computedChecksum: Int get() = bytes.take(13).sum() and 0xFF

    fun field(field: FrameField670): Int = field.extract(bytes)

    fun toHex(): String = bytes.joinToString(" ") { "%02x".format(it) }
}

/** Expected specification of a single ordered frame inside a Protocol 670 transmission. */
internal data class ExpectedFrame670(
    val frameIndex: Int,
    val role: String,
    val expectedHex: String,
    val keyFields: Map<FrameField670, Int>
) {
    val expectedBytes: IntArray = expectedHex.trim().split(Regex("\\s+"))
        .map { it.toInt(16) }
        .toIntArray()
        .also { require(it.size == Protocol670FrameCodec.BYTE_COUNT) { "Expected 14 bytes, got ${it.size}" } }
}

/** Complete traceable specification of one Protocol 670 encoding sample. */
internal data class AcProtocolSample670(
    val id: String,
    val description: String,
    val evidenceKind: AcSampleEvidenceKind,
    val evidenceBasis: String,
    val inputSettings: AcSettings,
    val action: AcAction,
    val expectedCarrierHz: Int = Protocol670FrameCodec.CARRIER_HZ,
    val expectedFrameCount: Int,
    val expectedFrames: List<ExpectedFrame670>,
    val digitalTolerance: PulseTimingTolerance = PulseTimingTolerance.EXACT_DIGITAL,
    val receiverTolerance: PulseTimingTolerance = PulseTimingTolerance.RECEIVER_CAPTURE_10_PERCENT
) {
    init {
        require(expectedFrameCount == expectedFrames.size) {
            "Sample $id expectedFrameCount ($expectedFrameCount) must match expectedFrames.size (${expectedFrames.size})"
        }
        expectedFrames.forEachIndexed { idx, frame ->
            require(frame.frameIndex == idx) { "Sample $id frame order index mismatch at $idx: got ${frame.frameIndex}" }
        }
    }
}

/**
 * Deterministic pulse-distance decoder, encoder, and sample verifier for AC Protocol 670 (`R_air_58_1`).
 *
 * Frame geometry:
 * - Carrier: 38,000 Hz
 * - Double leader: `[3047, 3047, 3047, 4432]` µs
 * - Payload: 14 bytes (112 bits), MSB-first per byte; each bit is `554` µs mark + `554` µs (`0`) or `1662` µs (`1`) space
 * - Trailer: `554` µs stop mark (total `4 + 112 * 2 + 1 = 229` pulses per burst)
 * - Checksum: `bytes[13] = (bytes[0] + ... + bytes[12]) & 0xFF`
 */
internal object Protocol670FrameCodec {
    const val PROTOCOL_ID = 670
    const val SOURCE_REMOTE_ID = "R_air_58_1"
    const val CARRIER_HZ = 38_000
    const val BYTE_COUNT = 14
    const val BIT_COUNT = BYTE_COUNT * 8
    const val PULSE_COUNT = 4 + BIT_COUNT * 2 + 1
    const val MAX_TOTAL_DURATION_MICROS = 2_000_000L

    val LEADER_MICROS = intArrayOf(3047, 3047, 3047, 4432)
    const val BIT_MARK_MICROS = 554
    const val ZERO_SPACE_MICROS = 554
    const val ONE_SPACE_MICROS = 1662

    const val SYNC_HEADER = 0xB9
    const val MODE_AUTO = 0x65
    const val MODE_FAN = 0x6A
    const val MODE_DRY = 0x69
    const val MODE_HEAT = 0x61
    const val MODE_COOL = 0x62

    const val FAN_AUTO = 0x5A
    const val FAN_LOW = 0x51
    const val FAN_MEDIUM = 0x54
    const val FAN_HIGH = 0x57

    const val CMD_TEMP_UP_OR_FAN = 0x00
    const val CMD_TEMP_DOWN = 0x01
    const val CMD_SWING_SLOT = 0x02
    const val CMD_POWER = 0x05
    const val CMD_MODE = 0x06
    const val CMD_TIMER = 0x0D

    fun decode(
        signal: IrSignal.Raw,
        tolerance: PulseTimingTolerance = PulseTimingTolerance.EXACT_DIGITAL
    ): DecodedFrame670 {
        require(tolerance.matchesCarrier(CARRIER_HZ, signal.frequencyHz)) {
            "Carrier ${signal.frequencyHz} Hz outside ${CARRIER_HZ}±${tolerance.carrierToleranceHz} Hz"
        }
        val pulses = signal.patternMicros
        require(pulses.size == PULSE_COUNT) {
            "Expected $PULSE_COUNT pulses for Protocol 670, got ${pulses.size}"
        }
        require(pulses.all { it > 0 } && pulses.sumOf { it.toLong() } < MAX_TOTAL_DURATION_MICROS) {
            "Invalid non-positive pulse or excessive burst duration"
        }
        for (i in LEADER_MICROS.indices) {
            require(tolerance.matchesPulse(LEADER_MICROS[i], pulses[i])) {
                "Leader pulse[$i]=${pulses[i]} µs outside ${LEADER_MICROS[i]}±${tolerance.allowedDeltaMicros(LEADER_MICROS[i])} µs"
            }
        }
        val bytes = IntArray(BYTE_COUNT)
        for (bit in 0 until BIT_COUNT) {
            val mark = pulses[4 + bit * 2]
            val space = pulses[5 + bit * 2]
            require(tolerance.matchesPulse(BIT_MARK_MICROS, mark)) {
                "Bit $bit mark=$mark µs outside ${BIT_MARK_MICROS}±${tolerance.allowedDeltaMicros(BIT_MARK_MICROS)} µs"
            }
            val bitValue = when {
                tolerance.matchesPulse(ZERO_SPACE_MICROS, space) -> 0
                tolerance.matchesPulse(ONE_SPACE_MICROS, space) -> 1
                else -> throw IllegalArgumentException(
                    "Bit $bit space=$space µs matches neither 0 ($ZERO_SPACE_MICROS µs) nor 1 ($ONE_SPACE_MICROS µs)"
                )
            }
            bytes[bit / 8] = bytes[bit / 8] or (bitValue shl (7 - bit % 8))
        }
        val stopMark = pulses[PULSE_COUNT - 1]
        require(tolerance.matchesPulse(BIT_MARK_MICROS, stopMark)) {
            "Stop mark=$stopMark µs outside ${BIT_MARK_MICROS}±${tolerance.allowedDeltaMicros(BIT_MARK_MICROS)} µs"
        }
        return DecodedFrame670(signal.frequencyHz, bytes)
    }

    fun encodeBytesToRaw(bytes: IntArray, frequencyHz: Int = CARRIER_HZ): IrSignal.Raw {
        require(bytes.size == BYTE_COUNT) { "Expected $BYTE_COUNT bytes, got ${bytes.size}" }
        val pulses = IntArray(PULSE_COUNT)
        LEADER_MICROS.copyInto(pulses, destinationOffset = 0)
        for (bit in 0 until BIT_COUNT) {
            pulses[4 + bit * 2] = BIT_MARK_MICROS
            val isOne = (bytes[bit / 8] and (1 shl (7 - bit % 8))) != 0
            pulses[5 + bit * 2] = if (isOne) ONE_SPACE_MICROS else ZERO_SPACE_MICROS
        }
        pulses[PULSE_COUNT - 1] = BIT_MARK_MICROS
        return IrSignal.Raw(frequencyHz, pulses)
    }

    /**
     * Verifies carrier, frame count, ordered frame roles, key byte/bit fields, additive checksum,
     * and full pulse pattern within the requested timing tolerance.
     */
    fun verifySample(
        sample: AcProtocolSample670,
        actualFrames: List<IrSignal.Raw>,
        tolerance: PulseTimingTolerance = sample.digitalTolerance
    ) {
        assertEquals("${sample.id}: frame count", sample.expectedFrameCount, actualFrames.size)
        sample.expectedFrames.forEachIndexed { index, expected ->
            val raw = actualFrames[index]
            assertTrue(
                "${sample.id} frame[$index] (${expected.role}): carrier ${raw.frequencyHz} Hz outside " +
                    "${sample.expectedCarrierHz}±${tolerance.carrierToleranceHz} Hz",
                tolerance.matchesCarrier(sample.expectedCarrierHz, raw.frequencyHz)
            )
            val decoded = try {
                decode(raw, tolerance)
            } catch (invalidFrame: IllegalArgumentException) {
                throw AssertionError(
                    "${sample.id} frame[$index] (${expected.role}): ${invalidFrame.message}",
                    invalidFrame
                )
            }
            assertEquals(
                "${sample.id} frame[$index] (${expected.role}): modulo-256 checksum",
                decoded.computedChecksum,
                decoded.field(FrameField670.CHECKSUM_BYTE)
            )
            for ((field, expectedValue) in expected.keyFields) {
                assertEquals(
                    "${sample.id} frame[$index] (${expected.role}): key field $field",
                    expectedValue,
                    decoded.field(field)
                )
            }
            assertEquals(
                "${sample.id} frame[$index] (${expected.role}): full 14-byte payload",
                expected.expectedHex,
                decoded.toHex()
            )
            val nominalPulses = encodeBytesToRaw(expected.expectedBytes, sample.expectedCarrierHz).patternMicros
            for (pulseIdx in nominalPulses.indices) {
                assertTrue(
                    "${sample.id} frame[$index] (${expected.role}): pulse[$pulseIdx]=${raw.patternMicros[pulseIdx]} µs " +
                        "outside ${nominalPulses[pulseIdx]}±${tolerance.allowedDeltaMicros(nominalPulses[pulseIdx])} µs",
                    tolerance.matchesPulse(nominalPulses[pulseIdx], raw.patternMicros[pulseIdx])
                )
            }
        }
    }
}

/**
 * Traceable standard test sample suite for AC Protocol 670 (`R_air_58_1`).
 */
internal object Protocol670StandardSamples {

    /**
     * Offline store (`AcSignalStore`) samples covering power on/off (including dual-frame ordering
     * for thermal vs non-thermal modes), 16°C/30°C temperature boundaries, and mode/fan combinations.
     */
    val storeBehaviorSnapshots: List<AcProtocolSample670> = listOf(
        AcProtocolSample670(
            id = "P670-SNAP-POWER-ON-COOL-26",
            description = "Power ON in COOL 26°C AUTO fan emits wake frame followed by TEMP_UP restore frame",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "AcSignalStore dual-frame POWER_ON policy + bundled ac_states.db (frame 0 also matches catalog_v1.db AC_670_K800_P1_M4_T26_W4_S0).",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = 26,
                mode = AcMode.COOL,
                fanSpeed = AcFanSpeed.AUTO,
                counter = 0
            ),
            action = AcAction.POWER_ON,
            expectedFrameCount = 2,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "WAKE_POWER_ON",
                    expectedHex = "b9 49 e0 00 50 5a 00 65 00 00 00 00 05 f6",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPLATE_MARKER_BYTE to 0xE0,
                        FrameField670.POWER_STATE_BYTE to 0x50,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_POWER,
                        FrameField670.CHECKSUM_BYTE to 0xF6
                    )
                ),
                ExpectedFrame670(
                    frameIndex = 1,
                    role = "RESTORE_THERMAL_STATE_TEMP_UP",
                    expectedHex = "b9 4a 00 00 40 5a 00 62 00 40 00 00 00 3f",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x4A,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.FAN_SPEED_BYTE to Protocol670FrameCodec.FAN_AUTO,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_COOL,
                        FrameField670.ACTIVE_STATE_FLAG_BYTE to 0x40,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TEMP_UP_OR_FAN,
                        FrameField670.CHECKSUM_BYTE to 0x3F
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-POWER-ON-DRY-24-LOW",
            description = "Power ON in non-thermal DRY 24°C LOW fan emits wake frame followed by MODE restore frame",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "AcSignalStore non-thermal POWER_ON restore rule (modes outside COOL/HEAT restore via MODE with counter + 1) + bundled ac_states.db.",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = 24,
                mode = AcMode.DRY,
                fanSpeed = AcFanSpeed.LOW,
                counter = 0
            ),
            action = AcAction.POWER_ON,
            expectedFrameCount = 2,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "WAKE_POWER_ON",
                    expectedHex = "b9 49 e0 00 50 5a 00 65 00 00 00 00 05 f6",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.POWER_STATE_BYTE to 0x50,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_POWER,
                        FrameField670.CHECKSUM_BYTE to 0xF6
                    )
                ),
                ExpectedFrame670(
                    frameIndex = 1,
                    role = "RESTORE_NON_THERMAL_STATE_MODE",
                    expectedHex = "b9 48 00 00 40 51 00 69 00 40 00 00 06 41",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x48,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.FAN_SPEED_BYTE to Protocol670FrameCodec.FAN_LOW,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_DRY,
                        FrameField670.ACTIVE_STATE_FLAG_BYTE to 0x40,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_MODE,
                        FrameField670.CHECKSUM_BYTE to 0x41
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-POWER-OFF-COOL-26",
            description = "Power OFF emits a single shutdown frame with power bit cleared",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "Bundled ac_states.db single-frame shutdown output (also matches catalog_v1.db AC_670_K800_P0_M4_T26_W4_S0).",
            inputSettings = AcSettings(
                powerOn = false,
                temperature = 26,
                mode = AcMode.COOL,
                fanSpeed = AcFanSpeed.AUTO,
                counter = 0
            ),
            action = AcAction.POWER_OFF,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "SHUTDOWN_POWER_OFF",
                    expectedHex = "b9 49 e0 00 10 5a 00 65 00 00 00 00 05 b6",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPLATE_MARKER_BYTE to 0xE0,
                        FrameField670.POWER_STATE_BYTE to 0x10,
                        FrameField670.POWER_ON_BIT to 0,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_POWER,
                        FrameField670.CHECKSUM_BYTE to 0xB6
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-TEMP-MIN-16-DOWN",
            description = "Lower temperature boundary 16°C encodes temperature byte 0x40 with TEMP_DOWN command 0x01",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "Bundled ac_states.db floor state (16°C -> 0x40 | 0 = 0x40, command 0x01).",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = AC_TEMP_RANGE.first,
                mode = AcMode.COOL,
                fanSpeed = AcFanSpeed.AUTO,
                counter = 0
            ),
            action = AcAction.TEMP_DOWN,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TEMP_FLOOR_16C",
                    expectedHex = "b9 40 00 00 40 5a 00 62 00 40 00 00 01 36",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x40,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.FAN_SPEED_BYTE to Protocol670FrameCodec.FAN_AUTO,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_COOL,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TEMP_DOWN,
                        FrameField670.CHECKSUM_BYTE to 0x36
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-TEMP-STEP-17-UP",
            description = "Stepping up from 16°C floor to 17°C encodes temperature byte 0x41 with TEMP_UP command 0x00",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "Bundled ac_states.db state after AcSettings(temperature = 16).apply(AcAction.TEMP_UP).",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = 16,
                mode = AcMode.COOL,
                fanSpeed = AcFanSpeed.AUTO,
                counter = 0
            ).apply(AcAction.TEMP_UP),
            action = AcAction.TEMP_UP,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TEMP_STEP_UP_17C",
                    expectedHex = "b9 41 00 00 40 5a 00 62 00 40 00 00 00 36",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x41,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_COOL,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TEMP_UP_OR_FAN,
                        FrameField670.CHECKSUM_BYTE to 0x36
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-TEMP-MAX-30-UP",
            description = "Upper temperature boundary 30°C in HEAT HIGH fan encodes temperature byte 0x4E",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "Bundled ac_states.db ceiling state (30°C -> 0x40 | 14 = 0x4E, HEAT 0x61, HIGH fan 0x57).",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = AC_TEMP_RANGE.last,
                mode = AcMode.HEAT,
                fanSpeed = AcFanSpeed.HIGH,
                counter = 0
            ),
            action = AcAction.TEMP_UP,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TEMP_CEILING_30C_HEAT_HIGH",
                    expectedHex = "b9 4e 00 00 40 57 00 61 00 40 00 00 00 3f",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x4E,
                        FrameField670.POWER_ON_BIT to 1,
                        FrameField670.FAN_SPEED_BYTE to Protocol670FrameCodec.FAN_HIGH,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_HEAT,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TEMP_UP_OR_FAN,
                        FrameField670.CHECKSUM_BYTE to 0x3F
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-SNAP-MODE-FAN-26-MEDIUM",
            description = "MODE command in FAN mode with MEDIUM fan speed encodes mode 0x6A, fan 0x54, command 0x06",
            evidenceKind = AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT,
            evidenceBasis = "Bundled ac_states.db mode switching frame for FAN (0x6A) and MEDIUM fan (0x54).",
            inputSettings = AcSettings(
                powerOn = true,
                temperature = 26,
                mode = AcMode.FAN,
                fanSpeed = AcFanSpeed.MEDIUM,
                counter = 0
            ),
            action = AcAction.MODE,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "MODE_FAN_MEDIUM",
                    expectedHex = "b9 4a 00 00 40 54 00 6a 00 40 00 00 06 47",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TEMPERATURE_BYTE to 0x4A,
                        FrameField670.FAN_SPEED_BYTE to Protocol670FrameCodec.FAN_MEDIUM,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_FAN,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_MODE,
                        FrameField670.CHECKSUM_BYTE to 0x47
                    )
                )
            )
        )
    )

    /**
     * Independent reference samples for Protocol 670's special `TIMER` action (`0..1440` minutes),
     * backed by `SkyworthTimer670.restoreHours`, `AcTimerOptions`, and verified 24-hour boundary rules.
     */
    val timerIndependentReferences: List<AcProtocolSample670> = listOf(
        AcProtocolSample670(
            id = "P670-REF-TIMER-CANCEL-0M",
            description = "Timer cancellation (0 min) preserves the native cancellation frame without overwriting byte 7",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours cancellation rule (minutes == 0 leaves mode byte 0x65 untouched) + AcTimerOptions(670).",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 0),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_CANCEL_SHUTDOWN_0M",
                    expectedHex = "b9 00 00 20 00 00 00 65 80 00 00 00 0d cb",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to Protocol670FrameCodec.MODE_AUTO,
                        FrameField670.TIMER_ACTIVE_BIT to 1,
                        FrameField670.TIMER_MINUTE_REMAINDER to 0,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0xCB
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-MIN-1M-SHUTDOWN",
            description = "Minimum positive shutdown timer (1 min) encodes 0 hours, 1 minute, flag 0x20, checksum 0x67",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours (1 min -> hours=0, remainder=1) + AcTimerOptions(670) 1-minute minimum.",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 1),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_SHUTDOWN_0H01M",
                    expectedHex = "b9 00 00 20 00 00 00 00 81 00 00 00 0d 67",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 0,
                        FrameField670.TIMER_ACTIVE_BIT to 1,
                        FrameField670.TIMER_MINUTE_REMAINDER to 1,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0x67
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-CARRY-59M-SHUTDOWN",
            description = "Pre-hour boundary (59 min) encodes 0 hours and 59 minutes before hour carry",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours sub-hour boundary (59 / 60 = 0, 59 % 60 = 59).",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 59),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_SHUTDOWN_0H59M",
                    expectedHex = "b9 00 00 20 00 00 00 00 bb 00 00 00 0d a1",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 0,
                        FrameField670.TIMER_MINUTE_REMAINDER to 59,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0xA1
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-CARRY-60M-SHUTDOWN",
            description = "Exact 1-hour boundary (60 min) carries into byte 7 = 1 hour with 0 minutes (sharing checksum 0x67 with 0h01m)",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours hour-carry boundary (60 / 60 = 1, 60 % 60 = 0).",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 60),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_SHUTDOWN_1H00M",
                    expectedHex = "b9 00 00 20 00 00 00 01 80 00 00 00 0d 67",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 1,
                        FrameField670.TIMER_MINUTE_REMAINDER to 0,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0x67
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-CARRY-61M-STARTUP",
            description = "Scheduled startup timer (powerOn = false, 61 min) sets startup flag 0x40, 1 hour, 1 minute",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours + AcSettings.apply(TIMER) preserving powerOn = false (flag 0x40).",
            inputSettings = AcSettings(powerOn = false).apply(AcAction.TIMER, minutes = 61),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_STARTUP_1H01M",
                    expectedHex = "b9 00 00 40 00 00 00 01 81 00 00 00 0d 88",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x40,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 1,
                        FrameField670.TIMER_MINUTE_REMAINDER to 1,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0x88
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-MAX-1439M-SHUTDOWN",
            description = "Pre-full-day boundary (1439 min = 23h 59m) encodes 23 hours and 59 minutes",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours upper minute boundary (1439 / 60 = 23, 1439 % 60 = 59).",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 1439),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_SHUTDOWN_23H59M",
                    expectedHex = "b9 00 00 20 00 00 00 17 bb 00 00 00 0d b8",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 23,
                        FrameField670.TIMER_MINUTE_REMAINDER to 59,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0xB8
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-MAX-1440M-SHUTDOWN",
            description = "Full-day shutdown boundary (1440 min = 24h 00m) retains 24 hours (0x18) without wrapping to 0",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours 24-hour duration semantics (1440 -> byte 7 = 24, checksum 0x7E).",
            inputSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 1440),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_SHUTDOWN_24H00M",
                    expectedHex = "b9 00 00 20 00 00 00 18 80 00 00 00 0d 7e",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x20,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 24,
                        FrameField670.TIMER_MINUTE_REMAINDER to 0,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0x7E
                    )
                )
            )
        ),
        AcProtocolSample670(
            id = "P670-REF-TIMER-MAX-1440M-STARTUP",
            description = "Full-day startup boundary (powerOn = false, 1440 min = 24h 00m) retains 24 hours with startup flag 0x40",
            evidenceKind = AcSampleEvidenceKind.INDEPENDENT_REFERENCE,
            evidenceBasis = "SkyworthTimer670.restoreHours 24-hour startup semantics (flag 0x40, byte 7 = 24, checksum 0x9E).",
            inputSettings = AcSettings(powerOn = false).apply(AcAction.TIMER, minutes = 1440),
            action = AcAction.TIMER,
            expectedFrameCount = 1,
            expectedFrames = listOf(
                ExpectedFrame670(
                    frameIndex = 0,
                    role = "TIMER_STARTUP_24H00M",
                    expectedHex = "b9 00 00 40 00 00 00 18 80 00 00 00 0d 9e",
                    keyFields = mapOf(
                        FrameField670.SYNC_BYTE to 0xB9,
                        FrameField670.TIMER_MODE_FLAGS to 0x40,
                        FrameField670.MODE_OR_TIMER_HOURS_BYTE to 24,
                        FrameField670.TIMER_MINUTE_REMAINDER to 0,
                        FrameField670.COMMAND_BYTE to Protocol670FrameCodec.CMD_TIMER,
                        FrameField670.CHECKSUM_BYTE to 0x9E
                    )
                )
            )
        )
    )

    val allSamples: List<AcProtocolSample670> = storeBehaviorSnapshots + timerIndependentReferences
}
