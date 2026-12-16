package org.qinyan.rimoat.widget

import android.appwidget.AppWidgetManager
import android.os.Bundle
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.compose

private val previewExecutor by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

@androidx.annotation.VisibleForTesting
fun createConfigurationPreviewHost(
    context: android.content.Context,
    widgetId: Int,
    providerInfo: android.appwidget.AppWidgetProviderInfo,
    executor: java.util.concurrent.Executor = previewExecutor
): android.appwidget.AppWidgetHostView = object : android.appwidget.AppWidgetHostView(
    WidgetPreviewComposer.previewContext(context)
) {
    init {
        viewTreeObserver.addOnScrollChangedListener { makePreviewOnly(this) }
        viewTreeObserver.addOnPreDrawListener {
            makePreviewOnly(this)
            true
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        makePreviewOnly(this)
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        // Collection rows can be rebound without laying out the host again.
        makePreviewOnly(this)
        super.dispatchDraw(canvas)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        makePreviewOnly(this)
        if (event.actionMasked != android.view.MotionEvent.ACTION_UP) return super.dispatchTouchEvent(event)
        val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
        return try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
    }

    // Allow preview lists to scroll without launching activities or sending commands.
    private fun makePreviewOnly(view: android.view.View) {
        if (view is android.widget.AdapterView<*>) {
            view.onItemClickListener = null
            view.onItemLongClickListener = null
        } else {
            if (view.hasOnClickListeners()) view.setOnClickListener(null)
            if (view.isClickable) view.isClickable = false
        }
        if (view.isLongClickable) {
            view.setOnLongClickListener(null)
            view.isLongClickable = false
        }
        if (view.isSoundEffectsEnabled) view.isSoundEffectsEnabled = false
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) makePreviewOnly(view.getChildAt(index))
        }
    }
}.apply {
    setAppWidget(widgetId, providerInfo)
    setPadding(0, 0, 0, 0)
    if (android.os.Build.VERSION.SDK_INT >= 26) setExecutor(executor)
    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

@OptIn(androidx.glance.ExperimentalGlanceApi::class, androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi::class)
@androidx.annotation.VisibleForTesting
suspend fun composeConfigurationPreview(
    context: android.content.Context,
    configuration: WidgetConfiguration,
    snapshot: WidgetSnapshot,
    availableSize: DpSize
): android.widget.RemoteViews {
    // Compose the same Glance content without starting a widget session. Sessions run a
    // WorkManager-style worker and write layout bookkeeping to a DataStore; a preview that is
    // closed or recomposed while that write is in flight can leave the store busy, and every
    // later preview then waits forever. GlanceRemoteViews renders the identical composables
    // (LocalSize = the canvas below) into one RemoteViews with no persistent state.
    val content: @androidx.compose.runtime.Composable () -> Unit = {
        WidgetColorTheme(snapshot) {
            RemoteWidgetContent(configuration.kind, -1,
                snapshot.copy(configurations = mapOf(-1 to configuration)), null)
        }
    }
    val options = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, availableSize.width.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, availableSize.width.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, availableSize.height.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, availableSize.height.value.toInt())
    }
    return androidx.glance.appwidget.GlanceRemoteViews().compose(
        context = context,
        size = availableSize,
        appWidgetOptions = options,
        content = content
    ).remoteViews
}
