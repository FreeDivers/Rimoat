package org.qinyan.rimoat.data

import org.qinyan.rimoat.hardware.IrSignal

/**
 * Pure-Kotlin pulse-distance encoder for AC Protocol 670 (`R_air_58_1`).
 *
 * Frame geometry:
 * - Carrier: 38,000 Hz
 * - Double leader: `[3047, 3047, 3047, 4432]` us
 * - Payload: 14 bytes (112 bits), MSB-first per byte; each bit is a `554` us mark followed by
 *   a `554` us space (`0`) or `1662` us space (`1`)
 * - Stop trailer: `554` us mark (229 pulses total)
 * - Checksum: `bytes[13] = (bytes[0] + ... + bytes[12]) & 0xFF`
 *
 * Legacy state frames (`POWER_ON`, `POWER_OFF`, `TEMP_UP`, `TEMP_DOWN`, `MODE`, `FAN`) do not
 * embed a counter toggle bit or vertical-swing bit. `POWER_ON` emits a fixed wake frame followed
 * by a state-restore frame (`TEMP_UP` for `COOL`/`HEAT`, `MODE` for `AUTO`/`DRY`/`FAN`).
 *
 * Timer encoding (`0..1440` minutes across shutdown `0x20` and startup `0x40` flags) follows the
 * `SkyworthTimer670` duration rules for offline verification while `AcSignalStore` keeps `TIMER`
 * and extended state actions on the ARM native boundary.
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
    const val POWER_TEMPLATE_TEMP: Int = 0x49
    const val POWER_TEMPLATE_MARKER: Int = 0xE0
    const val POWER_STATE_WAKE_ON: Int = 0x50
    const val POWER_STATE_ACTIVE: Int = 0x40
    const val POWER_STATE_SHUTDOWN: Int = 0x10
    const val ACTIVE_STATE_FLAG: Int = 0x40

    const val TIMER_FLAG_SHUTDOWN: Int = 0x20
    const val TIMER_FLAG_STARTUP: Int = 0x40
    const val TIMER_CANCEL_MODE_BYTE: Int = 0x65
    const val TIMER_ACTIVE_BIT: Int = 0x80

    const val MODE_AUTO: Int = 0x65
    const val MODE_FAN: Int = 0x6A
    const val MODE_DRY: Int = 0x69
    const val MODE_HEAT: Int = 0x61
    const val MODE_COOL: Int = 0x62

    const val FAN_AUTO: Int = 0x5A
    const val FAN_LOW: Int = 0x51
    const val FAN_MEDIUM: Int = 0x54
    const val FAN_HIGH: Int = 0x57

    const val CMD_TEMP_UP_OR_FAN: Int = 0x00
    const val CMD_TEMP_DOWN: Int = 0x01
    const val CMD_SWING_SLOT: Int = 0x02
    const val CMD_POWER: Int = 0x05
    const val CMD_MODE: Int = 0x06
    const val CMD_TIMER: Int = 0x0D

    /** Declared basic actions verified pulse-for-pulse across the offline state table. */
    val VERIFIED_LEGACY_ACTIONS: Set<AcAction> = setOf(
        AcAction.POWER_ON,
        AcAction.POWER_OFF,
        AcAction.TEMP_UP,
        AcAction.TEMP_DOWN,
        AcAction.MODE,
        AcAction.FAN
    )

    /** Declared Protocol 670 actions that remain on the native ARM encoder boundary. */
    val NATIVE_ROUTED_DECLARED_ACTIONS: Set<AcAction> = setOf(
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

    fun supportsLegacyAction(settings: AcSettings, action: AcAction): Boolean {
        if (!settings.isLegacyState() || action !in VERIFIED_LEGACY_ACTIONS) return false
        require(settings.temperature in AC_TEMP_RANGE) {
            "Temperature ${settings.temperature} outside $AC_TEMP_RANGE"
        }
        return true
    }

    fun restoreActionForPowerOn(mode: AcMode): AcAction =
        if (mode == AcMode.COOL || mode == AcMode.HEAT) AcAction.TEMP_UP else AcAction.MODE

    fun modeByte(mode: AcMode): Int = when (mode) {
        AcMode.AUTO -> MODE_AUTO
        AcMode.FAN -> MODE_FAN
        AcMode.DRY -> MODE_DRY
        AcMode.HEAT -> MODE_HEAT
        AcMode.COOL -> MODE_COOL
    }

    fun fanByte(fanSpeed: AcFanSpeed): Int = when (fanSpeed) {
        AcFanSpeed.AUTO -> FAN_AUTO
        AcFanSpeed.LOW -> FAN_LOW
        AcFanSpeed.MEDIUM -> FAN_MEDIUM
        AcFanSpeed.HIGH -> FAN_HIGH
    }

    /** Encodes the ordered transmission frames for a verified Protocol 670 legacy action. */
    fun encodeLegacy(settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
        require(settings.isLegacyState()) { "Protocol 670 legacy encoder requires a legacy AC state" }
        require(action in VERIFIED_LEGACY_ACTIONS) { "Action $action is outside Protocol 670 legacy scope" }
        require(settings.temperature in AC_TEMP_RANGE) {
            "Temperature ${settings.temperature} outside $AC_TEMP_RANGE"
        }
        val primary = encodeSingleLegacyFrame(settings, action, settings.counter)
        if (action != AcAction.POWER_ON) return listOf(primary)
        val restore = encodeSingleLegacyFrame(settings, restoreActionForPowerOn(settings.mode), settings.counter + 1)
        return listOf(primary, restore)
    }

    /** Encodes a single burst for a verified legacy action. */
    fun encodeSingleLegacyFrame(
        settings: AcSettings,
        action: AcAction,
        sequenceCounter: Int = settings.counter
    ): IrSignal.Raw {
        require(action in VERIFIED_LEGACY_ACTIONS) { "Action $action is outside Protocol 670 legacy scope" }
        return encodeLegacyTableFrame(settings, action, sequenceCounter)
    }

    /**
     * Encodes one burst corresponding to a row in the bundled 8,400-state offline table,
     * including the undeclared `SWING` command slot (`0x02`) for offline table parity checks.
     */
    @androidx.annotation.VisibleForTesting
    fun encodeLegacyTableFrame(
        settings: AcSettings,
        action: AcAction,
        @Suppress("UNUSED_PARAMETER") sequenceCounter: Int = settings.counter
    ): IrSignal.Raw = encodePayloadBytes(buildLegacyPayloadBytes(settings, action))

    /**
     * Encodes a Protocol 670 timer command (`0..1440` minutes) matching `SkyworthTimer670` rules.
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

    @androidx.annotation.VisibleForTesting
    fun buildLegacyPayloadBytes(settings: AcSettings, action: AcAction): IntArray {
        require(settings.temperature in AC_TEMP_RANGE) {
            "Temperature ${settings.temperature} outside $AC_TEMP_RANGE"
        }
        val bytes = IntArray(BYTE_COUNT)
        bytes[0] = SYNC_HEADER
        when (action) {
            AcAction.POWER_ON, AcAction.POWER_OFF -> {
                bytes[1] = POWER_TEMPLATE_TEMP
                bytes[2] = POWER_TEMPLATE_MARKER
                bytes[4] = if (action == AcAction.POWER_ON) POWER_STATE_WAKE_ON else POWER_STATE_SHUTDOWN
                bytes[5] = FAN_AUTO
                bytes[7] = MODE_AUTO
                bytes[12] = CMD_POWER
            }
            AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.MODE, AcAction.FAN, AcAction.SWING -> {
                bytes[1] = 0x40 or (settings.temperature - AC_TEMP_RANGE.first)
                bytes[4] = POWER_STATE_ACTIVE
                bytes[5] = fanByte(settings.fanSpeed)
                bytes[7] = modeByte(settings.mode)
                bytes[9] = ACTIVE_STATE_FLAG
                bytes[12] = when (action) {
                    AcAction.TEMP_UP, AcAction.FAN -> CMD_TEMP_UP_OR_FAN
                    AcAction.TEMP_DOWN -> CMD_TEMP_DOWN
                    AcAction.MODE -> CMD_MODE
                    AcAction.SWING -> CMD_SWING_SLOT
                    else -> error("Unexpected legacy table action: $action")
                }
            }
            else -> throw IllegalArgumentException("Action $action is not a Protocol 670 legacy table action")
        }
        bytes[13] = checksum(bytes)
        return bytes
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
