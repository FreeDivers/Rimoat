package org.qinyan.rimoat.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.requireUiText
import java.io.IOException

class BackupWriteException(cause: Exception) : IOException(cause)

class BackupFileStore(private val context: Context) {
    suspend fun read(uri: Uri): List<RemoteProfile> = readDocument(uri).backup.remotes

    suspend fun readDocument(
        uri: Uri,
        infrared: Boolean = false,
        targetApplianceType: ApplianceType? = null
    ): ImportDocument = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                requireUiText(output.size() + n <= RemoteBackupCodec.MAX_BYTES, R.string.msg_backup_too_large)
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        } ?: throw UiTextException(UiText.Resource(R.string.msg_file_read_failed))
        val text = bytes.toString(Charsets.UTF_8)
        if (infrared) {
            val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "IR.ir"
            IrFileImporter.decode(text, name, targetApplianceType)
        } else {
            ImportDocument(RemoteBackupCodec.decodeBackup(text))
        }
    }

    suspend fun write(uri: Uri, text: String, infrared: Boolean = false) = withContext(Dispatchers.IO) {
        // Run full import-equivalent preflight before opening the target document with truncation mode.
        val bytes = validateWritableBytes(text, infrared)
        try {
            // Opening a document for truncation can change it before the first write.
            val output = context.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("No output stream for the selected document")
            output.use {
                it.write(bytes)
                it.flush()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw BackupWriteException(e)
        }
    }

    private fun validateWritableBytes(text: String, infrared: Boolean): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (infrared) {
            requireUiText(bytes.size <= RemoteBackupCodec.MAX_BYTES, R.string.msg_backup_split_needed)
            val document = IrFileImporter.decode(text, "export.ir")
            RemoteBackupCodec.validateBackup(document.backup)
        } else {
            RemoteBackupCodec.verifyExternalBackupPayload(text)
        }
        return bytes
    }
}
