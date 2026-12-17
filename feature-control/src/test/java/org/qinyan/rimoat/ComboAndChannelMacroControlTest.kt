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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ComboRemoteBindings
import org.qinyan.rimoat.data.ComboRemoteRole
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
import org.qinyan.rimoat.ui.screens.digitButtonKey
import org.qinyan.rimoat.ui.screens.findComboAuxiliaryPowerButton
import org.qinyan.rimoat.ui.screens.findComboAuxiliarySourceButton
import org.qinyan.rimoat.ui.screens.rankComboCandidates
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class ComboAndChannelMacroControlTest {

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
                key = digitButtonKey(d)!!,
                markerPulse = basePulse + d * 10,
                altPulse = basePulse + 1000 + d * 10
            )
        }

    @Test
    fun comboRoutingDispatchesAcrossTvStbAndSoundbarWithRepeatAndGracefulTrashFallback() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("combo-routing-").toFile()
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
                // Dual-toggle waveform verifies fresh press advances toggle while repeat preserves parity.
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
                rawBtn("stb_vol_up", "音量+", ButtonKey.VOLUME_UP, 3300),
                rawBtn("stb_ch_up", "频道+", ButtonKey.CHANNEL_UP, 3400)
            ) + digitButtons("stb", 4000),
            panelLayout = RemotePanelLayout(
                comboBindings = ComboRemoteBindings(
                    powerAndSourceRemoteId = tv.id,
                    volumeRemoteId = soundbar.id
                )
            )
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

            waitUntil { vm.resolvedComboTargets.value.volume?.id == soundbar.id }

            // 1. Volume + routes to Soundbar (2100); long-press repeat keeps same toggle phase (2100);
            //    next distinct press advances toggle phase (2101).
            val stbVolUp = stb.buttons.first { it.key == ButtonKey.VOLUME_UP }
            vm.sendButton(stbVolUp)
            waitUntil { sentPulses.size == 1 }
            vm.repeatButton(stbVolUp)
            waitUntil { sentPulses.size == 2 }
            vm.sendButton(stbVolUp)
            waitUntil { sentPulses.size == 3 }
            assertEquals(listOf(2100, 2100, 2101), sentPulses.toList())

            // 2. Soundbar lacks Mute -> falls back cleanly to STB's own Mute (3200).
            val stbMute = stb.buttons.first { it.key == ButtonKey.MUTE }
            vm.sendButton(stbMute)
            waitUntil { sentPulses.size == 4 }
            assertEquals(3200, sentPulses.last())

            // 3. Hardware Volume Key resolves Volume Down on effectiveControlProfile even though STB has no Vol Down!
            val effective = checkNotNull(vm.effectiveControlProfile.value)
            val resolvedDown = VolumeKeyActionResolver.resolve(effective, KeyEvent.KEYCODE_VOLUME_DOWN)
            assertTrue(resolvedDown is VolumeKeyAction.Button)
            vm.sendButton((resolvedDown as VolumeKeyAction.Button).button)
            waitUntil { sentPulses.size == 5 }
            assertEquals(2200, sentPulses.last())

            // 4. Auxiliary TV Power & Input Source dispatch TV's signals while STB Power stays on STB.
            val tvPower = checkNotNull(findComboAuxiliaryPowerButton(tv))
            val tvSource = checkNotNull(findComboAuxiliarySourceButton(tv))
            vm.sendAuxiliaryComboButton(tv.id, tvPower)
            waitUntil { sentPulses.size == 6 }
            vm.sendAuxiliaryComboButton(tv.id, tvSource)
            waitUntil { sentPulses.size == 7 }
            vm.sendButton(stb.buttons.first { it.key == ButtonKey.POWER })
            waitUntil { sentPulses.size == 8 }
            assertEquals(listOf(1100, 1200, 3100), sentPulses.takeLast(3))

            // 5. Deleting Soundbar (moving to Trash) falls back cleanly to STB's own Volume + (3300).
            runBlocking { repo.deleteRemote(soundbar.id) }
            waitUntil { vm.resolvedComboTargets.value.volume == null }
            vm.sendButton(stbVolUp)
            waitUntil { sentPulses.size == 9 }
            assertEquals(3300, sentPulses.last())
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

        val stb = RemoteProfile(
            id = "stb_linked",
            name = "机顶盒",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            buttons = digitButtons("stb", 5000)
        )
        // TV has no digits of its own; it links navigation/channel to STB.
        val tv = RemoteProfile(
            id = "tv_main",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = listOf(rawBtn("tv_power", "电源", ButtonKey.POWER, 1000)),
            panelLayout = RemotePanelLayout(
                comboBindings = ComboRemoteBindings(navigationAndChannelRemoteId = stb.id),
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
            vm.setLinkedRemotesForTesting(listOf(stb))
            vm.macroStepDelayForTesting = { ms -> recordedDelays += ms }
            waitUntil { vm.resolvedComboTargets.value.navigationAndChannel?.id == stb.id }

            // 1. Sequential multi-digit burst "112" routes to STB digits 1, 1 (toggled parity!), 2 with two 220ms delays.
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
    fun candidateRankingPrioritizesSameRoomCompatibleDevicesAndExcludesSelf() {
        val primary = RemoteProfile(
            id = "stb_living",
            name = "客厅机顶盒",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            room = "客厅"
        )
        val sameRoomAc = RemoteProfile(
            id = "ac_living",
            name = "客厅空调",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            room = "客厅"
        )
        val sameRoomSoundbar = RemoteProfile(
            id = "amp_living",
            name = "客厅音响",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            room = "客厅",
            buttons = listOf(rawBtn("vol_up", "音量+", ButtonKey.VOLUME_UP, 500))
        )
        val bedroomSoundbar = RemoteProfile(
            id = "amp_bed",
            name = "卧室音响",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            room = "卧室",
            buttons = listOf(rawBtn("vol_up", "音量+", ButtonKey.VOLUME_UP, 600))
        )

        val groups = rankComboCandidates(
            primary = primary,
            allRemotes = listOf(primary, sameRoomAc, bedroomSoundbar, sameRoomSoundbar),
            role = ComboRemoteRole.VOLUME
        )
        assertTrue(groups.sameRoom.none { it.profile.id == primary.id })
        assertEquals(listOf("amp_living", "ac_living"), groups.sameRoom.map { it.profile.id })
        assertEquals(listOf("amp_bed"), groups.otherRemotes.map { it.profile.id })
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
