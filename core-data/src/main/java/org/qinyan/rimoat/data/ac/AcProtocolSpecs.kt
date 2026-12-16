package org.qinyan.rimoat.data.ac

import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream

/**
 * Immutable in-memory registry of physical modulation templates, logical bitfield tables,
 * mode/feature declarations, and remote-to-protocol bindings for all 101 bundled AC protocols.
 */
internal object AcProtocolSpecs {
    const val QUIRK_FULL_STATE_POWER_ON: Int = 1
    const val QUIRK_P147_AUTO_4X15: Int = 2
    const val QUIRK_P185_POWER_B14: Int = 4
    const val QUIRK_WHIRLPOOL_AUTO_25C_FAN: Int = 8
    const val QUIRK_P635_NO_HEAT: Int = 16
    const val QUIRK_P671_NO_FAN_TEMP: Int = 32

    const val SLOT_UNAVAILABLE: Int = 0xFF
    const val SLOT_P185_ON: Int = 0xFE
    const val SLOT_P185_OFF: Int = 0xFD
    const val SLOT_P147_AUTO: Int = 0xFC

    private val KEY_TYPES = intArrayOf(
        800, 804, 811, 812, 832, 833, 834, 835, 870, 871, 872, 873,
        874, 875, 876, 877, 878, 879, 880, 881, 882, 883, 884
    )

    class LogicalGroup(
        val templateIndex: Int,
        val basePacked: ByteArray,
        val tempTableIndex: Int,
        val fanTableIndex: Int,
        val swingMaskIndex: Int
    )

    class ProtocolSpec(
        val protocolId: Int,
        val frequencyHz: Int,
        val checksumKind: Int,
        val quirks: Int,
        val supportedModes: List<AcMode>,
        val declaredKeyTypes: Set<Int>,
        val declaredActions: Set<AcAction>,
        val physicalTemplates: Array<AcPhysicalModulator.PhysicalTemplate>,
        val slotToGroup: IntArray,
        val groups: Array<LogicalGroup>,
        val tempTables: Array<Array<ByteArray>>,
        val fanTables: Array<Array<ByteArray>>,
        val swingMasks: Array<ByteArray>,
        val p147AutoTable: ByteArray?,
        val p185OnTemplate: ByteArray?,
        val p185OffTemplate: ByteArray?
    ) {
        val hasFullStatePowerOn: Boolean
            get() = (quirks and QUIRK_FULL_STATE_POWER_ON) != 0

        val hasWhirlpoolAuto25cFanRule: Boolean
            get() = (quirks and QUIRK_WHIRLPOOL_AUTO_25C_FAN) != 0

        fun findTemplateByBitCount(bitCount: Int): AcPhysicalModulator.PhysicalTemplate? =
            physicalTemplates.firstOrNull { it.bitCount == bitCount }
    }

    private class ParsedRegistry(
        val byProtocolId: Map<Int, ProtocolSpec>,
        val sortedProtocolIds: IntArray,
        val remoteToProtocol: Map<String, Int>,
        val remotesByProtocol: Map<Int, List<String>>
    )

    private val registry: ParsedRegistry by lazy { parseAll() }

    val allProtocolIds: IntArray
        get() = registry.sortedProtocolIds

    val remoteToProtocolMap: Map<String, Int>
        get() = registry.remoteToProtocol

    val remotesByProtocolMap: Map<Int, List<String>>
        get() = registry.remotesByProtocol

    fun get(protocolId: Int): ProtocolSpec? = registry.byProtocolId[protocolId]

    private fun parseAll(): ParsedRegistry {
        val deflated = decodeBase64(AcProtocolSpecData.SPEC_ZLIB_BASE64)
        val raw = InflaterInputStream(ByteArrayInputStream(deflated)).use { it.readBytes() }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)

        val magic = ByteArray(8).also { buf.get(it) }
        check(magic.decodeToString() == "AC101v2\u0000") { "Invalid AC protocol spec header" }

        val protocolCount = buf.short.toInt() and 0xFFFF
        val specs = HashMap<Int, ProtocolSpec>(protocolCount * 2)
        val ids = IntArray(protocolCount)

