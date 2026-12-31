package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.core.content.ContextCompat
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.ui.components.catalogCategoryIcon

internal const val REMOTE_SHORTCUT_PREFIX = "remote:"
internal const val EXTRA_SHORTCUT_ICON_KEY = "shortcut_icon_key"
private const val SHORTCUT_ICON_BITMAP_PX = 216
private const val ADAPTIVE_GLYPH_FRACTION = 46f / 108f

internal fun shortcutIconKey(profile: RemoteProfile): String {
    val rawCode = profile.applianceType?.catalogCode ?: when (profile.category) {
        DeviceCategory.TV -> "tv"
        DeviceCategory.AC -> "air"
        DeviceCategory.FAN -> "fan"
        DeviceCategory.PROJECTOR -> "pjt"
        DeviceCategory.AUDIO -> "amp"
        DeviceCategory.CUSTOM -> "custom"
    }
    val normalized = rawCode.lowercase()
    return if (catalogCategoryIcon(normalized) != null) normalized else "custom"
}

internal fun renderShortcutIconBitmap(
    context: Context,
    iconKey: String,
    sizePx: Int = SHORTCUT_ICON_BITMAP_PX
): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val bgColor = ContextCompat.getColor(context, org.qinyan.rimoat.R.color.ic_launcher_bg)
    val fgColor = ContextCompat.getColor(context, org.qinyan.rimoat.R.color.ic_launcher_fg_primary)
    canvas.drawColor(bgColor)

    val vector = if (iconKey == "custom") null else catalogCategoryIcon(iconKey)
    if (vector == null) {
        val drawable = ContextCompat.getDrawable(context, org.qinyan.rimoat.R.drawable.ic_launcher_foreground)
        drawable?.setBounds(0, 0, sizePx, sizePx)
        drawable?.draw(canvas)
        return bitmap
    }

    val glyphSize = sizePx * ADAPTIVE_GLYPH_FRACTION
    val offset = (sizePx - glyphSize) / 2f
    val scaleX = glyphSize / vector.viewportWidth
    val scaleY = glyphSize / vector.viewportHeight
    canvas.save()
    canvas.translate(offset, offset)
    canvas.scale(scaleX, scaleY)
    drawVectorGroup(canvas, vector.root, fgColor)
    canvas.restore()
    return bitmap
}

private fun drawVectorGroup(canvas: Canvas, group: VectorGroup, fgColor: Int) {
    canvas.save()
    val hasTransform = group.translationX != 0f || group.translationY != 0f ||
        group.rotation != 0f || group.scaleX != 1f || group.scaleY != 1f
    if (hasTransform) {
        canvas.translate(group.translationX + group.pivotX, group.translationY + group.pivotY)
        if (group.rotation != 0f) canvas.rotate(group.rotation)
        if (group.scaleX != 1f || group.scaleY != 1f) canvas.scale(group.scaleX, group.scaleY)
        canvas.translate(-group.pivotX, -group.pivotY)
    }
    if (group.clipPathData.isNotEmpty()) {
        canvas.clipPath(group.clipPathData.toPath().asAndroidPath())
    }
    for (node in group) {
        when (node) {
            is VectorGroup -> drawVectorGroup(canvas, node, fgColor)
            is VectorPath -> {
                val androidPath = node.pathData.toPath().asAndroidPath()
                androidPath.fillType = if (node.pathFillType == PathFillType.EvenOdd) {
                    Path.FillType.EVEN_ODD
                } else {
                    Path.FillType.WINDING
                }
                if (node.fill != null && node.fillAlpha > 0f) {
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = fgColor
                        alpha = (node.fillAlpha.coerceIn(0f, 1f) * 255f).toInt()
                    }
                    canvas.drawPath(androidPath, fillPaint)
                }
                if (node.stroke != null && node.strokeAlpha > 0f && node.strokeLineWidth > 0f) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        color = fgColor
                        alpha = (node.strokeAlpha.coerceIn(0f, 1f) * 255f).toInt()
                        strokeWidth = node.strokeLineWidth
                    }
                    canvas.drawPath(androidPath, strokePaint)
                }
            }
        }
    }
    canvas.restore()
}

