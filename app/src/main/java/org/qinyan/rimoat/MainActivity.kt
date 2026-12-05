package org.qinyan.rimoat

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.ui.DisplayRefreshRateController
import org.qinyan.rimoat.ui.components.HardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.LocalHardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private val pageViewModels by viewModels<PageViewModelStores>()
    private val refreshRateController by lazy { DisplayRefreshRateController(this) }
    private val hardwareVolumeKeyDispatcher = HardwareVolumeKeyDispatcher()
    private var widgetDestination by mutableStateOf<AppScreen?>(null)
    private var initialColdResumeConsumed = false

    private fun readWidgetDestination(intent: Intent?) {
        RemoteShortcutManager.remoteIdFromIntent(intent)?.let {
            widgetDestination = AppScreen.RemoteControl(it)
            return
        }
        if (intent?.action != "org.qinyan.rimoat.OPEN_WIDGET") return
        widgetDestination = when (intent.getStringExtra("widget_destination")) {
            "add" -> AppScreen.AddRemote
            "list" -> AppScreen.RemoteList
            else -> intent.getStringExtra("widget_remote_id")?.takeIf { it.isNotBlank() }
                ?.let { AppScreen.RemoteControl(it) } ?: AppScreen.RemoteList
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readWidgetDestination(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 33) {
            // AppCompatDelegate dispatches locale changes directly to Activity without ViewRootImpl.
            window?.decorView?.dispatchConfigurationChanged(newConfig)
        }
        org.qinyan.rimoat.i18n.AppLanguage.invalidate()
        (application as IrRemoteApplication).learnerManager.noHardwareLearner.refreshLanguage()
    }

    override fun onResume() {
        super.onResume()
        refreshRateController.start()
        (application as IrRemoteApplication).let { app ->
            val justCreatedProcess = !initialColdResumeConsumed &&
                (SystemClock.uptimeMillis() - app.coldLaunchTimestampUptimeMs) in 0L..1500L
            initialColdResumeConsumed = true
            app.learnerManager.noHardwareLearner.refreshLanguage()
            app.applicationScope.launch { app.widgets.configurationChanged() }
            if (!justCreatedProcess) {
                app.applicationScope.launch(Dispatchers.IO) {
                    app.transmitterManager.refreshHardware(fromForegroundResume = true)
                }
                app.refreshShortcuts()
            }
        }
    }

    override fun onPause() {
        hardwareVolumeKeyDispatcher.clearSession()
        refreshRateController.stop()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshRateController.update()
        } else {
            hardwareVolumeKeyDispatcher.onFocusLost()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (hardwareVolumeKeyDispatcher.dispatchKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) readWidgetDestination(intent)

        val app = application as IrRemoteApplication
        val themePreferences = app.themePreferences

        setContent {
            val composeView = LocalView.current
            DisposableEffect(composeView) {
                refreshRateController.bind(composeView)
                onDispose { refreshRateController.bind(null) }
            }
            val useDynamicColor by themePreferences.useDynamicColor.collectAsStateWithLifecycle()
            val colorMode by themePreferences.colorMode.collectAsStateWithLifecycle()
            val pureBlackBackground by themePreferences.pureBlackBackground.collectAsStateWithLifecycle()

            CompositionLocalProvider(LocalHardwareVolumeKeyDispatcher provides hardwareVolumeKeyDispatcher) {
                IrRemoteTheme(colorMode = colorMode, dynamicColor = useDynamicColor, pureBlackBackground = pureBlackBackground) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        AppNavHost(
                            app = app,
                            pageViewModels = pageViewModels,
                            widgetDestination = widgetDestination,
                            onWidgetDestinationConsumed = { widgetDestination = null },
                            isChangingConfigurations = { isChangingConfigurations }
                        )
                    }
                }
            }
        }
    }
}