        for (pIdx in 0 until protocolCount) {
            val pid = buf.short.toInt() and 0xFFFF
            val freq = buf.short.toInt() and 0xFFFF
            val csKind = buf.get().toInt() and 0xFF
            val quirks = buf.get().toInt() and 0xFF
            val modesMask = buf.get().toInt() and 0xFF
            val physCount = buf.get().toInt() and 0xFF
            val featMask = buf.int
            buf.get() // reserved byte

            val supportedModes = AcMode.entries.filter { (modesMask and (1 shl it.nativeValue)) != 0 }
            val keySet = LinkedHashSet<Int>()
            for (kIdx in KEY_TYPES.indices) {
                if ((featMask and (1 shl kIdx)) != 0) {
                    keySet.add(KEY_TYPES[kIdx])
                }
            }
            val declaredActions = AcAction.entries.filterTo(LinkedHashSet()) { it.keyType in keySet }

            val templates = Array(physCount) {
                val kind = buf.get().toInt() and 0xFF
                if (kind == AcPhysicalModulator.KIND_MANCHESTER_AIRWELL_34 ||
                    kind == AcPhysicalModulator.KIND_FOUR_PPM_96
                ) {
                    val nbits = buf.short.toInt() and 0xFFFF
                    AcPhysicalModulator.PhysicalTemplate(
                        kind = kind,
                        pulseCount = if (kind == AcPhysicalModulator.KIND_FOUR_PPM_96) 99 else 211,
                        bitCount = nbits
                    )
                } else {
                    val plen = buf.short.toInt() and 0xFFFF
                    val nbits = buf.short.toInt() and 0xFFFF
                    val space0 = buf.short.toInt() and 0xFFFF
                    val space1 = buf.short.toInt() and 0xFFFF
                    val defaultMark = buf.short.toInt() and 0xFFFF
                    val depKind = buf.get().toInt() and 0xFF
                    val depM0 = buf.short.toInt() and 0xFFFF
                    val depM1 = buf.short.toInt() and 0xFFFF
                    val fixedOddCount = buf.get().toInt() and 0xFF
                    val specialEvenCount = buf.get().toInt() and 0xFF
                    val fixedOddIdx = IntArray(fixedOddCount)
                    val fixedOddVal = IntArray(fixedOddCount)
                    for (i in 0 until fixedOddCount) {
                        fixedOddIdx[i] = buf.short.toInt() and 0xFFFF
                        fixedOddVal[i] = buf.int
                    }
                    val specialEvenIdx = IntArray(specialEvenCount)
                    val specialEvenVal = IntArray(specialEvenCount)
                    for (i in 0 until specialEvenCount) {
                        specialEvenIdx[i] = buf.short.toInt() and 0xFFFF
                        specialEvenVal[i] = buf.short.toInt() and 0xFFFF
                    }
                    AcPhysicalModulator.PhysicalTemplate(
                        kind = kind,
                        pulseCount = plen,
                        bitCount = nbits,
                        zeroSpaceMicros = space0,
                        oneSpaceMicros = space1,
                        defaultMarkMicros = defaultMark,
                        markDependency = depKind,
                        markForZeroMicros = depM0,
                        markForOneMicros = depM1,
                        fixedOddIndices = fixedOddIdx,
                        fixedOddValues = fixedOddVal,
                        specialEvenIndices = specialEvenIdx,
                        specialEvenValues = specialEvenVal
                    )
                }
            }

            val slots = IntArray(35) { buf.get().toInt() and 0xFF }
            val groupCount = buf.get().toInt() and 0xFF
            val tempCount = buf.get().toInt() and 0xFF
            val fanCount = buf.get().toInt() and 0xFF
            val swingCount = buf.get().toInt() and 0xFF

            val groups = Array(groupCount) {
                val tmplIdx = buf.get().toInt() and 0xFF
                val baseLen = buf.get().toInt() and 0xFF
                val tId = buf.get().toInt() and 0xFF
                val fId = buf.get().toInt() and 0xFF
                val sId = buf.get().toInt() and 0xFF
                val baseBytes = ByteArray(baseLen).also { buf.get(it) }
                LogicalGroup(tmplIdx, baseBytes, tId, fId, sId)
            }
            val tempTables = Array(tempCount) {
                val rowLen = buf.get().toInt() and 0xFF
                Array(14) { ByteArray(rowLen).also { buf.get(it) } }
            }
            val fanTables = Array(fanCount) {
                val rowLen = buf.get().toInt() and 0xFF
                Array(3) { ByteArray(rowLen).also { buf.get(it) } }
            }
            val swingMasks = Array(swingCount) {
                val maskLen = buf.get().toInt() and 0xFF
                ByteArray(maskLen).also { buf.get(it) }
            }

            val p147Auto = if (pid == 147) ByteArray(300).also { buf.get(it) } else null
            val p185On = if (pid == 185) ByteArray(15).also { buf.get(it) } else null
            val p185Off = if (pid == 185) ByteArray(15).also { buf.get(it) } else null

            ids[pIdx] = pid
            specs[pid] = ProtocolSpec(
                protocolId = pid,
                frequencyHz = freq,
                checksumKind = csKind,
                quirks = quirks,
                supportedModes = supportedModes,
                declaredKeyTypes = keySet,
                declaredActions = declaredActions,
                physicalTemplates = templates,
                slotToGroup = slots,
                groups = groups,
                tempTables = tempTables,
                fanTables = fanTables,
                swingMasks = swingMasks,
                p147AutoTable = p147Auto,
                p185OnTemplate = p185On,
                p185OffTemplate = p185Off
            )
        }

        val remoteCount = buf.short.toInt() and 0xFFFF
        val remoteToProtocol = HashMap<String, Int>(remoteCount * 2)
        val remotesByProtocol = HashMap<Int, MutableList<String>>(protocolCount * 2)
        for (rIdx in 0 until remoteCount) {
            val idLen = buf.get().toInt() and 0xFF
            val idBytes = ByteArray(idLen).also { buf.get(it) }
            val remoteId = idBytes.decodeToString()
            val rPid = buf.short.toInt() and 0xFFFF
            remoteToProtocol[remoteId] = rPid
            remotesByProtocol.getOrPut(rPid) { mutableListOf() }.add(remoteId)
        }

        return ParsedRegistry(
            byProtocolId = specs,
            sortedProtocolIds = ids,
            remoteToProtocol = remoteToProtocol,
            remotesByProtocol = remotesByProtocol
        )
    }

    /** Pure-Kotlin RFC 4648 Base64 decoder compatible with Android minSdk 24 and pure JVM tests. */
    private fun decodeBase64(input: String): ByteArray {
        val cleanLen = input.count { it > ' ' }
        val padding = when {
            input.endsWith("==") -> 2
            input.endsWith("=") -> 1
            else -> 0
        }
        val out = ByteArray((cleanLen * 3) / 4 - padding)
        var outIdx = 0
        var acc = 0
        var bits = 0
        for (i in input.indices) {
            val c = input[i]
            if (c <= ' ' || c == '=') continue
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> error("Invalid Base64 character: $c")
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                if (outIdx < out.size) {
                    out[outIdx++] = ((acc ushr bits) and 0xFF).toByte()
                }
            }
        }
        return out
    }
}