private fun buildShortcutIcon(context: Context, iconKey: String): Icon {
    val bitmap = renderShortcutIconBitmap(context, iconKey)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Icon.createWithAdaptiveBitmap(bitmap)
    } else {
        Icon.createWithBitmap(bitmap)
    }
}

internal data class RemoteShortcutState(
    val id: String,
    val dynamic: Boolean = false,
    val pinned: Boolean = false,
    val enabled: Boolean = true
)

internal data class RemoteShortcutPlan(
    val dynamic: List<RemoteProfile>,
    val pinned: List<RemoteProfile>,
    val removeDynamic: List<String>,
    val disable: List<String>,
    val enable: List<String>
)

/** Stable repository order breaks ties. Signal/state edits never change the ranking. */
internal fun planRemoteShortcuts(
    profiles: List<RemoteProfile>,
    existing: List<RemoteShortcutState>,
    capacity: Int,
    manualRemoteIds: Set<String>? = null
): RemoteShortcutPlan {
    val valid = profiles.filter { it.id.isNotBlank() }.distinctBy { it.id }
    val byShortcut = valid.associateBy { REMOTE_SHORTCUT_PREFIX + it.id }
    val candidates = if (manualRemoteIds == null) valid else valid.filter { it.id in manualRemoteIds }
    val selected = candidates.sortedWith(compareByDescending<RemoteProfile> { it.isFavorite }
        .thenByDescending { it.lastUsedAt }).take(capacity.coerceAtLeast(0))
    val selectedIds = selected.mapTo(mutableSetOf()) { REMOTE_SHORTCUT_PREFIX + it.id }
    val owned = existing.filter { it.id.startsWith(REMOTE_SHORTCUT_PREFIX) }
    return RemoteShortcutPlan(
        dynamic = selected,
        pinned = owned.filter { it.pinned }.mapNotNull { byShortcut[it.id] },
        removeDynamic = owned.filter { it.dynamic && it.id !in selectedIds }.map { it.id },
        disable = owned.filter { it.enabled && it.id !in byShortcut }.map { it.id },
        enable = owned.filter { !it.enabled && it.id in byShortcut }.map { it.id }
    )
}

/** Publishes panel navigation only. Call with a fully loaded, committed repository snapshot. */
class RemoteShortcutManager(context: Context) {
    private val appContext = context.applicationContext
    internal var iconBuilder: (Context, String) -> Icon = ::buildShortcutIcon

    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private fun resolveMaxPerActivity(platform: ShortcutManager): Int =
        platform.maxShortcutCountPerActivity.takeIf { it > 0 } ?: DEFAULT_MAX_SHORTCUT_COUNT

    fun maxRemoteShortcutCount(): Int {
        if (Build.VERSION.SDK_INT < 25) return DEFAULT_MAX_SHORTCUT_COUNT
        val platform = appContext.getSystemService(ShortcutManager::class.java) ?: return DEFAULT_MAX_SHORTCUT_COUNT
        val maxPerActivity = resolveMaxPerActivity(platform)
        val unrelatedDynamic = platform.dynamicShortcuts.count { !it.id.startsWith(REMOTE_SHORTCUT_PREFIX) }
        return (maxPerActivity - platform.manifestShortcuts.size - unrelatedDynamic).coerceAtLeast(0)
    }

