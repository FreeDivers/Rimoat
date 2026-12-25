package org.qinyan.rimoat.data.ac

import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcFanSpeed
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.IrSignalEnvelopeMatcher
import org.qinyan.rimoat.data.NormalizedPulseEnvelope
import org.qinyan.rimoat.hardware.IrSignal

/**
 * Pure-Kotlin parametric encoding, capability resolution, temperature-invariance detection, and
 * raw waveform capture matching engine for all 101 bundled air-conditioner protocols.
 */
@androidx.annotation.VisibleForTesting
object AcProtocolEngine {

    private class ProtocolEnvelopeEntry(
        val protocolId: Int,
        val envelope: NormalizedPulseEnvelope
    )

    private val envelopeIndexByPulseCount: Map<Int, List<ProtocolEnvelopeEntry>> by lazy {
        buildEnvelopeIndex()
    }

    val allProtocolIds: IntArray
        get() = AcProtocolSpecs.allProtocolIds

    fun hasProtocol(protocolId: Int): Boolean = AcProtocolSpecs.get(protocolId) != null

    fun protocolForRemote(sourceRemoteId: String): Int? =
        AcProtocolSpecs.remoteToProtocolMap[sourceRemoteId]

    fun remoteIdsForProtocol(protocolId: Int): List<String> =
        AcProtocolSpecs.remotesByProtocolMap[protocolId].orEmpty()

    fun supportedModes(protocolId: Int): List<AcMode>? =
        AcProtocolSpecs.get(protocolId)?.supportedModes

    fun declaredKeyTypes(protocolId: Int): Set<Int>? =
        AcProtocolSpecs.get(protocolId)?.declaredKeyTypes

    fun availableActions(protocolId: Int, declaredKeysOverride: Set<Int>? = null): Set<AcAction> {
        val keys = declaredKeysOverride ?: AcProtocolSpecs.get(protocolId)?.declaredKeyTypes ?: return emptySet()
        if (keys.isEmpty()) return emptySet()
        return AcAction.entries.filterTo(LinkedHashSet()) { action ->
            action.keyType in keys &&
                (action != AcAction.TIMER || AcTimerOptions.forProtocol(protocolId).isNotEmpty())
        }
    }

    fun validateSettingsBounds(settings: AcSettings) {
        require(settings.temperature in AC_TEMP_RANGE) {
            "Temperature ${settings.temperature} outside supported state bounds $AC_TEMP_RANGE"
        }
        require(settings.timerMinutes in 0..1_440) {
            "Timer duration ${settings.timerMinutes} outside 0..1440"
        }
    }

    fun restoreActionForPowerOn(mode: AcMode): AcAction =
        if (mode == AcMode.COOL || mode == AcMode.HEAT) AcAction.TEMP_UP else AcAction.MODE

    fun isTemperatureInvariant(
        protocolId: Int,
        settings: AcSettings,
        action: AcAction
    ): Boolean {
        if (action != AcAction.TEMP_UP && action != AcAction.TEMP_DOWN) return false
        val spec = AcProtocolSpecs.get(protocolId) ?: return false
        if (settings.mode !in spec.supportedModes) return false
        if (settings.temperature !in AC_TEMP_RANGE) return false

        if (settings.isLegacyState()) {
            val slot = action.ordinal * 5 + settings.mode.nativeValue
            val gId = spec.slotToGroup[slot]
            if (gId == AcProtocolSpecs.SLOT_UNAVAILABLE || gId == AcProtocolSpecs.SLOT_P147_AUTO) {
                return false
            }
            if (gId >= spec.groups.size) return false
            val group = spec.groups[gId]
            if (group.tempTableIndex != 0xFF) return false
            if (spec.hasWhirlpoolAuto25cFanRule &&
                settings.mode == AcMode.AUTO &&
                settings.fanSpeed != AcFanSpeed.AUTO &&
                group.fanTableIndex != 0xFF
            ) {
                return false
            }
            return true
        }

        val first = encodeSingleFrame(spec, settings.copy(temperature = AC_TEMP_RANGE.first), action) ?: return false
        val last = encodeSingleFrame(spec, settings.copy(temperature = AC_TEMP_RANGE.last), action) ?: return false
        if (!rawEquals(first, last)) return false
        for (temp in (AC_TEMP_RANGE.first + 1) until AC_TEMP_RANGE.last) {
            val sample = encodeSingleFrame(spec, settings.copy(temperature = temp), action) ?: return false
            if (!rawEquals(first, sample)) return false
        }
        return true
    }

