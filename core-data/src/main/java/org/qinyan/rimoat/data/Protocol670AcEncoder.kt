package org.qinyan.rimoat.data

import org.qinyan.rimoat.hardware.IrSignal

/**
 * Pure-Kotlin pulse-distance timer encoder and constants for AC Protocol 670 (`R_air_58_1`).
 *
 * Frame geometry:
 * - Carrier: 38,000 Hz
 * - Double leader: `[3047, 3047, 3047, 4432]` us
 * - Payload: 14 bytes (112 bits), MSB-first per byte; each bit is a `554` us mark followed by
 *   a `554` us space (`0`) or `1662` us space (`1`)
 * - Stop trailer: `554` us mark (229 pulses total)
 * - Checksum: `bytes[13] = (bytes[0] + ... + bytes[12]) & 0xFF`
 *
 * Basic and non-timer extended frames are synthesized by `AcProtocolEngine` and
 * `AcExtendedSynthesizer`; this encoder handles the dedicated 14-byte timer frame layout
 * (`0..1440` minutes across shutdown `0x20` and startup `0x40` flags).
 */
@androidx.annotation.VisibleForTesting
object Protocol670AcEncoder {
    const val PROTOCOL_ID: Int = 670
    const val SOURCE_REMOTE_ID: String = "R_air_58_1"
    const val CARRIER_HZ: Int = 38_000
    const val BYTE_COUNT: Int = 14
    const val BIT_COUNT: Int = BYTE_COUNT * 8
    const val PULSE_COUNT: Int = 4 + BIT_COUNT * 2 + 1
    const val MAX_TIMER_MINUTES: Int = 1440

    const val LEADER_MARK_MICROS: Int = 3047
    const val LEADER_GAP_MICROS: Int = 4432
    const val BIT_MARK_MICROS: Int = 554
    const val ZERO_SPACE_MICROS: Int = 554
    const val ONE_SPACE_MICROS: Int = 1662

    const val SYNC_HEADER: Int = 0xB9
    const val POWER_STATE_SHUTDOWN: Int = 0x10

    const val TIMER_FLAG_SHUTDOWN: Int = 0x20
    const val TIMER_FLAG_STARTUP: Int = 0x40
    const val TIMER_CANCEL_MODE_BYTE: Int = 0x65
    const val TIMER_ACTIVE_BIT: Int = 0x80

    const val MODE_AUTO: Int = 0x65
    const val MODE_FAN: Int = 0x6A
    const val MODE_DRY: Int = 0x69
    const val MODE_HEAT: Int = 0x61
    const val MODE_COOL: Int = 0x62

    const val CMD_TIMER: Int = 0x0D

    /** Declared basic actions verified pulse-for-pulse across the 8,400-state matrix. */
    val VERIFIED_LEGACY_ACTIONS: Set<AcAction> = setOf(
        AcAction.POWER_ON,
        AcAction.POWER_OFF,
        AcAction.TEMP_UP,
        AcAction.TEMP_DOWN,
        AcAction.MODE,
        AcAction.FAN
    )

    /** Declared Protocol 670 extended and timer actions synthesized in pure Kotlin. */
    val EXTENDED_DECLARED_ACTIONS: Set<AcAction> = setOf(
        AcAction.HORIZONTAL_SWING,
        AcAction.WIND_DIRECTION,
        AcAction.LIGHT,
        AcAction.TURBO,
        AcAction.SLEEP,
        AcAction.VENTILATION,
        AcAction.AUXILIARY_HEAT,
        AcAction.TIMER,
        AcAction.DRY,
        AcAction.ECO,
        AcAction.COMFORT,
        AcAction.QUICK_COOL,
        AcAction.QUICK_HEAT,
        AcAction.QUIET
    )

    /** Actions absent from Protocol 670's declared capability set. */
    val UNSUPPORTED_PROTOCOL_ACTIONS: Set<AcAction> = setOf(
        AcAction.SWING,
        AcAction.ION,
        AcAction.TEMPERATURE_DISPLAY,
        AcAction.CLEAN
    )

    /**
     * Encodes a Protocol 670 dedicated timer command (`0..1440` minutes).
     *
     * Byte 3 carries `0x20` for scheduled shutdown (`powerOn == true`) and `0x40` for scheduled
     * startup (`powerOn == false`). Cancellation (`0` minutes) preserves `0x65` in byte 7; positive
     * durations encode `minutes / 60` (`0..24`) in byte 7 and `0x80 | (minutes % 60)` in byte 8.
     */
    fun encodeTimer(settings: AcSettings): IrSignal.Raw =
        encodeTimer(powerOn = settings.powerOn, timerMinutes = settings.timerMinutes)

    fun encodeTimer(powerOn: Boolean, timerMinutes: Int): IrSignal.Raw {
        require(timerMinutes in 0..MAX_TIMER_MINUTES) {
            "Timer duration $timerMinutes outside 0..$MAX_TIMER_MINUTES"
        }
        val bytes = IntArray(BYTE_COUNT)
        bytes[0] = SYNC_HEADER
        bytes[3] = if (powerOn) TIMER_FLAG_SHUTDOWN else TIMER_FLAG_STARTUP
        bytes[7] = if (timerMinutes == 0) TIMER_CANCEL_MODE_BYTE else timerMinutes / 60
        bytes[8] = TIMER_ACTIVE_BIT or (timerMinutes % 60)
        bytes[12] = CMD_TIMER
        bytes[13] = checksum(bytes)
        return encodePayloadBytes(bytes)
    }

    fun checksum(bytes: IntArray): Int {
        require(bytes.size >= BYTE_COUNT - 1) {
            "Expected at least ${BYTE_COUNT - 1} bytes for checksum"
        }
        var sum = 0
        for (index in 0 until BYTE_COUNT - 1) {
            sum += bytes[index] and 0xFF
        }
        return sum and 0xFF
    }

    fun encodePayloadBytes(bytes: IntArray): IrSignal.Raw {
        require(bytes.size == BYTE_COUNT) {
            "Expected $BYTE_COUNT bytes for Protocol 670, got ${bytes.size}"
        }
        val pulses = IntArray(PULSE_COUNT)
        pulses[0] = LEADER_MARK_MICROS
        pulses[1] = LEADER_MARK_MICROS
        pulses[2] = LEADER_MARK_MICROS
        pulses[3] = LEADER_GAP_MICROS
        var cursor = 4
        for (byteIndex in 0 until BYTE_COUNT) {
            val value = bytes[byteIndex] and 0xFF
            for (bit in 7 downTo 0) {
                pulses[cursor++] = BIT_MARK_MICROS
                pulses[cursor++] = if ((value and (1 shl bit)) != 0) ONE_SPACE_MICROS else ZERO_SPACE_MICROS
            }
        }
        pulses[cursor] = BIT_MARK_MICROS
        return IrSignal.Raw(CARRIER_HZ, pulses)
    }
}
