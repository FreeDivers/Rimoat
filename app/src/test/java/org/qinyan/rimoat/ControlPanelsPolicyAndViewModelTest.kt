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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.signalVersionFor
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
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairTrialPhase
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
    fun temporaryBrandLookupFindsCandidatesAndSavesOnlySignalOnUnbrandedRemote() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("b7-vm-temp-brand-").toFile()
        val ctx = isolatedContext(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val transmitted = mutableListOf<IrSignal>()
        val unbranded = RemoteProfile(
            id = "imported_tv",
            name = "导入电视",
            brand = "",
            brandIdx = null,
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = listOf(
                btn("power", "电源", ButtonKey.POWER, 560),
                btn("source", "信源", ButtonKey.SOURCE, 620),
                RemoteButton("custom_mystery", "神秘键", key = null, builtinLabel = null, rawPattern = listOf(9000, 4500, 560, 710))
            ),
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
        )
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val starlight = IrBrand(10, "星河", "Starlight", "xinghe", 2)
        val otherBrand = IrBrand(0, "其他", "Other", "qita", 1)
        val model1 = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "星河", "Starlight", 1, "SL-1", 2)
        val candidateSource = listOf(9000, 4500, 560, 1690)
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(tvCategory)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
                listOf(starlight, otherBrand).filter {
                    searchQuery.isBlank() || it.nameCn.contains(searchQuery, ignoreCase = true) ||
                        it.nameEn.contains(searchQuery, ignoreCase = true)
                }
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) =
                if (categoryId == 1 && brandIdx == 10) listOf(model1) else emptyList()
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                buttons = listOf(
                    btn("m_src", "信源", ButtonKey.SOURCE, 1690),
                    btn("m_mute", "静音", ButtonKey.MUTE, 1800)
                )
            )
        }
        try {
            val repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(unbranded)
            }
            val executor = RemoteCommandExecutor(
                readProfile = { id -> runBlocking { repo.getRemote(id) } },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { signals, _, _, before ->
                    before()
                    transmitted += signals
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = unbranded.id,
                repository = repo,
                initialProfile = unbranded,
                commandExecutor = executor,
                irCatalog = catalog
            ).also { store.put("vm", it) }

            assertTrue(vm.openButtonRepair("source"))
            waitUntil { !vm.repairState.value.isLoadingCandidates }
            assertEquals(CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY, vm.repairState.value.catalogLookupStatus)
            assertTrue(vm.repairState.value.canPickTemporaryBrand)

            vm.openRepairBrandPicker()
            waitUntil { !vm.repairState.value.isLoadingBrands && vm.repairState.value.availableBrands.isNotEmpty() }
            // "Other" brand is excluded from picker.
            assertEquals(listOf(starlight), vm.repairState.value.availableBrands)

            vm.applyTemporaryRepairBrand(starlight)
            waitUntil { !vm.repairState.value.isLoadingCandidates && vm.repairState.value.catalogOptions.isNotEmpty() }
            assertEquals(CatalogButtonRepairLookupStatus.FOUND, vm.repairState.value.catalogLookupStatus)
            assertEquals(starlight, vm.repairState.value.temporaryBrand)

            vm.sendRepairTrial()
            waitUntil { vm.repairState.value.trialPhase == ButtonRepairTrialPhase.AWAITING_CONFIRMATION }
            assertTrue(transmitted.isNotEmpty())

            var saved = false
            vm.confirmAndSaveRepair { saved = true }
            waitUntil { saved && !vm.repairState.value.isOpen }

            val persisted = runBlocking { repo.getRemote(unbranded.id)!! }
            assertEquals("", persisted.brand)
            assertNull(persisted.brandIdx)
            assertEquals(candidateSource, persisted.buttons.first { it.id == "source" }.rawPattern)
            assertEquals(MatchConclusionOutcome.VALID, persisted.buttons.first { it.id == "source" }.matchConclusion?.outcome)

            // Also verify unkeyed button with temporary function key + temporary brand.
            assertTrue(vm.openButtonRepair("custom_mystery"))
            waitUntil { !vm.repairState.value.isLoadingCandidates }
            assertEquals(CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION, vm.repairState.value.catalogLookupStatus)
            vm.openRepairBrandPicker()
            waitUntil { !vm.repairState.value.isLoadingBrands }
            vm.selectRepairTemporaryFunctionKey(ButtonKey.MUTE)
            vm.applyTemporaryRepairBrand(starlight)
            waitUntil { !vm.repairState.value.isLoadingCandidates && vm.repairState.value.catalogOptions.isNotEmpty() }
            assertEquals(1, vm.repairState.value.catalogOptions.size)
            assertNotNull(vm.repairState.value.selectedOption)
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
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