    fun supportsAction(
        protocolId: Int,
        settings: AcSettings,
        action: AcAction,
        availableActionsOverride: Set<AcAction>? = null
    ): Boolean {
        validateSettingsBounds(settings)
        val spec = AcProtocolSpecs.get(protocolId) ?: return false
        val available = availableActionsOverride ?: availableActions(protocolId)
        if (action !in available) return false
        if (settings.powerOffRestrictionReason(action) != null) return false
        if (settings.temperature !in AC_TEMP_RANGE) return false
        if (settings.mode !in spec.supportedModes) return false
        if (action == AcAction.TIMER && !AcTimerOptions.supports(protocolId, settings)) return false
        if ((action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) &&
            isTemperatureInvariant(protocolId, settings, action)
        ) {
            return false
        }
        val primary = encodeSingleFrame(spec, settings, action) ?: return false
        if (primary.patternMicros.isEmpty()) return false
        if (action == AcAction.POWER_ON && !spec.hasFullStatePowerOn) {
            val restore = restoreActionForPowerOn(settings.mode)
            val second = encodeSingleFrame(spec, settings, restore) ?: return false
            if (second.patternMicros.isEmpty()) return false
        }
        return true
    }

    fun encode(
        protocolId: Int,
        settings: AcSettings,
        action: AcAction
    ): List<IrSignal.Raw> {
        validateSettingsBounds(settings)
        val spec = AcProtocolSpecs.get(protocolId) ?: return emptyList()
        if (settings.temperature !in AC_TEMP_RANGE || settings.mode !in spec.supportedModes) {
            return emptyList()
        }
        val primary = encodeSingleFrame(spec, settings, action) ?: return emptyList()
        if (action != AcAction.POWER_ON || spec.hasFullStatePowerOn) {
            return listOf(primary)
        }
        val restore = restoreActionForPowerOn(settings.mode)
        val second = encodeSingleFrame(spec, settings, restore) ?: return emptyList()
        return listOf(primary, second)
    }

    /**
     * Encodes one table burst for basic actions (`0..6`: `POWER_ON..SWING`), matching the
     * exact single-frame state table representation across all 101 protocols.
     */
    fun encodeSingleTableFrame(
        protocolId: Int,
        settings: AcSettings,
        action: AcAction
    ): IrSignal.Raw? {
        require(action.ordinal <= AcAction.SWING.ordinal) {
            "Table frame lookup applies only to basic actions 0..6, got $action"
        }
        val spec = AcProtocolSpecs.get(protocolId) ?: return null
        if (settings.temperature !in AC_TEMP_RANGE) return null
        return encodeBaseSlotFrame(spec, settings, action.ordinal)
    }

    internal fun encodeSingleFrame(
        spec: AcProtocolSpecs.ProtocolSpec,
        settings: AcSettings,
        action: AcAction
    ): IrSignal.Raw? {
        if (action == AcAction.POWER_OFF) {
            return encodeBaseSlotFrame(spec, settings, actionOrdinal = 1)
        }
        if (action.ordinal <= AcAction.SWING.ordinal && settings.isLegacyState()) {
            return encodeBaseSlotFrame(spec, settings, action.ordinal)
        }
        if (action == AcAction.POWER_ON && !spec.hasFullStatePowerOn) {
            // Wake-template protocols emit their standard wake frame first, followed by the full-state restore frame.
            return encodeBaseSlotFrame(spec, settings, actionOrdinal = 0)
        }
        return AcExtendedSynthesizer.synthesize(spec, settings, action)
    }

