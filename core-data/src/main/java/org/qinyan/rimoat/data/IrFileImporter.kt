package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.requireUiText

/** Unified infrared file decoder routing Flipper `.ir`, LIRC `.conf`, and Pronto Hex inputs by content. */
object IrFileImporter {
    fun decode(
        text: String,
        fileName: String,
        targetApplianceType: ApplianceType? = null
    ): ImportDocument {
        requireUiText(
            text.toByteArray(Charsets.UTF_8).size <= RemoteBackupCodec.MAX_BYTES,
            R.string.msg_backup_too_large
        )
        return when {
            looksLikeFlipperIr(text) -> FlipperIrImporter.decode(text, fileName, targetApplianceType)
            LircIrImporter.looksLikeLirc(text) -> LircIrImporter.decode(text, fileName, targetApplianceType)
            ProntoHexImporter.looksLikeProntoHex(text) -> ProntoHexImporter.decode(text, fileName, targetApplianceType)
            else -> throw UiTextException(UiText.Resource(R.string.migration_ir_invalid))
        }
    }

    private fun looksLikeFlipperIr(text: String): Boolean {
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            return line.startsWith("Filetype:")
        }
        return false
    }
}
