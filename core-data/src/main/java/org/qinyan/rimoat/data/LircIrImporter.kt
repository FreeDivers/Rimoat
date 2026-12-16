package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.requireUiText
import java.security.MessageDigest
import java.util.Locale

/** Reader for LIRC `.conf` remote definitions (`begin raw_codes` and `SPACE_ENC` `begin codes`). */
object LircIrImporter {
    private const val DEFAULT_FREQUENCY_HZ = 38_000
    private const val MAX_PULSES = 20_000
    private const val MAX_TOTAL_DURATION_US = 2_000_000L
    private const val MAX_BUTTONS_TOTAL = 4096

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FLAG_SPLIT_REGEX = Regex("[|\\s]+")
    private val BEGIN_REMOTE_REGEX = Regex("(?i)^begin\\s+remote$")
    private val END_REMOTE_REGEX = Regex("(?i)^end\\s+remote$")
    private val BEGIN_CODES_REGEX = Regex("(?i)^begin\\s+codes$")
    private val END_CODES_REGEX = Regex("(?i)^end\\s+codes$")
    private val BEGIN_RAW_CODES_REGEX = Regex("(?i)^begin\\s+raw_codes$")
    private val END_RAW_CODES_REGEX = Regex("(?i)^end\\s+raw_codes$")

    private val UNSUPPORTED_MODULATION_FLAGS = setOf(
        "RC5", "RC6", "RCMM", "SHIFT_ENC", "SPACE_FIRST", "XMP", "SERIAL", "BO", "GRUNDIG", "GOLDSTAR"
    )

    private enum class Section { TOP, REMOTE, CODES, RAW_CODES }

    private class RemoteBuilder {
        var name: String? = null
        var frequencyHz: Int = DEFAULT_FREQUENCY_HZ
        var bits: Int? = null
        val flags = linkedSetOf<String>()
        var header: Pair<Int, Int>? = null
        var one: Pair<Int, Int>? = null
        var zero: Pair<Int, Int>? = null
        var ptrail: Int? = null
        var plead: Int? = null
        var preDataBits: Int = 0
        var preData: ULong? = null
        var postDataBits: Int = 0
        var postData: ULong? = null
        var pre: Pair<Int, Int>? = null
        var post: Pair<Int, Int>? = null
        val rawCodes = mutableListOf<Pair<String, MutableList<Int>>>()
        val codes = mutableListOf<Pair<String, ULong>>()
    }

