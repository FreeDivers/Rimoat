package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.hardware.DualRawSignal
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.requireUiText
import java.security.MessageDigest

/** Independent reader of the published Flipper IR signals format; no upstream code or database is bundled. */
object FlipperIrImporter {
    private const val MAX_ENTRIES = 4096
    private const val MAX_PULSES = 20_000
    private const val MAX_TOTAL_DURATION_US = 2_000_000L

    fun decode(
        text: String,
        fileName: String,
        targetApplianceType: ApplianceType? = null
    ): ImportDocument {
        fun invalid(): Nothing = throw UiTextException(UiText.Resource(R.string.migration_ir_invalid))
        val utf8Bytes = text.toByteArray(Charsets.UTF_8)
        requireUiText(utf8Bytes.size <= RemoteBackupCodec.MAX_BYTES, R.string.msg_backup_too_large)

        val entries = mutableListOf<MutableMap<String, String>>()
        val header = mutableMapOf<String, String>()
        var current: MutableMap<String, String>? = null
        for (source in text.removePrefix("\uFEFF").lineSequence()) {
            val line = source.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            val delimiter = line.indexOf(':')
            if (delimiter <= 0) invalid()
            val key = line.substring(0, delimiter).trim()
            val value = line.substring(delimiter + 1).trim()
            if (key == "name") {
                current = mutableMapOf()
                entries += current
                if (entries.size > MAX_ENTRIES) invalid()
            }
            val target = current ?: header
            if (target.put(key, value) != null) invalid()
        }
        if (header["Filetype"] !in setOf("IR signals file", "IR library file") || header["Version"] != "1" || entries.isEmpty()) {
            invalid()
        }

        val skipped = mutableListOf<SkippedIrSignal>()
        val digest = MessageDigest.getInstance("SHA-256").digest(utf8Bytes)
            .joinToString("") { "%02x".format(it) }.take(32)

        fun hex(value: String?): Long {
            val text = value ?: invalid()
            var count = 0
            var result = 0L
            forEachWhitespaceTokenRange(text) { start, end ->
                if (count >= 4 || end - start != 2) invalid()
                val high = hexValue(text[start])
                val low = hexValue(text[start + 1])
                if (high < 0 || low < 0) invalid()
                result += ((high shl 4) or low).toLong() shl (count * 8)
                count++
            }
            if (count != 4) invalid()
            return result
        }

        fun validateRawSignal(signal: IrSignal.Raw) {
            val pulses = signal.patternMicros
            if (signal.frequencyHz !in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ ||
                pulses.size !in 1..MAX_PULSES ||
                pulses.any { it <= 0 } ||
                pulses.sumOf { it.toLong() } > MAX_TOTAL_DURATION_US
            ) {
                invalid()
            }
        }

        fun rawButton(id: String, label: String, signal: IrSignal.Raw): RemoteButton {
            validateRawSignal(signal)
            return RemoteButton(
                id = id,
                label = label,
                signalType = SignalType.RAW,
                frequencyHz = signal.frequencyHz,
                rawPattern = signal.patternMicros.toList(),
                isLearned = true
            )
        }

        fun dualButton(id: String, label: String, dual: DualRawSignal): RemoteButton {
            validateRawSignal(dual.primary)
            validateRawSignal(dual.alternate)
            return RemoteButton(
                id = id,
                label = label,
                signalType = SignalType.RAW,
                frequencyHz = dual.primary.frequencyHz,
                rawPattern = dual.primary.patternMicros.toList(),
                alternateFrequencyHz = dual.alternate.frequencyHz,
                alternateRawPattern = dual.alternate.patternMicros.toList(),
                isLearned = true
            )
        }

        val buttons = entries.mapIndexedNotNull { index, entry ->
            val label = entry["name"]?.takeIf { it.isNotBlank() && it.length <= 100 } ?: invalid()
            val id = "import_${digest}_$index"
            when (entry["type"]) {
                "raw" -> {
                    val frequency = entry["frequency"]?.toIntOrNull() ?: invalid()
                    val duty = entry["duty_cycle"]?.toDoubleOrNull() ?: invalid()
                    val data = entry["data"] ?: invalid()
                    if (frequency !in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ ||
                        !duty.isFinite() || duty <= 0 || duty >= 1
                    ) {
                        invalid()
                    }
                    val pulses = ArrayList<Int>()
                    var totalDurationUs = 0L
                    forEachWhitespaceTokenRange(data) { start, end ->
                        if (pulses.size >= MAX_PULSES) invalid()
                        val pulse = parsePositiveInt(data, start, end) ?: invalid()
                        totalDurationUs += pulse.toLong()
                        if (totalDurationUs > MAX_TOTAL_DURATION_US) invalid()
                        pulses.add(pulse)
                    }
                    if (pulses.isEmpty()) invalid()
                    RemoteButton(id, label, frequencyHz = frequency, rawPattern = pulses, isLearned = true)
                }
                "parsed" -> {
                    val protocol = entry["protocol"] ?: invalid()
                    when (protocol) {
                        "NEC" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0xFF || command !in 0..0xFF) invalid()
                            RemoteButton(
                                id = id,
                                label = label,
                                signalType = SignalType.NEC,
                                necAddress = address.toInt(),
                                necCommand = command.toInt(),
                                necExtended = false,
                                isLearned = true
                            )
                        }
                        "NECext" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0xFFFF || command !in 0..0xFFFF) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeNecExt(address.toInt(), command.toInt()))
                        }
                        "NEC42" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x1FFF || command !in 0..0xFF) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeNec42(address.toInt(), command.toInt(), extended = false))
                        }
                        "NEC42ext" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x03FF_FFFF || command !in 0..0xFFFF) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeNec42(address.toInt(), command.toInt(), extended = true))
                        }
                        "Samsung32" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0xFF || command !in 0..0xFF) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeSamsung32(address.toInt(), command.toInt()))
                        }
                        "SIRC" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x1F || command !in 0..0x7F) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeSirc(address.toInt(), command.toInt(), bits = 12))
                        }
                        "SIRC15" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0xFF || command !in 0..0x7F) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeSirc(address.toInt(), command.toInt(), bits = 15))
                        }
                        "SIRC20" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x1FFF || command !in 0..0x7F) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeSirc(address.toInt(), command.toInt(), bits = 20))
                        }
                        "RC5" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x1F || command !in 0..0x3F) invalid()
                            dualButton(id, label, IrProtocolEncoder.encodeRc5(address.toInt(), command.toInt(), extended = false))
                        }
                        "RC5X" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x1F || command !in 0..0x7F) invalid()
                            dualButton(id, label, IrProtocolEncoder.encodeRc5(address.toInt(), command.toInt(), extended = true))
                        }
                        "RC6" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0xFF || command !in 0..0xFF) invalid()
                            dualButton(id, label, IrProtocolEncoder.encodeRc6(address.toInt(), command.toInt()))
                        }
                        "Kaseikyo" -> {
                            val address = hex(entry["address"])
                            val command = hex(entry["command"])
                            if (address !in 0..0x03FF_FFFF || command !in 0..0x03FF) invalid()
                            rawButton(id, label, IrProtocolEncoder.encodeKaseikyo(address.toInt(), command.toInt()))
                        }
                        else -> {
                            skipped += SkippedIrSignal(label, protocol)
                            null
                        }
                    }
                }
                else -> invalid()
            }
        }.map(IrImportSemantics::enrichButton)

        val baseName = fileName.substringBeforeLast('.').take(90).ifBlank { "IR" }
        val suggestedType = IrImportSemantics.inferApplianceType(baseName, fileName, buttons)
        val effectiveType = targetApplianceType ?: suggestedType
        val profiles = buttons.chunked(256).mapIndexed { index, keys ->
            RemoteProfile(
                id = "ir_${digest}_$index",
                name = if (buttons.size > 256) "$baseName ${index + 1}" else baseName,
                category = effectiveType.category,
                applianceType = effectiveType,
                useStaticAcButtons = effectiveType == ApplianceType.AC,
                buttons = keys
            )
        }
        return ImportDocument(
            backup = RemoteBackup(remotes = profiles),
            skippedSignals = skipped,
            suggestedApplianceType = suggestedType
        )
    }

    private inline fun forEachWhitespaceTokenRange(text: String, action: (Int, Int) -> Unit) {
        val len = text.length
        var i = 0
        while (i < len) {
            while (i < len && text[i].isWhitespace()) i++
            if (i >= len) break
            val start = i
            while (i < len && !text[i].isWhitespace()) i++
            action(start, i)
        }
    }

    private fun parsePositiveInt(text: String, start: Int, end: Int): Int? {
        if (start >= end) return null
        var i = start
        if (text[i] == '+') {
            i++
            if (i >= end) return null
        }
        var value = 0
        while (i < end) {
            val c = text[i++]
            if (c !in '0'..'9') return null
            val digit = c - '0'
            if (value > (Int.MAX_VALUE - digit) / 10) return null
            value = value * 10 + digit
        }
        return if (value > 0) value else null
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
