package org.qinyan.rimoat.widget

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RemoteCommandRecoveryRoborazziTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test fun corruptReceiptsRecoverAndAllowWidgetTemperatureCommand() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val context = WidgetPreviewComposer.previewContext(app)
        val damagedContent = """{"remote":"""
        val file = File(temporary.newFolder(), "remote-commands.json").apply { writeText(damagedContent) }
        val journal = RemoteCommandJournal(file)
        journal.load()
        assertTrue(journal.records.value.isEmpty())
        val backup = file.parentFile!!.listFiles()!!.single { it.name.startsWith("remote-commands-corrupt-") }
        assertEquals(damagedContent, backup.readText())

        val button = RemoteButton("temperature_up", AcAction.TEMP_UP.label, iconName = "add", acAction = AcAction.TEMP_UP)
        val profile = RemoteProfile("remote", "客厅空调", category = DeviceCategory.AC,
            buttons = listOf(button), acProtocolId = 27)
        val signal = IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560))
        val sent = mutableListOf<IrSignal>()
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
                assertEquals(27, protocol)
                assertEquals(27, settings.temperature)
                assertEquals(AcAction.TEMP_UP, action)
                return listOf(signal)
            }
        }
        val executor = RemoteCommandExecutor(
            readProfile = { id -> profile.takeIf { it.id == id } },
            commitSettings = { _, _ -> fail("Simulated commands must not commit appliance settings") },
            encoder = encoder,
            route = { TransmitterType.MOCK },
            transmit = { signals, _, route, before ->
                assertEquals(TransmitterType.MOCK, route)
                before()
                sent += signals
                TransmissionReceipt(simulated = true)
            },
            journal = journal
        )
        val configuration = WidgetConfiguration(WidgetKind.STATUS, profile.id,
            listOf(WidgetShortcut(profile.id, button.id)))
        fun snapshot() = WidgetSnapshot(loaded = true, profiles = listOf(profile),
            commands = mapOf(profile.id to WidgetCommands.choices(profile)),
            records = journal.records.value, simulated = true, localeTags = "zh-CN")
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            suspend fun capture(name: String, expectedTemperature: Int) {
                val views = composeConfigurationPreview(context, configuration, snapshot(), DpSize(250.dp, 160.dp))
                val parent = FrameLayout(host.get())
                host.get().setContentView(parent)
                parent.addView(views.apply(host.get(), parent))
                parent.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
                parent.layout(0, 0, 250, 160)
                fun texts(view: View): List<String> = when (view) {
                    is TextView -> listOf(view.text.toString())
                    is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
                    else -> emptyList()
                }
                assertTrue(texts(parent).contains(profile.name))
                assertTrue(texts(parent).contains("$expectedTemperature°"))
                parent.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
            }
            capture("remote_command_recovery_before", 26)
            val result = executor.executeButton(profile.id, button.id)!!
            assertTrue(result.simulated)
            assertNull(result.warning)
            assertArrayEquals(signal.patternMicros, (sent.single() as IrSignal.Raw).patternMicros)
            assertEquals(27, journal.records.value.getValue(profile.id).demoSettings!!.temperature)
            capture("remote_command_recovery_after", 27)
            val reopened = RemoteCommandJournal(file)
            reopened.load()
            assertEquals(journal.records.value, reopened.records.value)
            assertEquals(damagedContent, backup.readText())
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun globalSendingDisablesOtherWidgetInstanceAndRecovers() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val context = WidgetPreviewComposer.previewContext(app)
        val buttons = listOf(
            RemoteButton("power", "电源", iconName = "power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("vol_up", "音量+", iconName = "add", rawPattern = listOf(9000, 4500, 560))
        )
        val profile = RemoteProfile("tv_other", "客厅电视", category = DeviceCategory.TV, buttons = buttons)
        val configuration = WidgetConfiguration(
            WidgetKind.PANEL,
            profile.id,
            buttons.map { WidgetShortcut(profile.id, it.id) }
        )
        val baseSnapshot = WidgetSnapshot(
            loaded = true,
            profiles = listOf(profile),
            commands = mapOf(profile.id to WidgetCommands.choices(profile)),
            localeTags = "zh-CN"
        )
        fun descendants(view: View): List<View> = listOf(view) +
            if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

        fun assertAllButtonsEnabled(root: ViewGroup, expectedEnabled: Boolean) {
            val pendingIntentTag = root.resources.getIdentifier("pending_intent_tag", "id", "android")
            val targets = descendants(root).mapNotNull { view ->
                val pendingIntent = view.getTag(pendingIntentTag) as? PendingIntent ?: return@mapNotNull null
                val intent = org.robolectric.Shadows.shadowOf(pendingIntent).savedIntent
                if (intent.getStringExtra("ActionCallbackBroadcastReceiver:callbackClass") != SendWidgetCommand::class.java.name) {
                    return@mapNotNull null
                }
                val icon = descendants(view).filterIsInstance<ImageView>().single { !it.contentDescription.isNullOrBlank() }
                val content = generateSequence(icon.parent as? View) { it.parent as? View }.takeWhile { it !== view }.last()
                assertEquals(expectedEnabled, content.isEnabled)
                view
            }
            assertEquals(2, targets.size)
        }

        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            suspend fun renderAndAssert(name: String, snapshot: WidgetSnapshot, expectedEnabled: Boolean) {
                val views = composeConfigurationPreview(context, configuration, snapshot, DpSize(250.dp, 160.dp))
                val parent = FrameLayout(host.get())
                host.get().setContentView(parent)
                parent.addView(views.apply(host.get(), parent))
                parent.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
                parent.layout(0, 0, 250, 160)
                assertAllButtonsEnabled(parent, expectedEnabled)
                parent.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
            }

            renderAndAssert("widget_global_sending_before", baseSnapshot.copy(sending = false), expectedEnabled = true)
            renderAndAssert("widget_global_sending_busy", baseSnapshot.copy(sending = true), expectedEnabled = false)
            renderAndAssert("widget_global_sending_busy_dark", baseSnapshot.copy(sending = true, colorMode = AppColorMode.DARK), expectedEnabled = false)
            renderAndAssert("widget_global_sending_after", baseSnapshot.copy(sending = false), expectedEnabled = true)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp-mdpi")
    fun coldProcessUncertainAcStateDisplaysPendingConfirmationAndManualSendRecovers() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val previewCtx = WidgetPreviewComposer.previewContext(app)
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        var storedProfile = RemoteProfile(
            id = "ac_uncertain",
            name = "主卧空调",
            room = "主卧",
            category = DeviceCategory.AC,
            acProtocolId = 27,
            acSettings = AcSettings(temperature = 26, mode = AcMode.COOL)
        )
        // Simulate recreated process loading an unconfirmed in-flight real AC transmission from disk.
        val initialJournal = RemoteCommandJournal(journalFile)
        initialJournal.record(
            storedProfile.id,
            RemoteCommandRecord(
                label = AcAction.TEMP_UP.label,
                sentAt = 100L,
                acStateUncertain = true,
                uncertainAcBaseStamp = RemoteAcBaseStamp.from(storedProfile)
            )
        )

        val coldJournal = RemoteCommandJournal(journalFile)
        coldJournal.load()
        val sentTemperatures = mutableListOf<Int>()
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
                sentTemperatures += settings.temperature
                return listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560, 560)))
            }
        }
        val executor = RemoteCommandExecutor(
            readProfile = { id -> storedProfile.takeIf { it.id == id } },
            commitSettings = { _, committed -> storedProfile = storedProfile.copy(acSettings = committed, lastSentAt = 200L) },
            encoder = encoder,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                TransmissionReceipt(simulated = false)
            },
            journal = coldJournal
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = storedProfile.id,
            initialProfile = storedProfile,
            acSignalEncoder = encoder,
            commandExecutor = executor
        ).also { store.put("ac_uncertain", it) }

        val widgetConfig = WidgetConfiguration(
            kind = WidgetKind.STATUS,
            remoteId = storedProfile.id,
            shortcuts = listOf(
                WidgetShortcut(storedProfile.id, WidgetCommands.POWER),
                WidgetShortcut(storedProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_DOWN.name),
                WidgetShortcut(storedProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            )
        )
        fun currentWidgetSnapshot() = WidgetSnapshot(
            loaded = true,
            profiles = listOf(storedProfile),
            commands = mapOf(storedProfile.id to WidgetCommands.choices(storedProfile)),
            records = coldJournal.records.value,
            simulated = false,
            localeTags = "zh-CN",
            pendingAcSaves = executor.pendingAcSaves.value
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()
            assertTrue("Cold uncertain startup must never auto-transmit", sentTemperatures.isEmpty())
            assertTrue(vm.isAcStatePendingConfirmation.value)
            val pendingLabel = app.getString(R.string.ac_recovery_status_pending_confirmation)
            composeRule.onNodeWithContentDescription(pendingLabel).assertIsDisplayed()
            composeRule.onNodeWithText(pendingLabel, useUnmergedTree = true).assertIsDisplayed()
            composeRule.onRoot().captureRoboImage(
                "src/test/screenshots/ac_panel_pending_confirmation_before.webp",
                roborazziOptions = options
            )
            val beforeWidgetSnapshot = currentWidgetSnapshot()

            // Explicit user click on Temp Up sends 27°C once, confirms state, and clears pending confirmation.
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).performClick()
            composeRule.waitUntil(5_000) {
                composeRule.runOnIdle { !vm.isTransmitting.value && !vm.isAcStatePendingConfirmation.value }
            }
            composeRule.waitForIdle()
            assertEquals(listOf(27), sentTemperatures)
            val targetLabel = app.getString(R.string.control_target_temp)
            composeRule.onNodeWithContentDescription(targetLabel).assertIsDisplayed()
            composeRule.onNodeWithText("27", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onRoot().captureRoboImage(
                "src/test/screenshots/ac_panel_pending_confirmation_after.webp",
                roborazziOptions = options
            )
            val afterWidgetSnapshot = currentWidgetSnapshot()

            val host = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                suspend fun captureWidget(name: String, snapshot: WidgetSnapshot, expectedText: String) {
                    val views = composeConfigurationPreview(previewCtx, widgetConfig, snapshot, DpSize(250.dp, 160.dp))
                    val parent = FrameLayout(host.get())
                    host.get().setContentView(parent)
                    parent.addView(views.apply(host.get(), parent))
                    parent.measure(
                        View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY)
                    )
                    parent.layout(0, 0, 250, 160)
                    fun texts(view: View): List<String> = when (view) {
                        is TextView -> listOf(view.text.toString())
                        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
                        else -> emptyList()
                    }
                    assertTrue("Expected '$expectedText' in widget texts ${texts(parent)}", texts(parent).contains(expectedText))
                    parent.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
                }
                captureWidget(
                    "ac_widget_pending_confirmation_before",
                    beforeWidgetSnapshot,
                    app.getString(R.string.ac_recovery_widget_pending_confirmation)
                )
                captureWidget("ac_widget_pending_confirmation_after", afterWidgetSnapshot, "27°")
            } finally {
                host.pause().stop().destroy()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-night-mdpi")
    fun pendingConfirmationRemainsReachableInDarkNarrowLargeFontPanelAndWidget() = runBlocking {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        assertEquals(2f, app.resources.configuration.fontScale, 0.01f)
        val previewCtx = WidgetPreviewComposer.previewContext(app)
        val journalFile = File(temporary.newFolder(), "remote-commands-dark.json")
        val storedProfile = RemoteProfile(
            id = "ac_dark_large",
            name = "Bedroom AC",
            room = "Bedroom",
            category = DeviceCategory.AC,
            acProtocolId = 27,
            acSettings = AcSettings(temperature = 26, mode = AcMode.COOL)
        )
        val journal = RemoteCommandJournal(journalFile)
        journal.record(
            storedProfile.id,
            RemoteCommandRecord(
                label = AcAction.TEMP_UP.label,
                sentAt = 100L,
                acStateUncertain = true,
                uncertainAcBaseStamp = RemoteAcBaseStamp.from(storedProfile)
            )
        )
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560, 560)))
        }
        val executor = RemoteCommandExecutor(
            readProfile = { id -> storedProfile.takeIf { it.id == id } },
            commitSettings = { _, _ -> },
            encoder = encoder,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                TransmissionReceipt(simulated = false)
            },
            journal = journal
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = storedProfile.id,
            initialProfile = storedProfile,
            acSignalEncoder = encoder,
            commandExecutor = executor
        ).also { store.put("ac_dark_large", it) }
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()
            assertTrue(vm.isAcStatePendingConfirmation.value)
            composeRule.onNodeWithContentDescription(app.getString(R.string.ac_recovery_status_pending_confirmation))
                .assertIsDisplayed()
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_temp_up))
                .assertIsDisplayed()
            composeRule.onRoot().captureRoboImage(
                "src/test/screenshots/ac_panel_pending_confirmation_dark_large.webp",
                roborazziOptions = options
            )

            val widgetConfig = WidgetConfiguration(
                kind = WidgetKind.STATUS,
                remoteId = storedProfile.id,
                shortcuts = listOf(
                    WidgetShortcut(storedProfile.id, WidgetCommands.POWER),
                    WidgetShortcut(storedProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_DOWN.name),
                    WidgetShortcut(storedProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
                )
            )
            val darkSnapshot = WidgetSnapshot(
                loaded = true,
                profiles = listOf(storedProfile),
                commands = mapOf(storedProfile.id to WidgetCommands.choices(storedProfile)),
                records = journal.records.value,
                simulated = false,
                colorMode = AppColorMode.DARK,
                fontScale = 2f,
                localeTags = "en"
            )
            val host = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val views = composeConfigurationPreview(previewCtx, widgetConfig, darkSnapshot, DpSize(152.dp, 240.dp))
                val parent = FrameLayout(host.get())
                host.get().setContentView(parent)
                parent.addView(views.apply(host.get(), parent))
                parent.measure(
                    View.MeasureSpec.makeMeasureSpec(152, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY)
                )
                parent.layout(0, 0, 152, 240)
                fun texts(view: View): List<String> = when (view) {
                    is TextView -> listOf(view.text.toString())
                    is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
                    else -> emptyList()
                }
                assertTrue(texts(parent).contains(app.getString(R.string.ac_recovery_widget_pending_confirmation)))
                parent.captureRoboImage(
                    "src/test/screenshots/ac_widget_pending_confirmation_dark_large.webp",
                    roborazziOptions = options
                )
            } finally {
                host.pause().stop().destroy()
            }
        } finally {
            store.clear()
        }
    }
}