    @Synchronized
    fun sync(profiles: List<RemoteProfile>, manualRemoteIds: Set<String>? = null): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT < 25) return@runCatching
        val platform = appContext.getSystemService(ShortcutManager::class.java) ?: return@runCatching
        val dynamic = platform.dynamicShortcuts
        val pinned = platform.pinnedShortcuts
        val existing = (dynamic + pinned).associateBy { it.id }
        val maxPerActivity = resolveMaxPerActivity(platform)
        val unrelatedDynamic = dynamic.count { !it.id.startsWith(REMOTE_SHORTCUT_PREFIX) }
        val capacity = (maxPerActivity - platform.manifestShortcuts.size - unrelatedDynamic).coerceAtLeast(0)
        val plan = planRemoteShortcuts(profiles, existing.values.map {
            RemoteShortcutState(it.id, it.isDynamic, it.isPinned, it.isEnabled)
        }, capacity, manualRemoteIds)

        // Invalidation is never postponed by a publication rate limit.
        if (plan.removeDynamic.isNotEmpty()) platform.removeDynamicShortcuts(plan.removeDynamic)
        if (plan.disable.isNotEmpty()) platform.disableShortcuts(plan.disable,
            AppLanguage.wrap(appContext).getString(R.string.shortcut_remote_unavailable))
        if (plan.enable.isNotEmpty()) platform.enableShortcuts(plan.enable)

        fun shortcutChanged(profile: RemoteProfile, rank: Int, name: String, iconKey: String): Boolean {
            val previous = existing[REMOTE_SHORTCUT_PREFIX + profile.id] ?: return true
            return previous.shortLabel != name || previous.longLabel != name ||
                previous.rank != rank ||
                previous.extras?.getString(EXTRA_SHORTCUT_ICON_KEY) != "v1:$iconKey" ||
                remoteIdFromIntent(previous.intent) != profile.id
        }
        fun buildShortcut(profile: RemoteProfile, rank: Int, name: String, iconKey: String): ShortcutInfo {
            val extras = PersistableBundle().apply { putString(EXTRA_SHORTCUT_ICON_KEY, "v1:$iconKey") }
            return ShortcutInfo.Builder(appContext, REMOTE_SHORTCUT_PREFIX + profile.id)
                .setShortLabel(name).setLongLabel(name).setRank(rank)
                .setIcon(iconBuilder(appContext, iconKey))
                .setExtras(extras)
                .setIntent(openRemoteIntent(appContext, profile.id)).build()
        }
        val appName by lazy(LazyThreadSafetyMode.NONE) { AppLanguage.wrap(appContext).getString(R.string.app_name) }
        val additions = plan.dynamic.mapIndexedNotNull { rank, profile ->
            val id = REMOTE_SHORTCUT_PREFIX + profile.id
            val name = profile.name.ifBlank { appName }
            val iconKey = shortcutIconKey(profile)
            if (shortcutChanged(profile, rank, name, iconKey) || existing[id]?.isDynamic != true) {
                buildShortcut(profile, rank, name, iconKey)
            } else {
                null
            }
        }
        if (additions.isNotEmpty()) check(platform.addDynamicShortcuts(additions)) { "Shortcut publication rate limited" }
        val desiredIds = plan.dynamic.mapTo(mutableSetOf()) { REMOTE_SHORTCUT_PREFIX + it.id }
        val pinUpdates = plan.pinned.mapNotNull { profile ->
            val id = REMOTE_SHORTCUT_PREFIX + profile.id
            if (id in desiredIds) return@mapNotNull null
            val rank = existing[id]?.rank ?: 0
            val name = profile.name.ifBlank { appName }
            val iconKey = shortcutIconKey(profile)
            if (shortcutChanged(profile, rank, name, iconKey)) {
                buildShortcut(profile, rank, name, iconKey)
            } else {
                null
            }
        }
        if (pinUpdates.isNotEmpty()) check(platform.updateShortcuts(pinUpdates)) { "Pinned shortcut update rate limited" }
    }

    companion object {
        const val DEFAULT_MAX_SHORTCUT_COUNT = 4
        const val ACTION_OPEN_REMOTE = "org.qinyan.rimoat.action.OPEN_REMOTE"
        const val EXTRA_REMOTE_ID = "shortcut_remote_id"

        fun openRemoteIntent(context: Context, remoteId: String): Intent =
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_REMOTE)
                .setData(Uri.Builder().scheme("rimoat").authority("remote").appendPath(remoteId).build())
                .putExtra(EXTRA_REMOTE_ID, remoteId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** The destination must still be resolved against the loaded repository by MainActivity. */
        fun remoteIdFromIntent(intent: Intent?): String? =
            if (intent?.action == ACTION_OPEN_REMOTE) intent.getStringExtra(EXTRA_REMOTE_ID)?.takeIf { it.isNotBlank() }
            else null
    }
}
