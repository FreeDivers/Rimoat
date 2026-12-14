package org.qinyan.rimoat

import android.app.Application
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.ComposeCompatibility
import org.qinyan.rimoat.widget.WidgetEntryPoint

class IrRemoteApplication : Application(), WidgetEntryPoint.Owner {
    internal val graph by lazy { applicationGraph(this) }
    override val widgetEntryPoint: WidgetEntryPoint by lazy { graph.get() }
    private var startup: AppStartup? = null
    internal var coldLaunchTimestampUptimeMs: Long = 0L
        private set

    override fun onCreate() {
        ComposeCompatibility.initialize()
        super.onCreate()
        coldLaunchTimestampUptimeMs = android.os.SystemClock.uptimeMillis()
        AppLanguage.initialize(this)
        AppStrings.initialize(this)
        startup = graph.get<AppStartup>().also { it.start() }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.invalidate()
        startup?.onConfigurationChanged()
    }
}
