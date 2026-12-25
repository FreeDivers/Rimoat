package org.qinyan.rimoat.tile

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import java.security.SecureRandom
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.selectColdStartRemote

const val EXTRA_FROM_QUICK_TILE = "org.qinyan.rimoat.extra.FROM_QUICK_TILE"
const val ACTION_OPEN_QUICK_TILE_HOME = "org.qinyan.rimoat.action.OPEN_QUICK_TILE_HOME"
internal const val REQUEST_CODE_QUICK_TILE_LAUNCH = 0x517E
private const val EXTRA_QUICK_TILE_TOKEN = "org.qinyan.rimoat.extra.QUICK_TILE_TOKEN"

/**
 * Issues single-use, bounded, time-limited in-process tokens for Quick Tile launches so external
 * callers targeting the exported [MainActivity] cannot spoof lock-screen display or wake flags.
 */
internal object QuickTileLaunchGuard {
    private const val MAX_PENDING_TOKENS = 8
    private const val TOKEN_TTL_MS = 30_000L
    private const val TOKEN_BYTES = 16
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    private data class PendingLaunch(
        val remoteId: String?,
        val issuedAtElapsedMs: Long
    )

    private val lock = Any()
    private val random = SecureRandom()
    private val pendingTokens = LinkedHashMap<String, PendingLaunch>()

    fun issue(remoteId: String?): String {
        val nowMs = SystemClock.elapsedRealtime()
        val token = nextToken()
        synchronized(lock) {
            pruneExpiredLocked(nowMs)
            while (pendingTokens.size >= MAX_PENDING_TOKENS) {
                val eldest = pendingTokens.entries.iterator()
                if (eldest.hasNext()) {
                    eldest.next()
                    eldest.remove()
                }
            }
            pendingTokens[token] = PendingLaunch(
                remoteId = remoteId,
                issuedAtElapsedMs = nowMs
            )
        }
        return token
    }

    fun isValid(intent: Intent?): Boolean {
        val (validShape, remoteId) = extractTarget(intent)
        if (!validShape) return false
        val token = readToken(intent) ?: return false
        val nowMs = SystemClock.elapsedRealtime()
        return synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val entry = pendingTokens[token] ?: return@synchronized false
            entry.remoteId == remoteId
        }
    }

    fun consume(intent: Intent?): Boolean {
        val (validShape, remoteId) = extractTarget(intent)
        if (!validShape) return false
        val token = readToken(intent) ?: return false
        runCatching { intent?.removeExtra(EXTRA_QUICK_TILE_TOKEN) }
        runCatching { intent?.removeExtra(EXTRA_FROM_QUICK_TILE) }
        val nowMs = SystemClock.elapsedRealtime()
        return synchronized(lock) {
            pruneExpiredLocked(nowMs)
            val entry = pendingTokens[token] ?: return@synchronized false
            if (entry.remoteId != remoteId) return@synchronized false
            pendingTokens.remove(token)
            true
        }
    }

    private fun extractTarget(intent: Intent?): Pair<Boolean, String?> {
        if (intent == null) return false to null
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false to null
        if (intent.component?.className != MainActivity::class.java.name) return false to null
        return when (intent.action) {
            ACTION_OPEN_QUICK_TILE_HOME -> true to null
            RemoteShortcutManager.ACTION_OPEN_REMOTE -> {
                val remoteId = RemoteShortcutManager.remoteIdFromIntent(intent) ?: return false to null
                true to remoteId
            }
            else -> false to null
        }
    }

    private fun readToken(intent: Intent?): String? =
        runCatching { intent?.getStringExtra(EXTRA_QUICK_TILE_TOKEN) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iterator = pendingTokens.entries.iterator()
        while (iterator.hasNext()) {
            val elapsed = nowMs - iterator.next().value.issuedAtElapsedMs
            if (elapsed < 0L || elapsed > TOKEN_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private fun nextToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 0xFF
                append(HEX_DIGITS[value ushr 4])
                append(HEX_DIGITS[value and 0x0F])
            }
        }
    }
}

/**
 * Resolves the target remote for the Quick Settings tile.
 * Reuses [selectColdStartRemote] for most-recently-used ranking and falls back to the first
 * saved remote when multiple remotes exist without recorded usage.
 */
internal fun selectQuickTileRemote(
    remotes: List<RemoteProfile>,
    hasLoadError: Boolean = false
): RemoteProfile? {
    if (hasLoadError) return null
    selectColdStartRemote(remotes = remotes, hasLoadError = false)?.let { return it }
    return remotes.firstOrNull { it.id.isNotBlank() }
}

/**
 * Builds the [MainActivity] launch intent for a Quick Settings tile tap.
 * Targets the resolved remote panel directly, or Home when no saved remotes exist.
 */
internal fun buildQuickTileLaunchIntent(
    context: Context,
    remoteId: String?
): Intent {
    val resolvedId = remoteId?.takeIf { it.isNotBlank() }
    val token = QuickTileLaunchGuard.issue(resolvedId)
    return if (resolvedId != null) {
        RemoteShortcutManager.openRemoteIntent(context, resolvedId)
            .putExtra(EXTRA_QUICK_TILE_TOKEN, token)
    } else {
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_QUICK_TILE_HOME)
            .putExtra(EXTRA_QUICK_TILE_TOKEN, token)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
    }
}

internal fun isQuickTileIntent(intent: Intent?): Boolean =
    QuickTileLaunchGuard.isValid(intent)

internal fun consumeQuickTileIntent(intent: Intent?): Boolean =
    QuickTileLaunchGuard.consume(intent)

/**
 * Returns true when an outgoing Activity intent leaves the lock-screen remote control boundary
 * (for example, SAF file import/export pickers, share sheets, app updates, or system settings).
 */
internal fun isSensitiveLockScreenActivityIntent(intent: Intent?): Boolean {
    if (intent == null) return false
    return intent.component?.className != MainActivity::class.java.name
}