    internal fun encodeBaseSlotFrame(
        spec: AcProtocolSpecs.ProtocolSpec,
        settings: AcSettings,
        actionOrdinal: Int
    ): IrSignal.Raw? {
        val t = settings.temperature - AC_TEMP_RANGE.first
        if (t !in 0..14) return null
        val m = settings.mode.nativeValue
        val f = settings.fanSpeed.ordinal
        val slot = actionOrdinal * 5 + m
        val gId = spec.slotToGroup[slot]
        if (gId == AcProtocolSpecs.SLOT_UNAVAILABLE) return null

        if (gId == AcProtocolSpecs.SLOT_P185_ON || gId == AcProtocolSpecs.SLOT_P185_OFF) {
            val activeGroupId = spec.slotToGroup[2 * 5 + m]
            val (_, rawActBits) = buildRawSlotBits(spec, settings, 2, activeGroupId) ?: return null
            val checkedActBits = AcChecksumEngine.apply(spec.checksumKind, rawActBits, 2, m)
            val actB14 = AcPhysicalModulator.bitsToBytesLsb(checkedActBits)[14]
            val tplSource = if (gId == AcProtocolSpecs.SLOT_P185_ON) spec.p185OnTemplate else spec.p185OffTemplate
            val tpl = IntArray(15) { idx -> tplSource!![idx].toInt() and 0xFF }
            tpl[14] = (actB14 + if (gId == AcProtocolSpecs.SLOT_P185_OFF) 12 else 0) and 0xFF
            val finalBits = AcPhysicalModulator.bytesLsbToBits(tpl, 120)
            return AcPhysicalModulator.modulate(spec.frequencyHz, spec.physicalTemplates[0], finalBits)
        }

        if (gId == AcProtocolSpecs.SLOT_P147_AUTO) {
            val table = spec.p147AutoTable ?: return null
            val offset = (t * 4 + f) * 5
            val packed = table.copyOfRange(offset, offset + 5)
            val finalBits = AcPhysicalModulator.packedBytesMsbToBits(packed, 35)
            return AcPhysicalModulator.modulate(spec.frequencyHz, spec.physicalTemplates[0], finalBits)
        }

        val (template, rawBits) = buildRawSlotBits(spec, settings, actionOrdinal, gId) ?: return null
        val checkedBits = AcChecksumEngine.apply(spec.checksumKind, rawBits, actionOrdinal, m)
        return AcPhysicalModulator.modulate(spec.frequencyHz, template, checkedBits)
    }

    internal fun buildRawSlotBits(
        spec: AcProtocolSpecs.ProtocolSpec,
        settings: AcSettings,
        @Suppress("UNUSED_PARAMETER") actionOrdinal: Int,
        groupId: Int
    ): Pair<AcPhysicalModulator.PhysicalTemplate, ByteArray>? {
        val t = settings.temperature - AC_TEMP_RANGE.first
        if (t !in 0..14) return null
        val m = settings.mode.nativeValue
        val f = settings.fanSpeed.ordinal
        val s = if (settings.isSwingOn) 1 else 0

        if (groupId == AcProtocolSpecs.SLOT_P147_AUTO) {
            val table = spec.p147AutoTable ?: return null
            val offset = (t * 4 + f) * 5
            val packed = table.copyOfRange(offset, offset + 5)
            return spec.physicalTemplates[0] to AcPhysicalModulator.packedBytesMsbToBits(packed, 35)
        }
        if (groupId >= spec.groups.size) return null

        val group = spec.groups[groupId]
        val template = spec.physicalTemplates[group.templateIndex]
        val packed = group.basePacked.clone()

        if (t > 0 && group.tempTableIndex != 0xFF) {
            val tx = spec.tempTables[group.tempTableIndex][t - 1]
            for (i in packed.indices) packed[i] = (packed[i].toInt() xor tx[i].toInt()).toByte()
        }
        val effectiveFan = if (spec.hasWhirlpoolAuto25cFanRule && m == 0 && t != 9) 0 else f
        if (effectiveFan > 0 && group.fanTableIndex != 0xFF) {
            val fx = spec.fanTables[group.fanTableIndex][effectiveFan - 1]
            for (i in packed.indices) packed[i] = (packed[i].toInt() xor fx[i].toInt()).toByte()
        }
        if (s > 0 && group.swingMaskIndex != 0xFF) {
            val sx = spec.swingMasks[group.swingMaskIndex]
            for (i in packed.indices) packed[i] = (packed[i].toInt() xor sx[i].toInt()).toByte()
        }
        return template to AcPhysicalModulator.packedBytesMsbToBits(packed, template.bitCount)
    }