    fun decode(
        text: String,
        fileName: String,
        targetApplianceType: ApplianceType? = null
    ): ImportDocument {
        fun invalid(): Nothing = throw UiTextException(UiText.Resource(R.string.migration_ir_invalid))
        val utf8Bytes = text.toByteArray(Charsets.UTF_8)
        requireUiText(utf8Bytes.size <= RemoteBackupCodec.MAX_BYTES, R.string.msg_backup_too_large)

        fun parseIntToken(token: String): Int {
            val cleaned = token.trim()
            return if (cleaned.startsWith("0x", ignoreCase = true)) {
                cleaned.substring(2).toIntOrNull(16) ?: invalid()
            } else {
                cleaned.toIntOrNull(10) ?: invalid()
            }
        }

        fun parseULongToken(token: String): ULong {
            val cleaned = token.trim()
            return if (cleaned.startsWith("0x", ignoreCase = true)) {
                cleaned.substring(2).toULongOrNull(16) ?: invalid()
            } else {
                cleaned.toULongOrNull(10) ?: invalid()
            }
        }

        fun parsePair(tokens: List<String>): Pair<Int, Int> {
            if (tokens.size < 3) invalid()
            return parseIntToken(tokens[1]) to parseIntToken(tokens[2])
        }

        val builders = mutableListOf<RemoteBuilder>()
        var section = Section.TOP
        var current: RemoteBuilder? = null
        var currentRawKey: Pair<String, MutableList<Int>>? = null
        var totalButtonEntries = 0

        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue

            when (section) {
                Section.TOP -> {
                    if (BEGIN_REMOTE_REGEX.matches(line)) {
                        current = RemoteBuilder()
                        builders += current
                        if (builders.size > RemoteBackupCodec.MAX_PROFILES) invalid()
                        section = Section.REMOTE
                    }
                }
                Section.REMOTE -> {
                    val remote = current ?: invalid()
                    when {
                        END_REMOTE_REGEX.matches(line) -> {
                            current = null
                            section = Section.TOP
                        }
                        BEGIN_CODES_REGEX.matches(line) -> {
                            section = Section.CODES
                        }
                        BEGIN_RAW_CODES_REGEX.matches(line) -> {
                            currentRawKey = null
                            section = Section.RAW_CODES
                        }
                        else -> {
                            val tokens = line.split(WHITESPACE_REGEX)
                            when (tokens[0].lowercase(Locale.US)) {
                                "name" -> {
                                    val rest = line.substring(tokens[0].length).trim()
                                    if (rest.isNotEmpty()) remote.name = rest.take(90)
                                }
                                "frequency" -> {
                                    if (tokens.size < 2) invalid()
                                    val freq = parseIntToken(tokens[1])
                                    if (freq !in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ) invalid()
                                    remote.frequencyHz = freq
                                }
                                "bits" -> {
                                    if (tokens.size < 2) invalid()
                                    remote.bits = parseIntToken(tokens[1])
                                }
                                "flags" -> {
                                    val rest = line.substring(tokens[0].length).trim()
                                    rest.split(FLAG_SPLIT_REGEX)
                                        .filter { it.isNotEmpty() }
                                        .forEach { remote.flags += it.uppercase(Locale.US) }
                                }
                                "header" -> remote.header = parsePair(tokens)
                                "one" -> remote.one = parsePair(tokens)
                                "zero" -> remote.zero = parsePair(tokens)
                                "pre" -> remote.pre = parsePair(tokens)
                                "post" -> remote.post = parsePair(tokens)
                                "ptrail" -> {
                                    if (tokens.size < 2) invalid()
                                    remote.ptrail = parseIntToken(tokens[1])
                                }
                                "plead" -> {
                                    if (tokens.size < 2) invalid()
                                    remote.plead = parseIntToken(tokens[1])
                                }
                                "pre_data_bits" -> {
                                    if (tokens.size < 2) invalid()
                                    val count = parseIntToken(tokens[1])
                                    if (count !in 0..64) invalid()
                                    remote.preDataBits = count
                                }
                                "pre_data" -> {
                                    if (tokens.size < 2) invalid()
                                    remote.preData = parseULongToken(tokens[1])
                                }
                                "post_data_bits" -> {
                                    if (tokens.size < 2) invalid()
                                    val count = parseIntToken(tokens[1])
                                    if (count !in 0..64) invalid()
                                    remote.postDataBits = count
                                }
                                "post_data" -> {
                                    if (tokens.size < 2) invalid()
                                    remote.postData = parseULongToken(tokens[1])
                                }
                            }
                        }
                    }
                }
                Section.CODES -> {
                    val remote = current ?: invalid()
                    if (END_CODES_REGEX.matches(line)) {
                        section = Section.REMOTE
                    } else {
                        val tokens = line.split(WHITESPACE_REGEX)
                        if (tokens.size < 2) invalid()
                        val label = tokens[0].trim().take(100)
                        if (label.isEmpty()) invalid()
                        val code = parseULongToken(tokens[1])
                        totalButtonEntries++
                        if (totalButtonEntries > MAX_BUTTONS_TOTAL) invalid()
                        remote.codes += label to code
                    }
                }
                Section.RAW_CODES -> {
                    val remote = current ?: invalid()
                    if (END_RAW_CODES_REGEX.matches(line)) {
                        currentRawKey = null
                        section = Section.REMOTE
                    } else {
                        val tokens = line.split(WHITESPACE_REGEX)
                        if (tokens[0].equals("name", ignoreCase = true)) {
                            val label = line.substring(tokens[0].length).trim().take(100)
                            if (label.isEmpty()) invalid()
                            totalButtonEntries++
                            if (totalButtonEntries > MAX_BUTTONS_TOTAL) invalid()
                            val entry = label to mutableListOf<Int>()
                            remote.rawCodes += entry
                            currentRawKey = entry
                        } else {
                            val active = currentRawKey ?: invalid()
                            for (token in tokens) {
                                val value = parseIntToken(token)
                                if (value <= 0) invalid()
                                active.second += value
                                if (active.second.size > MAX_PULSES) invalid()
                            }
                        }
                    }
                }
            }
        }

