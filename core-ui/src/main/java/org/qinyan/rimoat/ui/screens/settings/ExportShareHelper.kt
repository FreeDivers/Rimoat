package org.qinyan.rimoat.ui.screens.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.content.FileProvider
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.toAppError
import java.io.File
import java.util.UUID

/**
 * Manages temporary share files in private app cache (`cacheDir/shared_exports/`) exposed through
 * the existing `FileProvider` authority `${packageName}.updates` so exports can be shared in one
 * step via `Intent.ACTION_SEND` without going through SAF first.
 */
object ExportShareHelper {
    const val SHARE_CACHE_DIR = "shared_exports"
    const val SHARE_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    const val MAX_CACHED_SHARE_ENTRIES = 12

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.updates"

    fun shareCacheDirectory(cacheDir: File): File = File(cacheDir, SHARE_CACHE_DIR)

    /** Removes expired share files/directories and caps retained cache entries to prevent growth. */
    fun cleanupStaleShareCache(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = SHARE_CACHE_MAX_AGE_MS,
        maxEntries: Int = MAX_CACHED_SHARE_ENTRIES
    ) {
        val root = shareCacheDirectory(cacheDir)
        if (!root.exists() || !root.isDirectory) return
        val cutoff = nowMs - maxAgeMs
        val children = root.listFiles().orEmpty()
        val retained = mutableListOf<File>()
        for (entry in children) {
            val modified = latestModifiedTime(entry)
            if (modified < cutoff) {
                runCatching { entry.deleteRecursively() }
            } else {
                retained += entry
            }
        }
        if (retained.size > maxEntries) {
            retained.sortBy { latestModifiedTime(it) }
            val excess = retained.size - maxEntries
            for (index in 0 until excess) {
                runCatching { retained[index].deleteRecursively() }
            }
        }
    }

    /**
     * Cleans stale share cache entries and writes [text] as UTF-8 inside an isolated subdirectory
     * under `cacheDir/shared_exports/` while preserving a clean user-facing [fileName].
     */
    fun writeShareFile(
        cacheDir: File,
        fileName: String,
        text: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        cleanupStaleShareCache(cacheDir = cacheDir, nowMs = nowMs)
        val root = shareCacheDirectory(cacheDir)
        if (!root.exists()) {
            check(root.mkdirs() || root.isDirectory) { "Unable to create share cache directory" }
        }
        val safeName = sanitizeShareFileName(fileName)
        val sessionDir = File(root, "${nowMs}_${UUID.randomUUID().toString().take(8)}")
        check(sessionDir.mkdirs() || sessionDir.isDirectory) { "Unable to create share session directory" }
        val target = File(sessionDir, safeName)
        val temp = File(sessionDir, ".${safeName}.tmp")
        try {
            temp.writeBytes(text.toByteArray(Charsets.UTF_8))
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target.setLastModified(nowMs)
            sessionDir.setLastModified(nowMs)
            return target
        } catch (e: Exception) {
            runCatching { sessionDir.deleteRecursively() }
            throw e
        }
    }

    fun buildDirectShareIntent(
        context: Context,
        file: File,
        mimeType: String,
        chooserTitle: String
    ): Intent {
        require(file.isFile) { "Share target must be an existing file" }
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context.findActivityOrNull() == null) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun launchDirectShare(
        context: Context,
        file: File,
        mimeType: String,
        chooserTitle: String,
        onError: (AppError) -> Unit
    ): Boolean {
        return try {
            context.startActivity(buildDirectShareIntent(context, file, mimeType, chooserTitle))
            true
        } catch (e: ActivityNotFoundException) {
            onError(e.toAppError(R.string.screen_share_unavailable))
            false
        } catch (e: Exception) {
            onError(e.toAppError(R.string.home_share_direct_failed))
            false
        }
    }

    @androidx.annotation.VisibleForTesting
fun sanitizeShareFileName(raw: String, fallback: String = "Rimoat-export.json"): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.map { ch ->
            if (ch.isISOControl() || ch in "<>:\"/\\|?*") '_' else ch
        }.joinToString("").trim().trim('.').take(96).trimEnd('.', ' ')
        return cleaned.ifBlank { fallback }
    }

    private fun latestModifiedTime(file: File): Long {
        if (!file.isDirectory) return file.lastModified()
        var latest = file.lastModified()
        file.listFiles().orEmpty().forEach { child ->
            val childMod = latestModifiedTime(child)
            if (childMod > latest) latest = childMod
        }
        return latest
    }

    private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivityOrNull()
        else -> null
    }
}

/** True when [RemoteProfile] has at least one static NEC or raw signal exportable to Flipper `.ir`. */
fun RemoteProfile.hasExportableFlipperIrSignals(): Boolean = buttons.any { button ->
    val isDynamicAcKey = button.acAction != null && !button.isLearned && !useStaticAcButtons
    !isDynamicAcKey && button.hasSignal
}

/** True when this remote is a dynamic catalog AC profile without any static learned/exportable signals. */
fun RemoteProfile.isDynamicCatalogAcWithoutStaticSignals(): Boolean =
    !hasExportableFlipperIrSignals() &&
        (acProtocolId != null || effectiveApplianceType() == ApplianceType.AC) &&
        !useStaticAcButtons