    fun matchProtocolsByRawSignal(
        signal: IrSignal.Raw,
        maxProtocols: Int = 5
    ): List<Pair<Int, Float>> {
        if (maxProtocols <= 0) return emptyList()
        val queries = IrSignalEnvelopeMatcher.extractQueryEnvelopes(signal)
        if (queries.isEmpty()) return emptyList()

        val validLengths = HashSet<Int>(queries.size * 3)
        for (q in queries) {
            validLengths.add(q.size - 1)
            validLengths.add(q.size)
            validLengths.add(q.size + 1)
        }

        val index = envelopeIndexByPulseCount
        val protocolScores = HashMap<Int, Float>()
        for (len in validLengths) {
            val candidates = index[len] ?: continue
            for (entry in candidates) {
                val score = IrSignalEnvelopeMatcher.bestScore(queries, entry.envelope)
                if (score > 0f) {
                    val prev = protocolScores[entry.protocolId]
                    if (prev == null || score > prev) {
                        protocolScores[entry.protocolId] = score
                    }
                }
            }
        }
        if (protocolScores.isEmpty()) return emptyList()

        return protocolScores.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Float>> { it.value }.thenBy { it.key })
            .take(maxProtocols)
            .map { it.key to it.value }
    }

    private fun buildEnvelopeIndex(): Map<Int, List<ProtocolEnvelopeEntry>> {
        val byLength = HashMap<Int, MutableList<ProtocolEnvelopeEntry>>()
        val sampleTemps = intArrayOf(16, 20, 24, 26, 30)
        val sampleFans = arrayOf(AcFanSpeed.AUTO, AcFanSpeed.LOW, AcFanSpeed.HIGH)

        for (pid in AcProtocolSpecs.allProtocolIds) {
            val spec = AcProtocolSpecs.get(pid) ?: continue
            val seenWaveforms = ArrayList<IntArray>(24)

            fun registerIfDistinct(raw: IrSignal.Raw?) {
                if (raw == null || raw.patternMicros.isEmpty()) return
                val pulses = raw.patternMicros
                if (seenWaveforms.any { it.contentEquals(pulses) }) return
                seenWaveforms.add(pulses)
                val env = NormalizedPulseEnvelope.fromPulses(pulses, raw.frequencyHz) ?: return
                byLength.getOrPut(env.size) { ArrayList() }
                    .add(ProtocolEnvelopeEntry(pid, env))
            }

            val defaultMode = spec.supportedModes.firstOrNull() ?: AcMode.COOL
            val base = AcSettings(powerOn = true, temperature = 26, mode = defaultMode, fanSpeed = AcFanSpeed.AUTO)
            registerIfDistinct(encodeBaseSlotFrame(spec, base, actionOrdinal = 0))
            registerIfDistinct(encodeBaseSlotFrame(spec, base.copy(powerOn = false), actionOrdinal = 1))
            registerIfDistinct(encodeBaseSlotFrame(spec, base.copy(isSwingOn = true), actionOrdinal = 6))

            for (mode in spec.supportedModes) {
                val actOrd = if (spec.slotToGroup[2 * 5 + mode.nativeValue] != AcProtocolSpecs.SLOT_UNAVAILABLE) 2 else 4
                for (temp in sampleTemps) {
                    registerIfDistinct(encodeBaseSlotFrame(spec, base.copy(temperature = temp, mode = mode), actOrd))
                }
                for (fan in sampleFans) {
                    registerIfDistinct(encodeBaseSlotFrame(spec, base.copy(mode = mode, fanSpeed = fan), 5))
                }
            }
        }
        return byLength
    }

    private fun rawEquals(a: IrSignal.Raw, b: IrSignal.Raw): Boolean =
        a.frequencyHz == b.frequencyHz && a.patternMicros.contentEquals(b.patternMicros)
}
