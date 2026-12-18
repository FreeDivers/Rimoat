package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.KeyEvent
import androidx.lifecycle.ViewModelStore
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.VolumeKeyAction
import org.qinyan.rimoat.ui.components.VolumeKeyActionResolver
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class FavoriteChannelControlTest {

    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    private fun isolatedContext(dir: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
        override fun getFilesDir(): File = dir
        override fun getDatabasePath(name: String): File =
            File(dir, "db/$name").apply { parentFile?.mkdirs() }
    }

    private fun rawBtn(
        id: String,
        label: String,
        key: ButtonKey,
        markerPulse: Int,
        altPulse: Int? = null
    ) = RemoteButton(
        id = id,
        label = label,
        key = key,
        rawPattern = listOf(9000, 4500, 560, markerPulse),
        alternateRawPattern = altPulse?.let { listOf(9000, 4500, 560, it) }.orEmpty()
    )

    private fun digitButtons(prefix: String, basePulse: Int): List<RemoteButton> =
        (0..9).map { d ->
            rawBtn(
                id = "${prefix}_num_$d",
                label = "$d",
                key = ButtonKey.valueOf("DIGIT_$d"),
                markerPulse = basePulse + d * 10,
                altPulse = basePulse + 1000 + d * 10
            )
        }

    @Test
    fun panelAndHardwareKeysUseOnlyTheCurrentRemoteWithOtherDevicesInTheRoom() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("panel-keys-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val sentPulses = CopyOnWriteArrayList<Int>()
        var repo: RemoteRepository? = null

        val tv = RemoteProfile(
            id = "living_tv",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            room = "客厅",
            buttons = listOf(
                rawBtn("tv_power", "电源", ButtonKey.POWER, 1100),
                rawBtn("tv_source", "信源", ButtonKey.SOURCE, 1200)
            )
        )
        val soundbar = RemoteProfile(
            id = "living_soundbar",
            name = "客厅回音壁",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            room = "客厅",
            buttons = listOf(
                rawBtn("amp_vol_up", "音量+", ButtonKey.VOLUME_UP, 2100, altPulse = 2101),
                rawBtn("amp_vol_down", "音量-", ButtonKey.VOLUME_DOWN, 2200, altPulse = 2201)
            )
        )
        val stb = RemoteProfile(
            id = "living_stb",
            name = "客厅机顶盒",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            room = "客厅",
            buttons = listOf(
                rawBtn("stb_power", "电源", ButtonKey.POWER, 3100),
                rawBtn("stb_mute", "静音", ButtonKey.MUTE, 3200),
                rawBtn("stb_vol_up", "音量+", ButtonKey.VOLUME_UP, 3300, altPulse = 3301),
                rawBtn("stb_ch_up", "频道+", ButtonKey.CHANNEL_UP, 3400)
            ) + digitButtons("stb", 4000)
        )

        try {
            repo = RemoteRepository(isolatedContext(dir), scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(tv)
                repo.saveRemote(soundbar)
                repo.saveRemote(stb)
            }
            val executor = RemoteCommandExecutor(
                readProfile = { id -> runBlocking { repo.getRemote(id) } },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { signals, _, _, before ->
                    before()
                    signals.forEach { sig ->
                        sentPulses += (sig as IrSignal.Raw).patternMicros[3]
                    }
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = stb.id,
                repository = repo,
                initialProfile = stb,
                commandExecutor = executor
            ).also { store.put("vm", it) }

            val stbVolUp = stb.buttons.first { it.key == ButtonKey.VOLUME_UP }
            vm.sendButton(stbVolUp)
            waitUntil { sentPulses.size == 1 && !vm.isTransmitting.value }
            vm.repeatButton(stbVolUp)
            waitUntil { sentPulses.size == 2 && !vm.isTransmitting.value }
            vm.sendButton(stbVolUp)
            waitUntil { sentPulses.size == 3 }
            assertEquals(listOf(3300, 3300, 3301), sentPulses.toList())

            val stbMute = stb.buttons.first { it.key == ButtonKey.MUTE }
            vm.sendButton(stbMute)
            waitUntil { sentPulses.size == 4 }
            assertEquals(3200, sentPulses.last())

            val profile = checkNotNull(vm.remoteProfile.value)
            assertNull(VolumeKeyActionResolver.resolve(profile, KeyEvent.KEYCODE_VOLUME_DOWN))
            val up = VolumeKeyActionResolver.resolve(profile, KeyEvent.KEYCODE_VOLUME_UP) as VolumeKeyAction.Button
            assertEquals(stbVolUp.id, up.button.id)
            vm.sendButton(stb.buttons.first { it.key == ButtonKey.POWER })
            waitUntil { sentPulses.size == 5 }
            assertEquals(3100, sentPulses.last())
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun channelMacroDispatchesDigitsSequentiallyWithDelaysAndSupportsMidBurstCancellation() {
        AppStrings.initialize(app)
        val store = ViewModelStore()
        val sentPulses = CopyOnWriteArrayList<Int>()
        val recordedDelays = CopyOnWriteArrayList<Long>()

        val tv = RemoteProfile(
            id = "tv_main",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = listOf(rawBtn("tv_power", "电源", ButtonKey.POWER, 1000)) + digitButtons("tv", 5000),
            panelLayout = RemotePanelLayout(
                favoriteChannels = listOf(
                    FavoriteChannelMacro("ch_112", "CCTV-1", "112", stepDelayMs = 220),
                    FavoriteChannelMacro("ch_508", "CCTV-5", "508", stepDelayMs = 380)
                )
            )
        )

        val vm = RemoteControlViewModel(
            remoteId = tv.id,
            initialProfile = tv,
            onTransmitSignal = { sig ->
                sentPulses += (sig as IrSignal.Raw).patternMicros[3]
            }
        ).also { store.put("vm", it) }

        try {
            vm.macroStepDelayForTesting = { ms -> recordedDelays += ms }

            // Repeated digits use the alternate pulse on the second press.
            vm.triggerFavoriteChannelMacro(tv.favoriteChannels[0])
            waitUntil { sentPulses.size == 3 && vm.activeChannelMacro.value == null }
            assertEquals(listOf(5010, 6010, 5020), sentPulses.toList())
            assertEquals(listOf(220L, 220L), recordedDelays.toList())

            // 2. Re-tapping active macro mid-burst cancels remaining digits cleanly.
            sentPulses.clear()
            recordedDelays.clear()
            val firstDelayReached = CompletableDeferred<Unit>()
            val releaseFirstDelay = CompletableDeferred<Unit>()
            vm.macroStepDelayForTesting = { ms ->
                recordedDelays += ms
                firstDelayReached.complete(Unit)
                releaseFirstDelay.await()
            }
            vm.triggerFavoriteChannelMacro(tv.favoriteChannels[1])
            waitUntil { firstDelayReached.isCompleted && vm.activeChannelMacro.value?.macroId == "ch_508" }
            assertEquals(listOf(5050), sentPulses.toList())

            // Tap same macro again -> cancels before digit '0' and '8' are sent.
            vm.triggerFavoriteChannelMacro(tv.favoriteChannels[1])
            waitUntil { vm.activeChannelMacro.value == null }
            releaseFirstDelay.complete(Unit)
            Thread.sleep(40)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(5050), sentPulses.toList())

            // 3. Pressing another button mid-burst cancels active macro and sends the new button.
            sentPulses.clear()
            val secondDelayReached = CompletableDeferred<Unit>()
            val releaseSecondDelay = CompletableDeferred<Unit>()
            vm.macroStepDelayForTesting = {
                secondDelayReached.complete(Unit)
                releaseSecondDelay.await()
            }
            vm.triggerFavoriteChannelMacro(tv.favoriteChannels[1])
            waitUntil { secondDelayReached.isCompleted }
            vm.sendButton(tv.buttons.first { it.key == ButtonKey.POWER })
            waitUntil { vm.activeChannelMacro.value == null && 1000 in sentPulses }
            releaseSecondDelay.complete(Unit)
            Thread.sleep(40)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(6050, 1000), sentPulses.toList())

            // 4. Screen stop mid-burst cancels remaining digits cleanly.
            sentPulses.clear()
            val thirdDelayReached = CompletableDeferred<Unit>()
            val releaseThirdDelay = CompletableDeferred<Unit>()
            vm.macroStepDelayForTesting = {
                thirdDelayReached.complete(Unit)
                releaseThirdDelay.await()
            }
            vm.triggerFavoriteChannelMacro(tv.favoriteChannels[1])
            waitUntil { thirdDelayReached.isCompleted }
            vm.onScreenStopped()
            waitUntil { vm.activeChannelMacro.value == null }
            releaseThirdDelay.complete(Unit)
            Thread.sleep(40)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(5050), sentPulses.toList())
        } finally {
            store.clear()
        }
    }

    @Test
    fun favoriteChannelCrudPersistsThroughViewModel() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("fav-channel-crud-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        val tv = RemoteProfile(
            id = "tv_crud_macro",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = digitButtons("tv", 7000)
        )
        try {
            repo = RemoteRepository(isolatedContext(dir), scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(tv)
            }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "CCTV-1", digits = "101", stepDelayMs = 220))
            waitUntil { runBlocking { repo.getRemote(tv.id)?.favoriteChannels?.size == 1 } }
            val created = runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.single() }
            assertEquals("CCTV-1", created.name)
            assertEquals("101", created.digits)

            vm.saveFavoriteChannel(created.copy(name = "CCTV-1 HD", digits = "201", stepDelayMs = 380))
            waitUntil { runBlocking { repo.getRemote(tv.id)?.favoriteChannels?.singleOrNull()?.digits == "201" } }
            val edited = runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.single() }
            assertEquals("CCTV-1 HD", edited.name)
            assertEquals(380, edited.stepDelayMs)

            vm.deleteFavoriteChannel(edited.id)
            waitUntil { runBlocking { repo.getRemote(tv.id)?.favoriteChannels?.isEmpty() == true } }
            assertNotNull(runBlocking { repo.getRemote(tv.id) })
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
