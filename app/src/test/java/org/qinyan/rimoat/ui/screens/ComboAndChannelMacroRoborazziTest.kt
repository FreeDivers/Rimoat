package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ComboRemoteBindings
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
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ComboAndChannelMacroRoborazziTest {

    @get:Rule
    val screenshotDifferences = ErrorCollector()

    @get:Rule
    val composeRule = createComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun rawBtn(id: String, label: String, key: ButtonKey, markerPulse: Int) = RemoteButton(
        id = id,
        label = label,
        key = key,
        rawPattern = listOf(9000, 4500, 560, markerPulse)
    )

    private fun sampleRemotes(): Triple<RemoteProfile, RemoteProfile, RemoteProfile> {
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
                rawBtn("amp_vol_up", "音量+", ButtonKey.VOLUME_UP, 2100),
                rawBtn("amp_vol_down", "音量-", ButtonKey.VOLUME_DOWN, 2200),
                rawBtn("amp_mute", "静音", ButtonKey.MUTE, 2300)
            )
        )
        val digits = (0..9).map { d ->
            rawBtn("stb_num_$d", "$d", digitButtonKey(d)!!, 3000 + d * 10)
        }
        val stb = RemoteProfile(
            id = "living_stb",
            name = "客厅机顶盒",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            room = "客厅",
            buttons = listOf(
                rawBtn("stb_power", "电源", ButtonKey.POWER, 4100),
                rawBtn("stb_mute", "静音", ButtonKey.MUTE, 4200),
                rawBtn("stb_up", "上", ButtonKey.UP, 4300),
                rawBtn("stb_down", "下", ButtonKey.DOWN, 4310),
                rawBtn("stb_left", "左", ButtonKey.LEFT, 4320),
                rawBtn("stb_right", "右", ButtonKey.RIGHT, 4330),
                rawBtn("stb_ok", "确定", ButtonKey.OK, 4340),
                rawBtn("stb_back", "返回", ButtonKey.BACK, 4350),
                rawBtn("stb_home", "主页", ButtonKey.HOME, 4360),
                rawBtn("stb_menu", "菜单", ButtonKey.MENU, 4370),
                rawBtn("stb_ch_up", "频道+", ButtonKey.CHANNEL_UP, 4400),
                rawBtn("stb_ch_down", "频道-", ButtonKey.CHANNEL_DOWN, 4410)
            ) + digits,
            panelLayout = RemotePanelLayout(
                comboBindings = ComboRemoteBindings(
                    powerAndSourceRemoteId = tv.id,
                    volumeRemoteId = soundbar.id
                ),
                favoriteChannels = listOf(
                    FavoriteChannelMacro("ch_cctv1", "CCTV-1", "101", 150),
                    FavoriteChannelMacro("ch_cctv5", "CCTV-5", "508", 220)
                )
            )
        )
        return Triple(tv, soundbar, stb)
    }

    @Test
    fun comboStbPanelRendersQuickBarAndFavoriteChannelsAndDispatchesMacros() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("roborazzi-combo-panel-").toFile()
        val ctx = object : ContextWrapper(app) {
            override fun getFilesDir(): File = dir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val sentPulses = CopyOnWriteArrayList<Int>()
        val (tv, soundbar, stb) = sampleRemotes()
        var repo: RemoteRepository? = null

        try {
            repo = RemoteRepository(ctx, scope)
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
                    signals.forEach { sentPulses += (it as IrSignal.Raw).patternMicros[3] }
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = stb.id,
                repository = repo,
                initialProfile = stb,
                commandExecutor = executor
            ).also {
                it.macroStepDelayForTesting = {}
                store.put("vm", it)
            }

            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()

            // Verify Combo Active Quick Bar + auxiliary TV Power/Input + Soundbar badge render cleanly.
            composeRule.onNodeWithTag("combo_active_quick_bar").assertIsDisplayed()
            composeRule.onNodeWithTag("combo_aux_power_button").assertIsDisplayed()
            composeRule.onNodeWithTag("combo_aux_source_button").assertIsDisplayed()
            composeRule.onNodeWithTag("combo_badge_volume").assertIsDisplayed()

            composeRule.onRoot().captureScreenshot(
                "src/test/screenshots/combo_stb_panel_top_light.webp",
                options
            )

            // Tap auxiliary TV Power -> sends TV's power pulse (1100).
            composeRule.onNodeWithTag("combo_aux_power_button").performClick()
            composeRule.waitUntil(5_000) { 1100 in sentPulses }

            // Scroll the LazyColumn to the Favorite Channels strip near the number pad and inspect visual layout.
            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("favorite_channels_card").assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1").assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv5").assertIsDisplayed()
            composeRule.onRoot().captureScreenshot(
                "src/test/screenshots/combo_stb_favorite_channels_light.webp",
                options
            )

            // Tap CCTV-1 -> sequentially transmits digits 1 (3010), 0 (3000), 1 (3010).
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1").performClick()
            composeRule.waitUntil(5_000) { sentPulses.size >= 4 && vm.activeChannelMacro.value == null }
            assertEquals(listOf(1100, 3010, 3000, 3010), sentPulses.toList())
        } finally {
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun comboLinkingBottomSheetShowsSameRoomCandidatesAndUpdatesSelectionInDarkTheme() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("roborazzi-combo-sheet-").toFile()
        val ctx = object : ContextWrapper(app) {
            override fun getFilesDir(): File = dir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val (tv, soundbar, stb) = sampleRemotes()
        val bedroomAmp = soundbar.copy(id = "bedroom_amp", name = "卧室音响", room = "卧室")
        val unlinkedStb = stb.copy(panelLayout = RemotePanelLayout(favoriteChannels = stb.favoriteChannels))
        var repo: RemoteRepository? = null

        try {
            repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(tv)
                repo.saveRemote(soundbar)
                repo.saveRemote(bedroomAmp)
                repo.saveRemote(unlinkedStb)
            }
            val vm = RemoteControlViewModel(
                remoteId = unlinkedStb.id,
                repository = repo,
                initialProfile = unlinkedStb
            ).also { store.put("vm", it) }

            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()

            // Open overflow menu -> tap Combo Remote Linking.
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("control_combo_menu_item").assertIsDisplayed().performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasTestTag("combo_linking_sheet")).fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithTag("combo_candidate_${soundbar.id}").assertIsDisplayed()
            composeRule.onNodeWithTag("combo_candidate_${soundbar.id}").performClick()
            composeRule.waitUntil(5_000) {
                runBlocking { repo.getRemote(unlinkedStb.id)?.comboBindings?.volumeRemoteId == soundbar.id }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("combo_linking_sheet").captureScreenshot(
                "src/test/screenshots/combo_linking_sheet_dark.webp",
                options
            )
        } finally {
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
    fun addFavoriteChannelDialogValidatesSavesAndRendersCleanlyAtLargeFontScale() {
        val originalFontScale = RuntimeEnvironment.getApplication().resources.configuration.fontScale
        RuntimeEnvironment.setFontScale(1.5f)
        val dir = Files.createTempDirectory("roborazzi-fav-dialog-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        try {
            val app = RuntimeEnvironment.getApplication()
            assertEquals(1.5f, app.resources.configuration.fontScale, 0f)
            AppStrings.initialize(app)
            val ctx = object : ContextWrapper(app) {
                override fun getFilesDir(): File = dir
            }
            val (_, _, stb) = sampleRemotes()
            val emptyMacroStb = stb.copy(panelLayout = RemotePanelLayout())

            repo = RemoteRepository(ctx, scope)
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(emptyMacroStb)
            }
            val vm = RemoteControlViewModel(
                remoteId = emptyMacroStb.id,
                repository = repo,
                initialProfile = emptyMacroStb
            ).also { store.put("vm", it) }

            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()

            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("fav_channel_empty_add_button").performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()
            }

            composeRule.onNodeWithTag("fav_channel_name_input").performTextInput("CCTV-6")
            composeRule.onNodeWithTag("fav_channel_digits_input").performTextInput("606")
            composeRule.onNodeWithTag("fav_channel_delay_slow").performScrollTo().performClick()
            composeRule.waitForIdle()

            composeRule.onNode(isDialog()).captureScreenshot(
                "src/test/screenshots/fav_channel_editor_dialog_large_font.webp",
                options
            )

            composeRule.onNodeWithTag("fav_channel_save_button").performClick()
            composeRule.waitUntil(5_000) {
                runBlocking { repo.getRemote(emptyMacroStb.id)?.favoriteChannels?.size == 1 }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("CCTV-6").assertIsDisplayed()
            assertTrue(runBlocking { repo.getRemote(emptyMacroStb.id)!!.favoriteChannels.single().digits == "606" })
        } finally {
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
            RuntimeEnvironment.setFontScale(originalFontScale)
        }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.captureScreenshot(
        path: String,
        roborazziOptions: RoborazziOptions
    ) {
        screenshotDifferences.checkSucceeds {
            captureRoboImage(path, roborazziOptions = roborazziOptions)
        }
    }
}
