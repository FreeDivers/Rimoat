package org.qinyan.rimoat.tile

import android.content.Context
import android.content.Intent
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.selectColdStartRemote

const val EXTRA_FROM_QUICK_TILE = "org.qinyan.rimoat.extra.FROM_QUICK_TILE"
const val ACTION_OPEN_QUICK_TILE_HOME = "org.qinyan.rimoat.action.OPEN_QUICK_TILE_HOME"
internal const val REQUEST_CODE_QUICK_TILE_LAUNCH = 0x517E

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
    return if (resolvedId != null) {
        RemoteShortcutManager.openRemoteIntent(context, resolvedId)
            .putExtra(EXTRA_FROM_QUICK_TILE, true)
    } else {
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_QUICK_TILE_HOME)
            .putExtra(EXTRA_FROM_QUICK_TILE, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
    }
}

internal fun isQuickTileIntent(intent: Intent?): Boolean =
    intent?.getBooleanExtra(EXTRA_FROM_QUICK_TILE, false) == true

/**
 * Returns true when an outgoing Activity intent leaves the lock-screen remote control boundary
 * (for example, SAF file import/export pickers, share sheets, app updates, or system settings).
 */
internal fun isSensitiveLockScreenActivityIntent(intent: Intent?): Boolean {
    if (intent == null) return false
    return intent.component?.className != MainActivity::class.java.name
}
