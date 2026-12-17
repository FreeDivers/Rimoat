package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.groupedApplianceButtons
import org.qinyan.rimoat.ui.components.lightApplianceButtons
import org.qinyan.rimoat.ui.components.mediaApplianceButtons
import org.qinyan.rimoat.ui.components.panelKey
import org.qinyan.rimoat.ui.components.projectorApplianceButtons
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.components.stbQuickButtons
import org.qinyan.rimoat.ui.components.streamingBoxQuickButtons
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class ControlPanelsPolicyAndViewModelTest {

    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    private fun isolatedContext(dir: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
        override fun getFilesDir(): File = dir
        override fun getDatabasePath(name: String): File =
            File(dir, "db/$name").apply { parentFile?.mkdirs() }
    }

    private fun btn(
        id: String,
        label: String,
        key: ButtonKey? = null,
        pulse: Int = 560,
        builtin: String? = key?.name,
        sourceKeyType: Int? = null
    ) = RemoteButton(
        id = id,
        label = label,
        key = key,
        builtinLabel = builtin,
        sourceKeyType = sourceKeyType,
        rawPattern = listOf(9000, 4500, 560, pulse)
    )

    @Test
    fun specializedAppliancePartitioningPromotesCoreKeysWithoutDuplication() {
        // 1. Set-top box & IPTV promote color keys and guide/recall onto page 0.
        val stb = RemoteProfile(
            id = "stb", name = "机顶盒", category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER),
                btn("up", "上", ButtonKey.UP), btn("down", "下", ButtonKey.DOWN),
                btn("left", "左", ButtonKey.LEFT), btn("right", "右", ButtonKey.RIGHT),
                btn("ok", "确定", ButtonKey.OK),
                btn("vol_up", "音量+", ButtonKey.VOLUME_UP), btn("vol_down", "音量-", ButtonKey.VOLUME_DOWN),
                btn("ch_up", "频道+", ButtonKey.CHANNEL_UP), btn("ch_down", "频道-", ButtonKey.CHANNEL_DOWN),
                btn("red", "红", ButtonKey.RED), btn("green", "绿", ButtonKey.GREEN),
                btn("yellow", "黄", ButtonKey.YELLOW), btn("blue", "蓝", ButtonKey.BLUE),
                btn("info", "导视", ButtonKey.INFO), btn("recall", "回看", ButtonKey.RECALL),
                btn("subtitles", "字幕", ButtonKey.SUBTITLES)
            )
        )
        val stbQuick = stbQuickButtons(stb)
        assertEquals(listOf("red", "green", "yellow", "blue"), stbQuick.colorKeys.map { it.id })
        assertEquals(listOf("recall", "info"), stbQuick.programQuick.map { it.id })
        assertEquals(listOf("subtitles"), remoteExtraButtons(stb).map { it.id })

        // 2. Streaming box promotes playback without pulling unrelated extensions.
        val box = RemoteProfile(
            id = "box", name = "电视盒子", category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER),
                btn("home", "主页", ButtonKey.HOME), btn("back", "返回", ButtonKey.BACK),
                btn("play", "播放/暂停", ButtonKey.PLAY_PAUSE), btn("rew", "快退", ButtonKey.REWIND),
                btn("ff", "快进", ButtonKey.FAST_FORWARD), btn("info", "信息", ButtonKey.INFO)
            )
        )
        assertEquals(listOf("play", "rew", "ff"), streamingBoxQuickButtons(box).map { it.id })
        assertEquals(listOf("info"), remoteExtraButtons(box).map { it.id })

        // 3. Audio / DVD groups Power/Source/Mute, Volume, and Media Transport.
        val dvd = RemoteProfile(
            id = "dvd", name = "蓝光机", category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("source", "输入", ButtonKey.SOURCE),
                btn("mute", "静音", ButtonKey.MUTE), btn("vol_up", "音量+", ButtonKey.VOLUME_UP),
                btn("vol_down", "音量-", ButtonKey.VOLUME_DOWN), btn("play", "播放", ButtonKey.PLAY_PAUSE),
                btn("stop", "停止", ButtonKey.STOP), btn("prev", "上一曲", ButtonKey.PREVIOUS),
                btn("next", "下一曲", ButtonKey.NEXT), btn("eject", "出仓", ButtonKey.EJECT),
                btn("sub", "字幕", ButtonKey.SUBTITLES)
            )
        )
        val media = mediaApplianceButtons(dvd)
        assertEquals(listOf("play", "stop", "prev", "next", "eject"), media.transport.map { it.id })
        assertEquals(listOf("vol_up", "vol_down"), listOfNotNull(media.volUp?.id, media.volDown?.id))
        assertEquals(listOf("sub"), remoteExtraButtons(dvd).map { it.id })

        // 4. Projector separates Focus +/- and Zoom/Picture.
        val projector = RemoteProfile(
            id = "pjt", name = "投影仪", category = DeviceCategory.PROJECTOR, applianceType = ApplianceType.PROJECTOR,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("source", "信号源", ButtonKey.SOURCE),
                btn("focus_p", "对焦+", ButtonKey.FOCUS_PLUS), btn("focus_m", "对焦-", ButtonKey.FOCUS_MINUS),
                btn("zoom_i", "放大", ButtonKey.ZOOM_IN), btn("zoom_o", "缩小", ButtonKey.ZOOM_OUT),
                btn("freeze", "冻结", ButtonKey.FREEZE), btn("eco", "节能", ButtonKey.ECO)
            )
        )
        val pjt = projectorApplianceButtons(projector)
        assertEquals(listOf("focus_p", "focus_m"), pjt.focus.map { it.id })
        assertEquals(listOf("zoom_i", "zoom_o", "freeze"), pjt.zoomAndPicture.map { it.id })
        assertEquals(listOf("eco"), remoteExtraButtons(projector).map { it.id })

        // 5. Light separates power switches and brightness/mode controls.
        val light = RemoteProfile(
            id = "light", name = "吸顶灯", category = DeviceCategory.CUSTOM, applianceType = ApplianceType.LIGHT,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("sw", "开关", ButtonKey.SWITCH),
                btn("bright", "亮度", ButtonKey.BRIGHTNESS), btn("up", "调亮", ButtonKey.CONTINUOUS_UP),
                btn("down", "调暗", ButtonKey.CONTINUOUS_DOWN), btn("mode", "色温", ButtonKey.MODE),
                btn("timer", "定时", ButtonKey.TIMER), btn("extra", "夜灯", null, builtin = null)
            )
        )
        val lightKeys = lightApplianceButtons(light)
        assertEquals(listOf("power", "sw"), lightKeys.power.map { it.id })
        assertEquals(listOf("bright", "up", "down"), lightKeys.brightness.map { it.id })
        assertEquals(listOf("mode", "timer"), lightKeys.modeAndColor.map { it.id })
        assertEquals(listOf("extra"), remoteExtraButtons(light).map { it.id })

        // 6. New appliances (Air Purifier, Water Heater, Robot Vacuum) group semantic keys without truncating at 6.
        val purifier = RemoteProfile(
            id = "purifier", name = "空气净化器", category = DeviceCategory.FAN, applianceType = ApplianceType.AIR_PURIFIER,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("speed", "风速", ButtonKey.FAN_SPEED),
                btn("mode", "模式", ButtonKey.MODE), btn("auto", "自动", ButtonKey.AUTO),
                btn("turbo", "强力", ButtonKey.TURBO), btn("sleep", "睡眠", ButtonKey.SLEEP),
                btn("ion", "负离子", ButtonKey.ION), btn("light", "灯光", ButtonKey.LIGHT),
                btn("lock", "童锁", ButtonKey.LOCK), btn("timer", "定时", ButtonKey.TIMER),
                btn("custom_reset", "滤网复位", null, builtin = null)
            )
        )
        val purifierGroups = groupedApplianceButtons(purifier)
        assertEquals(2, purifierGroups.sections.size)
        assertTrue(purifierGroups.sections.flatMap { it.buttons }.size == 9)
        assertEquals(listOf("custom_reset"), remoteExtraButtons(purifier).map { it.id })

        val heater = RemoteProfile(
            id = "heater", name = "热水器", category = DeviceCategory.CUSTOM, applianceType = ApplianceType.WATER_HEATER,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("temp_up", "升温", ButtonKey.TEMPERATURE_UP),
                btn("temp_down", "降温", ButtonKey.TEMPERATURE_DOWN), btn("heat", "速热", ButtonKey.QUICK_HEAT),
                btn("keep_warm", "保温", ButtonKey.KEEP_WARM), btn("bath", "预约洗浴", ButtonKey.BATH_TIMER),
                btn("eco", "节能", ButtonKey.ECO)
            )
        )
        assertEquals(2, groupedApplianceButtons(heater).sections.size)
        assertTrue(remoteExtraButtons(heater).isEmpty())

        val vacuum = RemoteProfile(
            id = "vacuum", name = "扫地机", category = DeviceCategory.CUSTOM, applianceType = ApplianceType.ROBOT_VACUUM,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER), btn("clean", "清扫", ButtonKey.CLEAN),
                btn("auto", "自动", ButtonKey.AUTO), btn("turbo", "强力", ButtonKey.TURBO),
                btn("home", "回充", ButtonKey.HOME), btn("timer", "预约", ButtonKey.TIMER),
                btn("up", "前", ButtonKey.UP), btn("down", "后", ButtonKey.DOWN),
                btn("left", "左", ButtonKey.LEFT), btn("right", "右", ButtonKey.RIGHT),
                btn("ok", "暂停", ButtonKey.OK)
            )
        )
        val vacGroups = groupedApplianceButtons(vacuum)
        assertEquals(5, vacGroups.dpad.size)
        assertEquals(2, vacGroups.sections.size)
        assertTrue(remoteExtraButtons(vacuum).isEmpty())
    }

    @Test
    fun viewModelAddRenameDeleteButtonPersistsAndPreservesSemanticIdentity() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("b7-vm-crud-").toFile()
        val ctx = isolatedContext(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val baseButtons = listOf(
            btn("tv_power", "电源", ButtonKey.POWER, 560),
            btn("tv_source", "信号源", ButtonKey.SOURCE, 620, sourceKeyType = 43),
            btn("tv_mute", "静音", ButtonKey.MUTE, 630)
        )
        val initialBase = RemoteProfile(
            id = "tv_crud",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = baseButtons,
            verifiedFunctions = listOf("SOURCE"),
            panelLayout = RemotePanelLayout(
                order = listOf(panelKey("tv_mute"), panelKey("tv_source")),
                hidden = setOf(panelKey("tv_mute"))
            ),
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
        )
        val initial = initialBase.copy(
            buttons = baseButtons.map { b ->
                if (b.id == "tv_source") {
                    b.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "SOURCE",
                            signalVersion = initialBase.signalVersionFor(b),
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                } else b
            }
        )
        try {
            val repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(initial)
            }
            val vm = RemoteControlViewModel(initial.id, repository = repo, initialProfile = initial)
                .also { store.put("vm", it) }

            // 1. Add custom button.
            var created: RemoteButton? = null
            vm.addCustomButton("投影幕布降下", semanticKey = ButtonKey.LIGHT) { created = it }
            waitUntil { created != null && runBlocking { repo.getRemote(initial.id)?.buttons?.any { it.id == created!!.id } == true } }
            val added = runBlocking { repo.getRemote(initial.id)!!.buttons.first { it.id == created!!.id } }
            assertEquals("投影幕布降下", added.label)
            assertEquals(ButtonKey.LIGHT, added.key)
            assertFalse(added.hasSignal)
            assertEquals("投影幕布降下", localizedButtonLabel(added, app))

            // 2. Rename catalog button preserves ButtonKey, signal, and valid matchConclusion.
            var renamedDone = false
            vm.renameButton("tv_source", "HDMI 1 机顶盒") { renamedDone = true }
            waitUntil { renamedDone }
            val renamed = runBlocking { repo.getRemote(initial.id)!!.buttons.first { it.id == "tv_source" } }
            assertEquals("HDMI 1 机顶盒", renamed.label)
            assertEquals("HDMI 1 机顶盒", localizedButtonLabel(renamed, app))
            assertEquals(ButtonKey.SOURCE, renamed.key)
            assertNull(renamed.builtinLabel)
            assertNull(renamed.sourceKeyType)
            assertEquals(listOf(9000, 4500, 560, 620), renamed.rawPattern)
            assertEquals(MatchConclusionOutcome.VALID, renamed.matchConclusion?.outcome)

            // 3. Delete button removes it from buttons, panelLayout hidden/order, and verifiedFunctions.
            var deletedDone = false
            vm.deleteButton("tv_mute") { deletedDone = true }
            waitUntil { deletedDone }
            val afterDelete = runBlocking { repo.getRemote(initial.id)!! }
            assertTrue(afterDelete.buttons.none { it.id == "tv_mute" })
            assertFalse(panelKey("tv_mute") in afterDelete.panelLayout.hidden)
            assertFalse(panelKey("tv_mute") in afterDelete.panelLayout.order)
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            dir.deleteRecursively()
        }
    }

    @Test
    fun singleButtonRc6LearningPersistsDualToggleAcrossRoomReloadAndAlternatesTransmits() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("control-vm-rc6-toggle-").toFile()
        val ctx = isolatedContext(dir)
        val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var firstRepo: RemoteRepository? = null
        var reloadedRepo: RemoteRepository? = null
        val transmitted = mutableListOf<IrSignal>()
        val baseButtons = listOf(
            btn("power", "电源", ButtonKey.POWER, 560),
            btn("source", "信源", ButtonKey.SOURCE, 620)
        )
        val base = RemoteProfile(
            id = "tv_rc6_persist",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = baseButtons,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
        )
        val seeded = base.copy(
            buttons = baseButtons.map { b ->
                if (b.id == "source") {
                    b.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "SOURCE",
                            signalVersion = base.signalVersionFor(b),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                } else b
            }
        )
        try {
            val repo = RemoteRepository(ctx, writeScope).also { firstRepo = it }
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(seeded)
            }
            val writeVm = RemoteControlViewModel(seeded.id, repository = repo, initialProfile = seeded)
                .also { store.put("write_vm", it) }

            val rc6Capture = IrProtocolEncoder.encodeRc6(address = 0, command = 56)
                .primary.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
            var savedDone = false
            writeVm.startLearningButton(seeded.buttons.first { it.id == "source" })
            writeVm.saveLearnedButton(seeded.buttons.first { it.id == "source" }, rc6Capture) { savedDone = true }
            waitUntil { savedDone }

            // Cold reload from Room to verify both primary and alternate RC6 waveforms persisted.
            store.clear()
            runBlocking { writeScope.coroutineContext[Job]?.cancelAndJoin() }
            repo.close()
            firstRepo = null

            val coldRepo = RemoteRepository(ctx, readScope).also { reloadedRepo = it }
            runBlocking { coldRepo.awaitLoaded() }
            val persisted = checkNotNull(runBlocking { coldRepo.getRemote(seeded.id) })
            val persistedSource = persisted.buttons.first { it.id == "source" }
            assertTrue(persistedSource.isLearned)
            assertEquals(36000, persistedSource.frequencyHz)
            assertEquals(36000, persistedSource.alternateFrequencyHz)
            assertTrue(persistedSource.alternateRawPattern.isNotEmpty())
            assertNull(persistedSource.matchConclusion)

            val executor = RemoteCommandExecutor(
                readProfile = { id -> runBlocking { coldRepo.getRemote(id) } },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { signals, _, _, before ->
                    before()
                    transmitted += signals
                    TransmissionReceipt(simulated = false)
                }
            )
            val sendVm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = coldRepo,
                initialProfile = persisted,
                commandExecutor = executor
            ).also { store.put("send_vm", it) }

            sendVm.sendButton(persistedSource)
            waitUntil { transmitted.size == 1 }
            sendVm.sendButton(persistedSource)
            waitUntil { transmitted.size == 2 }

            val firstFrame = transmitted[0] as IrSignal.Raw
            val secondFrame = transmitted[1] as IrSignal.Raw
            assertEquals(36000, firstFrame.frequencyHz)
            assertEquals(36000, secondFrame.frequencyHz)
            assertFalse(firstFrame.patternMicros.contentEquals(secondFrame.patternMicros))
        } finally {
            store.clear()
            runBlocking {
                writeScope.coroutineContext[Job]?.cancelAndJoin()
                readScope.coroutineContext[Job]?.cancelAndJoin()
            }
            firstRepo?.close()
            reloadedRepo?.close()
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
