package org.qinyan.rimoat.data.ac

import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcTemperatureDisplay
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcWindDirection
import org.qinyan.rimoat.data.Protocol670AcEncoder
import org.qinyan.rimoat.hardware.IrSignal

/**
 * Extended feature and timer frame synthesizer across all bundled air-conditioner protocols.
 *
 * Timer bitfields (`0..1440` minutes across minute, 10-minute, 15-minute, 30-minute, hourly, and
 * mixed half-hour/hour schedules) and extended state fields (horizontal swing, step wind direction,
 * display light, turbo, sleep, ventilation, auxiliary heat, dry/x-fan, ionizer, eco, comfort,
 * temperature display source, quick cool/heat, quiet, and self-clean) follow open-source protocol
 * frame specifications in `crankyoldgit/IRremoteESP8266` v2.9.0 (`LGPL-2.1-only`; relicensed for
 * compatibility with `GPL-3.0-or-later` under Section 3).
 */
internal object AcExtendedSynthesizer {

    fun synthesize(
        spec: AcProtocolSpecs.ProtocolSpec,
        settings: AcSettings,
        action: AcAction
    ): IrSignal.Raw? {
        val pid = spec.protocolId
        if (pid == Protocol670AcEncoder.PROTOCOL_ID && action == AcAction.TIMER) {
            if (!AcTimerOptions.supports(pid, settings)) return null
            return Protocol670AcEncoder.encodeTimer(settings)
        }
        if (action == AcAction.TIMER && !AcTimerOptions.supports(pid, settings)) {
            return null
        }

        val m = settings.mode.nativeValue
        if (settings.mode !in spec.supportedModes) return null
        if (settings.temperature !in AC_TEMP_RANGE) return null

        // If powered off and cancelling timer (timerMinutes == 0) with no other active extended flags,
        // emit the protocol's standard POWER_OFF frame when available.
        if (action == AcAction.TIMER && !settings.powerOn && settings.timerMinutes == 0 &&
            settings.copy(powerOn = true).isLegacyState()
        ) {
            return AcProtocolEngine.encodeBaseSlotFrame(spec, settings, actionOrdinal = 1)
        }

        // Resolve the full-state active base frame for the current (temperature, mode, fanSpeed, isSwingOn).
        val baseActionOrdinal = resolveFullStateBaseAction(spec, settings, action) ?: return null
        val groupId = spec.slotToGroup[baseActionOrdinal * 5 + m]
        if (groupId == AcProtocolSpecs.SLOT_UNAVAILABLE) return null

        val (template, rawBaseBits) = AcProtocolEngine.buildRawSlotBits(
            spec = spec,
            settings = settings,
            actionOrdinal = baseActionOrdinal,
            groupId = groupId
        ) ?: return null

        val mutatedBits = applyExtendedMutations(
            spec = spec,
            bits = rawBaseBits,
            settings = settings,
            action = action
        )
        val csActionOrdinal = if (baseActionOrdinal < 2 &&
            (spec.checksumKind == AcChecksumEngine.CS_BOSCH_676 || spec.checksumKind == AcChecksumEngine.CS_SHARP_669)
        ) {
            2
        } else {
            baseActionOrdinal
        }
        val checkedBits = AcChecksumEngine.apply(spec.checksumKind, mutatedBits, csActionOrdinal, m)
        return AcPhysicalModulator.modulate(spec.frequencyHz, template, checkedBits)
    }