        if (section != Section.TOP || builders.isEmpty()) invalid()

        val digest = MessageDigest.getInstance("SHA-256").digest(utf8Bytes)
            .joinToString("") { "%02x".format(it) }.take(32)
        val fallbackBaseName = fileName.substringBeforeLast('.').take(90).ifBlank { "LIRC" }
        val profiles = mutableListOf<RemoteProfile>()
        val skipped = mutableListOf<SkippedIrSignal>()
        var firstSuggestedType: ApplianceType? = null

        fun validatePulses(pulses: List<Int>, frequencyHz: Int) {
            if (frequencyHz !in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ ||
                pulses.size !in 1..MAX_PULSES ||
                pulses.any { it <= 0 } ||
                pulses.sumOf { it.toLong() } > MAX_TOTAL_DURATION_US
            ) {
                invalid()
            }
        }

        builders.forEachIndexed { remoteIndex, remote ->
            val buttons = mutableListOf<RemoteButton>()

            remote.rawCodes.forEach { (label, pulses) ->
                validatePulses(pulses, remote.frequencyHz)
                buttons += RemoteButton(
                    id = "lirc_${digest}_${remoteIndex}_${buttons.size}",
                    label = label,
                    signalType = SignalType.RAW,
                    frequencyHz = remote.frequencyHz,
                    rawPattern = pulses.toList(),
                    isLearned = true
                )
            }

            if (remote.codes.isNotEmpty()) {
                val unsupportedFlag = remote.flags.firstOrNull { it in UNSUPPORTED_MODULATION_FLAGS }
                val hasUnsupportedPlead = (remote.plead ?: 0) > 0
                val one = remote.one
                val zero = remote.zero
                val bits = remote.bits
                val canEncodeSpaceEnc = unsupportedFlag == null &&
                    !hasUnsupportedPlead &&
                    one != null && one.first > 0 && one.second > 0 &&
                    zero != null && zero.first > 0 && zero.second > 0 &&
                    bits != null && bits in 1..64 &&
                    (remote.preDataBits == 0 || remote.preData != null) &&
                    (remote.postDataBits == 0 || remote.postData != null)

                if (!canEncodeSpaceEnc) {
                    val reason = unsupportedFlag ?: if (hasUnsupportedPlead) "LIRC (plead)" else "LIRC"
                    remote.codes.forEach { (label, _) ->
                        skipped += SkippedIrSignal(label, reason)
                    }
                } else {
                    val reverse = "REVERSE" in remote.flags
                    remote.codes.forEach { (label, code) ->
                        val pulses = encodeSpaceEnc(
                            remote = remote,
                            bits = bits,
                            code = code,
                            one = one,
                            zero = zero,
                            reverse = reverse
                        )
                        validatePulses(pulses, remote.frequencyHz)
                        buttons += RemoteButton(
                            id = "lirc_${digest}_${remoteIndex}_${buttons.size}",
                            label = label,
                            signalType = SignalType.RAW,
                            frequencyHz = remote.frequencyHz,
                            rawPattern = pulses,
                            isLearned = true
                        )
                    }
                }
            }

            val enrichedButtons = buttons.map(IrImportSemantics::enrichButton)
            val remoteBaseName = remote.name?.takeIf { it.isNotBlank() }
                ?: if (builders.size > 1) "$fallbackBaseName ${remoteIndex + 1}" else fallbackBaseName
            val remoteSuggestedType = IrImportSemantics.inferApplianceType(remoteBaseName, fileName, enrichedButtons)
            if (firstSuggestedType == null && enrichedButtons.isNotEmpty()) {
                firstSuggestedType = remoteSuggestedType
            }
            val effectiveType = targetApplianceType ?: remoteSuggestedType
            enrichedButtons.chunked(256).forEachIndexed { chunkIndex, keys ->
                if (profiles.size >= RemoteBackupCodec.MAX_PROFILES) invalid()
                profiles += RemoteProfile(
                    id = "lirc_${digest}_${remoteIndex}_$chunkIndex",
                    name = if (enrichedButtons.size > 256) "$remoteBaseName ${chunkIndex + 1}" else remoteBaseName,
                    category = effectiveType.category,
                    applianceType = effectiveType,
                    useStaticAcButtons = effectiveType == ApplianceType.AC,
                    buttons = keys
                )
            }
        }

