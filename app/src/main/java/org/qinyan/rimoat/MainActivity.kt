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
import org.qinyan.rimoat.ui.components.LocalThemePreferences

class MainActivity : AppCompatActivity() {
    private val process get() = application as IrRemoteApplication
    private val entry by lazy { process.graph.get<MainEntryPoint>() }
    private val refreshRateController by lazy { DisplayRefreshRateController(this) }
    private val hardwareVolumeKeyDispatcher = HardwareVolumeKeyDispatcher()
    private var widgetDestination by mutableStateOf<AppScreen?>(null)
    private var widgetTimerRemoteId by mutableStateOf<String?>(null)
    private var coldStartAutoOpenEligible by mutableStateOf(false)
    private var initialColdResumeConsumed = false

    private fun readWidgetDestination(intent: Intent?) {
        val parsed = parseWidgetNavigationTarget(intent) ?: return
        widgetDestination = parsed.screen
        widgetTimerRemoteId = parsed.timerRemoteId
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        coldStartAutoOpenEligible = false
        readWidgetDestination(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 33) {
            // AppCompatDelegate dispatches locale changes directly to Activity without ViewRootImpl.
            window?.decorView?.dispatchConfigurationChanged(newConfig)
        }
        org.qinyan.rimoat.i18n.AppLanguage.invalidate()
        entry.learnerManager.noHardwareLearner.refreshLanguage()
    }

    override fun onResume() {
        super.onResume()
        refreshRateController.start()
        val justCreatedProcess = !initialColdResumeConsumed &&
            (SystemClock.uptimeMillis() - process.coldLaunchTimestampUptimeMs) in 0L..1500L
        initialColdResumeConsumed = true
        entry.learnerManager.noHardwareLearner.refreshLanguage()
        entry.startup.onResume(justCreatedProcess)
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
        if (savedInstanceState == null) {
            readWidgetDestination(intent)
            coldStartAutoOpenEligible = widgetDestination == null && isNormalColdLaunchIntent(intent)
        } else {
            coldStartAutoOpenEligible = false
        }

        val themePreferences = entry.themePreferences

        setContent {
            val composeView = LocalView.current
            DisposableEffect(composeView) {
                refreshRateController.bind(composeView)
                onDispose { refreshRateController.bind(null) }
            }
            val useDynamicColor by themePreferences.useDynamicColor.collectAsStateWithLifecycle()
            val colorMode by themePreferences.colorMode.collectAsStateWithLifecycle()
            val pureBlackBackground by themePreferences.pureBlackBackground.collectAsStateWithLifecycle()

            CompositionLocalProvider(
                LocalHardwareVolumeKeyDispatcher provides hardwareVolumeKeyDispatcher,
                LocalThemePreferences provides themePreferences
            ) {
                IrRemoteTheme(colorMode = colorMode, dynamicColor = useDynamicColor, pureBlackBackground = pureBlackBackground) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        AppNavHost(
                            entry = entry,
                            widgetDestination = widgetDestination,
                            onWidgetDestinationConsumed = { widgetDestination = null },
                            allowColdStartAutoOpen = coldStartAutoOpenEligible,
                            onColdStartAutoOpenConsumed = { coldStartAutoOpenEligible = false },
                            widgetTimerRemoteId = widgetTimerRemoteId,
                            onWidgetTimerConsumed = { widgetTimerRemoteId = null }
                        )
                    }
                }
            }
        }
    }

    internal data class WidgetNavigationTarget(
        val screen: AppScreen,
        val timerRemoteId: String? = null
    )

    internal companion object {
        internal fun parseWidgetNavigationTarget(intent: Intent?): WidgetNavigationTarget? {
            RemoteShortcutManager.remoteIdFromIntent(intent)?.let {
                return WidgetNavigationTarget(AppScreen.RemoteControl(it))
            }
            deepLinkRemoteIdFromIntent(intent)?.let {
                return WidgetNavigationTarget(AppScreen.RemoteControl(it))
            }
            if (intent?.action != "org.qinyan.rimoat.OPEN_WIDGET") return null
            val remoteId = intent.getStringExtra("widget_remote_id")?.takeIf { it.isNotBlank() }
            return when (intent.getStringExtra("widget_destination")) {
                "add" -> WidgetNavigationTarget(AppScreen.AddRemote())
                "list" -> WidgetNavigationTarget(AppScreen.RemoteList)
                "timer" -> if (remoteId != null) {
                    WidgetNavigationTarget(AppScreen.RemoteControl(remoteId), timerRemoteId = remoteId)
                } else {
                    WidgetNavigationTarget(AppScreen.RemoteList)
                }
                else -> WidgetNavigationTarget(
                    remoteId?.let { AppScreen.RemoteControl(it) } ?: AppScreen.RemoteList
                )
            }
        }

        internal fun deepLinkRemoteIdFromIntent(intent: Intent?): String? {
            val data = intent?.data ?: return null
            if (data.scheme != "rimoat" || data.authority != "remote") return null
            return data.pathSegments.singleOrNull()?.takeIf { it.isNotBlank() }
        }

        internal fun isNormalColdLaunchIntent(intent: Intent?): Boolean {
            if (intent == null) return true
            val action = intent.action
            if (action != null && action != Intent.ACTION_MAIN) return false
            if (intent.data != null) return false
            if (intent.hasExtra("widget_destination") ||
                intent.hasExtra("widget_remote_id") ||
                intent.hasExtra(RemoteShortcutManager.EXTRA_REMOTE_ID)
            ) {
                return false
            }
            return true
        }
    }
}