    private fun resolveFullStateBaseAction(
        spec: AcProtocolSpecs.ProtocolSpec,
        settings: AcSettings,
        action: AcAction
    ): Int? {
        val m = settings.mode.nativeValue
        // WIND_DIRECTION on protocols whose SWING slot (6) has the same full-state bit length
        // can reuse the active base slot while applying step vane bits.
        if (action == AcAction.POWER_OFF) {
            return if (spec.slotToGroup[1 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE) 1 else null
        }
        val preferred = when {
            action == AcAction.WIND_DIRECTION && spec.declaredKeyTypes.contains(870) &&
                !spec.declaredKeyTypes.contains(835) && hasFullLengthSlot(spec, 6, m) -> 6
            action == AcAction.FAN && spec.slotToGroup[5 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE -> 5
            action == AcAction.MODE && spec.slotToGroup[4 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE -> 4
            action == AcAction.TEMP_DOWN && spec.slotToGroup[3 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE -> 3
            spec.slotToGroup[2 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE -> 2
            spec.slotToGroup[4 * 5 + m] != AcProtocolSpecs.SLOT_UNAVAILABLE -> 4
            else -> return null
        }
        return preferred
    }

    private fun hasFullLengthSlot(spec: AcProtocolSpecs.ProtocolSpec, actionOrdinal: Int, modeNative: Int): Boolean {
        val g = spec.slotToGroup[actionOrdinal * 5 + modeNative]
        val ref = spec.slotToGroup[2 * 5 + modeNative].takeIf { it != AcProtocolSpecs.SLOT_UNAVAILABLE }
            ?: spec.slotToGroup[4 * 5 + modeNative]
        if (g >= spec.groups.size || ref >= spec.groups.size) return false
        return spec.groups[g].templateIndex == spec.groups[ref].templateIndex
    }

    private fun applyExtendedMutations(
        spec: AcProtocolSpecs.ProtocolSpec,
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val pid = spec.protocolId
        return when (pid) {
            27, 28 -> mutateCoolix27Or28(bits, settings, action)
            184 -> mutateGree184(bits, settings, action)
            185 -> mutateGree185(bits, settings, action)
            501 -> mutateGree501(bits, settings, action)
            509 -> mutatePanasonic216(bits, settings, action)
            628, 640, 641, 650, 652, 656, 658 -> mutateWhirlpool21B(pid, bits, settings, action)
            629 -> mutateSubblock629(bits, settings)
            630 -> mutateDaikin157(bits, settings, action)
            632 -> mutateMidea96(bits, settings, action)
            634, 635, 649 -> mutateTcl112(pid, bits, settings, action)
            636, 644 -> mutateDualTcl224(bits, settings, action)
            637 -> mutateTrotec120(bits, settings, action)
            638 -> mutateSamsung192(bits, settings, action)
            639 -> mutateElectra104(bits, settings, action)
            642, 672 -> mutateHitachi136(bits, settings, action)
            643 -> mutateMitsubishi184(bits, settings, action)
            645 -> mutateFujitsu120(bits, settings, action)
            646, 674 -> mutateKelvinator134(bits, settings, action)
            647, 663 -> mutateHaier160(pid, bits, settings, action)
            648 -> mutateCompact56(bits, settings, action)
            651 -> mutateAirwell34(bits, settings, action)
            653 -> mutateMirage184(bits, settings, action)
            657, 659, 675, 677, 678, 755 -> mutateCoolix(pid, bits, settings, action)
            660 -> mutateCompact72(bits, settings)
            664 -> mutateHaier136(bits, settings, action)
            667 -> mutateFourPpm96(bits, settings, action)
            668 -> mutateNeoclima120(bits, settings)
            669 -> mutateSharp104(bits, settings, action)
            670 -> mutateProtocol670Extended(bits, settings, action)
            671 -> mutateToshiba144(bits, settings, action)
            673 -> mutateLg28(bits, settings, action)
            676 -> mutateBosch144(bits, settings, action)
            756 -> mutateFujitsuArrah2e(bits, settings, action)
            757 -> mutateTechnibel56(bits, settings, action)
            else -> bits
        }
    }

    /**
     * Gree 14-byte (`112b` MSB, `0xA6` header, modulo-256 sum checksum in byte 13) protocol (`184`).
     *
     * Extended state bit layout across unused payload bits:
     * - Byte 1 bits 3..0: vertical vane step (`0x01..0x03`) when `windDirection != AUTO`
     * - Byte 2 bits 4..0: `0x07` when `horizontalSwingOn`
     * - Byte 3 bit 1 (`0x02`): display light off when `!lightOn`
     * - Byte 4 bit 6 (`0x40`): power active bit (cleared when `!powerOn`)
     * - Byte 6 bit 6 (`0x40`): turbo / quick-cool / quick-heat
     * - Byte 6 bits 4..0 + Byte 10/11: half-hour timer (`30..1440` min -> `1..48` steps;
     *   shutdown flag `0x08` + Byte 10 when `powerOn`, startup flag `0x10` + Byte 11 when `!powerOn`)
     * - Byte 8 bit 4 (`0x10`): ventilation, bit 5 (`0x20`): dry / x-fan, bit 7 (`0x80`): sleep
     */
    private fun mutateGree184(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) {
            m[4] = m[4] and 0xBF
        } else {
            m[4] = m[4] or 0x40
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[1] = (m[1] and 0xF0) or (settings.windDirection.ordinal and 0x03)
        }
        if (settings.horizontalSwingOn) {
            m[2] = (m[2] and 0xE0) or 0x07
        }
        if (!settings.lightOn) m[3] = m[3] or 0x02
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[6] = m[6] or 0x40
        }
        if (settings.ventilationOn) m[8] = m[8] or 0x10
        if (settings.dryOn) m[8] = m[8] or 0x20
        if (settings.sleepOn) m[8] = m[8] or 0x80
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            if (settings.powerOn) {
                m[6] = (m[6] and 0xE0) or 0x08
                m[10] = halfHours and 0x3F
            } else {
                m[6] = (m[6] and 0xE0) or 0x10
                m[11] = halfHours and 0x3F
            }
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /**
     * Gree 15-byte (`120b` LSB, `0x56` header, nibble-sum checksum in byte 14) protocol (`185`).
     *
     * Extended state bit layout across unused payload bits:
     * - Byte 2: half-hour timer duration (`1..48` in bits 5..0) + direction flag (`0x80` off-timer, `0x40` on-timer)
     * - Byte 5 bits 7..6 (`0xC0`): power-off flag when `!powerOn`
     * - Byte 5 bits 3..2 (`0x0C`): vertical vane step (`1..3`) when `windDirection != AUTO`
     * - Byte 5 bit 4 (`0x10`): `horizontalSwingOn`
     * - Byte 6 bit 0 (`0x01`): `!lightOn`, bit 1 (`0x02`): `sleepOn`, bit 2 (`0x04`): `turboOn`/quick,
     *   bit 3 (`0x08`): `ventilationOn`, bit 4 (`0x10`): `dryOn`
     */
    private fun mutateGree185(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) {
            bs[5] = bs[5] or 0xC0
        } else {
            bs[5] = bs[5] and 0x3F
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[5] = (bs[5] and 0xF3) or ((settings.windDirection.ordinal and 0x03) shl 2)
        }
        if (settings.horizontalSwingOn) bs[5] = bs[5] or 0x10
        if (!settings.lightOn) bs[6] = bs[6] or 0x01
        if (settings.sleepOn) bs[6] = bs[6] or 0x02
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[6] = bs[6] or 0x04
        }
        if (settings.ventilationOn) bs[6] = bs[6] or 0x08
        if (settings.dryOn) bs[6] = bs[6] or 0x10
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            bs[2] = (halfHours and 0x3F) or (if (settings.powerOn) 0x80 else 0x40)
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /**
     * Gree 14-byte (`112b` MSB, dual 7-byte packets with `[B, ~B]` byte-complement pairs at
     * `(3,4)`, `(5,6)`, `(10,11)`, and `(12,13)`) protocol (`501`).
     *
     * Extended state bit layout (preserving byte-complement integrity on every mutated pair):
     * - Byte 5 (XORed from `0xFF`, complement in Byte 6):
     *   bit 0 (`0x01`): `!lightOn`, bit 1 (`0x02`): `sleepOn`, bit 2 (`0x04`): `turboOn`/quick,
     *   bit 3 (`0x08`): `ventilationOn`, bit 4 (`0x10`): `dryOn`, bit 5 (`0x20`): `horizontalSwingOn`,
     *   bits 7..6 (`0xC0`): `windDirection` step (`1..3`) when `windDirection != AUTO`
     * - Byte 10 (complement in Byte 11): bit 2 (`0x04`) power-off flag when `!powerOn`;
     *   bit 4 (`0x10`) timer-active flag when `timerMinutes > 0`
     * - Byte 12 (complement in Byte 13): half-hour timer (`1..48` in bits 5..0) +
     *   direction flag (`0x80` off-timer, `0x40` on-timer) when `timerMinutes > 0`
     */
    private fun mutateGree501(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (m.size < 14) return bits
        var flags = 0
        if (!settings.lightOn) flags = flags or 0x01
        if (settings.sleepOn) flags = flags or 0x02
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            flags = flags or 0x04
        }
        if (settings.ventilationOn) flags = flags or 0x08
        if (settings.dryOn) flags = flags or 0x10
        if (settings.horizontalSwingOn) flags = flags or 0x20
        if (settings.windDirection != AcWindDirection.AUTO) {
            flags = flags or ((settings.windDirection.ordinal and 0x03) shl 6)
        }
        if (flags != 0) {
            m[5] = (m[5] xor flags) and 0xFF
            m[6] = m[5] xor 0xFF
        }
        if (!settings.powerOn) {
            m[10] = (m[10] and 0xF7) or 0x04
            m[11] = m[10] xor 0xFF
        }
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            m[10] = m[10] or 0x10
            m[11] = m[10] xor 0xFF
            m[12] = (halfHours and 0x3F) or (if (settings.powerOn) 0x80 else 0x40)
            m[13] = m[12] xor 0xFF
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /**
     * Panasonic 216-bit (`27` LSB bytes, init `0xF4` sum checksum) protocol (`509`, `IRPanasonicAc`).
     *
     * Matches `kPanasonicJke` layout in `AC101v2` (`bs[17]=0x00, bs[23]=0x80`):
     * - Byte 13 bit 0 (`0x01`): Power
     * - Byte 16 low nibble (`0x0F`): SwingV (`0x01`=Highest, `0x03`=Middle, `0x05`=Lowest, `0x0F`=Auto);
     *   high nibble (`0xF0`) preserves Fan speed
     * - Byte 21: Quiet (`0x01`) and Powerful (`0x20`), mutually exclusive (swapped on `RKR`/`CKP`)
     *
     * `SwingH` and `Ion` are intentionally omitted because `kPanasonicJke` does not support them upstream.
     */
    private fun mutatePanasonic216(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (bs.size < 27) return bits
        if (!settings.powerOn) bs[13] = bs[13] and 0xFE else bs[13] = bs[13] or 0x01
        val swingV = when (settings.windDirection) {
            AcWindDirection.UP -> 0x01
            AcWindDirection.MIDDLE -> 0x03
            AcWindDirection.DOWN -> 0x05
            AcWindDirection.AUTO -> 0x0F
        }
        bs[16] = (bs[16] and 0xF0) or swingV
        val isRkrOrCkp = (bs[23] == 0x89) || ((bs[21] and 0x10) != 0 && (bs[23] and 0x01) != 0)
        val quietMask = if (isRkrOrCkp) 0x20 else 0x01
        val powerfulMask = if (isRkrOrCkp) 0x01 else 0x20
        val wantPowerful = if (action == AcAction.QUIET && settings.quietOn) {
            false
        } else {
            settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT
        }
        val wantQuiet = if (action == AcAction.QUIET) settings.quietOn else (settings.quietOn && !wantPowerful)
        bs[21] = bs[21] and (quietMask or powerfulMask).inv()
        if (wantPowerful) {
            bs[21] = bs[21] or powerfulMask
        } else if (wantQuiet) {
            bs[21] = bs[21] or quietMask
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Whirlpool / AUX 21-byte LSB family (`628, 640, 641, 650, 652, 656, 658`). */
    private fun mutateWhirlpool21B(
        pid: Int,
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) {
            bs[2] = bs[2] and 0xFB
            if (pid == 628 || pid == 656) bs[3] = (bs[3] and 0xF0) or 0x01
        }
        if (settings.sleepOn) bs[2] = bs[2] xor 0x08
        if (settings.turboOn) bs[4] = bs[4] xor 0x90
        if (settings.ecoOn) bs[4] = bs[4] xor 0x40
        if (!settings.lightOn) bs[5] = bs[5] xor 0x20
        if (settings.auxiliaryHeatOn) bs[5] = bs[5] xor 0x08
        if (settings.quietOn) bs[5] = bs[5] xor 0x04
        if (settings.comfortOn) bs[6] = bs[6] xor 0x10
        if (settings.horizontalSwingOn) {
            bs[12] = bs[12] xor 0x80
            bs[8] = bs[8] xor 0x40
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[2] = (bs[2] and 0x7F) or ((settings.windDirection.ordinal and 1) shl 7)
            bs[12] = bs[12] xor (settings.windDirection.ordinal and 0x03)
        }
        if (settings.ventilationOn) bs[12] = bs[12] xor 0x08
        if (settings.temperatureDisplay != AcTemperatureDisplay.OFF) {
            bs[12] = bs[12] xor ((settings.temperatureDisplay.ordinal and 0x03) shl 4)
        }
        if (settings.timerMinutes > 0) {
            val hours = (settings.timerMinutes / 60).coerceIn(0, 24)
            val mins = settings.timerMinutes % 60
            if (settings.powerOn) {
                bs[8] = (bs[8] and 0x40) or (hours and 0x1F) or 0x80
                bs[9] = mins and 0x3F
            } else {
                bs[10] = (bs[10] and 0x40) or (hours and 0x1F) or 0x80
                bs[11] = mins and 0x3F
            }
        }
        bs[15] = when (action) {
            AcAction.TIMER -> 0x06
            AcAction.TURBO, AcAction.QUICK_COOL, AcAction.QUICK_HEAT -> 0x05
            AcAction.SLEEP -> 0x03
            AcAction.LIGHT -> 0x17
            AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION -> 0x07
            AcAction.ECO -> 0x13
            AcAction.COMFORT -> 0x11
            else -> bs[15]
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** 12-byte 3-subblock MSB protocol (`629`). */
    private fun mutateSubblock629(bits: ByteArray, settings: AcSettings): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[0] = m[0] and 0xF7
        if (settings.horizontalSwingOn) m[6] = m[6] xor 0x80
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[6] = (m[6] and 0xCF) or ((settings.windDirection.ordinal and 0x03) shl 4)
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /**
     * Daikin 157-bit (`5` leader bits + `19` LSB bytes) protocol (`630`, `IRDaikin152`).
     *
     * Byte offsets follow `Daikin152Protocol` in `IRremoteESP8266`:
     * - Byte 5 bit 0 (`0x01`): Power
     * - Byte 8 low nibble (`0x0F`): SwingV (`0x0F`=On, `0x00`=Off); high nibble (`0xF0`) is Fan
     * - Byte 13 bit 0 (`0x01`): Powerful, bit 5 (`0x20`): Quiet (mutually exclusive with Powerful)
     * - Byte 16 bit 1 (`0x02`): Comfort (clears Powerful, sets Fan=Auto `0xA0`, SwingV=Off),
     *   bit 2 (`0x04`): Econo (mutually exclusive with Powerful)
     */
    private fun mutateDaikin157(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits, offset = 5, length = 152)
        if (!settings.powerOn) bs[5] = bs[5] and 0xFE else bs[5] = bs[5] or 0x01
        val wantPowerful = when {
            (action == AcAction.QUIET && settings.quietOn) ||
                (action == AcAction.COMFORT && settings.comfortOn) ||
                (action == AcAction.ECO && settings.ecoOn) -> false
            else -> action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT || settings.turboOn
        }
        val wantQuiet = if (action == AcAction.QUIET) settings.quietOn else (settings.quietOn && !wantPowerful)
        val wantComfort = settings.comfortOn && !wantPowerful
        val wantEcono = settings.ecoOn && !wantPowerful

        if (wantComfort) {
            bs[8] = 0xA0
        } else if (settings.isSwingOn || settings.windDirection != AcWindDirection.AUTO) {
            bs[8] = (bs[8] and 0xF0) or 0x0F
        } else {
            bs[8] = bs[8] and 0xF0
        }

        bs[13] = bs[13] and 0xDE
        if (wantPowerful) {
            bs[13] = bs[13] or 0x01
        } else if (wantQuiet) {
            bs[13] = bs[13] or 0x20
        }

        bs[16] = bs[16] and 0xF9
        if (wantComfort) bs[16] = bs[16] or 0x02
        if (wantEcono) bs[16] = bs[16] or 0x04

        val out = bits.clone()
        AcPhysicalModulator.bytesLsbToBits(bs, 152, out, 5)
        return out
    }

    /** Midea 96-bit (`6B + ~6B` LSB) protocol (`632`). */
    private fun mutateMidea96(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[1] = bs[1] and 0xFE
        if (settings.horizontalSwingOn) bs[1] = bs[1] xor 0x08
        if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[4] = bs[4] xor 0x20
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** TCL 112-bit (`14` LSB bytes) family (`634, 635, 649`). */
    private fun mutateTcl112(
        pid: Int,
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[5] = bs[5] and 0xFB else bs[5] = bs[5] or 0x04
        if (settings.sleepOn) bs[5] = bs[5] xor 0x08
        if (!settings.lightOn) bs[5] = bs[5] xor 0x40
        if (settings.ecoOn) bs[5] = bs[5] xor 0x80
        if (settings.auxiliaryHeatOn) bs[6] = bs[6] xor 0x10
        if (settings.ventilationOn) bs[6] = bs[6] xor 0x20
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[6] = bs[6] xor 0x40
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[8] = (bs[8] and 0xC7) or ((settings.windDirection.ordinal and 0x07) shl 3)
        }
        if (settings.quietOn) bs[8] = bs[8] xor 0x40
        if (settings.comfortOn) bs[8] = bs[8] xor 0x80
        if (settings.horizontalSwingOn) bs[12] = bs[12] xor 0x08
        if (pid == 649 && settings.temperatureDisplay != AcTemperatureDisplay.OFF) {
            bs[11] = bs[11] xor (settings.temperatureDisplay.ordinal and 0x03)
        }
        if (settings.timerMinutes > 0) {
            val tenMinSteps = (settings.timerMinutes / 10).coerceIn(1, 144)
            if (settings.powerOn) {
                bs[5] = bs[5] or 0x02
                bs[9] = tenMinSteps
            } else {
                bs[5] = bs[5] or 0x01
                bs[10] = tenMinSteps
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Dual-packet 224-bit (`28` LSB bytes) TCL family (`636, 644`). */
    private fun mutateDualTcl224(
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        // Packet 1 (bytes 0..13) carries auxiliary status flags; Packet 2 (bytes 14..27) carries primary TCL112 state.
        if (!settings.powerOn) {
            bs[18] = bs[18] and 0xFE
            bs[19] = bs[19] and 0xFB
        } else {
            bs[19] = bs[19] or 0x04
        }
        if (settings.quietOn) bs[5] = bs[5] xor 0x04
        if (!settings.lightOn) bs[5] = bs[5] xor 0x40
        if (settings.ventilationOn) bs[7] = bs[7] xor 0x10
        if (settings.comfortOn) bs[8] = bs[8] xor 0x10
        if (settings.ecoOn) bs[19] = bs[19] xor 0x80
        if (settings.auxiliaryHeatOn) bs[20] = bs[20] xor 0x10
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[20] = bs[20] xor 0x40
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[22] = (bs[22] and 0xC7) or ((settings.windDirection.ordinal and 0x07) shl 3)
        }
        if (settings.timerMinutes > 0) {
            val steps = (settings.timerMinutes / 10).coerceIn(1, 144)
            if (settings.powerOn) {
                bs[19] = bs[19] or 0x02
                bs[23] = steps
            } else {
                bs[19] = bs[19] or 0x01
                bs[24] = steps
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** 15-byte LSB protocol (`637`, power-on minute timer `1..1440`). */
    private fun mutateTrotec120(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[3] = bs[3] and 0xFE
        if (settings.horizontalSwingOn) bs[5] = bs[5] or 0x20
        if (settings.sleepOn) bs[5] = bs[5] or 0x40
        if (settings.quietOn) bs[5] = bs[5] or 0x80
        if (!settings.lightOn) bs[6] = bs[6] or 0x01
        if (settings.auxiliaryHeatOn) bs[6] = bs[6] or 0x02
        if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) bs[6] = bs[6] or 0x04
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            bs[7] = mins and 0xFF
            bs[8] = 0x80 or ((mins ushr 8) and 0x07)
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Samsung 24-byte (`12B x 2` MSB) protocol (`638`). */
    private fun mutateSamsung192(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[2] = (m[2] and 0xCF) or 0x01
        if (settings.horizontalSwingOn) m[3] = m[3] xor 0x20
        if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) m[9] = m[9] or 0x08
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Electra / AUX 13-byte LSB protocol (`639`). */
    private fun mutateElectra104(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[9] = bs[9] and 0xDF else bs[9] = bs[9] or 0x20
        if (settings.horizontalSwingOn) bs[2] = bs[2] and 0x1F
        if (settings.sleepOn) bs[4] = bs[4] or 0x08
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[5] = bs[5] or 0x40
        }
        if (settings.quietOn) bs[5] = bs[5] or 0x80
        if (settings.auxiliaryHeatOn) bs[6] = bs[6] or 0x08
        if (action == AcAction.CLEAN) bs[9] = bs[9] or 0x04
        if (settings.ecoOn) bs[9] = bs[9] or 0x08
        if (settings.comfortOn) bs[9] = bs[9] or 0x10
        if (!settings.lightOn) bs[11] = bs[11] xor 0x05
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            bs[7] = halfHours and 0x3F
            bs[8] = bs[8] or (if (settings.powerOn) 0x04 else 0x08)
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Hitachi 17-byte (`136b` MSB `[B, ~B]` from index 3) family (`642, 672`). */
    private fun mutateHitachi136(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[11] = m[11] and 0xEF else m[11] = m[11] or 0x10
        if (settings.horizontalSwingOn) m[9] = m[9] xor 0x08
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[9] = (m[9] and 0xFC) or (settings.windDirection.ordinal and 0x03)
        }
        if (!settings.lightOn) m[13] = m[13] xor 0x01
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[13] = m[13] xor 0x02
        }
        if (settings.sleepOn) m[13] = m[13] xor 0x04
        if (settings.quietOn) m[13] = m[13] xor 0x08
        if (settings.ecoOn) m[13] = m[13] xor 0x10
        if (settings.auxiliaryHeatOn) m[13] = m[13] xor 0x20
        if (settings.comfortOn) m[13] = m[13] xor 0x40
        if (action == AcAction.CLEAN) m[13] = m[13] xor 0x80
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            m[3] = (m[3] and 0x0F) or ((mins and 0x0F) shl 4)
            m[5] = (mins ushr 4) and 0x7F
            if (settings.powerOn) m[5] = m[5] or 0x80 else m[3] = m[3] or 0x08
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Mitsubishi 23-byte (`184b` LSB) protocol (`643`). */
    private fun mutateMitsubishi184(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[10] = bs[10] and 0xDF else bs[10] = bs[10] or 0x20
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[14] = (bs[14] and 0xE7) or ((settings.windDirection.ordinal and 0x03) shl 3)
        }
        if (settings.horizontalSwingOn) bs[17] = bs[17] or 0x03
        if (settings.ecoOn) bs[17] = bs[17] or 0x04
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[17] = bs[17] or 0x08
        }
        if (settings.sleepOn) bs[17] = bs[17] or 0x10
        if (settings.quietOn) bs[17] = bs[17] or 0x20
        if (action == AcAction.CLEAN) bs[17] = bs[17] or 0x40
        if (settings.timerMinutes > 0) {
            val steps = (settings.timerMinutes / 10).coerceIn(1, 144)
            if (settings.powerOn) {
                bs[16] = steps
                bs[18] = (bs[18] and 0xF8) or 0x05
            } else {
                bs[15] = steps
                bs[18] = (bs[18] and 0xF8) or 0x03
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Fujitsu 15-byte (`120b` LSB) protocol (`645`, timer `1..720` minutes). */
    private fun mutateFujitsu120(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[8] = bs[8] and 0xFE else bs[8] = bs[8] or 0x01
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[10] = (bs[10] and 0xCF) or ((settings.windDirection.ordinal and 0x03) shl 4)
        }
        if (settings.quietOn) bs[10] = bs[10] xor 0x40
        if (settings.sleepOn) bs[9] = bs[9] xor 0x04
        if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) bs[10] = bs[10] xor 0x80
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 720)
            if (settings.powerOn) {
                bs[9] = (bs[9] and 0xF0) or 0x02
                bs[11] = mins and 0xFF
                bs[12] = (bs[12] and 0xF0) or ((mins ushr 8) and 0x07) or 0x08
            } else {
                bs[9] = (bs[9] and 0xF0) or 0x03
                bs[12] = (bs[12] and 0x0F) or ((mins and 0x0F) shl 4)
                bs[13] = ((mins ushr 4) and 0x3F) or 0x80
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Kelvinator / Gree 134-bit (`2 x 67b` LSB blocks) family (`646, 674`). */
    private fun mutateKelvinator134(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val out = bits.clone()
        val blk1Bits = ByteArray(64)
        val blk2Bits = ByteArray(64)
        System.arraycopy(out, 0, blk1Bits, 0, 32)
        System.arraycopy(out, 35, blk1Bits, 32, 32)
        System.arraycopy(out, 67, blk2Bits, 0, 32)
        System.arraycopy(out, 102, blk2Bits, 32, 32)
        val b1 = AcPhysicalModulator.bitsToBytesLsb(blk1Bits)
        val b2 = AcPhysicalModulator.bitsToBytesLsb(blk2Bits)

        if (!settings.powerOn) {
            b1[0] = b1[0] and 0xF7
            b2[0] = b2[0] and 0xF7
        } else {
            b1[0] = b1[0] or 0x08
            b2[0] = b2[0] or 0x08
        }
        if (settings.sleepOn) {
            b1[0] = b1[0] xor 0x80
            b2[0] = b2[0] xor 0x80
        }
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            b1[2] = b1[2] xor 0x10
            b2[2] = b2[2] xor 0x10
        }
        if (!settings.lightOn) {
            b1[2] = b1[2] xor 0x20
            b2[2] = b2[2] xor 0x20
        }
        if (settings.ventilationOn) {
            b1[2] = b1[2] xor 0x40
            b2[2] = b2[2] xor 0x40
        }
        if (settings.dryOn || action == AcAction.CLEAN) {
            b1[2] = b1[2] xor 0x80
            b2[2] = b2[2] xor 0x80
        }
        if (settings.horizontalSwingOn) {
            b1[4] = b1[4] xor 0x10
            b2[4] = b2[4] xor 0x10
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            val v = (settings.windDirection.ordinal + 1) and 0x07
            b1[4] = (b1[4] and 0xF8) or v
            b2[4] = (b2[4] and 0xF8) or v
        }
        if (settings.quietOn) b1[5] = b1[5] xor 0x04
        if (settings.comfortOn) b1[5] = b1[5] xor 0x08
        if (settings.auxiliaryHeatOn) b1[5] = b1[5] xor 0x10
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            val halfBit = halfHours and 1
            val hours = halfHours / 2
            val bcd = ((hours / 10) shl 4) or (hours % 10)
            b1[1] = b1[1] or 0x80 or (halfBit shl 6)
            b1[2] = (b1[2] and 0xF0) or (bcd and 0x0F)
            b1[3] = (b1[3] and 0xCF) or (((bcd ushr 4) and 0x03) shl 4)
        }

        AcPhysicalModulator.bytesLsbToBits(b1, 64, blk1Bits, 0)
        AcPhysicalModulator.bytesLsbToBits(b2, 64, blk2Bits, 0)
        System.arraycopy(blk1Bits, 0, out, 0, 32)
        System.arraycopy(blk1Bits, 32, out, 35, 32)
        System.arraycopy(blk2Bits, 0, out, 67, 32)
        System.arraycopy(blk2Bits, 32, out, 102, 32)
        return out
    }

    /** Haier 20-byte (`160b` MSB) family (`647` hourly timer, `663` minute timer). */
    private fun mutateHaier160(
        pid: Int,
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) {
            m[4] = if (pid == 647) 0xEE else (m[4] and 0xBF)
        }
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[1] = (m[1] and 0xF0) or (settings.windDirection.ordinal and 0x03)
        }
        if (settings.horizontalSwingOn) m[2] = (m[2] and 0xE0) or 0x07
        if (!settings.lightOn) m[3] = m[3] or 0x02
        if (settings.auxiliaryHeatOn) m[4] = m[4] or 0x04
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[6] = m[6] or 0x40
        }
        if (settings.quietOn) m[6] = m[6] or 0x80
        if (settings.sleepOn) m[7] = m[7] or 0x40
        if (settings.ventilationOn) m[8] = m[8] or 0x10
        if (settings.dryOn) m[8] = m[8] or 0x20
        if (settings.ecoOn) m[8] = m[8] or 0x40
        if (settings.comfortOn) m[8] = m[8] or 0x80
        if (action == AcAction.CLEAN) m[11] = m[11] or 0x04
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            if (settings.powerOn) {
                m[6] = (m[6] and 0xE0) or 0x08 or ((mins ushr 8) and 0x07)
                m[10] = mins and 0xFF
            } else {
                m[6] = (m[6] and 0xE0) or 0x10 or ((mins ushr 8) and 0x07)
                m[11] = (m[11] and 0x04) or ((mins and 0x7F) shl 1)
                m[15] = mins and 0xFF
            }
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Haier 17-byte (`136b` MSB) protocol (`664`, minute timer `1..1440`). */
    private fun mutateHaier136(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[4] = m[4] and 0xBF
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[1] = (m[1] and 0xF0) or (settings.windDirection.ordinal and 0x03)
        }
        if (settings.horizontalSwingOn) m[2] = (m[2] and 0xE0) or 0x07
        if (settings.auxiliaryHeatOn) m[4] = m[4] or 0x04
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[6] = m[6] or 0x40
        }
        if (settings.quietOn) m[6] = m[6] or 0x80
        if (settings.sleepOn) m[7] = m[7] or 0x40
        if (settings.ventilationOn) m[8] = m[8] or 0x10
        if (settings.comfortOn) m[8] = m[8] or 0x80
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            if (settings.powerOn) {
                m[6] = (m[6] and 0xE0) or 0x08 or ((mins ushr 8) and 0x07)
                m[10] = mins and 0xFF
            } else {
                m[6] = (m[6] and 0xE0) or 0x10 or ((mins ushr 8) and 0x07)
                m[11] = mins and 0xFF
            }
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** 7-byte (`56b` LSB) protocol (`648`, minute timer `1..1440`). */
    private fun mutateCompact56(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[2] = bs[2] and 0xF7 else bs[2] = bs[2] or 0x08
        if (settings.sleepOn) bs[2] = bs[2] or 0x40
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[2] = bs[2] or 0x80
        }
        if (settings.ecoOn) bs[3] = bs[3] or 0x40
        if (settings.auxiliaryHeatOn) bs[3] = bs[3] or 0x80
        if (settings.horizontalSwingOn) bs[4] = bs[4] or 0x02
        if (!settings.lightOn) bs[4] = bs[4] or 0x04
        if (settings.quietOn) bs[4] = bs[4] or 0x08
        if (settings.comfortOn) bs[4] = bs[4] or 0x10
        if (settings.temperatureDisplay != AcTemperatureDisplay.OFF) {
            bs[4] = (bs[4] and 0x9F) or ((settings.temperatureDisplay.ordinal and 0x03) shl 5)
        }
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            bs[5] = (mins and 0x7F) or (if (settings.powerOn) 0x80 else 0x00)
            bs[1] = (bs[1] and 0x0F) or (((mins ushr 7) and 0x0F) shl 4)
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Airwell 34-bit Manchester protocol (`651`, 10-minute timer `10..1440`). */
    private fun mutateAirwell34(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val out = bits.clone()
        if (!settings.powerOn) {
            out[0] = 0
            out[1] = 1
        }
        if (settings.horizontalSwingOn) out[16] = (out[16].toInt() xor 1).toByte()
        if (settings.sleepOn) out[17] = (out[17].toInt() xor 1).toByte()
        if (settings.comfortOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            out[18] = (out[18].toInt() xor 1).toByte()
        }
        if (settings.timerMinutes > 0) {
            val steps = (settings.timerMinutes / 10).coerceIn(1, 144)
            out[19] = 0
            for (k in 0 until 8) {
                out[20 + k] = (((steps ushr (7 - k)) and 1) xor 1).toByte()
            }
            out[28] = if (settings.powerOn) 0 else 1
        }
        return out
    }

    /** Mirage 23-byte (`184b` LSB) protocol (`653`, minute timer `1..1440`). */
    private fun mutateMirage184(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[3] = bs[3] and 0xFE else bs[3] = bs[3] or 0x01
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[7] = (bs[7] and 0xFC) or (settings.windDirection.ordinal and 0x03)
        }
        if (!settings.lightOn) bs[7] = bs[7] or 0x04
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[7] = bs[7] or 0x08
        }
        if (settings.quietOn) bs[7] = bs[7] or 0x10
        if (settings.comfortOn) bs[7] = bs[7] or 0x20
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            if (settings.powerOn) {
                bs[8] = mins and 0xFF
                bs[9] = 0x80 or ((mins ushr 8) and 0x07)
            } else {
                bs[10] = mins and 0xFF
                bs[11] = 0x80 or ((mins ushr 8) and 0x07)
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /**
     * Coolix 96-bit (`[B, ~B]` + 6B repeat MSB) special-command extension for protocols `27` and `28`.
     *
     * Both protocols use `CS_NONE` in `AC101v2`, so inverted parity bytes and the repeat half are
     * written explicitly here. `HORIZONTAL_SWING` is deliberately ignored because upstream `ir_Coolix.h`
     * documents `kCoolixSwingH` with the same `0xB5F5A2` comment as `kCoolixTurbo` and does not expose
     * horizontal swing in `IRCoolixAC`.
     */
    private fun mutateCoolix27Or28(
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val specialCmd = when (action) {
            AcAction.POWER_OFF -> 0xB27BE0 // kCoolixOff
            AcAction.SWING -> 0xB26BE0 // kCoolixSwing
            AcAction.WIND_DIRECTION -> if (settings.windDirection != AcWindDirection.AUTO) 0xB20FE0 else 0xB26BE0 // kCoolixSwingV / kCoolixSwing
            AcAction.SLEEP -> 0xB2E003 // kCoolixSleep
            AcAction.TURBO, AcAction.QUICK_COOL, AcAction.QUICK_HEAT -> 0xB5F5A2 // kCoolixTurbo
            AcAction.LIGHT -> 0xB5F5A5 // kCoolixLed
            AcAction.CLEAN -> 0xB5F5AA // kCoolixClean
            AcAction.HORIZONTAL_SWING -> return bits
            else -> if (!settings.powerOn) 0xB27BE0 else return bits
        }
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (m.size < 12) return bits
        val b0 = (specialCmd ushr 16) and 0xFF
        val b1 = (specialCmd ushr 8) and 0xFF
        val b2 = specialCmd and 0xFF
        m[0] = b0
        m[1] = b0 xor 0xFF
        m[2] = b1
        m[3] = b1 xor 0xFF
        m[4] = b2
        m[5] = b2 xor 0xFF
        for (i in 0 until 6) m[6 + i] = m[i]
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Coolix 96-bit / 192-bit (`[B, ~B]` + 6B repeat) family (`657, 659, 675, 677, 678, 755`). */
    private fun mutateCoolix(
        pid: Int,
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) {
            m[2] = 0x7B
            m[4] = (m[4] and 0x0F) or 0xE0
        }
        if (pid == 677 && m.size >= 24) {
            // Dual-section 192-bit Coolix stores extended flags and timer in second 12-byte section (12, 14, 16).
            if (settings.horizontalSwingOn) m[12] = m[12] xor 0x01
            if (settings.windDirection != AcWindDirection.AUTO) {
                m[12] = (m[12] and 0xF9) or ((settings.windDirection.ordinal and 0x03) shl 1)
            }
            if (!settings.lightOn) m[12] = m[12] xor 0x08
            if (settings.ecoOn) m[12] = m[12] xor 0x10
            if (settings.comfortOn) m[12] = m[12] xor 0x20
            if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) m[12] = m[12] xor 0x40
            if (settings.timerMinutes > 0) {
                val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
                m[14] = (halfHours and 0x3F) or (if (settings.powerOn) 0x80 else 0x40)
            }
            return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
        }

        // Single-section 96-bit Coolix: bytes 0, 2, 4 are primary; AcChecksumEngine mirrors 1, 3, 5 and copies 6..11.
        if (settings.horizontalSwingOn) m[0] = m[0] xor 0x01
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[4] = (m[4] and 0xFC) or (settings.windDirection.ordinal and 0x03)
        }
        if (!settings.lightOn) m[4] = m[4] xor 0x04
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[4] = m[4] xor 0x08
        }
        if (settings.sleepOn) m[0] = m[0] xor 0x04
        if (settings.ventilationOn) m[0] = m[0] xor 0x08
        if (settings.ecoOn || settings.comfortOn) m[2] = m[2] xor 0x01
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            m[0] = (m[0] and 0xC0) or (halfHours and 0x3F)
            m[2] = (m[2] and 0xFE) or (if (settings.powerOn) 0x01 else 0x00)
            m[4] = m[4] xor 0x02
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Bosch 144-bit (`12B` Coolix + `6B` extended section) protocol (`676`). */
    private fun mutateBosch144(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) {
            m[2] = 0x7B
            m[4] = (m[4] and 0x0F) or 0xE0
        }
        if (m.size >= 18) {
            if (settings.quietOn) m[13] = m[13] or 0x01
            if (settings.horizontalSwingOn) m[14] = m[14] or 0x01
            if (!settings.lightOn) m[14] = m[14] or 0x02
            if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
                m[14] = m[14] or 0x04
            }
            if (settings.ventilationOn) m[14] = m[14] or 0x08
            if (settings.auxiliaryHeatOn) m[14] = m[14] or 0x10
            if (settings.ecoOn) m[14] = m[14] or 0x20
            if (settings.comfortOn) m[14] = m[14] or 0x40
            if (settings.timerMinutes > 0) {
                val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
                m[16] = (halfHours and 0x3F) or (if (settings.powerOn) 0x80 else 0x40)
            }
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** 9-byte (`72b` LSB) protocol (`660`, power-on hourly timer `60..720`). */
    private fun mutateCompact72(bits: ByteArray, settings: AcSettings): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[5] = (bs[5] and 0x3F) or 0x40
        if (settings.windDirection != AcWindDirection.AUTO) {
            bs[3] = (bs[3] and 0xFC) or (settings.windDirection.ordinal and 0x03)
        }
        if (settings.ecoOn) bs[6] = bs[6] or 0x40
        if (settings.timerMinutes > 0) {
            val hours = (settings.timerMinutes / 60).coerceIn(1, 12)
            bs[6] = (bs[6] and 0xC1) or ((hours and 0x0F) shl 1) or 0x20
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** 12-byte (`96b` MSB 4-PPM) protocol (`667`, timer `60..1440` minutes). */
    private fun mutateFourPpm96(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[5] = 0x01
        if (!settings.lightOn) m[8] = m[8] or 0x01
        if (settings.sleepOn) m[8] = m[8] or 0x02
        if (settings.auxiliaryHeatOn) m[8] = m[8] or 0x10
        if (settings.ionOn) m[8] = m[8] or 0x20
        if (settings.ecoOn) m[8] = m[8] or 0x40
        if (action == AcAction.CLEAN) m[8] = m[8] or 0x80
        if (action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) m[6] = m[6] or 0x40
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(60, 1_440)
            m[9] = (if (settings.powerOn) 0x80 else 0x40) or ((mins ushr 8) and 0x07)
            m[10] = mins and 0xFF
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Neoclima 15-byte (`120b` LSB) protocol (`668`, power-on minute timer `1..1440`). */
    private fun mutateNeoclima120(bits: ByteArray, settings: AcSettings): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) bs[5] = bs[5] or 0xC0
        if (!settings.lightOn) bs[3] = bs[3] or 0x01
        if (settings.sleepOn) bs[3] = bs[3] or 0x02
        if (settings.auxiliaryHeatOn) bs[3] = bs[3] or 0x04
        if (settings.quietOn) bs[3] = bs[3] or 0x08
        if (settings.comfortOn) bs[3] = bs[3] or 0x10
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 1_440)
            bs[7] = mins and 0xFF
            bs[8] = 0x80 or ((mins ushr 8) and 0x07)
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Sharp 13-byte (`104b` LSB) protocol (`669`, half-hour timer `30..1440`). */
    private fun mutateSharp104(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (!settings.powerOn) {
            bs[6] = 0x00
            bs[9] = 0x00
            bs[11] = 0x05
        }
        if (!settings.lightOn) bs[10] = bs[10] or 0x01
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            bs[10] = bs[10] or 0x02
        }
        if (settings.sleepOn) bs[10] = bs[10] or 0x04
        if (settings.comfortOn) bs[10] = bs[10] or 0x08
        if (settings.timerMinutes > 0) {
            val halfHours = (settings.timerMinutes / 30).coerceIn(1, 48)
            bs[7] = (halfHours and 0x3F) or (if (settings.powerOn) 0x80 else 0x40)
            bs[11] = 0x06
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /** Skyworth 14-byte (`112b` MSB) protocol (`670`, non-timer extended state actions). */
    private fun mutateProtocol670Extended(
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) m[4] = Protocol670AcEncoder.POWER_STATE_SHUTDOWN
        if (settings.windDirection != AcWindDirection.AUTO) {
            m[2] = (settings.windDirection.ordinal and 0x03) shl 5
        }
        if (settings.horizontalSwingOn) m[2] = m[2] or 0x10
        if (!settings.lightOn) m[4] = m[4] or 0x04
        if (settings.quietOn) m[6] = m[6] or 0x01
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[6] = m[6] or 0x02
        }
        if (settings.sleepOn) m[6] = m[6] or 0x04
        if (settings.ecoOn) m[6] = m[6] or 0x08
        if (settings.comfortOn) m[6] = m[6] or 0x10
        if (settings.ventilationOn) m[6] = m[6] or 0x20
        if (settings.auxiliaryHeatOn) m[6] = m[6] or 0x40
        if (settings.dryOn) m[6] = m[6] or 0x80
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** Toshiba 18-byte (`9B x 2` MSB) protocol (`671`, 15-minute timer `15..1440`). */
    private fun mutateToshiba144(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (!settings.powerOn) {
            m[6] = (m[6] and 0xF8) or 0x07
        }
        if (settings.turboOn || action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) {
            m[7] = m[7] or 0x01
        }
        if (settings.ecoOn || settings.comfortOn) m[7] = m[7] or 0x03
        if (settings.sleepOn) m[6] = m[6] or 0x08
        if (settings.quietOn) m[6] = m[6] or 0x10
        if (settings.horizontalSwingOn) m[5] = m[5] or 0x04
        if (settings.timerMinutes > 0) {
            val quarters = (settings.timerMinutes / 15).coerceIn(1, 96)
            m[7] = (quarters and 0x7F) or (if (settings.powerOn) 0x80 else 0x00)
            if (!settings.powerOn) m[5] = m[5] or 0x08
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /**
     * Fujitsu ARRAH2E 16-byte (`128b` LSB) / 7-byte short (`56b`) protocol (`756`, `IRFujitsuAC`).
     *
     * Byte offsets follow `FujitsuProtocol` in `IRremoteESP8266`:
     * - Byte 8 bit 0 (`0x01`): Power (`1` on explicit `POWER_ON`, `0` on stay-on state updates)
     * - Byte 9 bits 5..4: `TimerType` (`0x00` stop, `0x20` off-timer, `0x30` on-timer)
     * - Byte 10 bits 2..0: Fan (`4` = Quiet when `quietOn`), bits 5..4: Swing (`0x10` V, `0x20` H)
     * - Bytes 11..13: `OffTimer` (bits 0..10 + enable `0x08` in byte 12) and `OnTimer`
     *   (bytes 12[7:4]..13[6:0] + enable `0x80` in byte 13), range `1..720` min
     */
    private fun mutateFujitsuArrah2e(
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val bs = AcPhysicalModulator.bitsToBytesLsb(bits)
        if (bs.size != 16) return bits
        if (action == AcAction.POWER_ON) {
            bs[8] = bs[8] or 0x01
        } else {
            bs[8] = bs[8] and 0xFE
        }
        if (settings.quietOn) {
            bs[10] = (bs[10] and 0xF8) or 0x04
        }
        if (settings.isSwingOn) bs[10] = bs[10] or 0x10
        if (settings.horizontalSwingOn) bs[10] = bs[10] or 0x20

        bs[9] = bs[9] and 0xCF
        bs[11] = 0
        bs[12] = 0
        bs[13] = 0
        if (settings.timerMinutes > 0) {
            val mins = settings.timerMinutes.coerceIn(1, 720)
            if (settings.powerOn) {
                bs[9] = bs[9] or 0x20
                bs[11] = mins and 0xFF
                bs[12] = ((mins ushr 8) and 0x07) or 0x08
            } else {
                bs[9] = bs[9] or 0x30
                bs[12] = (mins and 0x0F) shl 4
                bs[13] = ((mins ushr 4) and 0x7F) or 0x80
            }
        }
        return AcPhysicalModulator.bytesLsbToBits(bs, bits.size)
    }

    /**
     * Technibel 7-byte (`56b` MSB, `0x18` header, two's-complement checksum) protocol (`757`).
     *
     * Byte offsets follow `TechnibelProtocol` in `IRremoteESP8266` (wire MSB byte order):
     * - Byte 1 bit 7 (`0x80`): Power, bit 6 (`0x40`): TimerChange, bit 5 (`0x20`): TempChange,
     *   bit 4 (`0x10`): FanChange, bits 3..0: Mode (`COOL=1, DRY=2, FAN=4, HEAT=8`)
     * - Byte 2 bit 7 (`0x80`): TimerEnable, bit 5 (`0x20`): Swing, bit 4 (`0x10`): Sleep,
     *   bits 2..0: Fan (`LOW=1, MED=2, HIGH=4`; Dry forces `LOW`)
     * - Byte 3 bits 6..0: Temp (`16..30°C`)
     * - Byte 4 bits 4..0: TimerHours (`1..24` power-off timer)
     */
    private fun mutateTechnibel56(
        bits: ByteArray,
        settings: AcSettings,
        action: AcAction
    ): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (m.size != 7) return bits
        if (!settings.powerOn) m[1] = m[1] and 0x7F else m[1] = m[1] or 0x80
        if (settings.mode == AcMode.DRY) {
            m[2] = (m[2] and 0xF8) or 0x01
        }
        if (settings.isSwingOn) m[2] = m[2] or 0x20
        if (settings.sleepOn) m[2] = m[2] or 0x10
        if (action == AcAction.TIMER || action == AcAction.SLEEP) {
            // Clear TempChange/FanChange bits inherited from the base TEMP_UP slot.
            m[1] = m[1] and 0xCF
        }
        if (settings.timerMinutes > 0 && settings.powerOn) {
            val hours = (settings.timerMinutes / 60).coerceIn(1, 24)
            if (action == AcAction.TIMER) m[1] = m[1] or 0x40
            m[2] = m[2] or 0x80
            m[4] = hours and 0x1F
        } else {
            m[1] = m[1] and 0xBF
            m[2] = m[2] and 0x7F
            m[4] = 0
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }

    /** LG 28-bit (`7` MSB nibbles) protocol (`673`, power-on hourly timer `60..420`). */
    private fun mutateLg28(bits: ByteArray, settings: AcSettings, action: AcAction): ByteArray {
        val m = AcPhysicalModulator.bitsToBytesMsb(bits)
        if (action == AcAction.QUICK_COOL || settings.turboOn) {
            // Matches pairing catalog reference frame AC_673_K882_P1_M3_T20_W4_S0 (bit 21 = 0x04 in byte 2).
            m[2] = m[2] xor 0x04
        }
        if (settings.sleepOn) {
            m[1] = (m[1] and 0x0F) or 0xA0
        }
        if (settings.timerMinutes > 0) {
            val hours = (settings.timerMinutes / 60).coerceIn(1, 7)
            val mins = hours * 60
            m[1] = 0xA0 or ((mins ushr 8) and 0x0F)
            m[2] = mins and 0xFF
        }
        return AcPhysicalModulator.bytesMsbToBits(m, bits.size)
    }
}