        if (profiles.isEmpty() && skipped.isEmpty()) invalid()
        val suggestedType = firstSuggestedType
            ?: IrImportSemantics.inferApplianceType(fallbackBaseName, fileName, emptyList())
        return ImportDocument(
            backup = RemoteBackup(remotes = profiles),
            skippedSignals = skipped,
            suggestedApplianceType = suggestedType
        )
    }

    private fun encodeSpaceEnc(
        remote: RemoteBuilder,
        bits: Int,
        code: ULong,
        one: Pair<Int, Int>,
        zero: Pair<Int, Int>,
        reverse: Boolean
    ): List<Int> {
        // plead > 0 is filtered out in decode() because a standalone leading mark without a
        // companion space would shift every subsequent (mark, space) pair and invert polarity.
        require((remote.plead ?: 0) <= 0) { "plead > 0 is unsupported in SPACE_ENC encoding" }
        val out = ArrayList<Int>(128)
        remote.header?.let { (mark, space) ->
            if (mark > 0 && space > 0) {
                out.add(mark)
                out.add(space)
            }
        }
        if (remote.preDataBits > 0) {
            appendBits(out, remote.preData ?: 0uL, remote.preDataBits, one, zero, reverse)
        }
        remote.pre?.let { (mark, space) ->
            if (mark > 0 && space > 0) {
                out.add(mark)
                out.add(space)
            }
        }
        appendBits(out, code, bits, one, zero, reverse)
        remote.post?.let { (mark, space) ->
            if (mark > 0 && space > 0) {
                out.add(mark)
                out.add(space)
            }
        }
        if (remote.postDataBits > 0) {
            appendBits(out, remote.postData ?: 0uL, remote.postDataBits, one, zero, reverse)
        }
        remote.ptrail?.let { ptrail ->
            if (ptrail > 0) out.add(ptrail)
        }
        return out
    }

    private fun appendBits(
        out: MutableList<Int>,
        value: ULong,
        bitCount: Int,
        one: Pair<Int, Int>,
        zero: Pair<Int, Int>,
        reverse: Boolean
    ) {
        if (reverse) {
            for (i in 0 until bitCount) {
                val pair = if (((value shr i) and 1uL) != 0uL) one else zero
                out.add(pair.first)
                out.add(pair.second)
            }
        } else {
            for (i in (bitCount - 1) downTo 0) {
                val pair = if (((value shr i) and 1uL) != 0uL) one else zero
                out.add(pair.first)
                out.add(pair.second)
            }
        }
    }

    internal fun looksLikeLirc(text: String): Boolean {
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (BEGIN_REMOTE_REGEX.matches(line)) return true
        }
        return false
    }
}
