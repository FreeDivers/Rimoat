package org.qinyan.rimoat.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.transmitterManager
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.widgets
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

@Implements(AppWidgetManager::class)
class FailingAppWidgetManagerShadow {
    companion object {
        @Volatile var throwOnGetInstance: Boolean = false
        @Volatile var throwOnBinderCalls: Boolean = false

        fun reset() {
            throwOnGetInstance = false
            throwOnBinderCalls = false
        }

        @JvmStatic
        @Implementation
        protected fun getInstance(context: Context): AppWidgetManager {
            if (throwOnGetInstance) {
                throw RuntimeException("AppWidgetService dead")
            }
            return Shadow.newInstanceOf(AppWidgetManager::class.java)
        }
    }

    @Implementation
    protected fun getAppWidgetInfo(appWidgetId: Int): AppWidgetProviderInfo? {
        if (throwOnBinderCalls) throw RuntimeException("getAppWidgetInfo binder failure")
        return null
    }

    @Implementation
    protected fun getAppWidgetOptions(appWidgetId: Int): Bundle {
        if (throwOnBinderCalls) throw RuntimeException("getAppWidgetOptions binder failure")
        return Bundle.EMPTY
    }

    @Implementation
    protected fun getAppWidgetIds(provider: ComponentName): IntArray {
        if (throwOnBinderCalls) throw RuntimeException("getAppWidgetIds binder failure")
        return intArrayOf()
    }

    @Implementation
    protected fun updateAppWidget(appWidgetId: Int, views: android.widget.RemoteViews) {
        if (throwOnBinderCalls) throw RuntimeException("updateAppWidget binder failure")
    }

    @Implementation
    protected fun updateAppWidgetOptions(appWidgetId: Int, options: Bundle) {
        if (throwOnBinderCalls) throw RuntimeException("updateAppWidgetOptions binder failure")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = IrRemoteApplication::class,
    shadows = [FailingAppWidgetManagerShadow::class]
)
class WidgetAppWidgetManagerSafetyTest {
    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        FailingAppWidgetManagerShadow.reset()
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.transmitterManager.release()
        app.learnerManager.unregisterReceiver()
        runBlocking { app.applicationScope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test
    fun getInstanceRuntimeExceptionDegradesAllWidgetEntryPointsSafely() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        FailingAppWidgetManagerShadow.throwOnGetInstance = true

        assertNull(safeAppWidgetManager(app))

        // Picker synchronization and legacy receiver cleanup must not crash.
        WidgetPickerPreviews.synchronize(app)
        WidgetPickerPreviews.onReceiverDisabled(app, EnSingleRemoteWidgetReceiver::class.java)

        // Composition error recovery must not crash when AppWidgetManager is unavailable.
        SingleRemoteWidget().onCompositionError(
            context = app,
            glanceId = object : GlanceId {},
            appWidgetId = 42,
            throwable = IllegalStateException("composition boom")
        )

        // Configuration activity must finish cleanly with RESULT_CANCELED instead of crashing.
        val intent = Intent(app, WidgetConfigurationActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 42)
        val controller = Robolectric.buildActivity(WidgetConfigurationActivity::class.java, intent).create()
        val activity = controller.get()
        assertTrue("Activity should finish cleanly when AppWidgetManager fails", activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, org.robolectric.Shadows.shadowOf(activity).resultCode)
        controller.destroy()

        // Preview sizing must fall back to valid positive dimensions.
        val size = widgetPreviewSize(app, 42, Configuration.ORIENTATION_PORTRAIT)
        assertTrue("Fallback preview width must be positive: $size", size.width.value > 0f)
        assertTrue("Fallback preview height must be positive: $size", size.height.value > 0f)

        // Default runtime update paths must return safely without crashing.
        runBlocking {
            app.widgets.updateWidget(42)
            app.widgets.updateAll()
        }

        // ConfigurationPreview composable must render its unavailable fallback without crashing.
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ConfigurationPreview(
                    widgetId = 42,
                    preview = WidgetPreview(DpSize(200.dp, 160.dp), views = null),
                    kind = WidgetKind.PANEL
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.widget_preview_unavailable)).assertIsDisplayed()
    }

    @Test
    fun binderCallsThrowingRuntimeExceptionDegradeSafely() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        FailingAppWidgetManagerShadow.throwOnBinderCalls = true

        WidgetPickerPreviews.synchronize(app)
        WidgetPickerPreviews.onReceiverDisabled(app, EnSingleRemoteWidgetReceiver::class.java)

        SingleRemoteWidget().onCompositionError(
            context = app,
            glanceId = object : GlanceId {},
            appWidgetId = 7,
            throwable = IllegalStateException("composition boom")
        )

        val intent = Intent(app, WidgetConfigurationActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 7)
        val controller = Robolectric.buildActivity(WidgetConfigurationActivity::class.java, intent).create()
        val activity = controller.get()
        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, org.robolectric.Shadows.shadowOf(activity).resultCode)
        controller.destroy()

        val size = widgetPreviewSize(app, 7, Configuration.ORIENTATION_LANDSCAPE)
        assertTrue(size.width.value > 0f && size.height.value > 0f)

        runBlocking {
            app.widgets.updateWidget(7)
            app.widgets.updateAll()
        }

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ConfigurationPreview(
                    widgetId = 7,
                    preview = WidgetPreview(DpSize(200.dp, 160.dp), views = null),
                    kind = WidgetKind.SINGLE
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.widget_preview_unavailable)).assertIsDisplayed()
    }
}
