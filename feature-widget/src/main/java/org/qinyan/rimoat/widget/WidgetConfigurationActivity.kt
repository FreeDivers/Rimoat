package org.qinyan.rimoat.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class WidgetConfigurationActivity : AppCompatActivity() {
    private val refreshRateController by lazy { org.qinyan.rimoat.ui.DisplayRefreshRateController(this) }

    override fun onResume() {
        super.onResume()
        refreshRateController.start()
        widgetEntry.refresh()
    }
    override fun onPause() { refreshRateController.stop(); super.onPause() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshRateController.update()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(Activity.RESULT_CANCELED, result)
        val info = safeAppWidgetManager(this)?.safeCall("getAppWidgetInfo($widgetId)") {
            it.getAppWidgetInfo(widgetId)
        }
        val kind = WidgetPickerPreviews.kind(info?.provider) ?: run { finish(); return }
        enableEdgeToEdge()
        val entry = widgetEntry
        setContent {
            val composeView = LocalView.current
            DisposableEffect(composeView) {
                refreshRateController.bind(composeView)
                onDispose { refreshRateController.bind(null) }
            }
            val dynamic by entry.themePreferences.useDynamicColor.collectAsStateWithLifecycle()
            val colorMode by entry.themePreferences.colorMode.collectAsStateWithLifecycle()
            val pureBlack by entry.themePreferences.pureBlackBackground.collectAsStateWithLifecycle()
            IrRemoteTheme(colorMode = colorMode, dynamicColor = dynamic, pureBlackBackground = pureBlack) {
                WidgetConfigurationScreen(entry.widgets, widgetId, kind, onCancel = ::finish,
                    onSaved = { setResult(Activity.RESULT_OK, result); finish() })
            }
        }
    }
}
