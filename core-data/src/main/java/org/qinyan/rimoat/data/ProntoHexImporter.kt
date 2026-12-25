package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.requireUiText
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Reader for learned Pronto Hex (format 0000) single-key and multi-key text files. */
object ProntoHexImporter {
    private const val PRONTO_TIME_BASE_US = 0.241246
    private const val MAX_ENTRIES = 4096
    private const val MAX_PULSES = 20_000
    private const val MAX_WORDS = 4 + MAX_PULSES
    private const val MAX_TOTAL_DURATION_US = 2_000_000L

    private data class RawEntry(val label: String?, val words: MutableList<Int>)

    fun decode(
        text: String,
        fileName: String,
        targetApplianceType: ApplianceType? = null
    ): ImportDocument {
        fun invalid(): Nothing = throw UiTextException(UiText.Resource(R.string.migration_ir_invalid))
        val utf8Bytes = text.toByteArray(Charsets.UTF_8)
        requireUiText(utf8Bytes.size <= RemoteBackupCodec.MAX_BYTES, R.string.msg_backup_too_large)

        val entries = mutableListOf<RawEntry>()
        var current: RawEntry? = null
        var pendingLabel: String? = null

        fun expectedWordCount(entry: RawEntry): Int? {
            if (entry.words.size < 4) return null
            val totalPairs = entry.words[2] + entry.words[3]
            return 4 + totalPairs * 2
        }

        fun isComplete(entry: RawEntry): Boolean {
            val expected = expectedWordCount(entry) ?: return false
            return entry.words.size >= expected
        }

        fun parseHexTokens(segment: String, maxWords: Int = MAX_WORDS): List<Int>? {
            val len = segment.length
            var i = 0
            val result = ArrayList<Int>()
            while (i < len) {
                while (i < len && segment[i].isWhitespace()) i++
                if (i >= len) break
                val start = i
                while (i < len && !segment[i].isWhitespace()) i++
                if (i - start != 4 || result.size >= maxWords) return null
                var value = 0
                for (pos in start until i) {
                    val digit = hexValue(segment[pos])
                    if (digit < 0) return null
                    value = (value shl 4) or digit
                }
                result.add(value)
            }
            return result.takeIf { it.isNotEmpty() }
        }

        fun startEntry(label: String?, words: List<Int>) {
            if (entries.size >= MAX_ENTRIES) invalid()
            val entry = RawEntry(label, words.toMutableList())
            entries += entry
            current = entry
        }

        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                val active = current
                if (active != null && isComplete(active)) {
                    current = null
                }
                continue
            }
            if (line.startsWith('#')) {
                val active = current
                if (active != null && !isComplete(active)) invalid()
                current = null
                val comment = line.removePrefix("#").trim()
                if (comment.isNotEmpty()) {
                    pendingLabel = comment.take(100)
                }
                continue
            }

            val colonIndex = line.indexOf(':')
            if (colonIndex > 0) {
                val active = current
                if (active != null && !isComplete(active)) invalid()
                current = null
                val label = line.substring(0, colonIndex).trim()
                if (label.isEmpty() || label.length > 100) invalid()
                val rest = line.substring(colonIndex + 1).trim()
                if (rest.isEmpty()) {
                    pendingLabel = label
                } else {
                    val words = parseHexTokens(rest) ?: invalid()
                    pendingLabel = null
                    startEntry(label, words)
                }
                continue
            }

            val active = current
            if (active != null && !isComplete(active)) {
                val remaining = (MAX_WORDS - active.words.size).coerceAtLeast(0)
                val words = parseHexTokens(line, maxWords = remaining) ?: invalid()
                active.words.addAll(words)
            } else {
                val words = parseHexTokens(line, maxWords = MAX_WORDS) ?: invalid()
                val label = pendingLabel
                pendingLabel = null
                startEntry(label, words)
            }
        }

        if (entries.isEmpty()) invalid()

        val digest = MessageDigest.getInstance("SHA-256").digest(utf8Bytes)
            .joinToString("") { "%02x".format(it) }.take(32)
        val baseName = fileName.substringBeforeLast('.').take(90).ifBlank { "IR" }

        val buttons = entries.mapIndexed { index, entry ->
            val signal = decodeProntoWords(entry.words)
            val label = entry.label?.takeIf { it.isNotBlank() && it.length <= 100 }
                ?: if (entries.size == 1) baseName.take(100).ifBlank { "Key 1" } else "Key ${index + 1}"
            IrImportSemantics.enrichButton(
                RemoteButton(
                    id = "pronto_${digest}_$index",
                    label = label,
                    signalType = SignalType.RAW,
                    frequencyHz = signal.frequencyHz,
                    rawPattern = signal.patternMicros.toList(),
                    isLearned = true
                )
            )
        }

        val suggestedType = IrImportSemantics.inferApplianceType(baseName, fileName, buttons)
        val effectiveType = targetApplianceType ?: suggestedType
        val profiles = buttons.chunked(256).mapIndexed { index, keys ->
            RemoteProfile(
                id = "pronto_${digest}_$index",
                name = if (buttons.size > 256) "$baseName ${index + 1}" else baseName,
                category = effectiveType.category,
                applianceType = effectiveType,
                useStaticAcButtons = effectiveType == ApplianceType.AC,
                buttons = keys
            )
        }
        return ImportDocument(
            backup = RemoteBackup(remotes = profiles),
            suggestedApplianceType = suggestedType
        )
    }

    internal fun decodeProntoWords(words: List<Int>): IrSignal.Raw {
        fun invalid(): Nothing = throw UiTextException(UiText.Resource(R.string.migration_ir_invalid))
        if (words.size < 6) invalid()
        if (words[0] != 0x0000) invalid()

        val freqWord = words[1]
        if (freqWord <= 0) invalid()
        val carrierHz = (1_000_000.0 / (freqWord * PRONTO_TIME_BASE_US)).roundToInt()
        if (carrierHz !in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ) invalid()

        val seq1Pairs = words[2]
        val seq2Pairs = words[3]
        val totalPairs = seq1Pairs.toLong() + seq2Pairs.toLong()
        if (totalPairs <= 0 || totalPairs * 2 > MAX_PULSES) invalid()
        val expectedWords = 4L + totalPairs * 2
        if (words.size.toLong() != expectedWords) invalid()

        val pulseCount = (totalPairs * 2).toInt()
        val pulses = IntArray(pulseCount)
        var totalDurationUs = 0L
        for (i in 0 until pulseCount) {
            val rawWord = words[4 + i]
            if (rawWord <= 0) invalid()
            val durationUs = (rawWord * 1_000_000.0 / carrierHz).roundToInt()
            if (durationUs <= 0) invalid()
            totalDurationUs += durationUs
            if (totalDurationUs > MAX_TOTAL_DURATION_US) invalid()
            pulses[i] = durationUs
        }

        return IrSignal.Raw(carrierHz, pulses)
    }

    internal fun looksLikeProntoHex(text: String): Boolean {
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            val candidate = if (':' in line) line.substringAfter(':').trim() else line
            if (candidate.isEmpty()) continue
            var i = 0
            var count = 0
            while (i < candidate.length && count < 4) {
                while (i < candidate.length && candidate[i].isWhitespace()) i++
                if (i >= candidate.length) break
                val start = i
                while (i < candidate.length && !candidate[i].isWhitespace()) i++
                if (i - start != 4) return false
                for (pos in start until i) {
                    if (hexValue(candidate[pos]) < 0) return false
                }
                if (count == 0 && !candidate.regionMatches(start, "0000", 0, 4)) return false
                count++
            }
            return count == 4
        }
        return false
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
