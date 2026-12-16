package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import androidx.compose.ui.res.stringResource
import android.appwidget.AppWidgetManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.compose
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

/**
 * Responsive Glance renders layout buckets, then the Launcher measures that
 * RemoteViews tree using the actual allocation. Keep those two sizes separate so the editor
 * preview uses the app's canonical canvas when launcher allocations
 * include space outside the widget's content view.
 */
@androidx.annotation.VisibleForTesting
data class WidgetPreview(
    val displaySize: DpSize,
    val views: android.widget.RemoteViews?,
    val failed: Boolean = false,
    val onRetry: () -> Unit = {}
)

@OptIn(androidx.glance.ExperimentalGlanceApi::class)
@Composable
internal fun rememberConfigurationPreview(widgetId: Int, configuration: WidgetConfiguration?, snapshot: WidgetSnapshot): WidgetPreview {
    val sourceContext = LocalContext.current
    val device = LocalConfiguration.current
    val context = remember(sourceContext, android.content.res.Configuration(device)) {
        WidgetPreviewComposer.previewContext(sourceContext)
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WidgetPreviewComposer.cleanStaleLayouts(context) }
    }
    val availableSize = remember(widgetId, device.orientation, device.densityDpi) {
        widgetPreviewSize(context, widgetId, device.orientation)
    }
    val selected = remember(configuration, snapshot) { configuration?.let { value ->
        val ids = (value.shortcuts.map { it.remoteId } + value.remoteId).filter(String::isNotBlank).toSet()
        snapshot.copy(
            profiles = if (ids.isEmpty()) snapshot.profiles.take(1) else snapshot.profiles.filter { it.id in ids },
            configurations = mapOf(-1 to value),
            commands = snapshot.commands.filterKeys { it in ids },
            records = snapshot.records.filterKeys { it in ids },
            pendingAcSaves = snapshot.pendingAcSaves.filterKeys { it in ids },
            profileVersions = snapshot.profileVersions.filterKeys { it in ids }
        )
    } }
    val timeZone = java.util.TimeZone.getDefault()
    val use24HourClock = android.text.format.DateFormat.is24HourFormat(context)
    val previewKey = remember(configuration, selected, availableSize, device.uiMode, device.fontScale,
        device.densityDpi, device.locales.toLanguageTags(), timeZone.id, use24HourClock) {
        configurationPreviewKey(configuration, selected, availableSize, device, timeZone, use24HourClock)
    }
    var views by remember { mutableStateOf(WidgetPreviewComposer.cached(previewKey)) }
    var failed by remember { mutableStateOf(false) }
    var retryToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(previewKey, retryToken) {
        if (configuration == null || selected == null) return@LaunchedEffect
        failed = false
        views = WidgetPreviewComposer.cached(previewKey)
        if (views != null) return@LaunchedEffect
        val started = android.os.SystemClock.elapsedRealtime()
        // The composition itself runs in an application-lifetime scope; leaving this page or
        // changing the draft only stops waiting for it, never interrupts Glance mid-write.
        val deferred = WidgetPreviewComposer.request(previewKey) {
            composeConfigurationPreview(context, configuration, selected, availableSize)
        }
        try {
            views = kotlinx.coroutines.withTimeout(PREVIEW_TIMEOUT_MS) { deferred.await() }
            android.util.Log.d("RimoatWidget", "Preview composed in " +
                "${android.os.SystemClock.elapsedRealtime() - started}ms at $availableSize")
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            android.util.Log.e("RimoatWidget", "Configuration preview timed out after ${PREVIEW_TIMEOUT_MS}ms", e)
            failed = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.e("RimoatWidget", "Configuration preview failed", e)
            failed = true
        }
    }
    val onRetry: () -> Unit = remember(previewKey) {
        {
            WidgetPreviewComposer.clearInFlight(previewKey)
            retryToken += 1
        }
    }
    return WidgetPreview(availableSize, views, failed, onRetry)
}

private const val PREVIEW_TIMEOUT_MS = 10_000L

/** Encode versions and display inputs without reducing content to a collision-prone hash. */
@androidx.annotation.VisibleForTesting
fun configurationPreviewKey(
    configuration: WidgetConfiguration?,
    snapshot: WidgetSnapshot?,
    size: DpSize,
    device: android.content.res.Configuration,
    timeZone: java.util.TimeZone = java.util.TimeZone.getDefault(),
    use24HourClock: Boolean = true
): String = Json.encodeToString(listOf(
    size.width.value.toString(), size.height.value.toString(), device.uiMode.toString(),
    device.fontScale.toString(), device.densityDpi.toString(), device.locales.toLanguageTags(),
    Json.encodeToString(configuration),
    Json.encodeToString(snapshot?.profiles?.map { listOf(it.id, it.updatedAt.toString()) }),
    Json.encodeToString(snapshot?.commands?.mapValues { (_, commands) -> commands.map { it.id } }),
    // Receipts have a timestamp rather than a revision counter. Include their small state
    // payload as well so two operations in the same millisecond cannot share a stale preview.
    Json.encodeToString(snapshot?.records),
    Json.encodeToString(snapshot?.pendingAcSaves?.mapValues { (_, pending) ->
        listOf(pending.sequence.toString(), Json.encodeToString(pending.settings))
    }),
    Json.encodeToString(widgetTimerFreshnessKey(snapshot, timeZone, use24HourClock)),
    snapshot?.loaded.toString(), snapshot?.simulated.toString(), snapshot?.dynamicColor.toString(),
    snapshot?.colorMode.toString(), snapshot?.fontScale.toString(), snapshot?.isRtl.toString(),
    snapshot?.localeTags.orEmpty(), snapshot?.sending.toString(), (snapshot?.error != null).toString()
))

