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
): android.appwidget.AppWidgetHostView = createConfigurationPreviewHost(
    context = context,
    widgetId = widgetId,
    providerInfo = providerInfo,
    executor = executor,
    onSubtreeSanitized = null
)

@androidx.annotation.VisibleForTesting
fun createConfigurationPreviewHost(
    context: android.content.Context,
    widgetId: Int,
    providerInfo: android.appwidget.AppWidgetProviderInfo,
    executor: java.util.concurrent.Executor = previewExecutor,
    onSubtreeSanitized: ((android.view.View) -> Unit)? = null
): android.appwidget.AppWidgetHostView = ConfigurationPreviewHostView(
    context = WidgetPreviewComposer.previewContext(context),
    executor = executor,
    onSubtreeSanitized = onSubtreeSanitized
).apply {
    setAppWidget(widgetId, providerInfo)
    setPadding(0, 0, 0, 0)
    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

private class ConfigurationPreviewHostView(
    context: android.content.Context,
    executor: java.util.concurrent.Executor,
    private val onSubtreeSanitized: ((android.view.View) -> Unit)?
) : android.appwidget.AppWidgetHostView(context) {
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val scheduledGeneration = java.util.concurrent.atomic.AtomicInteger(0)
    private val adapterWatchers = java.util.WeakHashMap<android.widget.AdapterView<*>, AdapterViewWatcher>()
    private var cleanedGeneration = 0
    private var asyncScheduledInCurrentUpdate = false
    private var preparedInCurrentUpdate = false
    private var preparedView: android.view.View? = null

    init {
        clearViewActions(this)
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val hostRef = java.lang.ref.WeakReference(this)
            super.setExecutor { command ->
                val host = hostRef.get()
                if (host == null) {
                    executor.execute(command)
                    return@setExecutor
                }
                host.asyncScheduledInCurrentUpdate = true
                val taskGeneration = host.scheduledGeneration.incrementAndGet()
                executor.execute {
                    try {
                        command.run()
                    } finally {
                        mainHandler.post {
                            hostRef.get()?.onAsyncApplyFinished(taskGeneration)
                        }
                    }
                }
            }
        }
    }

    override fun updateAppWidget(remoteViews: android.widget.RemoteViews?) {
        preparedView = null
        asyncScheduledInCurrentUpdate = false
        preparedInCurrentUpdate = false
        val updateGeneration = scheduledGeneration.incrementAndGet()
        super.updateAppWidget(remoteViews)
        if (!asyncScheduledInCurrentUpdate && !preparedInCurrentUpdate) {
            if (cleanedGeneration < updateGeneration) cleanedGeneration = updateGeneration
            sanitizeHostChildren()
        }
    }

    override fun prepareView(view: android.view.View) {
        super.prepareView(view)
        // Fresh inflation calls prepareView() immediately before addView(); remember the root so
        // onViewAdded() does not scan the same subtree a second time.
        preparedView = view
        preparedInCurrentUpdate = true
        val currentGeneration = scheduledGeneration.get()
        if (cleanedGeneration < currentGeneration) cleanedGeneration = currentGeneration
        sanitizeSubtree(view)
    }

    override fun onViewAdded(child: android.view.View) {
        super.onViewAdded(child)
        if (child === preparedView) {
            preparedView = null
            return
        }
        sanitizeSubtree(child)
    }

    override fun onDetachedFromWindow() {
        preparedView = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked != android.view.MotionEvent.ACTION_UP) return super.dispatchTouchEvent(event)
        val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
        return try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
    }

    private fun onAsyncApplyFinished(taskGeneration: Int) {
        // In-place reapply skips prepareView() and onViewAdded(), so sanitize once after
        // RemoteViews actions finish on the main thread.
        if (taskGeneration != scheduledGeneration.get() || cleanedGeneration >= taskGeneration) return
        cleanedGeneration = taskGeneration
        sanitizeHostChildren()
    }

    private fun sanitizeHostChildren() {
        onSubtreeSanitized?.invoke(this)
        clearViewActions(this)
        for (index in 0 until childCount) sanitizeNode(getChildAt(index))
    }

    private fun sanitizeSubtree(view: android.view.View) {
        onSubtreeSanitized?.invoke(view)
        sanitizeNode(view)
    }

    private fun sanitizeAdapterChildren(adapterView: android.widget.AdapterView<*>) {
        onSubtreeSanitized?.invoke(adapterView)
        clearViewActions(adapterView)
        for (index in 0 until adapterView.childCount) sanitizeNode(adapterView.getChildAt(index))
    }

    private fun sanitizeNode(view: android.view.View) {
        clearViewActions(view)
        if (view is android.widget.AdapterView<*>) {
            val watcher = adapterWatchers[view]
            if (watcher == null) {
                adapterWatchers[view] = AdapterViewWatcher(
                    adapterView = view,
                    onSanitizeSubtree = ::sanitizeSubtree,
                    onSanitizeAdapter = ::sanitizeAdapterChildren
                ).also { it.attach() }
            } else {
                watcher.syncAdapter()
            }
        }
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) sanitizeNode(view.getChildAt(index))
        }
    }
}

