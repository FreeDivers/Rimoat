package org.qinyan.rimoat

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.tile.ACTION_OPEN_QUICK_TILE_HOME
import org.qinyan.rimoat.tile.consumeQuickTileIntent
import org.qinyan.rimoat.tile.isQuickTileIntent
import org.qinyan.rimoat.tile.isSensitiveLockScreenActivityIntent
import org.qinyan.rimoat.ui.DisplayRefreshRateController
import org.qinyan.rimoat.ui.components.HardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.LocalHardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.LocalThemePreferences
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

class MainActivity : AppCompatActivity() {
    private val process get() = application as IrRemoteApplication
    private val entry by lazy { process.graph.get<MainEntryPoint>() }
    private val refreshRateController by lazy { DisplayRefreshRateController(this) }
    private val hardwareVolumeKeyDispatcher = HardwareVolumeKeyDispatcher()
    private var widgetDestination by mutableStateOf<AppScreen?>(null)
    private var widgetTimerRemoteId by mutableStateOf<String?>(null)
    private var coldStartAutoOpenEligible by mutableStateOf(false)
    private var quickTileSessionActive by mutableStateOf(false)
    private var quickTileLockedRemoteId by mutableStateOf<String?>(null)
    private var isKeyguardLockedState by mutableStateOf(false)
    private var userPresentReceiverRegistered = false
    private var initialColdResumeConsumed = false
    private val userPresentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_PRESENT) {
                refreshKeyguardLockedState()
            }
        }
    }

    private fun readWidgetDestination(intent: Intent?) {
        val parsed = parseWidgetNavigationTarget(intent) ?: return
        widgetDestination = parsed.screen
        widgetTimerRemoteId = parsed.timerRemoteId
    }

    private fun queryKeyguardLocked(): Boolean {
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        return keyguardManager?.isKeyguardLocked == true
    }

    private fun refreshKeyguardLockedState() {
        val locked = queryKeyguardLocked()
        if (!locked && quickTileSessionActive) {
            clearQuickTileSession()
        } else {
            isKeyguardLockedState = locked
        }
    }

    private fun applyQuickTileIntentState(
        intent: Intent?,
        fromQuickTile: Boolean = consumeQuickTileIntent(intent)
    ) {
        if (fromQuickTile && queryKeyguardLocked()) {
            val targetRemoteId = (parseWidgetNavigationTarget(intent)?.screen as? AppScreen.RemoteControl)?.remoteId
            quickTileLockedRemoteId = targetRemoteId
            applyQuickTileLockScreenMode(true)
        } else {
            clearQuickTileSession()
        }
    }

    private fun applyQuickTileLockScreenMode(enabled: Boolean) {
        if (!enabled) {
            clearQuickTileSession()
            return
        }
        quickTileSessionActive = true
        isKeyguardLockedState = queryKeyguardLocked()
        setLockScreenWindowFlags(true)
        syncUserPresentReceiver(true)
    }

    private fun clearQuickTileSession() {
        quickTileSessionActive = false
        quickTileLockedRemoteId = null
        isKeyguardLockedState = false
        if (!isDestroyed) {
            setLockScreenWindowFlags(false)
        }
        syncUserPresentReceiver(false)
    }

    private fun setLockScreenWindowFlags(enabled: Boolean) {
        @Suppress("DEPRECATION")
        val legacyFlags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            Api27LockScreenHelper.setLockScreenDisplay(this, enabled)
            if (!enabled) {
                window.clearFlags(legacyFlags)
            }
        } else if (enabled) {
            window.addFlags(legacyFlags)
        } else {
            window.clearFlags(legacyFlags)
        }
    }

    private fun syncUserPresentReceiver(shouldRegister: Boolean) {
        if (shouldRegister && !userPresentReceiverRegistered) {
            userPresentReceiverRegistered = runCatching {
                ContextCompat.registerReceiver(
                    this,
                    userPresentReceiver,
                    IntentFilter(Intent.ACTION_USER_PRESENT),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                true
            }.getOrDefault(false)
        } else if (!shouldRegister && userPresentReceiverRegistered) {
            runCatching { unregisterReceiver(userPresentReceiver) }
            userPresentReceiverRegistered = false
        }
    }

    internal fun isLockScreenQuickTileGuarded(): Boolean =
        quickTileSessionActive && queryKeyguardLocked()

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (isLockScreenQuickTileGuarded() && isSensitiveLockScreenActivityIntent(intent)) {
            guardSensitiveLockScreenLaunch(intent, requestCode, options)
            return
        }
        super.startActivityForResult(intent, requestCode, options)
    }

    @Suppress("DEPRECATION")
    private fun guardSensitiveLockScreenLaunch(
        intent: Intent,
        requestCode: Int,
        options: Bundle?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val keyguardManager = getSystemService(KeyguardManager::class.java)
            if (keyguardManager != null && keyguardManager.isKeyguardLocked) {
                Api26KeyguardHelper.requestDismissKeyguard(
                    keyguardManager = keyguardManager,
                    activity = this,
                    onSucceeded = {
                        clearQuickTileSession()
                        if (!isFinishing && !isDestroyed) {
                            super@MainActivity.startActivityForResult(intent, requestCode, options)
                        }
                    },
                    onDismissedOrCancelled = {
                        refreshKeyguardLockedState()
                        if (requestCode >= 0 && !isDestroyed) {
                            onActivityResult(requestCode, RESULT_CANCELED, null)
                        }
                    }
                )
                return
            }
        }
        if (requestCode >= 0 && !isDestroyed) {
            onActivityResult(requestCode, RESULT_CANCELED, null)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        coldStartAutoOpenEligible = false
        applyQuickTileIntentState(intent)
        readWidgetDestination(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_QUICK_TILE_SESSION, quickTileSessionActive)
        outState.putString(STATE_QUICK_TILE_REMOTE_ID, quickTileLockedRemoteId)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 33) {
            // AppCompatDelegate dispatches locale changes directly to Activity without ViewRootImpl.
            window?.decorView?.dispatchConfigurationChanged(newConfig)
        }
        org.qinyan.rimoat.i18n.AppLanguage.invalidate()
    }

    override fun onResume() {
        super.onResume()
        refreshKeyguardLockedState()
        refreshRateController.start()
        val justCreatedProcess = !initialColdResumeConsumed &&
            (SystemClock.uptimeMillis() - process.coldLaunchTimestampUptimeMs) in 0L..1500L
        initialColdResumeConsumed = true
        entry.startup.onResume(justCreatedProcess)
    }

    override fun onPause() {
        hardwareVolumeKeyDispatcher.clearSession()
        refreshRateController.stop()
        super.onPause()
    }

    override fun onDestroy() {
        syncUserPresentReceiver(false)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshKeyguardLockedState()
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
            val fromQuickTile = consumeQuickTileIntent(intent)
            readWidgetDestination(intent)
            applyQuickTileIntentState(intent, fromQuickTile = fromQuickTile)
            coldStartAutoOpenEligible = widgetDestination == null &&
                isNormalColdLaunchIntent(intent, fromQuickTile = fromQuickTile)
        } else {
            coldStartAutoOpenEligible = false
            val restoredQuickTile = savedInstanceState.getBoolean(STATE_QUICK_TILE_SESSION, false)
            if (restoredQuickTile && queryKeyguardLocked()) {
                quickTileLockedRemoteId = savedInstanceState.getString(STATE_QUICK_TILE_REMOTE_ID)
                applyQuickTileLockScreenMode(true)
            } else {
                clearQuickTileSession()
            }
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
                        val lockScreenControlRemoteId = quickTileLockedRemoteId?.takeIf {
                            quickTileSessionActive && isKeyguardLockedState
                        }
                        if (lockScreenControlRemoteId != null) {
                            val volumeKeyMapping by themePreferences.volumeKeyMapping.collectAsStateWithLifecycle()
                            BackHandler(enabled = true) {
                                finish()
                            }
                            val controlScreen = remember(lockScreenControlRemoteId) {
                                AppScreen.RemoteControl(lockScreenControlRemoteId)
                            }
                            val controlViewModel = viewModel<RemoteControlViewModel>(
                                key = "quick_tile_lock:$lockScreenControlRemoteId",
                                factory = remember(entry.factories, controlScreen) {
                                    entry.factories.remoteControl(controlScreen)
                                }
                            )
                            RemoteControlScreen(
                                viewModel = controlViewModel,
                                onBack = { finish() },
                                volumeKeyMappingEnabled = volumeKeyMapping
                            )
                        } else {
                            AppNavHost(
                                entry = entry,
                                widgetDestination = widgetDestination,
                                onWidgetDestinationConsumed = { widgetDestination = null },
                                allowColdStartAutoOpen = coldStartAutoOpenEligible,
                                onColdStartAutoOpenConsumed = { coldStartAutoOpenEligible = false },
                                widgetTimerRemoteId = widgetTimerRemoteId,
                                onWidgetTimerConsumed = { widgetTimerRemoteId = null }
                            )
                            BackHandler(enabled = quickTileSessionActive && isKeyguardLockedState) {
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26KeyguardHelper {
        fun requestDismissKeyguard(
            keyguardManager: KeyguardManager,
            activity: Activity,
            onSucceeded: () -> Unit,
            onDismissedOrCancelled: () -> Unit
        ) {
            keyguardManager.requestDismissKeyguard(
                activity,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = onSucceeded()
                    override fun onDismissCancelled() = onDismissedOrCancelled()
                    override fun onDismissError() = onDismissedOrCancelled()
                }
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.O_MR1)
    private object Api27LockScreenHelper {
        fun setLockScreenDisplay(activity: Activity, enabled: Boolean) {
            activity.setShowWhenLocked(enabled)
            activity.setTurnScreenOn(enabled)
        }
    }

    internal data class WidgetNavigationTarget(
        val screen: AppScreen,
        val timerRemoteId: String? = null
    )

    internal companion object {
        private const val STATE_QUICK_TILE_SESSION = "quick_tile_session_active"
        private const val STATE_QUICK_TILE_REMOTE_ID = "quick_tile_locked_remote_id"

        internal fun parseWidgetNavigationTarget(intent: Intent?): WidgetNavigationTarget? {
            RemoteShortcutManager.remoteIdFromIntent(intent)?.let {
                return WidgetNavigationTarget(AppScreen.RemoteControl(it))
            }
            deepLinkRemoteIdFromIntent(intent)?.let {
                return WidgetNavigationTarget(AppScreen.RemoteControl(it))
            }
            if (intent?.action == ACTION_OPEN_QUICK_TILE_HOME) {
                return WidgetNavigationTarget(AppScreen.RemoteList)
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

        internal fun isNormalColdLaunchIntent(
            intent: Intent?,
            fromQuickTile: Boolean = isQuickTileIntent(intent)
        ): Boolean {
            if (intent == null) return true
            val action = intent.action
            if (action != null && action != Intent.ACTION_MAIN) return false
            if (intent.data != null) return false
            if (intent.hasExtra("widget_destination") ||
                intent.hasExtra("widget_remote_id") ||
                intent.hasExtra(RemoteShortcutManager.EXTRA_REMOTE_ID) ||
                fromQuickTile
            ) {
                return false
            }
            return true
        }
    }
}
