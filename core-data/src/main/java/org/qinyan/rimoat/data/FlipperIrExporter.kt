package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.requireUiText
import java.util.Locale
import kotlin.math.abs

/** Exports static NEC and raw signals of a [RemoteProfile] to the published Flipper `.ir` format. */
object FlipperIrExporter {
    private const val MAX_PULSES = 20_000
    private const val MAX_TOTAL_DURATION_US = 2_000_000L

    fun encode(profile: RemoteProfile): String {
        val out = StringBuilder(512)
        out.append("Filetype: IR signals file\n")
        out.append("Version: 1\n")
        out.append("# Exported by Rimoat\n")

        var exportedCount = 0
        for (button in profile.buttons) {
            if (button.acAction != null && !button.isLearned && !profile.useStaticAcButtons) continue
            if (!button.hasSignal) continue

            val label = sanitizeSingleLineLabel(button.label, button.id)
            when (button.signalType) {
                SignalType.NEC -> {
                    val address = button.necAddress ?: continue
                    val command = button.necCommand ?: continue
                    requireUiText(command in 0..0xFF, R.string.msg_nec_button_invalid)
                    if (!button.necExtended) {
                        requireUiText(address in 0..0xFF, R.string.msg_nec_button_invalid)
                        out.append("#\n")
                        out.append("name: ").append(label).append('\n')
                        out.append("type: parsed\n")
                        out.append("protocol: NEC\n")
                        out.append(String.format(Locale.US, "address: %02X 00 00 00\n", address and 0xFF))
                        out.append(String.format(Locale.US, "command: %02X 00 00 00\n", command and 0xFF))
                    } else {
                        requireUiText(address in 0..0xFFFF, R.string.msg_nec_button_invalid)
                        val addrLo = address and 0xFF
                        val addrHi = (address ushr 8) and 0xFF
                        val cmdLo = command and 0xFF
                        val cmdInv = cmdLo.inv() and 0xFF
                        out.append("#\n")
                        out.append("name: ").append(label).append('\n')
                        out.append("type: parsed\n")
                        out.append("protocol: NECext\n")
                        out.append(String.format(Locale.US, "address: %02X %02X 00 00\n", addrLo, addrHi))
                        out.append(String.format(Locale.US, "command: %02X %02X 00 00\n", cmdLo, cmdInv))
                    }
                    exportedCount++
                }
                SignalType.RAW -> {
                    requireUiText(
                        button.frequencyHz in IrProtocolEncoder.MIN_FREQUENCY_HZ..IrProtocolEncoder.MAX_FREQUENCY_HZ &&
                            button.rawPattern.size in 1..MAX_PULSES,
                        R.string.msg_frequency_pulses_invalid
                    )
                    requireUiText(
                        button.rawPattern.all { it != 0 && it != Int.MIN_VALUE },
                        R.string.msg_pulses_invalid
                    )
                    val positivePulses = button.rawPattern.map { abs(it) }
                    requireUiText(
                        positivePulses.sumOf { it.toLong() } <= MAX_TOTAL_DURATION_US,
                        R.string.msg_pulses_invalid
                    )
                    out.append("#\n")
                    out.append("name: ").append(label).append('\n')
                    out.append("type: raw\n")
                    out.append("frequency: ").append(button.frequencyHz).append('\n')
                    out.append("duty_cycle: 0.330000\n")
                    out.append("data: ")
                    positivePulses.forEachIndexed { index, value ->
                        if (index > 0) out.append(' ')
                        out.append(value)
                    }
                    out.append('\n')
                    exportedCount++
                }
            }
        }

        if (exportedCount == 0) {
            throw UiTextException(UiText.Resource(R.string.migration_ir_export_no_signals))
        }

        val encoded = out.toString()
        checkUiText(
            encoded.toByteArray(Charsets.UTF_8).size <= RemoteBackupCodec.MAX_BYTES,
            R.string.msg_backup_split_needed
        )
        return encoded
    }

    private fun sanitizeSingleLineLabel(label: String, fallbackId: String): String {
        val cleaned = label
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(100)
        if (cleaned.isNotEmpty()) return cleaned
        return fallbackId
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
            .take(100)
            .ifEmpty { "Key" }
    }
}