// Allow preview lists to scroll without launching activities, sending commands, or playing sounds.
private fun clearViewActions(view: android.view.View) {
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
}

private class AdapterViewWatcher(
    private val adapterView: android.widget.AdapterView<*>,
    private val onSanitizeSubtree: (android.view.View) -> Unit,
    private val onSanitizeAdapter: (android.widget.AdapterView<*>) -> Unit
) : android.view.ViewGroup.OnHierarchyChangeListener,
    android.view.View.OnLayoutChangeListener,
    android.view.View.OnAttachStateChangeListener,
    android.view.View.OnScrollChangeListener {
    private var registeredAdapter: android.widget.Adapter? = null
    private var dataDirty = false
    private var detachedSinceAttach = false
    private var lastFirstVisible = -1
    private var lastVisibleCount = -1
    private var lastTotalCount = -1

    private val dataSetObserver = object : android.database.DataSetObserver() {
        override fun onChanged() {
            dataDirty = true
        }

        override fun onInvalidated() {
            dataDirty = true
        }
    }

    fun attach() {
        adapterView.setOnHierarchyChangeListener(this)
        adapterView.addOnLayoutChangeListener(this)
        adapterView.addOnAttachStateChangeListener(this)
        // Use View.OnScrollChangeListener rather than AbsListView.OnScrollListener:
        // AbsListView.invokeOnItemScrollListener() always calls onScrollChanged(0, 0, 0, 0)
        // after scroll and layout updates without replacing any adapter scroll listener.
        adapterView.setOnScrollChangeListener(this)
        syncAdapter()
        recordVisibleWindow()
    }

    fun syncAdapter() {
        val currentAdapter = adapterView.adapter
        if (currentAdapter !== registeredAdapter) {
            unregisterObserver()
            registeredAdapter = currentAdapter
            currentAdapter?.registerDataSetObserver(dataSetObserver)
            dataDirty = true
        }
    }

    private fun unregisterObserver() {
        registeredAdapter?.unregisterDataSetObserver(dataSetObserver)
        registeredAdapter = null
    }

    private fun recordVisibleWindow() {
        lastFirstVisible = adapterView.firstVisiblePosition
        lastVisibleCount = adapterView.childCount
        lastTotalCount = adapterView.count
    }

    private fun hasVisibleWindowChanged(first: Int, visible: Int, total: Int): Boolean =
        first != lastFirstVisible || visible != lastVisibleCount || total != lastTotalCount

    private fun sanitizeIfDirtyOrWindowChanged(first: Int, visible: Int, total: Int) {
        if (!dataDirty && !hasVisibleWindowChanged(first, visible, total)) return
        dataDirty = false
        lastFirstVisible = first
        lastVisibleCount = visible
        lastTotalCount = total
        onSanitizeAdapter(adapterView)
    }

    override fun onChildViewAdded(parent: android.view.View?, child: android.view.View?) {
        if (child != null) onSanitizeSubtree(child)
    }

    override fun onChildViewRemoved(parent: android.view.View?, child: android.view.View?) = Unit

    override fun onScrollChange(
        v: android.view.View?,
        scrollX: Int,
        scrollY: Int,
        oldScrollX: Int,
        oldScrollY: Int
    ) {
        sanitizeIfDirtyOrWindowChanged(
            adapterView.firstVisiblePosition,
            adapterView.childCount,
            adapterView.count
        )
    }

    override fun onLayoutChange(
        v: android.view.View?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int
    ) {
        syncAdapter()
        sanitizeIfDirtyOrWindowChanged(
            adapterView.firstVisiblePosition,
            adapterView.childCount,
            adapterView.count
        )
    }

    override fun onViewAttachedToWindow(v: android.view.View) {
        if (detachedSinceAttach) {
            detachedSinceAttach = false
            dataDirty = true
        }
        syncAdapter()
    }

    override fun onViewDetachedFromWindow(v: android.view.View) {
        unregisterObserver()
        detachedSinceAttach = true
    }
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
