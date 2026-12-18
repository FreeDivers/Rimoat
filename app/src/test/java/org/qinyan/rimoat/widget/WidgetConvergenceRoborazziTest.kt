package org.qinyan.rimoat.widget

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.LocaleList
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.themePreferences
import org.qinyan.rimoat.transmitterManager
import org.qinyan.rimoat.widgets
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class, ExperimentalGlanceApi::class, ExperimentalGlanceRemoteViewsApi::class)
class WidgetConvergenceRoborazziTest {
    @get:Rule val screenshotDifferences = org.junit.rules.ErrorCollector()
    @get:Rule val composeRule = createEmptyComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private val acProfile = RemoteProfile(
        id = "ac_compact_2x1",
        name = "Bedroom AC",
        room = "Bedroom",
        category = DeviceCategory.AC,
        acProtocolId = 670,
        acSettings = AcSettings(powerOn = true, temperature = 25)
    )

    private val tvProfile = RemoteProfile(
        id = "tv_compact_2x1",
        name = "Living TV",
        room = "Living Room",
        category = DeviceCategory.TV,
        buttons = listOf(
            RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560), key = ButtonKey.POWER),
            RemoteButton("vol_up", "Volume +", iconName = "add", rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("vol_down", "Volume -", iconName = "remove", rawPattern = listOf(9000, 4500, 560))
        )
    )

    @Test
    @Config(application = IrRemoteApplication::class, shadows = [PickerMetadataShadow::class])
    fun rejectedStepShowsRetryOnTheAffectedKeyUntilAnotherTapSucceeds(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val runtime = app.widgets
        val key = WidgetShortcut(tvProfile.id, "vol_up")
        val config = WidgetConfiguration(WidgetKind.STATUS, tvProfile.id, listOf(key))
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            app.transmitterManager.setForceMockMode(true)
            app.transmitterManager.mockTransmitter.simulateDelayMs = 0
            app.repository.awaitLoaded()
            app.repository.saveRemote(tvProfile)
            runtime.awaitReady()
            runtime.updateAllWidgets = {}
            runtime.updateWidgetById = {}
            runtime.save(26, config)
            val base = WidgetSnapshot(
                loaded = true, simulated = true, profiles = listOf(tvProfile),
                commands = mapOf(tvProfile.id to WidgetCommands.choices(tvProfile))
            )
            RuntimeEnvironment.setFontScale(2f)
            val size = DpSize(152.dp, 240.dp)
            val initial = base.copy(localeTags = "zh-CN", colorMode = AppColorMode.DARK, fontScale = 2f)
            renderStatusCompact("burst_initial", size, config, initial, key.buttonId, expectBusy = false)
            runtime.beforeCommandExecution = { _, _ ->
                entered.complete(Unit)
                release.await()
            }
            kotlinx.coroutines.withTimeout(5_000) {
                val active = async(kotlinx.coroutines.Dispatchers.Default) { runtime.perform(26, key) }
                entered.await()
                repeat(5) { runtime.perform(26, key) }
                release.complete(Unit)
                active.await()
            }
            runtime.beforeCommandExecution = null
            val feedback = requireNotNull(runtime.feedback.value[26])
            assertEquals(key, feedback.shortcut)
            assertTrue(feedback.error)
            for (locale in listOf("en", "zh-CN", "ja", "zh-Hant")) {
                for (mode in listOf(AppColorMode.LIGHT, AppColorMode.DARK)) {
                    val state = initial.copy(localeTags = locale, colorMode = mode)
                    renderStatusCompact("burst_rejected_${locale}_$mode", size, config, state, key.buttonId,
                        feedback = feedback, expectBusy = true)
                }
            }
            runtime.perform(26, key)
            assertEquals(null, runtime.feedback.value[26])
            renderStatusCompact("burst_recovered", size, config, initial, key.buttonId, expectBusy = false)
        } finally {
            release.complete(Unit)
            RuntimeEnvironment.setFontScale(1f)
            runtime.beforeCommandExecution = null
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun compactTwoByOneStatusAlwaysKeepsPrimaryShortcutForAcAndTvAcrossThemesAndDoubleFont() = runBlocking {
        val acShortcuts = listOf(
            WidgetShortcut(acProfile.id, WidgetCommands.POWER),
            WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name),
            WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_DOWN.name)
        )
        val acConfig = WidgetConfiguration(WidgetKind.STATUS, acProfile.id, acShortcuts)
        val acBase = WidgetSnapshot(
            loaded = true,
            localeTags = "en",
            profiles = listOf(acProfile),
            commands = mapOf(acProfile.id to WidgetCommands.choices(acProfile))
        )

        val tvShortcuts = listOf(
            WidgetShortcut(tvProfile.id, "power"),
            WidgetShortcut(tvProfile.id, "vol_up"),
            WidgetShortcut(tvProfile.id, "vol_down")
        )
        val tvConfig = WidgetConfiguration(WidgetKind.STATUS, tvProfile.id, tvShortcuts)
        val tvBase = WidgetSnapshot(
            loaded = true,
            localeTags = "en",
            profiles = listOf(tvProfile),
            commands = mapOf(tvProfile.id to WidgetCommands.choices(tvProfile))
        )

        renderStatusCompact("status_2x1_ac_light", DpSize(128.dp, 64.dp), acConfig, acBase.copy(colorMode = AppColorMode.LIGHT), WidgetCommands.POWER)
        renderStatusCompact("status_2x1_ac_dark", DpSize(128.dp, 64.dp), acConfig, acBase.copy(colorMode = AppColorMode.DARK), WidgetCommands.POWER)
        renderStatusCompact("status_wide_compact_ac_light", DpSize(280.dp, 64.dp), acConfig, acBase.copy(colorMode = AppColorMode.LIGHT), WidgetCommands.POWER)
        renderStatusCompact("status_2x1_tv_light", DpSize(128.dp, 64.dp), tvConfig, tvBase.copy(colorMode = AppColorMode.LIGHT), "power")
        renderStatusCompact("status_2x1_tv_dark", DpSize(128.dp, 64.dp), tvConfig, tvBase.copy(colorMode = AppColorMode.DARK), "power")

        RuntimeEnvironment.setFontScale(2f)
        try {
            renderStatusCompact(
                "status_2x1_ac_large",
                DpSize(128.dp, 64.dp),
                acConfig,
                acBase.copy(colorMode = AppColorMode.LIGHT, fontScale = 2f),
                WidgetCommands.POWER
            )
            renderStatusCompact(
                "status_2x1_ac_zh_light",
                DpSize(128.dp, 64.dp),
                acConfig,
                acBase.copy(localeTags = "zh-CN", colorMode = AppColorMode.LIGHT, fontScale = 1f),
                WidgetCommands.POWER,
                overrideFontScale = 1f
            )
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    @Config(
        sdk = [35],
        qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
        application = IrRemoteApplication::class,
        shadows = [PickerMetadataShadow::class]
    )
    fun timerDeepLinkAutoExpandsAcTimerBottomSheetLight() =
        captureTimerDeepLink(AppColorMode.LIGHT, "light")

    @Test
    @Config(
        sdk = [35],
        qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
        application = IrRemoteApplication::class,
        shadows = [PickerMetadataShadow::class]
    )
    fun timerDeepLinkAutoExpandsAcTimerBottomSheetDark() =
        captureTimerDeepLink(AppColorMode.DARK, "dark")

    private fun captureTimerDeepLink(mode: AppColorMode, suffix: String) {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.themePreferences.setColorMode(mode)
        val profile = acProfile.copy(id = "ac_timer_visual_$suffix", name = "卧室空调", room = "卧室")
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(profile)
            app.widgets.awaitReady()
        }
        val intent = remoteWidgetIntent(app, remoteId = profile.id, destination = "timer")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        try {
            val sheetTitle = app.getString(R.string.control_timer_off)
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(sheetTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(sheetTitle).assertIsDisplayed()
            screenshotDifferences.checkSucceeds {
                composeRule.onNode(isDialog()).captureRoboImage(
                    "src/test/screenshots/widget_converge_timer_deeplink_$suffix.webp",
                    roborazziOptions = options
                )
            }
        } finally {
            controller.pause().stop().destroy()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    private suspend fun renderStatusCompact(
        name: String,
        size: DpSize,
        configuration: WidgetConfiguration,
        snapshot: WidgetSnapshot,
        expectedPrimaryButtonId: String,
        overrideFontScale: Float = snapshot.fontScale,
        feedback: WidgetFeedback? = null,
        expectBusy: Boolean? = null
    ) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val resourceConfig = Configuration(activity.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(snapshot.localeTags.ifBlank { "en" }))
                fontScale = overrideFontScale
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (snapshot.colorMode == AppColorMode.DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context = WidgetPreviewComposer.previewContext(activity.createConfigurationContext(resourceConfig))
            val state = snapshot.copy(fontScale = overrideFontScale, configurations = mapOf(-1 to configuration))
            val remoteViews = GlanceRemoteViews().compose(context = context, size = size) {
                WidgetColorTheme(state) { RemoteWidgetContent(configuration.kind, -1, state, feedback) }
            }.remoteViews
            val parent = FrameLayout(context)
            activity.setContentView(parent, ViewGroup.LayoutParams(size.width.value.toInt(), size.height.value.toInt()))
            parent.addView(remoteViews.apply(context, parent))
            shadowOf(Looper.getMainLooper()).idle()
            parent.measure(
                View.MeasureSpec.makeMeasureSpec(size.width.value.toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(size.height.value.toInt(), View.MeasureSpec.EXACTLY)
            )
            parent.layout(0, 0, size.width.value.toInt(), size.height.value.toInt())

            val pendingIntentTag = parent.resources.getIdentifier("pending_intent_tag", "id", "android")
            val commandTargets = descendants(parent).mapNotNull { view ->
                val pending = view.getTag(pendingIntentTag) as? PendingIntent ?: return@mapNotNull null
                val intent = shadowOf(pending).savedIntent
                if (intent.getStringExtra("ActionCallbackBroadcastReceiver:callbackClass") != SendWidgetCommand::class.java.name) {
                    return@mapNotNull null
                }
                val params = requireNotNull(intent.getBundleExtra("ActionCallbackBroadcastReceiver:parameters"))
                view to requireNotNull(params.getString("button"))
            }
            assertEquals("Compact STATUS widget must expose its 1st primary command button", 1, commandTargets.size)
            val (primaryView, actualButtonId) = commandTargets.single()
            assertEquals(expectedPrimaryButtonId, actualButtonId)
            assertTrue("Primary touch target width >= 48dp", primaryView.width >= 48)
            assertTrue("Primary touch target height >= 48dp", primaryView.height >= 48)
            val bounds = Rect()
            assertTrue(primaryView.getGlobalVisibleRect(bounds))
            assertEquals(primaryView.width, bounds.width())
            assertEquals(primaryView.height, bounds.height())

            val moreControlsDesc = context.getString(R.string.widget_more_controls)
            val hasMoreControlsIcon = descendants(parent).filterIsInstance<ImageView>().any {
                it.contentDescription?.toString() == moreControlsDesc
            }
            assertTrue("Compact STATUS widget must not substitute primary key with MoreControls", !hasMoreControlsIcon)

            if (expectBusy != null) {
                val reason = context.getString(R.string.widget_action_busy)
                val descriptions = descendants(parent).mapNotNull { it.contentDescription?.toString() }
                assertEquals(overrideFontScale, context.resources.configuration.fontScale, 0.001f)
                assertEquals(descriptions.toString(), expectBusy, descriptions.any { reason in it })
            }
            val allText = descendants(parent).filterIsInstance<TextView>().joinToString(" ") { it.text.toString() }
            assertTrue("No banned U+00B7 separator", !allText.contains("\u00B7"))

            screenshotDifferences.checkSucceeds {
                parent.captureRoboImage("src/test/screenshots/widget_converge_$name.webp", roborazziOptions = options)
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
