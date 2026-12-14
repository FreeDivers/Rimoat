package org.qinyan.rimoat.widget

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.ThemePreferences

/** Android creates Glance callbacks, receivers and workers independently of the UI. */
class WidgetEntryPoint(
    val widgets: WidgetRuntime,
    val themePreferences: ThemePreferences,
    private val scope: CoroutineScope
) {
    interface Owner { val widgetEntryPoint: WidgetEntryPoint }

    fun refresh() {
        scope.launch { widgets.configurationChanged() }
    }
}

internal val Context.widgetEntry: WidgetEntryPoint
    get() = (applicationContext as WidgetEntryPoint.Owner).widgetEntryPoint