@Suppress("DEPRECATION")
internal fun widgetPreviewSize(context: android.content.Context, id: Int, orientation: Int): DpSize {
    val manager = AppWidgetManager.getInstance(context)
    val options = manager.getAppWidgetOptions(id)
    val info = manager.getAppWidgetInfo(id)
    val portrait = orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // Provider dimensions are resolved pixels; options are already dp. Before the
    // launcher supplies options, use the provider's requested initial dimensions.
    val density = context.resources.displayMetrics.density
    val minSize = info?.let { DpSize((it.minWidth / density).dp, (it.minHeight / density).dp) }
    val defaultWidth = (minSize?.width?.value ?: 160f).coerceAtLeast(128f)
    val defaultHeight = (minSize?.height?.value ?: 144f).coerceAtLeast(64f)
    val width = options.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
        .takeIf { it > 0 }?.toFloat() ?: defaultWidth
    val height = options.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        .takeIf { it > 0 }?.toFloat() ?: defaultHeight
    val sizes = if (android.os.Build.VERSION.SDK_INT >= 31)
        options.getParcelableArrayList<android.util.SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty() else emptyList()
    val optionsSize = sizes.filter { it.width > 0 && it.height > 0 }.minByOrNull {
        kotlin.math.abs(it.width - width) + kotlin.math.abs(it.height - height)
    }?.let { DpSize(it.width.dp, it.height.dp) } ?: DpSize(width.dp, height.dp)
    return previewCanvasSize(optionsSize)
}

private enum class PreviewDisplayState { LOADING, READY, UNAVAILABLE }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
@androidx.annotation.VisibleForTesting
fun ConfigurationPreview(widgetId: Int, preview: WidgetPreview, kind: WidgetKind = WidgetKind.PANEL) {
    val context = LocalContext.current
    var retryAttempt by remember(widgetId) { mutableIntStateOf(0) }
    val providerInfo = remember(context, widgetId, retryAttempt) {
        AppWidgetManager.getInstance(context).getAppWidgetInfo(widgetId)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        SectionHeader(
            text = stringResource(R.string.widget_preview),
            modifier = Modifier.align(Alignment.Start).padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = if (ExpressiveSurface.isDark) {
                MaterialTheme.colorScheme.surfaceContainerLowest
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                val scale = (maxWidth / preview.displaySize.width).coerceAtMost(1f)
                val unavailable = preview.failed || providerInfo == null
                val displayState = when {
                    preview.views != null && !preview.failed && providerInfo != null -> PreviewDisplayState.READY
                    unavailable -> PreviewDisplayState.UNAVAILABLE
                    else -> PreviewDisplayState.LOADING
                }
                StateSwap(displayState, modifier = Modifier.fillMaxWidth()) { state ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when (state) {
                            PreviewDisplayState.READY -> {
                                val views = preview.views
                                if (views != null && providerInfo != null) {
                                    Box(
                                        Modifier.size(preview.displaySize.width * scale, preview.displaySize.height * scale),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AndroidView(factory = { createConfigurationPreviewHost(it, widgetId, providerInfo) },
                                            modifier = Modifier.requiredSize(preview.displaySize.width, preview.displaySize.height).graphicsLayer {
                                                scaleX = scale; scaleY = scale
                                            }, update = { host ->
                                                if (host.tag !== views) {
                                                    host.tag = views
                                                    host.updateAppWidget(views)
                                                }
                                            })
                                    }
                                }
                            }
                            PreviewDisplayState.UNAVAILABLE -> {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(painterResource(when (kind) {
                                        WidgetKind.SINGLE -> org.qinyan.rimoat.widgets.R.drawable.widget_preview_single
                                        WidgetKind.PANEL -> org.qinyan.rimoat.widgets.R.drawable.widget_preview_panel
                                        WidgetKind.STATUS -> org.qinyan.rimoat.widgets.R.drawable.widget_preview_status
                                    }), contentDescription = null,
                                        modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().height(144.dp))
                                    Text(
                                        stringResource(R.string.widget_preview_unavailable),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                    TextButton(
                                        onClick = { retryAttempt++; preview.onRetry() },
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.screen_retry))
                                    }
                                }
                            }
                            PreviewDisplayState.LOADING -> {
                                Box(
                                    Modifier.size(preview.displaySize.width * scale, preview.displaySize.height * scale),
                                    contentAlignment = Alignment.Center
                                ) {
                                    ContainedLoadingIndicator()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
