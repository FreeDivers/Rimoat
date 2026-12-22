package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.hardware.ConsumerIrManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainEntryPoint
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.transmitterManager
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.widgets
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.data.AC_TIMER_MILLIS_PER_MINUTE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.audio.FakeAudioTrackShadow
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = IrRemoteApplication::class, shadows = [PickerMetadataShadow::class])
class WidgetRuntimeConcurrencyTest {
    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeAudioTrackShadow::class])
    fun widgetRequiresFreshAudioConfirmationAndNeverReplaysOnReconnect() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val am = requireNotNull(app.getSystemService(AudioManager::class.java))
        val headset = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_HEADSET).build()
        shadowOf(am).setOutputDevices(listOf(headset))
        shadowOf(am).setStreamMaxVolume(15)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 15, 0)
        shadowOf(am).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        FakeAudioTrackShadow.resetCounts()
        val manager = app.transmitterManager
        try {
            val profile = RemoteProfile(
                id = "tv_audio", name = "TV", category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            val shortcut = WidgetShortcut(profile.id, "power")
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.AUDIO)
            app.repository.awaitLoaded()
            app.repository.saveRemote(profile)
            app.widgets.awaitReady()
            app.widgets.updateWidgetById = {}
            app.widgets.save(12, WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(shortcut)))
            withTimeout(5_000) { app.widgets.state.first { it.commands[profile.id]?.any { key -> key.id == "power" } == true } }

            app.widgets.perform(12, shortcut)
            assertEquals(UiText.Resource(R.string.audio_ir_confirmation_required), app.widgets.feedback.value[12]?.text)
            assertNull(app.widgets.state.value.records[profile.id])
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            assertTrue(manager.confirmAudioAccessory(requireNotNull(manager.audioTransmitter.output.value.connection)))
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            app.widgets.perform(12, shortcut)
            assertNull(app.widgets.feedback.value[12])
            val record = withTimeout(5_000) {
                app.widgets.state.first { it.records[profile.id] != null }.records.getValue(profile.id)
            }
            assertFalse(record.simulated)
            assertEquals(1, FakeAudioTrackShadow.writeCount.get())
            shadowOf(am).setOutputDevices(emptyList())
            manager.refreshHardware()
            shadowOf(am).setOutputDevices(listOf(headset))
            manager.refreshHardware()
            app.widgets.perform(12, shortcut)
            assertEquals(UiText.Resource(R.string.audio_ir_confirmation_required), app.widgets.feedback.value[12]?.text)
            assertEquals(record, app.widgets.state.value.records[profile.id])
            assertEquals(1, FakeAudioTrackShadow.writeCount.get())
        } finally {
            manager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
            FakeAudioTrackShadow.resetCounts()
        }
    }

    @Test fun concurrentStartNeverLeaksDuplicateObservationsOrCorruptsCache() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            val profiles = (1..80).map { index ->
                RemoteProfile(
                    id = "remote_$index",
                    name = "Remote $index",
                    category = DeviceCategory.TV,
                    buttons = (1..16).map { btn ->
                        RemoteButton(
                            id = "btn_${index}_$btn",
                            label = "Button $btn",
                            rawPattern = listOf(9000, 4500, 560)
                        )
                    }
                )
            }
            runBlocking {
                app.repository.awaitLoaded()
                profiles.forEach { app.repository.saveRemote(it) }
                app.widgets.awaitReady()
            }

            // 1) Concurrent start() race: unsynchronized read-cancel-write on `observation`
            //    leaves orphaned observation coroutines alive inside applicationScope.
            // 2) Concurrent start() while mapLatest iterates `cachedCommands` triggers
            //    ConcurrentModificationException on the plain HashMap, putting state into error.
            val failures = AtomicInteger(0)
            val appJob = app.applicationScope.coroutineContext[Job]!!
            // Count baseline children (shortcuts collector etc.) before blasting start().
            val baselineChildren = appJob.children.count()

            val threads = 8
            val gate = CountDownLatch(1)
            val workers = (1..threads).map { worker ->
                thread(name = "widget-start-race-$worker") {
                    gate.await(5, TimeUnit.SECONDS)
                    repeat(80) { iter ->
                        app.widgets.start()
                        if (app.widgets.state.value.error != null) failures.incrementAndGet()
                        if (iter % 10 == 0) Thread.yield()
                    }
                }
            }
            gate.countDown()
            workers.forEach { it.join(15_000) }

            // Also test interleaved start() + profile removal/addition to trigger retainAll vs put.
            runBlocking(Dispatchers.Default) {
                val starter = async {
                    repeat(60) {
                        app.widgets.start()
                        if (app.widgets.state.value.error != null) failures.incrementAndGet()
                        delay(1)
                    }
                }
                val mutator = async {
                    repeat(20) { iter ->
                        val temp = RemoteProfile(
                            id = "temp_$iter",
                            name = "Temp $iter",
                            category = DeviceCategory.TV,
                            buttons = listOf(RemoteButton("p", "Power", rawPattern = listOf(9000, 4500, 560)))
                        )
                        app.repository.saveRemote(temp)
                        app.repository.deleteRemote(temp.id)
                    }
                }
                listOf(starter, mutator).awaitAll()
            }

            // Wait for any cancelled jobs to finish and the active observation to settle.
            runBlocking {
                val deadline = System.currentTimeMillis() + 5_000
                while (System.currentTimeMillis() < deadline) {
                    if (app.widgets.state.value.error != null) {
                        failures.incrementAndGet()
                        break
                    }
                    if (appJob.children.count() <= baselineChildren &&
                        app.widgets.state.value.commands.size == profiles.size
                    ) break
                    delay(20)
                }
            }

            val finalState = app.widgets.state.value
            val activeChildren = appJob.children.count()
            assertNull("WidgetRuntime must not enter error state: ${finalState.error}", finalState.error)
            assertEquals("No transient error states expected", 0, failures.get())
            assertTrue(
                "Only one WidgetRuntime observation coroutine may stay active (baseline=$baselineChildren, actual=$activeChildren)",
                activeChildren <= baselineChildren
            )
            assertEquals(profiles.size, finalState.commands.size)
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test fun cancelledPerformPushesInterruptedUpdateAndReleasesLock() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            val profile = RemoteProfile(
                id = "tv_cancel",
                name = "Cancel TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560)))
            )
            val shortcut = WidgetShortcut(profile.id, "power")
            val updatedWidgets = CopyOnWriteArrayList<Triple<Int, Boolean, WidgetFeedback?>>()
            val transmitEntered = CompletableDeferred<Unit>()
            val allowContinue = CompletableDeferred<Unit>()
            val finallyActive = CompletableDeferred<Boolean>()

            runBlocking {
                app.repository.awaitLoaded()
                app.repository.saveRemote(profile)
                app.widgets.awaitReady()
                app.widgets.save(11, WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(shortcut)))
                delay(120)
                app.widgets.beforeCommandExecution = { widgetId, _ ->
                    if (widgetId == 11 && !transmitEntered.isCompleted) {
                        transmitEntered.complete(Unit)
                        allowContinue.await()
                    }
                }
                app.widgets.updateWidgetById = { widgetId ->
                    val feedback = app.widgets.feedback.value[widgetId]
                    updatedWidgets += Triple(widgetId, currentCoroutineContext().isActive, feedback)
                    if (feedback?.error == true && !finallyActive.isCompleted) {
                        delay(1)
                        finallyActive.complete(currentCoroutineContext().isActive)
                    }
                }

                withTimeout(5_000) {
                    val job = launch(Dispatchers.Default) {
                        app.widgets.perform(11, shortcut)
                    }
                    transmitEntered.await()
                    assertTrue("No pre-transmit busy IPC refresh before command execution", updatedWidgets.isEmpty())
                    assertFalse("Global sending lockout must stay false", app.widgets.state.value.sending)
                    job.cancel()
                    job.join()
                    assertTrue("finally update must run inside NonCancellable", finallyActive.await())
                }

                val interrupted = app.widgets.feedback.value[11]
                assertNotNull(interrupted)
                assertTrue(interrupted!!.error)
                assertFalse(interrupted.busy)
                assertEquals(org.qinyan.rimoat.i18n.UiText.Resource(R.string.widget_interrupted), interrupted.text)
                assertFalse(app.widgets.state.value.sending)

                // Verify the mutex was unlocked, follow-up clears the error banner once, and a repeat tap emits zero IPC.
                app.widgets.beforeCommandExecution = null
                updatedWidgets.clear()
                app.widgets.perform(11, shortcut)
                assertNull(app.widgets.feedback.value[11])
                assertEquals("Clearing previous error banner refreshes target widget once", listOf(11), updatedWidgets.map { it.first })

                updatedWidgets.clear()
                app.widgets.perform(11, shortcut)
                delay(120)
                assertTrue("Clean repeat static button tap performs zero redundant IPC", updatedWidgets.isEmpty())
            }
        } finally {
            app.widgets.beforeCommandExecution = null
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun rapidAndConcurrentPerformSkipsPreTransmitBusyLockoutAndBoundsBurstClicks() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            val tvProfile = RemoteProfile(
                id = "tv_fast",
                name = "Fast TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("vol_up", "Volume +", iconName = "add", rawPattern = listOf(9000, 4500, 560)))
            )
            val acProfile = RemoteProfile(
                id = "ac_fast",
                name = "Fast AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = AcSettings(powerOn = true, temperature = 24)
            )
            val volShortcut = WidgetShortcut(tvProfile.id, "vol_up")
            val tempUpShortcut = WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            val updatedWidgets = CopyOnWriteArrayList<Int>()
            val fullUpdatesDuringPerform = AtomicInteger(0)

            app.repository.awaitLoaded()
            app.repository.saveRemote(tvProfile)
            app.repository.saveRemote(acProfile)
            app.widgets.awaitReady()
            app.widgets.save(21, WidgetConfiguration(WidgetKind.SINGLE, tvProfile.id, listOf(volShortcut)))
            app.widgets.save(22, WidgetConfiguration(WidgetKind.PANEL, tvProfile.id, listOf(volShortcut)))
            app.widgets.save(23, WidgetConfiguration(WidgetKind.STATUS, acProfile.id, listOf(tempUpShortcut)))
            withTimeout(5_000) {
                app.widgets.state.first {
                    it.commands[tvProfile.id]?.any { c -> c.id == volShortcut.buttonId } == true &&
                        it.commands[acProfile.id]?.any { c -> c.id == tempUpShortcut.buttonId } == true
                }
            }
            delay(150)

            app.widgets.updateAllWidgets = { fullUpdatesDuringPerform.incrementAndGet() }
            app.widgets.updateWidgetById = { widgetId -> updatedWidgets += widgetId }

            // 1) Fast consecutive static TV taps emit IR immediately with zero pre- or post-transmit IPC and no busy lockout.
            repeat(3) {
                app.widgets.perform(21, volShortcut)
                assertFalse(app.widgets.state.value.sending)
                assertNull(app.widgets.feedback.value[21])
            }
            delay(120)
            assertEquals(3, irHardware.transmitCount)
            assertEquals("Static SINGLE/PANEL taps must trigger zero RemoteViews IPC", emptyList<Int>(), updatedWidgets.toList())
            assertEquals("Static taps must never trigger updateAll", 0, fullUpdatesDuringPerform.get())

            // Fill the four waiting positions. Overflow and other widgets receive distinct local feedback.
            val firstEntered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            app.widgets.beforeCommandExecution = { widgetId, _ ->
                if (widgetId == 21 && !firstEntered.isCompleted) {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                }
            }
            withTimeout(5_000) {
                val first = async(Dispatchers.Default) { app.widgets.perform(21, volShortcut) }
                firstEntered.await()
                assertFalse("In-flight perform must not flip global sending lockout", app.widgets.state.value.sending)
                assertNull("In-flight perform must not set transient busy feedback", app.widgets.feedback.value[21])
                assertTrue("No pre-transmit widget IPC before IR dispatch", updatedWidgets.isEmpty())
                assertEquals(0, fullUpdatesDuringPerform.get())

                repeat(4) {
                    app.widgets.perform(21, volShortcut)
                    assertNull(app.widgets.feedback.value[21])
                }
                assertTrue(updatedWidgets.isEmpty())
                repeat(3) { app.widgets.perform(21, volShortcut) }
                app.widgets.perform(22, volShortcut)
                for (id in listOf(21, 22)) {
                    val rejected = requireNotNull(app.widgets.feedback.value[id])
                    assertEquals(volShortcut, rejected.shortcut)
                    assertEquals(UiText.Resource(R.string.widget_action_busy), rejected.text)
                    assertTrue(rejected.error)
                    assertFalse(rejected.busy)
                }
                assertEquals(setOf(21, 22), updatedWidgets.toSet())
                assertEquals(3, irHardware.transmitCount)

                releaseFirst.complete(Unit)
                first.await()
            }
            app.widgets.beforeCommandExecution = null
            delay(120)
            assertEquals(8, irHardware.transmitCount)
            assertEquals(setOf(21, 22), updatedWidgets.toSet())
            assertEquals(volShortcut, app.widgets.feedback.value[21]?.shortcut)
            assertEquals(volShortcut, app.widgets.feedback.value[22]?.shortcut)
            assertEquals(0, fullUpdatesDuringPerform.get())

            // 3) Unrelated widget 22 and AC widget 23 succeed immediately without lockout after burst drains.
            updatedWidgets.clear()
            app.widgets.perform(22, volShortcut)
            assertNull(app.widgets.feedback.value[22])
            assertEquals(volShortcut, app.widgets.feedback.value[21]?.shortcut)
            app.widgets.perform(21, volShortcut)
            assertNull(app.widgets.feedback.value[21])
            assertEquals(setOf(21, 22), updatedWidgets.toSet())
            updatedWidgets.clear()
            app.widgets.perform(23, tempUpShortcut)
            app.widgets.perform(23, tempUpShortcut)
            assertEquals(12, irHardware.transmitCount)
            assertEquals(26, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)
            assertFalse(app.widgets.state.value.sending)
            assertEquals("Only AC widget 23 should refresh on AC temperature changes", setOf(23), updatedWidgets.toSet())
            assertEquals(0, fullUpdatesDuringPerform.get())
        } finally {
            app.widgets.beforeCommandExecution = null
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun orderedBurstsRejectStaleBindingsAndExpiredOrInterruptedSteps(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val hardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val runtime = app.widgets
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()
            val tv = RemoteProfile(
                id = "tv_order", name = "TV", category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("up", "Volume +", rawPattern = listOf(9000, 4500, 560)),
                    RemoteButton("down", "Volume -", rawPattern = listOf(9000, 4500, 640)),
                    RemoteButton("toggle", "Power", key = org.qinyan.rimoat.data.ButtonKey.POWER,
                        rawPattern = listOf(9000, 4500, 720))
                )
            )
            app.repository.saveRemote(tv)
            val (up, down, power) = tv.buttons.map { WidgetShortcut(tv.id, it.id) }
            val panel = WidgetConfiguration(WidgetKind.PANEL, tv.id, listOf(up, down, power))
            runtime.awaitReady()
            runtime.updateWidgetById = {}
            runtime.updateAllWidgets = {}
            runtime.save(24, panel)
            var elapsed = 100L
            runtime.elapsedMillis = { elapsed }
            val presses = AtomicInteger()
            runtime.performKeyPressHaptic = { presses.incrementAndGet() }
            val steps = CopyOnWriteArrayList<WidgetShortcut>()
            suspend fun burst(first: WidgetShortcut, during: suspend () -> Unit) {
                val entered = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                runtime.beforeCommandExecution = { _, key ->
                    steps += key
                    entered.complete(Unit)
                    release.await()
                }
                withTimeout(5_000) {
                    val active = async(Dispatchers.Default) { runtime.perform(24, first) }
                    entered.await()
                    during()
                    release.complete(Unit)
                    active.await()
                }
                runtime.beforeCommandExecution = null
            }

            val ordered = listOf(up, down, up, down, up)
            burst(up) {
                ordered.drop(1).forEach { runtime.perform(24, it) }
                assertNull(runtime.feedback.value[24])
                runtime.perform(24, down)
                assertEquals(down, runtime.feedback.value[24]?.shortcut)
                assertEquals(0, presses.get())
            }
            assertEquals(ordered, steps.toList())
            // The built-in transmitter adds a trailing space after the final mark.
            val expectedFrames = listOf(560, 640, 560, 640, 560).map { mark ->
                listOf(9000, 4500, mark, 40_000)
            }
            assertEquals(expectedFrames, hardware.transmittedPatterns.map { it.toList() })
            assertEquals(5, presses.get())
            assertEquals(down, runtime.feedback.value[24]?.shortcut)
            assertEquals(UiText.Resource(R.string.widget_action_busy), runtime.feedback.value[24]?.text)
            runtime.perform(24, down)
            assertNull(runtime.feedback.value[24])
            burst(power) { runtime.perform(24, power) }
            assertEquals(7, hardware.transmitCount)
            assertEquals(1, steps.count { it == power })
            assertEquals(power, runtime.feedback.value[24]?.shortcut)
            assertEquals(UiText.Resource(R.string.widget_action_busy), runtime.feedback.value[24]?.text)

            burst(up) {
                runtime.perform(24, down)
                elapsed += 1_500
            }
            assertEquals(8, hardware.transmitCount)
            assertEquals(down, runtime.feedback.value[24]?.shortcut)
            assertEquals(UiText.Resource(R.string.widget_interrupted), runtime.feedback.value[24]?.text)
            assertEquals(8, presses.get())

            burst(up) {
                runtime.perform(24, down)
                runtime.save(24, panel.copy(shortcuts = listOf(power)))
            }
            assertEquals(8, hardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_shortcut_changed), runtime.feedback.value[24]?.text)
            runtime.save(24, panel)
            burst(up) {
                runtime.perform(24, down)
                runtime.store.remove(24)
            }
            assertEquals(8, hardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_select_remote_first), runtime.feedback.value[24]?.text)
            runtime.save(24, panel)
            burst(up) {
                runtime.perform(24, down)
                app.transmitterManager.setForceMockMode(true)
            }
            assertEquals(8, hardware.transmitCount)
            assertTrue(runtime.feedback.value[24]?.error == true)
            assertEquals(UiText.Resource(R.string.msg_transmitter_changed), runtime.feedback.value[24]?.text)
            app.transmitterManager.setForceMockMode(false)
            runtime.perform(24, down)
            assertEquals(9, hardware.transmitCount)
            assertEquals(9, presses.get())
            assertNull(runtime.feedback.value[24])
        } finally {
            runtime.beforeCommandExecution = null
            hardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun targetedRefreshUpdatesOnlyChangedWidgetsSiblingsAndErrorLifecycle() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            val livingAc = RemoteProfile(
                id = "ac_living_target",
                name = "Living AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = AcSettings(powerOn = true, temperature = 26)
            )
            val bedroomAc = RemoteProfile(
                id = "ac_bedroom_target",
                name = "Bedroom AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = AcSettings(powerOn = true, temperature = 25)
            )
            val tvProfile = RemoteProfile(
                id = "tv_target",
                name = "Living TV",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("vol_up", "Volume +", iconName = "add", rawPattern = listOf(9000, 4500, 560)),
                    RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560))
                )
            )
            val livingTempUp = WidgetShortcut(livingAc.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            val bedroomTempUp = WidgetShortcut(bedroomAc.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            val tvVolUp = WidgetShortcut(tvProfile.id, "vol_up")
            val tvPower = WidgetShortcut(tvProfile.id, "power")

            app.repository.awaitLoaded()
            app.repository.saveRemote(livingAc)
            app.repository.saveRemote(bedroomAc)
            app.repository.saveRemote(tvProfile)
            app.widgets.awaitReady()
            app.widgets.updateWidgetById = {}
            app.widgets.updateAllWidgets = {}
            app.widgets.save(31, WidgetConfiguration(WidgetKind.STATUS, livingAc.id, listOf(livingTempUp)))
            app.widgets.save(32, WidgetConfiguration(WidgetKind.SINGLE, livingAc.id, listOf(livingTempUp)))
            app.widgets.save(33, WidgetConfiguration(WidgetKind.STATUS, bedroomAc.id, listOf(bedroomTempUp)))
            app.widgets.save(34, WidgetConfiguration(WidgetKind.SINGLE, tvProfile.id, listOf(tvVolUp)))
            app.widgets.save(35, WidgetConfiguration(WidgetKind.STATUS, tvProfile.id, listOf(tvPower, tvVolUp)))
            withTimeout(5_000) {
                app.widgets.state.first {
                    it.commands[livingAc.id]?.any { c -> c.id == livingTempUp.buttonId } == true &&
                        it.commands[bedroomAc.id]?.any { c -> c.id == bedroomTempUp.buttonId } == true &&
                        it.commands[tvProfile.id]?.any { c -> c.id == tvVolUp.buttonId } == true
                }
            }
            delay(150)

            val updatedWidgets = CopyOnWriteArrayList<Int>()
            val updateAllCount = AtomicInteger(0)
            app.widgets.updateWidgetById = { widgetId -> updatedWidgets += widgetId }
            app.widgets.updateAllWidgets = { updateAllCount.incrementAndGet() }

            // 1) Stateful AC update refreshes ONLY target widget 31 and sibling widget 32 bound to livingAc.
            app.widgets.perform(31, livingTempUp)
            delay(120)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(27, app.repository.getRemote(livingAc.id)!!.acSettings.temperature)
            assertEquals(setOf(31, 32), updatedWidgets.toSet())
            assertEquals("Each visibly changed AC widget refreshes once without duplicate debounced IPC", 2, updatedWidgets.size)
            assertEquals(0, updateAllCount.get())

            // 2) First TV Volume+ tap updates only TV STATUS sibling (35: lastCommand null -> vol_up); repeat taps emit 0 IPC.
            updatedWidgets.clear()
            app.widgets.perform(34, tvVolUp)
            delay(120)
            assertEquals(listOf(35), updatedWidgets.toList())
            assertEquals(0, updateAllCount.get())

            updatedWidgets.clear()
            app.widgets.perform(34, tvVolUp)
            app.widgets.perform(34, tvVolUp)
            delay(120)
            assertEquals(emptyList<Int>(), updatedWidgets.toList())
            assertEquals(0, updateAllCount.get())

            // 3) Transmission failure refreshes ONLY target widget 34; recovery clears error on ONLY widget 34.
            updatedWidgets.clear()
            app.widgets.beforeCommandExecution = { _, _ -> throw IOException("transient emitter error") }
            app.widgets.perform(34, tvVolUp)
            delay(120)
            assertTrue(app.widgets.feedback.value[34]?.error == true)
            assertEquals(listOf(34), updatedWidgets.toList())
            assertEquals(0, updateAllCount.get())

            updatedWidgets.clear()
            app.widgets.beforeCommandExecution = null
            app.widgets.perform(34, tvVolUp)
            delay(120)
            assertNull(app.widgets.feedback.value[34])
            assertEquals(listOf(34), updatedWidgets.toList())
            assertEquals(0, updateAllCount.get())

            // 4) Deleting tv_target invalidates and refreshes ONLY TV widgets 34 and 35 (not AC widgets 31-33).
            updatedWidgets.clear()
            app.repository.deleteRemote(tvProfile.id)
            withTimeout(5_000) {
                while (!updatedWidgets.containsAll(listOf(34, 35))) {
                    delay(20)
                }
            }
            delay(120)
            assertEquals(setOf(34, 35), updatedWidgets.toSet())
            assertEquals(0, updateAllCount.get())
        } finally {
            app.widgets.beforeCommandExecution = null
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test fun configurationChangedNoOpAndRapidUpdatesAreCoalesced() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            val updateAllCount = AtomicInteger(0)
            runBlocking {
                app.repository.awaitLoaded()
                app.widgets.awaitReady()
                delay(150)
                app.widgets.updateDebounceMs = 40L
                app.widgets.updateAllWidgets = {
                    updateAllCount.incrementAndGet()
                }

                // Calling configurationChanged repeatedly without locale/fontScale change must not emit updateAll.
                repeat(5) {
                    app.widgets.configurationChanged()
                }
                delay(120)
                assertEquals(0, updateAllCount.get())

                // Burst of repository changes must coalesce into far fewer updateAll calls.
                repeat(6) { idx ->
                    app.repository.saveRemote(
                        RemoteProfile(
                            id = "burst_$idx",
                            name = "Burst $idx",
                            category = DeviceCategory.TV,
                            buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
                        )
                    )
                }
                delay(200)
                assertTrue("Expected coalesced updateAll calls (actual=${updateAllCount.get()})",
                    updateAllCount.get() in 1..2)
            }
            } finally {
                app.transmitterManager.release()
                app.learnerManager.unregisterReceiver()
                runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
            }
        }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun productionExecutorSyncsWidgetAndPanelDirectlyAndReportsSaveFailure() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val vmStore = ViewModelStore()
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = vmStore
        }
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            val acProfile = RemoteProfile(
                id = "ac_prod_sync",
                name = "Living Room AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = AcSettings(temperature = 26, mode = AcMode.COOL)
            )
            app.repository.saveRemote(acProfile)
            app.widgets.awaitReady()
            app.widgets.updateWidgetById = {}
            app.widgets.updateAllWidgets = {}

            val tempUpShortcut = WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            val powerShortcut = WidgetShortcut(acProfile.id, WidgetCommands.POWER)
            app.widgets.save(
                31,
                WidgetConfiguration(
                    kind = WidgetKind.STATUS,
                    remoteId = acProfile.id,
                    shortcuts = listOf(powerShortcut, tempUpShortcut)
                )
            )
            withTimeout(5_000) {
                app.widgets.state.first {
                    it.commands[acProfile.id]?.any { cmd -> cmd.id == tempUpShortcut.buttonId } == true
                }
            }

            // Instantiate foreground RemoteControlViewModel through production AppViewModelFactories.
            val mainEntry = app.graph.get<MainEntryPoint>()
            val vm = ViewModelProvider(
                owner,
                mainEntry.factories.remoteControl(AppScreen.RemoteControl(acProfile.id))
            )[RemoteControlViewModel::class.java]

            // 1) Physical send with DB failure emits IR, surfaces warning, and leaves persisted 26°C untouched.
            var failWrites = true
            app.repository.beforeWriteForTest = {
                if (failWrites) throw IOException("SQLite write failure")
            }
            app.widgets.perform(31, tempUpShortcut)

            assertEquals(1, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.msg_sent_settings_failed), app.widgets.feedback.value[31]?.text)
            assertEquals(26, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)
            assertEquals(26, widgetAcSettings(app.repository.getRemote(acProfile.id)!!, app.widgets.state.value).temperature)

            // 2) Once persistence recovers, widget sends advance 26°C -> 27°C -> 28°C across repository, widget, and panel.
            failWrites = false
            app.widgets.perform(31, tempUpShortcut)
            val pattern27 = checkNotNull(irHardware.lastPattern)
            assertEquals(2, irHardware.transmitCount)
            assertNull(app.widgets.feedback.value[31])

            withTimeout(5_000) {
                app.widgets.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcSettings(current, snapshot).temperature == 27
                }
            }
            withTimeout(5_000) {
                while (vm.acState.value.temperature != 27) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            assertEquals(27, vm.acState.value.temperature)
            assertEquals(27, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)

            app.widgets.perform(31, tempUpShortcut)
            val pattern28 = checkNotNull(irHardware.lastPattern)
            assertEquals(3, irHardware.transmitCount)
            assertFalse("28°C frame must differ from 27°C frame", pattern27.contentEquals(pattern28))

            withTimeout(5_000) {
                app.widgets.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcSettings(current, snapshot).temperature == 28
                }
            }
            withTimeout(5_000) {
                while (vm.acState.value.temperature != 28) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            assertEquals(28, vm.acState.value.temperature)
            assertEquals(28, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)
        } finally {
            app.repository.beforeWriteForTest = null
            vmStore.clear()
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun widgetSimulationAndImportReplacementIsolateDemoAndPersistedState() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.mockTransmitter.simulateDelayMs = 0
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            val acProfile = RemoteProfile(
                id = "ac_version_guard",
                name = "Study AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = AcSettings(temperature = 26, mode = AcMode.COOL)
            )
            app.repository.saveRemote(acProfile)
            app.widgets.awaitReady()
            app.widgets.updateWidgetById = {}
            app.widgets.updateAllWidgets = {}

            val tempUpShortcut = WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            app.widgets.save(
                32,
                WidgetConfiguration(
                    kind = WidgetKind.SINGLE,
                    remoteId = acProfile.id,
                    shortcuts = listOf(tempUpShortcut)
                )
            )
            withTimeout(5_000) {
                app.widgets.state.first {
                    it.commands[acProfile.id]?.any { cmd -> cmd.id == tempUpShortcut.buttonId } == true
                }
            }

            // Physical send 26 -> 27°C persists to profile.
            app.widgets.perform(32, tempUpShortcut)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(27, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)

            // Switch to simulation mode on widget: simulated 27 -> 28°C does not emit physical IR or pollute saved 27°C.
            app.transmitterManager.setForceMockMode(true)
            withTimeout(5_000) { app.widgets.state.first { it.simulated } }
            app.widgets.perform(32, tempUpShortcut)
            assertEquals(1, irHardware.transmitCount)
            withTimeout(5_000) {
                app.widgets.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcSettings(current, snapshot).temperature == 28
                }
            }
            assertEquals(27, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)

            // Switch back to physical channel: widget reading returns to persisted real 27°C.
            app.transmitterManager.setForceMockMode(false)
            withTimeout(5_000) {
                app.widgets.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    !snapshot.simulated && widgetAcSettings(current, snapshot).temperature == 27
                }
            }

            // Import backup replacing the same remote ID with 22°C HEAT updates widget and invalidates demo state.
            val imported = acProfile.copy(acSettings = AcSettings(temperature = 22, mode = AcMode.HEAT))
            app.repository.importBackup(
                RemoteBackup(remotes = listOf(imported)),
                mapOf(acProfile.id to ConflictChoice.OVERWRITE)
            )
            withTimeout(5_000) {
                app.widgets.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcSettings(current, snapshot).temperature == 22
                }
            }
            assertEquals(1, irHardware.transmitCount)
            assertEquals(22, app.repository.getRemote(acProfile.id)!!.acSettings.temperature)
        } finally {
            app.repository.beforeWriteForTest = null
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    private class TimerCapableTestEncoder : AcSignalEncoder {
        val encodedCommands = CopyOnWriteArrayList<Pair<AcAction, Int>>()
        var beforeEncode: suspend (AcAction, Int) -> Unit = { _, _ -> }

        override suspend fun protocolFor(sourceRemoteId: String): Int? = null
        override suspend fun supportedModes(protocol: Int): List<AcMode> = listOf(AcMode.COOL, AcMode.HEAT)

        override suspend fun availableActions(protocol: Int): Set<AcAction> = buildSet {
            add(AcAction.POWER_ON)
            add(AcAction.POWER_OFF)
            add(AcAction.TEMP_UP)
            add(AcAction.TEMP_DOWN)
            add(AcAction.MODE)
            add(AcAction.FAN)
            add(AcAction.SWING)
            if (AcTimerOptions.forProtocol(protocol, powerOn = true).isNotEmpty() ||
                AcTimerOptions.forProtocol(protocol, powerOn = false).isNotEmpty()
            ) {
                add(AcAction.TIMER)
            }
        }

        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean {
            if (action !in availableActions(protocol)) return false
            if (action == AcAction.TIMER) return AcTimerOptions.supports(protocol, settings)
            return true
        }

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            beforeEncode(action, settings.timerMinutes)
            encodedCommands += action to settings.timerMinutes
            return listOf(IrSignal.Raw(38_000, intArrayOf(9000, 4500, 560, 560 + settings.timerMinutes)))
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun timerPresetTransmitsExactMinutesWhileGenericZeroAndProtocolSwitchesEmitZeroSignals(): Unit = runBlocking {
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

            var fakeClock = 1_777_669_200_000L // 2026-05-01 21:00:00 UTC
            val encoder = TimerCapableTestEncoder()
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = encoder,
                transmitterManager = app.transmitterManager,
                journal = journal,
                invalidationScope = testScope,
                nowMillis = { fakeClock }
            )
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.graph.get<ThemePreferences>(),
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                nowMillis = { fakeClock }
                availableActionsForProtocol = encoder::availableActions
                updateWidgetById = {}
                updateAllWidgets = {}
            }

            val legacyTimerButton = RemoteButton("legacy_timer", AcAction.TIMER.label, acAction = AcAction.TIMER)
            val acProfile = RemoteProfile(
                id = "ac_timer_exec",
                name = "Bedroom AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26, timerMinutes = 0),
                buttons = listOf(legacyTimerButton)
            )
            app.repository.saveRemote(acProfile)
            runtime.start()
            runtime.awaitReady()

            val genericTimer = WidgetShortcut(acProfile.id, WidgetCommands.TIMER)
            val legacyTimer = WidgetShortcut(acProfile.id, legacyTimerButton.id)
            val preset30 = WidgetShortcut(acProfile.id, WidgetCommands.timerPresetId(30))
            val preset60 = WidgetShortcut(acProfile.id, WidgetCommands.timerPresetId(60))
            runtime.save(
                41,
                WidgetConfiguration(
                    kind = WidgetKind.STATUS,
                    remoteId = acProfile.id,
                    shortcuts = listOf(WidgetShortcut(acProfile.id, WidgetCommands.POWER), genericTimer, legacyTimer, preset30, preset60)
                )
            )
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val ids = snapshot.commands[acProfile.id].orEmpty().map { it.id }
                    WidgetCommands.TIMER in ids && WidgetCommands.timerPresetId(60) in ids
                }
            }
            assertEquals("Startup and refresh emit zero IR signals", 0, irHardware.transmitCount)

            // 1) Explicit valid preset transmits exact 60 minutes once and commits timestamp + direction.
            runtime.perform(41, preset60)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(listOf(AcAction.TIMER to 60), encoder.encodedCommands.toList())
            val committed = app.repository.getRemote(acProfile.id)!!.acSettings
            assertEquals(60, committed.timerMinutes)
            assertEquals(fakeClock, committed.timerSentAtEpochMs)
            assertEquals(false, committed.timerTargetPowerOn)
            assertFalse(committed.timerStateUncertain)

            // 2) Generic @ac:TIMER and legacy dynamic timer button emit 0 IR signals and keep existing timer untouched.
            fakeClock += 5 * AC_TIMER_MILLIS_PER_MINUTE
            runtime.perform(41, genericTimer)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_timer_open_in_app), runtime.feedback.value[41]?.text)
            assertEquals(committed, app.repository.getRemote(acProfile.id)!!.acSettings)

            runtime.perform(41, legacyTimer)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_timer_open_in_app), runtime.feedback.value[41]?.text)
            assertEquals(committed, app.repository.getRemote(acProfile.id)!!.acSettings)

            // 3) Zero-value timer shortcuts emit 0 IR signals and never cancel the active timer.
            runtime.perform(41, WidgetShortcut(acProfile.id, "@ac:TIMER:0"))
            runtime.perform(41, WidgetShortcut(acProfile.id, WidgetCommands.TIMER, timerMinutes = 0))
            assertEquals(1, irHardware.transmitCount)
            assertEquals(committed, app.repository.getRemote(acProfile.id)!!.acSettings)

            // 4) Switching protocol 670 -> 647 (hourly only) rejects 30m with 0 IR while 60m still works.
            app.repository.saveRemote(app.repository.getRemote(acProfile.id)!!.copy(acProtocolId = 647))
            runtime.perform(41, preset30)
            assertEquals(1, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_button_unavailable), runtime.feedback.value[41]?.text)

            runtime.perform(41, preset60)
            assertEquals(2, irHardware.transmitCount)
            assertEquals(listOf(AcAction.TIMER to 60, AcAction.TIMER to 60), encoder.encodedCommands.toList())

            // 5) Switching to protocol 27 (no timer support) rejects 60m with 0 IR.
            app.repository.saveRemote(app.repository.getRemote(acProfile.id)!!.copy(acProtocolId = 27))
            runtime.perform(41, preset60)
            assertEquals(2, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.widget_button_unavailable), runtime.feedback.value[41]?.text)

            // 6) Power-on-only protocol 673 rejects 60m when powered off with 0 IR.
            app.repository.saveRemote(
                app.repository.getRemote(acProfile.id)!!.copy(
                    acProtocolId = 673,
                    acSettings = AcSettings(powerOn = false, temperature = 26)
                )
            )
            runtime.perform(41, preset60)
            assertEquals(2, irHardware.transmitCount)
            assertEquals(UiText.Resource(R.string.msg_timer_unsupported), runtime.feedback.value[41]?.text)
        } finally {
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun timerFreshnessReevaluatesOnColdStartDataUpdateRefreshAndPreviewWithZeroTransmissions(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coldStartScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            var fakeClock = 1_777_669_200_000L // 2026-05-01 21:00:00 UTC
            val encoder = TimerCapableTestEncoder()
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = encoder,
                transmitterManager = app.transmitterManager,
                journal = journal,
                invalidationScope = testScope,
                nowMillis = { fakeClock }
            )
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.graph.get<ThemePreferences>(),
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                nowMillis = { fakeClock }
                availableActionsForProtocol = encoder::availableActions
                updateWidgetById = {}
                updateAllWidgets = {}
            }

            val acProfile = RemoteProfile(
                id = "ac_timer_fresh",
                name = "Study AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26)
            )
            app.repository.saveRemote(acProfile)
            runtime.start()
            runtime.awaitReady()

            val preset60 = WidgetShortcut(acProfile.id, WidgetCommands.timerPresetId(60))
            val config = WidgetConfiguration(WidgetKind.STATUS, acProfile.id, listOf(WidgetShortcut(acProfile.id, WidgetCommands.POWER), preset60))
            runtime.save(42, config)
            withTimeout(5_000) {
                runtime.state.first { it.commands[acProfile.id]?.any { cmd -> cmd.id == preset60.buttonId } == true }
            }

            // Send 60-minute timer at 21:00 -> ActiveWithEta (ETA 22:00).
            runtime.perform(42, preset60)
            assertEquals(1, irHardware.transmitCount)
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcTimerRecordState(current, snapshot) is AcTimerRecordState.ActiveWithEta
                }
            }

            // 1) Normal refresh past ETA (22:05) re-evaluates to PastEstimatedTime with 0 new IR emissions.
            fakeClock += 65 * AC_TIMER_MILLIS_PER_MINUTE
            runtime.updateWidget(42)
            assertEquals(1, irHardware.transmitCount)
            val afterRefresh = runtime.state.value
            val refreshedProfile = afterRefresh.profiles.first { it.id == acProfile.id }
            assertTrue(widgetAcTimerRecordState(refreshedProfile, afterRefresh) is AcTimerRecordState.PastEstimatedTime)

            // 2) Configuration preview emits 0 new IR signals while reflecting the same expired state.
            composeConfigurationPreview(app, config, afterRefresh, DpSize(280.dp, 240.dp))
            assertEquals(1, irHardware.transmitCount)

            // 3) Data update after a fresh timer expires re-evaluates to PastEstimatedTime with 0 new IR emissions.
            fakeClock = 1_777_669_200_000L + 10 * AC_TIMER_MILLIS_PER_MINUTE
            runtime.perform(42, preset60)
            assertEquals(2, irHardware.transmitCount)
            fakeClock += 65 * AC_TIMER_MILLIS_PER_MINUTE
            app.repository.saveRemote(app.repository.getRemote(acProfile.id)!!.copy(room = "Guest Room"))
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    current.room == "Guest Room" &&
                        widgetAcTimerRecordState(current, snapshot) is AcTimerRecordState.PastEstimatedTime
                }
            }
            assertEquals(2, irHardware.transmitCount)

            // 4) Cold start in a fresh WidgetRuntime instance evaluates PastEstimatedTime immediately with 0 IR.
            val coldRuntime = WidgetRuntime(
                app = app,
                applicationScope = coldStartScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.graph.get<ThemePreferences>(),
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                nowMillis = { fakeClock }
                availableActionsForProtocol = encoder::availableActions
                updateWidgetById = {}
                updateAllWidgets = {}
            }
            coldRuntime.start()
            coldRuntime.awaitReady()
            val coldSnapshot = coldRuntime.state.value
            val coldProfile = coldSnapshot.profiles.first { it.id == acProfile.id }
            assertTrue(widgetAcTimerRecordState(coldProfile, coldSnapshot) is AcTimerRecordState.PastEstimatedTime)
            assertEquals(2, irHardware.transmitCount)
        } finally {
            coldStartScope.coroutineContext[Job]!!.cancelAndJoin()
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    @Config(shadows = [PickerMetadataShadow::class, FakeConsumerIrManager::class])
    fun timerSimulationRapidDuplicateTapsAndNonTimerUncertaintyMaintainExactTransmissionCounts(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val consumerIr = requireNotNull(app.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            app.transmitterManager.refreshHardware()
            app.transmitterManager.mockTransmitter.simulateDelayMs = 0
            app.transmitterManager.selectTransmitterType(TransmitterType.BUILT_IN)
            app.repository.awaitLoaded()

            var fakeClock = 1_777_669_200_000L
            val encoder = TimerCapableTestEncoder()
            val journal = RemoteCommandJournal()
            val executor = RemoteCommandExecutor.create(
                repository = app.repository,
                encoder = encoder,
                transmitterManager = app.transmitterManager,
                journal = journal,
                invalidationScope = testScope,
                nowMillis = { fakeClock }
            )
            val runtime = WidgetRuntime(
                app = app,
                applicationScope = testScope,
                repository = app.repository,
                commands = executor,
                themePreferences = app.graph.get<ThemePreferences>(),
                transmitterManager = app.transmitterManager,
                acSignals = app.graph.get<AcSignalStore>()
            ).apply {
                nowMillis = { fakeClock }
                availableActionsForProtocol = encoder::availableActions
                updateWidgetById = {}
                updateAllWidgets = {}
            }

            val acProfile = RemoteProfile(
                id = "ac_timer_sim_dup",
                name = "Living Room AC",
                category = DeviceCategory.AC,
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26)
            )
            app.repository.saveRemote(acProfile)
            runtime.start()
            runtime.awaitReady()

            val preset60 = WidgetShortcut(acProfile.id, WidgetCommands.timerPresetId(60))
            val preset120 = WidgetShortcut(acProfile.id, WidgetCommands.timerPresetId(120))
            val tempUp = WidgetShortcut(acProfile.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name)
            runtime.save(
                43,
                WidgetConfiguration(WidgetKind.STATUS, acProfile.id, listOf(preset60, preset120, tempUp))
            )
            withTimeout(5_000) {
                runtime.state.first { it.commands[acProfile.id]?.any { cmd -> cmd.id == preset120.buttonId } == true }
            }

            // 1) Concurrent duplicate taps on preset60 emit exactly 1 IR transmission (second tap dropped while busy).
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            encoder.beforeEncode = { _, _ ->
                if (!entered.isCompleted) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            withTimeout(5_000) {
                val first = async(Dispatchers.Default) { runtime.perform(43, preset60) }
                entered.await()
                runtime.perform(43, preset60) // concurrent duplicate tap must not queue or emit
                release.complete(Unit)
                first.await()
            }
            encoder.beforeEncode = { _, _ -> }
            assertEquals(1, irHardware.transmitCount)
            assertEquals(listOf(AcAction.TIMER to 60), encoder.encodedCommands.toList())

            // 2) Sequential duplicate tap sends a fresh 60m frame (never accumulates to 120m or cancels to 0).
            fakeClock += 10 * AC_TIMER_MILLIS_PER_MINUTE
            runtime.perform(43, preset60)
            assertEquals(2, irHardware.transmitCount)
            assertEquals(listOf(AcAction.TIMER to 60, AcAction.TIMER to 60), encoder.encodedCommands.toList())
            assertEquals(fakeClock, app.repository.getRemote(acProfile.id)!!.acSettings.timerSentAtEpochMs)

            // 3) Simulated mode sends 120m into demoSettings with 0 physical IR emissions and preserves real 60m.
            app.transmitterManager.setForceMockMode(true)
            withTimeout(5_000) { runtime.state.first { it.simulated } }
            runtime.perform(43, preset120)
            assertEquals(2, irHardware.transmitCount)
            assertEquals(60, app.repository.getRemote(acProfile.id)!!.acSettings.timerMinutes)
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    val state = widgetAcTimerRecordState(current, snapshot)
                    state is AcTimerRecordState.ActiveWithEta && state.durationMinutes == 120
                }
            }

            // Switch back to real channel -> widget returns to real 60m timer.
            app.transmitterManager.setForceMockMode(false)
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    val state = widgetAcTimerRecordState(current, snapshot)
                    !snapshot.simulated && state is AcTimerRecordState.ActiveWithEta && state.durationMinutes == 60
                }
            }

            // 4) Non-timer command (TEMP_UP) sends timerMinutes=0 and marks timer state Uncertain.
            runtime.perform(43, tempUp)
            assertEquals(3, irHardware.transmitCount)
            assertEquals(AcAction.TEMP_UP to 0, encoder.encodedCommands.last())
            withTimeout(5_000) {
                runtime.state.first { snapshot ->
                    val current = snapshot.profiles.first { it.id == acProfile.id }
                    widgetAcTimerRecordState(current, snapshot) is AcTimerRecordState.Uncertain
                }
            }
        } finally {
            testScope.coroutineContext[Job]!!.cancelAndJoin()
            irHardware.resetTransmissions()
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            app.applicationScope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }
}
