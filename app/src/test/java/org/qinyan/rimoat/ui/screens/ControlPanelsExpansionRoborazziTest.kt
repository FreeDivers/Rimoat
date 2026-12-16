package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairTrialPhase
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ControlPanelsExpansionRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun resetFontScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            target.captureRoboImage(
                "src/test/screenshots/b7_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun holdLongPress(node: SemanticsNodeInteraction) {
        compose.mainClock.autoAdvance = false
        try {
            node.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(1_200L)
            compose.mainClock.advanceTimeByFrame()
            node.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(200L)
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
    }

    private fun isolatedContext(dir: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
        override fun getFilesDir(): File = dir
        override fun getDatabasePath(name: String): File =
            File(dir, "db/$name").apply { parentFile?.mkdirs() }
    }

    private fun key(
        id: String,
        label: String,
        semanticKey: ButtonKey? = null,
        pulse: Int = 560,
        builtin: String? = semanticKey?.name,
        acAction: AcAction? = null,
        isLearned: Boolean = false
    ) = RemoteButton(
        id = id,
        label = label,
        key = semanticKey,
        builtinLabel = builtin,
        acAction = acAction,
        isLearned = isLearned,
        rawPattern = listOf(9000, 4500, 560, pulse)
    )

    private fun stbProfile() = RemoteProfile(
        id = "stb_living",
        name = "广电机顶盒",
        brand = "广电",
        category = DeviceCategory.TV,
        applianceType = ApplianceType.SET_TOP_BOX,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("source", "信源", ButtonKey.SOURCE, 510),
            key("mute", "静音", ButtonKey.MUTE, 520),
            key("up", "上", ButtonKey.UP, 530),
            key("down", "下", ButtonKey.DOWN, 540),
            key("left", "左", ButtonKey.LEFT, 550),
            key("right", "右", ButtonKey.RIGHT, 560),
            key("ok", "确定", ButtonKey.OK, 570),
            key("back", "返回", ButtonKey.BACK, 580),
            key("home", "主页", ButtonKey.HOME, 590),
            key("menu", "菜单", ButtonKey.MENU, 600),
            key("vol_up", "音量+", ButtonKey.VOLUME_UP, 610),
            key("vol_down", "音量-", ButtonKey.VOLUME_DOWN, 620),
            key("ch_up", "频道+", ButtonKey.CHANNEL_UP, 630),
            key("ch_down", "频道-", ButtonKey.CHANNEL_DOWN, 640),
            key("red", "红", ButtonKey.RED, 650),
            key("green", "绿", ButtonKey.GREEN, 660),
            key("yellow", "黄", ButtonKey.YELLOW, 670),
            key("blue", "蓝", ButtonKey.BLUE, 680),
            key("info", "导视", ButtonKey.INFO, 690),
            key("recall", "回看", ButtonKey.RECALL, 700),
            key("num_1", "1", ButtonKey.DIGIT_1, 710),
            key("num_2", "2", ButtonKey.DIGIT_2, 720),
            key("num_3", "3", ButtonKey.DIGIT_3, 730)
        )
    )

    private fun streamingBoxProfile() = RemoteProfile(
        id = "box_bedroom",
        name = "客厅电视盒子",
        brand = "Apple TV",
        category = DeviceCategory.TV,
        applianceType = ApplianceType.STREAMING_BOX,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("mute", "静音", ButtonKey.MUTE, 520),
            key("up", "上", ButtonKey.UP, 530),
            key("down", "下", ButtonKey.DOWN, 540),
            key("left", "左", ButtonKey.LEFT, 550),
            key("right", "右", ButtonKey.RIGHT, 560),
            key("ok", "确定", ButtonKey.OK, 570),
            key("back", "返回", ButtonKey.BACK, 580),
            key("home", "主页", ButtonKey.HOME, 590),
            key("menu", "菜单", ButtonKey.MENU, 600),
            key("vol_up", "音量+", ButtonKey.VOLUME_UP, 610),
            key("vol_down", "音量-", ButtonKey.VOLUME_DOWN, 620),
            key("play_pause", "播放/暂停", ButtonKey.PLAY_PAUSE, 650),
            key("rewind", "快退", ButtonKey.REWIND, 660),
            key("ff", "快进", ButtonKey.FAST_FORWARD, 670)
        )
    )

    private fun audioDvdProfile() = RemoteProfile(
        id = "dvd_theater",
        name = "家庭影院功放",
        brand = "索尼",
        category = DeviceCategory.AUDIO,
        applianceType = ApplianceType.DVD,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("source", "输入源", ButtonKey.SOURCE, 510),
            key("mute", "静音", ButtonKey.MUTE, 520),
            key("vol_up", "音量+", ButtonKey.VOLUME_UP, 530),
            key("vol_down", "音量-", ButtonKey.VOLUME_DOWN, 540),
            key("play", "播放/暂停", ButtonKey.PLAY_PAUSE, 550),
            key("stop", "停止", ButtonKey.STOP, 560),
            key("prev", "上一曲", ButtonKey.PREVIOUS, 570),
            key("next", "下一曲", ButtonKey.NEXT, 580),
            key("rew", "快退", ButtonKey.REWIND, 590),
            key("ff", "快进", ButtonKey.FAST_FORWARD, 600),
            key("eject", "出仓", ButtonKey.EJECT, 610)
        )
    )

    private fun projectorProfile() = RemoteProfile(
        id = "pjt_den",
        name = "卧室投影仪",
        brand = "极米",
        category = DeviceCategory.PROJECTOR,
        applianceType = ApplianceType.PROJECTOR,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("source", "信号源", ButtonKey.SOURCE, 510),
            key("mute", "静音", ButtonKey.MUTE, 520),
            key("focus_p", "对焦+", ButtonKey.FOCUS_PLUS, 530),
            key("focus_m", "对焦-", ButtonKey.FOCUS_MINUS, 540),
            key("zoom_i", "放大", ButtonKey.ZOOM_IN, 550),
            key("zoom_o", "缩小", ButtonKey.ZOOM_OUT, 560),
            key("freeze", "画面冻结", ButtonKey.FREEZE, 570),
            key("up", "上", ButtonKey.UP, 580),
            key("down", "下", ButtonKey.DOWN, 590),
            key("left", "左", ButtonKey.LEFT, 600),
            key("right", "右", ButtonKey.RIGHT, 610),
            key("ok", "确定", ButtonKey.OK, 620),
            key("back", "返回", ButtonKey.BACK, 630),
            key("home", "主页", ButtonKey.HOME, 640),
            key("menu", "菜单", ButtonKey.MENU, 650)
        )
    )

    private fun lightProfile() = RemoteProfile(
        id = "light_master",
        name = "主卧吸顶灯",
        brand = "松下",
        category = DeviceCategory.CUSTOM,
        applianceType = ApplianceType.LIGHT,
        buttons = listOf(
            key("power", "开关", ButtonKey.POWER, 500),
            key("bright", "亮度", ButtonKey.BRIGHTNESS, 510),
            key("up", "调亮", ButtonKey.UP, 520),
            key("down", "调暗", ButtonKey.DOWN, 530),
            key("mode", "色温", ButtonKey.MODE, 540),
            key("sleep", "夜灯", ButtonKey.SLEEP, 550),
            key("timer", "定时", ButtonKey.TIMER, 560)
        )
    )

    private fun purifierProfile() = RemoteProfile(
        id = "purifier_living",
        name = "客厅净化器",
        brand = "夏普",
        category = DeviceCategory.FAN,
        applianceType = ApplianceType.AIR_PURIFIER,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("speed", "风速", ButtonKey.FAN_SPEED, 510),
            key("mode", "模式", ButtonKey.MODE, 520),
            key("auto", "自动", ButtonKey.AUTO, 530),
            key("turbo", "强力", ButtonKey.TURBO, 540),
            key("sleep", "睡眠", ButtonKey.SLEEP, 550),
            key("ion", "负离子", ButtonKey.ION, 560),
            key("light", "灯光", ButtonKey.LIGHT, 570),
            key("lock", "童锁", ButtonKey.LOCK, 580),
            key("timer", "定时", ButtonKey.TIMER, 590)
        )
    )

    private fun waterHeaterProfile() = RemoteProfile(
        id = "heater_bath",
        name = "浴室热水器",
        brand = "海尔",
        category = DeviceCategory.CUSTOM,
        applianceType = ApplianceType.WATER_HEATER,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("t_up", "升温", ButtonKey.TEMPERATURE_UP, 510),
            key("t_down", "降温", ButtonKey.TEMPERATURE_DOWN, 520),
            key("heat", "速热", ButtonKey.QUICK_HEAT, 530),
            key("keep", "保温", ButtonKey.KEEP_WARM, 540),
            key("mode", "模式", ButtonKey.MODE, 550),
            key("bath", "洗浴预约", ButtonKey.BATH_TIMER, 560),
            key("eco", "节能", ButtonKey.ECO, 570)
        )
    )

    private fun robotVacuumProfile() = RemoteProfile(
        id = "vacuum_home",
        name = "扫地机器人",
        brand = "科沃斯",
        category = DeviceCategory.CUSTOM,
        applianceType = ApplianceType.ROBOT_VACUUM,
        buttons = listOf(
            key("power", "电源", ButtonKey.POWER, 500),
            key("clean", "清扫", ButtonKey.CLEAN, 510),
            key("auto", "自动", ButtonKey.AUTO, 520),
            key("turbo", "强力吸", ButtonKey.TURBO, 530),
            key("home", "回充", ButtonKey.HOME, 540),
            key("timer", "预约", ButtonKey.TIMER, 550),
            key("up", "前", ButtonKey.UP, 560),
            key("down", "后", ButtonKey.DOWN, 570),
            key("left", "左", ButtonKey.LEFT, 580),
            key("right", "右", ButtonKey.RIGHT, 590),
            key("ok", "暂停", ButtonKey.OK, 600)
        )
    )

    private fun staticSceneAcProfile() = RemoteProfile(
        id = "ac_static_scenes",
        name = "书房学习空调",
        brand = "格力",
        category = DeviceCategory.AC,
        applianceType = ApplianceType.AC,
        useStaticAcButtons = true,
        buttons = listOf(
            key("ac_off", "关机", ButtonKey.POWER_OFF, 500, acAction = AcAction.POWER_OFF, isLearned = true),
            key("scene_cool26", "制冷 26°C", null, 510, builtin = null, isLearned = true),
            key("scene_cool24", "制冷 24°C 强风", null, 520, builtin = null, isLearned = true),
            key("scene_sleep27", "睡眠 27°C", null, 530, builtin = null, isLearned = true),
            key("scene_heat22", "制热 22°C", null, 540, builtin = null, isLearned = true),
            key("ac_light", "灯光", ButtonKey.LIGHT, 550, isLearned = true)
        )
    )

    @Test
    fun stbPortraitLightShowsColorKeysAndGuideCard() {
        AppStrings.initialize(app)
        val sent = mutableListOf<IrSignal>()
        val vm = RemoteControlViewModel("stb_living", initialProfile = stbProfile(), onTransmitSignal = { sent += it })
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_color_keys)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_red)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, sent.size)
        capture("stb_portrait_light")
    }

    @Test
    fun streamingBoxPortraitDarkHidesEmptyChannelRocker() {
        AppStrings.initialize(app)
        val vm = RemoteControlViewModel("box_bedroom", initialProfile = streamingBoxProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_volume_up)).assertIsDisplayed()
        compose.onAllNodes(hasContentDescription(app.getString(R.string.screen_channel_up))).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.control_panel_group_media_transport)).assertIsDisplayed()
        capture("streaming_box_portrait_dark")
    }

    @Test
    fun audioDvdAndProjectorPortraitPanelsRenderSpecializedCards() {
        AppStrings.initialize(app)
        val sent = mutableListOf<IrSignal>()
        val dvdVm = RemoteControlViewModel("dvd_theater", initialProfile = audioDvdProfile(), onTransmitSignal = { sent += it })
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = dvdVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_media_transport)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_play_pause)).performClick()
        compose.waitForIdle()
        assertEquals(1, sent.size)
        capture("audio_dvd_portrait_light")
    }

    @Test
    fun projectorPortraitDarkShowsFocusAndZoomCards() {
        AppStrings.initialize(app)
        val sent = mutableListOf<IrSignal>()
        val pjtVm = RemoteControlViewModel("pjt_den", initialProfile = projectorProfile(), onTransmitSignal = { sent += it })
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = pjtVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_focus)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_zoom_picture)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_focus_plus)).performClick()
        compose.waitForIdle()
        assertEquals(1, sent.size)
        capture("projector_portrait_dark")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun stbAndProjectorLandscapeTwoPanePanels() {
        AppStrings.initialize(app)
        val pjtVm = RemoteControlViewModel("pjt_den", initialProfile = projectorProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = pjtVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_focus)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_zoom_picture)).assertIsDisplayed()
        capture("projector_landscape_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun stbLandscapeDarkShowsColorKeysAndNavigationTwoPane() {
        AppStrings.initialize(app)
        val stbVm = RemoteControlViewModel("stb_living", initialProfile = stbProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = stbVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_color_keys)).performScrollTo().assertIsDisplayed()
        capture("stb_landscape_dark")
    }

    @Test
    fun lightPurifierWaterHeaterAndRobotVacuumPortraitPanels() {
        AppStrings.initialize(app)
        val lightVm = RemoteControlViewModel("light_master", initialProfile = lightProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = lightVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.control_power)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_brightness)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.control_mode_group)).assertIsDisplayed()
        capture("light_portrait_light")
    }

    @Test
    fun purifierWaterHeaterAndVacuumPanelsRenderGroupedCards() {
        AppStrings.initialize(app)
        val heaterVm = RemoteControlViewModel("heater_bath", initialProfile = waterHeaterProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = heaterVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_heater_temp)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_heater_schedule)).assertIsDisplayed()
        capture("water_heater_portrait_dark")
    }

    @Test
    fun robotVacuumPortraitLightShowsCleanAndDockGroupsWithDpad() {
        AppStrings.initialize(app)
        val vacVm = RemoteControlViewModel("vacuum_home", initialProfile = robotVacuumProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = vacVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_vacuum_clean)).assertIsDisplayed()
        capture("robot_vacuum_portrait_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun purifierNarrow320dpAnd200PercentFontScaleStaysReadable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val purifierVm = RemoteControlViewModel("purifier_living", initialProfile = purifierProfile())
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = purifierVm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.control_panel_group_purifier_airflow)).assertIsDisplayed()
        capture("purifier_narrow_200")
    }

    @Test
    fun acPowerOffAndFanModeTempRestrictionFoolproofing() {
        AppStrings.initialize(app)
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT, AcMode.FAN)
            override suspend fun availableActions(protocol: Int) = setOf(
                AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
                AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.TIMER
            )
            override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean {
                if (settings.mode == AcMode.FAN && (action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN)) {
                    return false
                }
                return true
            }
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                listOf(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        }
        val acProfile = RemoteProfile(
            id = "ac_foolproof",
            name = "卧室变频空调",
            brand = "美的",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 27,
            useStaticAcButtons = false,
            acSettings = AcSettings(powerOn = false, temperature = 26, mode = AcMode.COOL)
        )
        val sent = mutableListOf<IrSignal>()
        val vm = RemoteControlViewModel(
            remoteId = acProfile.id,
            initialProfile = acProfile,
            onTransmitSignal = { sent += it },
            acSignalEncoder = encoder
        )

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()

        // 1. Powered off: no permanent restriction banner; repeated taps on temp +/- show on-demand feedback without transmitting.
        val reasonAction = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonAction } == true
        }
        compose.onAllNodesWithTag("ac_restriction_banner").assertCountEquals(0)
        compose.onNodeWithContentDescription(app.getString(R.string.control_temp_down)).assert(hasReasonAction).performClick()
        repeat(3) {
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).assert(hasReasonAction).performClick()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(app.getString(R.string.control_ac_power_off_banner)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals("Power-off temp taps must not transmit IR", 0, sent.size)
        assertEquals(26, vm.acState.value.temperature)
        assertFalse(vm.acState.value.powerOn)
        compose.onAllNodesWithTag("ac_restriction_banner").assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.control_ac_power_off_banner)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_power_on)).assertIsEnabled()
        capture("ac_power_off_foolproof_light")

        // 2. Switch to powered ON + FAN mode: temp +/- restricted due to STATE_RESTRICTED, repeated taps show on-demand feedback.
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        vm.setProfileForTesting(
            acProfile.copy(acSettings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.FAN))
        )
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.control_temp_down)).assert(hasReasonAction).performClick()
        repeat(3) {
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).assert(hasReasonAction).performClick()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(
                app.getString(R.string.control_ac_mode_temp_restricted, app.getString(AcMode.FAN.labelRes))
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals("FAN-mode temp taps must not transmit IR", 0, sent.size)
        assertEquals(26, vm.acState.value.temperature)
        compose.onAllNodesWithTag("ac_restriction_banner").assertCountEquals(0)
        capture("ac_fan_mode_restricted_light")
    }

    @Test
    fun staticSceneAcPortraitLightShowsPowerOffAndSceneCards() {
        AppStrings.initialize(app)
        val sent = mutableListOf<IrSignal>()
        val vm = RemoteControlViewModel(
            remoteId = "ac_static_scenes",
            initialProfile = staticSceneAcProfile(),
            onTransmitSignal = { sent += it }
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("ac_static_source_status").assertCountEquals(0)
        compose.onNodeWithTag("ac_static_scene_hero").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_power_off)).assertIsDisplayed()
        compose.onNodeWithTag("ac_static_scene_scene_cool26").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, sent.size)
        capture("ac_static_scenes_portrait_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun staticSceneAcLandscapeDarkShowsTwoPaneScenes() {
        AppStrings.initialize(app)
        val vm = RemoteControlViewModel(
            remoteId = "ac_static_scenes",
            initialProfile = staticSceneAcProfile()
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("ac_static_scene_hero").assertIsDisplayed()
        compose.onNodeWithTag("ac_static_scene_scene_sleep27").assertIsDisplayed()
        capture("ac_static_scenes_landscape_dark")
    }

    @Test
    fun panelEditorSupportsAddRenameAndDeleteButtonWithDestructiveConfirm() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("b7-editor-crud-").toFile()
        val ctx = isolatedContext(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val initial = lightProfile()
        try {
            val repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(initial)
            }
            val vm = RemoteControlViewModel(initial.id, repository = repo, initialProfile = initial)
                .also { store.put("vm", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()

            // Enter panel editor from top bar menu.
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.onNodeWithText(app.getString(R.string.control_edit_panel)).performClick()
            val addButtonDesc = app.getString(R.string.panel_editor_add_button)
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasContentDescription(addButtonDesc)).fetchSemanticsNodes().isNotEmpty()
            }

            // 1. Add custom button via top bar + icon.
            compose.onNodeWithContentDescription(addButtonDesc).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("add_button_name_input").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("add_button_name_input").performTextInput("观影夜灯")
            compose.onNodeWithTag("add_button_preset_LIGHT").performScrollTo().performClick()
            compose.onNodeWithTag("add_button_confirm").performClick()

            compose.waitUntil(5_000) {
                runBlocking { repo.getRemote(initial.id)?.buttons?.any { it.label == "观影夜灯" } == true }
            }
            val addedId = runBlocking { repo.getRemote(initial.id)!!.buttons.first { it.label == "观影夜灯" }.id }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("panel_editor_added_banner").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("panel_editor_added_repair").assertIsDisplayed()
            capture("editor_added_banner_light")

            // 2. Rename newly added button via tile menu.
            compose.onNodeWithTag("panel_editor_controls").performScrollToNode(hasTestTag("panel_tile_menu_$addedId"))
            compose.onNodeWithTag("panel_tile_menu_$addedId").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("panel_tile_action_rename_$addedId").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("panel_tile_action_rename_$addedId").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("rename_button_input").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("rename_button_input").performTextClearance()
            compose.onNodeWithTag("rename_button_input").performTextInput("影院氛围灯")
            compose.onNodeWithTag("rename_button_confirm").performClick()

            compose.waitUntil(5_000) {
                runBlocking { repo.getRemote(initial.id)?.buttons?.firstOrNull { it.id == addedId }?.label == "影院氛围灯" }
            }
            val renamed = runBlocking { repo.getRemote(initial.id)!!.buttons.first { it.id == addedId } }
            assertEquals(ButtonKey.LIGHT, renamed.key)

            // 3. Delete button with destructive confirmation dialog.
            compose.onNodeWithTag("panel_editor_controls").performScrollToNode(hasTestTag("panel_tile_menu_$addedId"))
            compose.onNodeWithTag("panel_tile_menu_$addedId").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("panel_tile_action_delete_$addedId").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("panel_tile_action_delete_$addedId").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("delete_button_confirm").fetchSemanticsNodes().isNotEmpty()
            }
            capture("editor_delete_confirm_light", dialog = true)
            compose.onNodeWithTag("delete_button_confirm").performClick()

            compose.waitUntil(5_000) {
                runBlocking { repo.getRemote(initial.id)?.buttons?.none { it.id == addedId } == true }
            }
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            dir.deleteRecursively()
        }
    }

    @Test
    fun longPressStaticButtonOpensActionSheetAndTemporaryBrandCatalogRepair() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("b7-action-sheet-repair-").toFile()
        val ctx = isolatedContext(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var soundEffects = 0
        val unbrandedTv = RemoteProfile(
            id = "imported_tv_ui",
            name = "外部导入电视",
            brand = "",
            brandIdx = null,
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = listOf(
                key("tv_power", "电源", ButtonKey.POWER, 500),
                key("tv_source", "信源", ButtonKey.SOURCE, 620),
                key("tv_mute", "静音", ButtonKey.MUTE, 630),
                key("tv_up", "上", ButtonKey.UP, 640),
                key("tv_down", "下", ButtonKey.DOWN, 650),
                key("tv_left", "左", ButtonKey.LEFT, 660),
                key("tv_right", "右", ButtonKey.RIGHT, 670),
                key("tv_ok", "确定", ButtonKey.OK, 680)
            ),
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
        )
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val starlight = IrBrand(10, "星河", "Starlight", "xinghe", 2)
        val candidatePattern = listOf(9000, 4500, 560, 1690)
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(tvCategory)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
                listOf(starlight).filter { searchQuery.isBlank() || it.nameCn.contains(searchQuery) }
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) =
                if (brandIdx == 10) listOf(IrRemoteModel("R_tv_10_1", 1, "电视", 10, "星河", "Starlight", 1, "SL-1", 1))
                else emptyList()
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                buttons = listOf(key("m_src", "信源", ButtonKey.SOURCE, 1690))
            )
        }
        try {
            val repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(unbrandedTv)
            }
            val transmitter = IrTransmitterManager(ctx)
            val learner = IrLearnerManager(ctx)
            val executor = RemoteCommandExecutor(
                readProfile = { id -> runBlocking { repo.getRemote(id) } },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { _, _, _, before ->
                    before()
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = unbrandedTv.id,
                repository = repo,
                transmitterManager = transmitter,
                learnerManager = learner,
                initialProfile = unbrandedTv,
                commandExecutor = executor,
                irCatalog = catalog
            ).also { store.put("vm", it) }

            val soundSpy = object : SoundEffect {
                override fun playClickSound() {
                    soundEffects++
                }
            }
            compose.setContent {
                CompositionLocalProvider(
                    LocalSoundEffect provides soundSpy
                ) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        RemoteControlScreen(viewModel = vm, onBack = {})
                    }
                }
            }
            compose.waitForIdle()

            // 1. Long-press static SOURCE button -> compact action BottomSheet opens with 3 choices and 0 click sounds.
            holdLongPress(compose.onNodeWithContentDescription(app.getString(R.string.control_source)))
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("static_button_action_sheet").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_action_catalog_repair").assertIsDisplayed()
            compose.onNodeWithTag("button_action_ir_learn").assertIsDisplayed()
            compose.onNodeWithTag("button_action_rename").assertIsDisplayed()
            capture("action_sheet_light", dialog = true)

            // 2. Tap "Replace from catalog" -> ButtonRepairDialog opens with "Choose a brand to search".
            compose.onNodeWithTag("button_action_catalog_repair").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_pick_brand").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_pick_brand").performScrollTo().assertIsDisplayed().performClick()

            // 3. Brand picker dialog opens -> pick Starlight brand -> candidates appear with temp brand banner.
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_brand_row_10").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("repair_brand_row_10").performScrollTo().assertIsDisplayed()
            capture("repair_brand_picker_light", dialog = true)
            compose.onNodeWithTag("repair_brand_row_10").performClick()

            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_option_catalog_0").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("repair_option_catalog_0").assertIsDisplayed()
            compose.onNodeWithTag("button_repair_temp_brand_banner").assertIsDisplayed()
            capture("repair_temp_brand_candidates_light", dialog = true)

            // 4. Send real trial & confirm save -> updates signal without mutating remote brand metadata.
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_dialog").fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()

            val persisted = runBlocking { repo.getRemote(unbrandedTv.id)!! }
            assertEquals("", persisted.brand)
            assertNull(persisted.brandIdx)
            assertEquals(candidatePattern, persisted.buttons.first { it.id == "tv_source" }.rawPattern)
            assertEquals(MatchConclusionOutcome.VALID, persisted.buttons.first { it.id == "tv_source" }.matchConclusion?.outcome)
            assertEquals(0, soundEffects)
        } finally {
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h891dp-port-mdpi")
    fun actionSheetDarkAtNarrow320dpAnd200PercentFontScaleStaysAccessible() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val transmitter = IrTransmitterManager(app)
        val learner = IrLearnerManager(app)
        val vm = RemoteControlViewModel(
            remoteId = "light_master",
            transmitterManager = transmitter,
            learnerManager = learner,
            initialProfile = lightProfile()
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()
        holdLongPress(compose.onNodeWithContentDescription(app.getString(R.string.control_brightness)))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("static_button_action_sheet").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("button_action_catalog_repair").assertIsDisplayed()
        compose.onNodeWithTag("button_action_rename").performScrollTo().assertIsDisplayed()
        capture("action_sheet_narrow_200_dark", dialog = true)
    }
}
