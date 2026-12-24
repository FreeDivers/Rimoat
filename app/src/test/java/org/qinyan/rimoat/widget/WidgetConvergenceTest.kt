package org.qinyan.rimoat.widget

import android.content.Intent
import android.hardware.ConsumerIrManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.audio.FakeAudioTrackShadow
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "en-rUS-w411dp-h891dp-mdpi",
    application = IrRemoteApplication::class,
    shadows = [PickerMetadataShadow::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetConvergenceTest {
    @get:Rule val composeRule = createEmptyComposeRule()

    private class ControllableAcEncoder : AcSignalEncoder {
        val encodedCommands = CopyOnWriteArrayList<Pair<AcAction, Int>>()
        var beforeEncode: suspend (AcAction, Int) -> Unit = { _, _ -> }

        override suspend fun protocolFor(sourceRemoteId: String): Int? = null
        override suspend fun supportedModes(protocol: Int): List<AcMode> = listOf(AcMode.COOL, AcMode.HEAT)

        override suspend fun availableActions(protocol: Int): Set<AcAction> = setOf(
            AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.MODE,
            AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.FAN, AcAction.SWING, AcAction.TIMER
        )

        override suspend fun encode(
            protocol: Int,
            settings: AcSettings,
            action: AcAction
        ): List<IrSignal.Raw> {
            beforeEncode(action, settings.timerMinutes)
            encodedCommands += action to settings.timerMinutes
            return listOf(IrSignal.Raw(38_000, intArrayOf(9000, 4500, 560, 560)))
        }
    }

    @Test
    fun parseWidgetNavigationTargetRecognizesTimerAndStandardDestinations() {
        val app = RuntimeEnvironment.getApplication()
        try {
            val timerIntent = remoteWidgetIntent(app, remoteId = "ac_670", destination = "timer")
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteControl("ac_670"), timerRemoteId = "ac_670"),
                MainActivity.parseWidgetNavigationTarget(timerIntent)
            )

            val blankTimerIntent = remoteWidgetIntent(app, remoteId = "   ", destination = "timer")
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteList, timerRemoteId = null),
                MainActivity.parseWidgetNavigationTarget(blankTimerIntent)
            )

            val remoteIntent = remoteWidgetIntent(app, remoteId = "tv_1", destination = "remote")
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteControl("tv_1"), timerRemoteId = null),
                MainActivity.parseWidgetNavigationTarget(remoteIntent)
            )

            val addIntent = remoteWidgetIntent(app, destination = "add")
            val addParsed = MainActivity.parseWidgetNavigationTarget(addIntent)
            assertTrue(addParsed?.screen is AppScreen.AddRemote)
            assertNull(addParsed?.timerRemoteId)

            val listIntent = remoteWidgetIntent(app, destination = "list")
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteList, timerRemoteId = null),
                MainActivity.parseWidgetNavigationTarget(listIntent)
            )

            val shortcutIntent = RemoteShortcutManager.openRemoteIntent(app, "tv_2")
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteControl("tv_2"), timerRemoteId = null),
                MainActivity.parseWidgetNavigationTarget(shortcutIntent)
            )

            val deepLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse("rimoat://remote/ac_deep"))
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteControl("ac_deep"), timerRemoteId = null),
                MainActivity.parseWidgetNavigationTarget(deepLinkIntent)
            )

            assertNull(MainActivity.parseWidgetNavigationTarget(Intent(Intent.ACTION_MAIN)))
        } finally {
            shutdownApp(app as IrRemoteApplication)
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun timerDeepLinkAutoOpensTimerSheetConsumesOnceAndDoesNotRepopOnRecreation() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val acProfile = RemoteProfile(
            id = "ac_timer_deeplink",
            name = "Bedroom AC",
            room = "Bedroom",
            category = DeviceCategory.AC,
            acProtocolId = 670,
            acSettings = AcSettings(powerOn = true, temperature = 25)
        )
        runBlocking {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()
            app.repository.saveRemote(acProfile)
            app.widgets.awaitReady()
        }

        val intent = remoteWidgetIntent(app, remoteId = acProfile.id, destination = "timer")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        try {
            val sheetTitle = app.getString(R.string.control_timer_off)
            val setTimerLabel = app.getString(R.string.control_set_timer)
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(sheetTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(sheetTitle).assertIsDisplayed()
            composeRule.onNodeWithText(setTimerLabel).assertIsDisplayed()

            // Dismissing the sheet must clear the one-shot deep link so recreation/rotation never re-pops it.
            composeRule.onNode(isDialog()).performTouchInput { click(Offset(centerX, height * 0.08f)) }
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }

            controller.recreate()
            controller.visible()
            composeRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.onNodeWithText(acProfile.name).assertIsDisplayed()
            assertTrue(
                "Recreated activity must not re-pop consumed widget timer sheet",
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            )

            // Delivering a fresh timer intent via onNewIntent while already on this AC opens the sheet again.
            controller.newIntent(remoteWidgetIntent(app, remoteId = acProfile.id, destination = "timer"))
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(sheetTitle).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(setTimerLabel).performClick()
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            }
            // Pure-Kotlin AC engine encodes and transmits Protocol 670 TIMER directly via IrTransmitterManager.
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                irHardware.transmitCount >= 1
            }
            controller.recreate()
            controller.visible()
            composeRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Recreated activity after sending timer must not re-pop sheet",
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            )
        } finally {
            controller.pause().stop().destroy()
            irHardware.resetTransmissions()
            shutdownApp(app)
        }
    }

    @Test
    fun timerDeepLinkForNonTimerRemoteOpensControlWithoutShowingSheet() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val tvProfile = RemoteProfile(
            id = "tv_no_timer",
            name = "Living Room TV",
            room = "Living Room",
            category = DeviceCategory.TV,
            buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
        )
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(tvProfile)
            app.widgets.awaitReady()
        }

        val intent = remoteWidgetIntent(app, remoteId = tvProfile.id, destination = "timer")
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup().visible()
        try {
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(tvProfile.name).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            assertTrue(
                "Non-AC remote must not show an AC timer sheet",
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
            )
        } finally {
            controller.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun boundedSingleStepBufferExecutesSecondTapAndNeverBuildsUnboundedQueue(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            val encoder = ControllableAcEncoder()
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = encoder,
                transmitterManager = app.transmitterManager,
                journal = journal,
                invalidationScope = testScope
            )
            val pressHaptics = AtomicInteger(0)
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.themePreferences,
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                availableActionsForProtocol = encoder::availableActions
                performKeyPressHaptic = { pressHaptics.incrementAndGet() }
                updateWidgetById = {}
                updateAllWidgets = {}
            }

            val acProfile = RemoteProfile(
                id = "ac_rapid_step",
                name = "Study AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26)
            )
            val tvProfile = RemoteProfile(
                id = "tv_rapid_burst",
                name = "TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("vol_up", "Volume +", rawPattern = listOf(9000, 4500, 560)))
            )
            app.repository.saveRemote(acProfile)
            app.repository.saveRemote(tvProfile)
            runtime.start()
            runtime.awaitReady()

            val tempUp = WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            val volUp = WidgetShortcut(tvProfile.id, "vol_up")
            runtime.save(51, WidgetConfiguration(WidgetKind.STATUS, acProfile.id, listOf(tempUp)))
            runtime.save(52, WidgetConfiguration(WidgetKind.SINGLE, tvProfile.id, listOf(volUp)))
            withTimeout(5_000) {
                runtime.state.first {
                    it.commands[acProfile.id]?.any { c -> c.id == tempUp.buttonId } == true &&
                        it.commands[tvProfile.id]?.any { c -> c.id == volUp.buttonId } == true
                }
            }

            // 1) Rapid double tap on Temp+ executes both steps (26 -> 27 -> 28) instead of dropping tap 2.
            val enteredFirst = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            encoder.beforeEncode = { _, _ ->
                if (!enteredFirst.isCompleted) {
                    enteredFirst.complete(Unit)
                    releaseFirst.await()
                }
            }
            withTimeout(5_000) {
                val first = async(Dispatchers.Default) { runtime.perform(51, tempUp) }
                enteredFirst.await()
                runtime.perform(51, tempUp)
                releaseFirst.complete(Unit)
                first.await()
            }
            encoder.beforeEncode = { _, _ -> }
            assertEquals(2, irHardware.transmitCount)
            assertEquals(2, pressHaptics.get())
            assertEquals(28, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)

            // Every tap in a five-step burst must reach the transmitter in order.
            val busyEntered = CompletableDeferred<Unit>()
            val releaseBusy = CompletableDeferred<Unit>()
            runtime.beforeCommandExecution = { widgetId, _ ->
                if (widgetId == 52 && !busyEntered.isCompleted) {
                    busyEntered.complete(Unit)
                    releaseBusy.await()
                }
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(52, volUp) }
                busyEntered.await()
                repeat(4) { runtime.perform(52, volUp) }
                releaseBusy.complete(Unit)
                active.await()
            }
            runtime.beforeCommandExecution = null
            assertEquals(7, irHardware.transmitCount)
            assertEquals(7, pressHaptics.get())
            assertNull(runtime.feedback.value[52])

            // A different widget gets immediate feedback instead of a delayed send.
            val crossEntered = CompletableDeferred<Unit>()
            val crossRelease = CompletableDeferred<Unit>()
            encoder.beforeEncode = { _, _ ->
                if (!crossEntered.isCompleted) {
                    crossEntered.complete(Unit)
                    crossRelease.await()
                }
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(51, tempUp) }
                crossEntered.await()
                runtime.perform(52, volUp)
                val rejected = requireNotNull(runtime.feedback.value[52])
                assertTrue(rejected.error)
                assertEquals(volUp, rejected.shortcut)
                assertEquals(org.qinyan.rimoat.i18n.UiText.Resource(R.string.widget_action_busy), rejected.text)
                assertFalse(rejected.busy)
                crossRelease.complete(Unit)
                active.await()
            }
            encoder.beforeEncode = { _, _ -> }
            assertEquals(8, irHardware.transmitCount)
            assertEquals(8, pressHaptics.get())
            runtime.perform(52, volUp)
            assertNull(runtime.feedback.value[52])
            assertEquals(9, irHardware.transmitCount)

            // Only the first step can still raise the temperature from 29 to 30.
            val atLimit = CompletableDeferred<Unit>()
            val releaseLimit = CompletableDeferred<Unit>()
            encoder.beforeEncode = { _, _ ->
                atLimit.complete(Unit)
                releaseLimit.await()
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(51, tempUp) }
                atLimit.await()
                runtime.perform(51, tempUp)
                releaseLimit.complete(Unit)
                active.await()
            }
            assertEquals(30, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)
            assertEquals(10, irHardware.transmitCount)
            assertEquals(10, pressHaptics.get())
            assertEquals(tempUp, runtime.feedback.value[51]?.shortcut)
            assertTrue(runtime.feedback.value[51]?.error == true)

            val cold = acProfile.copy(id = "ac_cold", acSettings = AcSettings(powerOn = true, temperature = 17))
            app.repository.saveRemote(cold)
            val down = WidgetShortcut(cold.id, WidgetCommands.PREFIX + AcAction.TEMP_DOWN.name)
            runtime.save(51, WidgetConfiguration(WidgetKind.STATUS, cold.id, listOf(down)))
            val lowering = CompletableDeferred<Unit>()
            val releaseLowering = CompletableDeferred<Unit>()
            encoder.beforeEncode = { _, _ ->
                lowering.complete(Unit)
                releaseLowering.await()
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(51, down) }
                lowering.await()
                runtime.perform(51, down)
                releaseLowering.complete(Unit)
                active.await()
            }
            assertEquals(16, app.repository.getRemote(cold.id)!!.acSettings.temperature)
            assertEquals(11, irHardware.transmitCount)
            assertEquals(11, pressHaptics.get())
            assertEquals(down, runtime.feedback.value[51]?.shortcut)
            assertTrue(runtime.feedback.value[51]?.error == true)
        } finally {
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            irHardware.resetTransmissions()
            shutdownApp(app)
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeAudioTrackShadow::class])
    fun failedOrCancelledActiveActionDiscardsBufferedFollowUpSlot(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val am = requireNotNull(app.getSystemService(AudioManager::class.java))
        val headset = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_HEADSET).build()
        shadowOf(am).setOutputDevices(listOf(headset))
        shadowOf(am).setStreamMaxVolume(15)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 15, 0)
        shadowOf(am).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        FakeAudioTrackShadow.resetCounts()

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.AUDIO)
            app.repository.awaitLoaded()

            val tv = RemoteProfile(
                id = "tv_fail_discard",
                name = "Audio TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("vol_up", "Volume +", rawPattern = listOf(9000, 4500, 560)))
            )
            app.repository.saveRemote(tv)
            val shortcut = WidgetShortcut(tv.id, "vol_up")
            val pressHaptics = AtomicInteger(0)
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = app.graph.get<AcSignalStore>(),
                transmitterManager = app.transmitterManager,
                journal = journal,
                invalidationScope = testScope
            )
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.themePreferences,
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                performKeyPressHaptic = { pressHaptics.incrementAndGet() }
                updateAllWidgets = {}
            }
            runtime.start()
            runtime.awaitReady()
            runtime.save(61, WidgetConfiguration(WidgetKind.SINGLE, tv.id, listOf(shortcut)))

            // Tap 1 fails (unconfirmed audio) -> buffered tap 2 must be discarded, not re-attempted.
            val busyEntered = CompletableDeferred<Unit>()
            val releaseBusy = CompletableDeferred<Unit>()
            runtime.updateWidgetById = {}
            runtime.beforeCommandExecution = { widgetId, _ ->
                if (widgetId == 61 && !busyEntered.isCompleted) {
                    busyEntered.complete(Unit)
                    releaseBusy.await()
                }
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(61, shortcut) }
                busyEntered.await()
                runtime.perform(61, shortcut)
                releaseBusy.complete(Unit)
                active.await()
            }
            runtime.beforeCommandExecution = null
            assertEquals("Failed tap 1 must discard the buffered slot without firing a second attempt", 1, pressHaptics.get())
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            assertEquals(R.string.audio_ir_confirmation_required, (runtime.feedback.value[61]?.text as? org.qinyan.rimoat.i18n.UiText.Resource)?.id)

            // Cancelled tap 1 -> buffered tap 2 must also be discarded cleanly.
            val cancelEntered = CompletableDeferred<Unit>()
            val neverRelease = CompletableDeferred<Unit>()
            runtime.beforeCommandExecution = { widgetId, _ ->
                if (widgetId == 61 && !cancelEntered.isCompleted) {
                    cancelEntered.complete(Unit)
                    neverRelease.await()
                }
            }
            withTimeout(5_000) {
                val active = async(Dispatchers.Default) { runtime.perform(61, shortcut) }
                cancelEntered.await()
                runtime.perform(61, shortcut)
                active.cancelAndJoin()
            }
            runtime.beforeCommandExecution = null
            assertEquals(1, pressHaptics.get())
            assertFalse(runtime.state.value.sending)
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            assertEquals(shortcut, runtime.feedback.value[61]?.shortcut)
            assertTrue(app.transmitterManager.confirmAudioAccessory(requireNotNull(app.transmitterManager.audioTransmitter.output.value.connection)))
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            runtime.perform(61, shortcut)
            assertEquals(1, FakeAudioTrackShadow.writeCount.get())
            assertNull(runtime.feedback.value[61])
        } finally {
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            FakeAudioTrackShadow.resetCounts()
            shutdownApp(app)
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun widgetHapticsEmitClickAndPhysicalConfirmationButNeverFakeConfirmationInMockMode(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val confirmationHaptics = AtomicInteger(0)
        val localTransmitter = IrTransmitterManager(app, onTransmissionConfirmed = { confirmationHaptics.incrementAndGet() })
        try {
            localTransmitter.refreshHardware()
            localTransmitter.mockTransmitter.simulateDelayMs = 0
            localTransmitter.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            val pressHaptics = AtomicInteger(0)
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = ControllableAcEncoder(),
                transmitterManager = localTransmitter,
                journal = journal,
                invalidationScope = testScope
            )
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.themePreferences,
                transmitterManager = localTransmitter,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                availableActionsForProtocol = ControllableAcEncoder()::availableActions
                performKeyPressHaptic = { pressHaptics.incrementAndGet() }
                updateWidgetById = {}
                updateAllWidgets = {}
            }

            val tv = RemoteProfile(
                id = "tv_haptics",
                name = "Haptic TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            val ac = RemoteProfile(
                id = "ac_haptics",
                name = "Haptic AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26)
            )
            app.repository.saveRemote(tv)
            app.repository.saveRemote(ac)
            runtime.start()
            runtime.awaitReady()

            val tvPower = WidgetShortcut(tv.id, "power")
            val acGenericTimer = WidgetShortcut(ac.id, WidgetCommands.TIMER)
            runtime.save(71, WidgetConfiguration(WidgetKind.SINGLE, tv.id, listOf(tvPower)))
            runtime.save(72, WidgetConfiguration(WidgetKind.SINGLE, ac.id, listOf(acGenericTimer)))

            // 1) Real physical send: 1 press click + 1 physical transmission confirmation tick.
            runtime.perform(71, tvPower)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(1, pressHaptics.get())
            assertEquals(1, confirmationHaptics.get())

            // 2) Simulated / mock mode: 1 press click, ZERO fake physical completion vibration.
            localTransmitter.setForceMockMode(true)
            withTimeout(5_000) { runtime.state.first { it.simulated } }
            runtime.perform(71, tvPower)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(2, pressHaptics.get())
            assertEquals("Simulated mode must never fake physical completion vibration", 1, confirmationHaptics.get())

            // 3) Non-transmitting intent (OpenTimerConfig) and invalid shortcut emit ZERO haptics.
            runtime.perform(72, acGenericTimer)
            runtime.perform(71, WidgetShortcut(tv.id, "missing_key"))
            assertEquals(2, pressHaptics.get())
            assertEquals(1, confirmationHaptics.get())
        } finally {
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            localTransmitter.release()
            irHardware.resetTransmissions()
            shutdownApp(app)
        }
    }

    @Test
    fun permanentDeletionAndEmptyTrashCleanUpWidgetsTouchpadAndManualShortcuts(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            // Resolve startup so the permanent-deletion listener registered in AppModules is active.
            app.graph.get<org.qinyan.rimoat.MainEntryPoint>()
            app.repository.awaitLoaded()
            app.widgets.awaitReady()
            app.widgets.updateAllWidgets = {}
            app.widgets.updateWidgetById = {}

            val tvA = RemoteProfile(
                id = "tv_del_a", name = "TV A", category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            val tvB = RemoteProfile(
                id = "tv_del_b", name = "TV B", category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            val tvC = RemoteProfile(
                id = "tv_keep_c", name = "TV C", category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            app.repository.saveRemote(tvA)
            app.repository.saveRemote(tvB)
            app.repository.saveRemote(tvC)

            val touchpad = RemoteTouchpadPreferences.get(app)
            touchpad.replaceAll(setOf(tvA.id, tvB.id, tvC.id))
            app.themePreferences.setManualShortcutIds(setOf(tvA.id, tvB.id, tvC.id))

            app.widgets.save(81, WidgetConfiguration(WidgetKind.SINGLE, tvA.id, listOf(WidgetShortcut(tvA.id, "power"))))
            app.widgets.save(82, WidgetConfiguration(WidgetKind.STATUS, tvB.id, listOf(WidgetShortcut(tvB.id, "power"))))
            app.widgets.save(
                83,
                WidgetConfiguration(
                    WidgetKind.PANEL,
                    tvA.id,
                    listOf(WidgetShortcut(tvA.id, "power"), WidgetShortcut(tvC.id, "power"))
                )
            )
            app.widgets.save(84, WidgetConfiguration(WidgetKind.SINGLE, tvC.id, listOf(WidgetShortcut(tvC.id, "power"))))

            // Soft-deleting to trash must NOT destroy widget bindings, touchpad prefs, or shortcuts yet.
            assertTrue(app.repository.deleteRemote(tvA.id))
            delay(100)
            assertNotNull(app.widgets.store.configurations.value[81])
            assertTrue(touchpad.isEnabled(tvA.id))
            assertTrue(tvA.id in app.themePreferences.manualShortcutIds.value)

            // Permanently deleting tvA removes single widget #81, trims mixed panel #83 to tvC, and cleans prefs.
            val entryA = app.repository.deletedEntries().first { it.profile.id == tvA.id }
            app.repository.permanentlyDelete(entryA.entryId)
            withTimeout(5_000) {
                app.widgets.store.configurations.first { configs ->
                    81 !in configs && configs[83]?.shortcuts == listOf(WidgetShortcut(tvC.id, "power"))
                }
            }
            assertFalse(touchpad.isEnabled(tvA.id))
            assertTrue(touchpad.isEnabled(tvB.id))
            assertTrue(touchpad.isEnabled(tvC.id))
            assertEquals(setOf(tvB.id, tvC.id), app.themePreferences.manualShortcutIds.value)
            assertEquals(tvC.id, app.widgets.store.configurations.value[83]?.remoteId)
            assertNotNull(app.widgets.store.configurations.value[82])
            assertNotNull(app.widgets.store.configurations.value[84])

            // Soft-deleting tvB and emptying trash removes status widget #82 and cleans tvB prefs while preserving tvC.
            assertTrue(app.repository.deleteRemote(tvB.id))
            app.repository.emptyTrash()
            withTimeout(5_000) {
                app.widgets.store.configurations.first { configs -> 82 !in configs }
            }
            assertFalse(touchpad.isEnabled(tvB.id))
            assertTrue(touchpad.isEnabled(tvC.id))
            assertEquals(setOf(tvC.id), app.themePreferences.manualShortcutIds.value)
            assertNotNull(app.widgets.store.configurations.value[84])
        } finally {
            shutdownApp(app)
        }
    }

    @Test
    fun portableBackupRoundTripsTouchpadPreferencesAndWidgetShortcutLayouts(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            app.repository.awaitLoaded()
            app.widgets.awaitReady()
            app.widgets.updateAllWidgets = {}
            app.widgets.updateWidgetById = {}

            val ac = RemoteProfile(
                id = "ac_portable",
                name = "Living AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 25)
            )
            val tv = RemoteProfile(
                id = "tv_portable",
                name = "Living TV",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)),
                    RemoteButton("vol_up", "Volume +", rawPattern = listOf(9000, 4500, 560))
                )
            )
            app.repository.saveRemote(ac)
            app.repository.saveRemote(tv)

            val touchpad = RemoteTouchpadPreferences.get(app)
            touchpad.replaceAll(setOf(tv.id, "stale_deleted_remote"))

            val statusConfig = WidgetConfiguration(
                kind = WidgetKind.STATUS,
                remoteId = ac.id,
                shortcuts = listOf(
                    WidgetShortcut(ac.id, WidgetCommands.POWER),
                    WidgetShortcut(ac.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name),
                    WidgetShortcut(ac.id, WidgetCommands.timerPresetId(60), timerMinutes = 60)
                )
            )
            val panelConfig = WidgetConfiguration(
                kind = WidgetKind.PANEL,
                remoteId = tv.id,
                shortcuts = listOf(
                    WidgetShortcut(tv.id, "power"),
                    WidgetShortcut(tv.id, "vol_up"),
                    WidgetShortcut(ac.id, WidgetCommands.POWER)
                ),
                arrangement = WidgetArrangement.LIST
            )
            app.widgets.save(91, statusConfig)
            app.widgets.save(92, panelConfig)

            val exported = app.widgets.exportPortableBackup()
            val decoded = RemoteBackupCodec.decodeBackup(exported.text)
            assertEquals(setOf(tv.id), decoded.preferences?.touchpadEnabledRemoteIds)
            assertEquals(2, decoded.widgetBindings.size)
            assertEquals("STATUS", decoded.widgetBindings[0].kind)
            assertEquals("PANEL", decoded.widgetBindings[1].kind)
            assertEquals("LIST", decoded.widgetBindings[1].arrangement)

            // Simulate restoring onto a fresh device with an additional stale entry in the backup payload.
            touchpad.replaceAll(emptySet())
            app.widgets.store.remove(91)
            app.widgets.store.remove(92)

            val backupWithStale = decoded.copy(
                preferences = (decoded.preferences ?: PortablePreferences()).copy(
                    touchpadEnabledRemoteIds = setOf(tv.id, "unknown_remote")
                ),
                widgetBindings = decoded.widgetBindings + WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = "unknown_remote",
                    shortcuts = listOf(WidgetShortcutSnapshot("unknown_remote", "power")),
                    arrangement = "GRID"
                )
            )

            val restored = app.widgets.restorePortableBackup(backupWithStale)
            assertEquals(setOf(tv.id), restored.touchpadRemoteIdsRestored)
            assertEquals(2, restored.widgetBindingsRestored)
            assertTrue(touchpad.isEnabled(tv.id))
            assertFalse(touchpad.isEnabled("unknown_remote"))

            val validIds = setOf(ac.id, tv.id)
            assertEquals(statusConfig, app.widgets.store.suggestedInitialConfiguration(WidgetKind.STATUS, validIds))
            assertEquals(panelConfig, app.widgets.store.suggestedInitialConfiguration(WidgetKind.PANEL, validIds))
            assertNull(app.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, validIds))

            // Saving a newly placed STATUS widget consumes the restored template.
            app.widgets.save(105, statusConfig)
            assertNull(app.widgets.store.suggestedInitialConfiguration(WidgetKind.STATUS, validIds))

            // Legacy backups without widgetBindings or touchpad IDs restore safely as no-ops.
            val legacyResult = app.widgets.restorePortableBackup(RemoteBackup(remotes = listOf(tv)))
            assertEquals(emptySet<String>(), legacyResult.touchpadRemoteIdsRestored)
            assertEquals(0, legacyResult.widgetBindingsRestored)

            // UI import opts out of touchpad writes so repository transaction owns touchpad & undo state.
            touchpad.replaceAll(emptySet())
            val bindingsOnly = app.widgets.restorePortableBackup(
                backup = backupWithStale,
                validRemoteIds = validIds,
                restoreTouchpadPreferences = false
            )
            assertEquals(emptySet<String>(), bindingsOnly.touchpadRemoteIdsRestored)
            assertEquals(2, bindingsOnly.widgetBindingsRestored)
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(statusConfig, app.widgets.store.suggestedInitialConfiguration(WidgetKind.STATUS, validIds))
            assertEquals(panelConfig, app.widgets.store.suggestedInitialConfiguration(WidgetKind.PANEL, validIds))
        } finally {
            shutdownApp(app)
        }
    }

    private fun shutdownApp(app: IrRemoteApplication) {
        app.transmitterManager.release()
        app.learnerManager.unregisterReceiver()
        runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
    }
}
