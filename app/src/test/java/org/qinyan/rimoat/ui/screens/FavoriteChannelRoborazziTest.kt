package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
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
class FavoriteChannelRoborazziTest {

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
            rawBtn("stb_num_$d", "$d", ButtonKey.valueOf("DIGIT_$d"), 3000 + d * 10)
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
                favoriteChannels = listOf(
                    FavoriteChannelMacro("ch_cctv1", "CCTV-1", "101", 150),
                    FavoriteChannelMacro("ch_cctv5", "CCTV-5", "508", 220)
                )
            )
        )
        return Triple(tv, soundbar, stb)
    }

    @Test
    fun stbPanelUsesItsOwnKeysAndDispatchesFavoriteChannels() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("roborazzi-stb-panel-").toFile()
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

            composeRule.onNodeWithTag("combo_active_quick_bar").assertDoesNotExist()

            composeRule.onRoot().captureScreenshot(
                "src/test/screenshots/stb_panel_top_light.webp",
                options
            )

            // Scroll the LazyColumn to the Favorite Channels strip near the number pad and inspect visual layout.
            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("favorite_channels_card").assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_manage_button").assertDoesNotExist()
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_fav_channels_add))
                .assertIsDisplayed().assertIsEnabled()
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1").assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv5").assertIsDisplayed()
            composeRule.onRoot().captureScreenshot(
                "src/test/screenshots/stb_favorite_channels_light.webp",
                options
            )

            // Tap CCTV-1 -> sequentially transmits digits 1 (3010), 0 (3000), 1 (3010).
            composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1").performClick()
            composeRule.waitUntil(5_000) { sentPulses.size >= 3 && vm.activeChannelMacro.value == null }
            assertEquals(listOf(3010, 3000, 3010), sentPulses.toList())
        } finally {
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w336dp-h760dp-mdpi")
    fun tuningSwitchingAndStoppingKeepTheChannelRowAndNumberPadInPlace() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val stb = sampleRemotes().third
        val store = ViewModelStore()
        val sent = CopyOnWriteArrayList<Int>()
        val resumeDigits = CompletableDeferred<Unit>()
        val vm = RemoteControlViewModel(
            remoteId = stb.id,
            initialProfile = stb,
            onTransmitSignal = { sent += (it as IrSignal.Raw).patternMicros[3] }
        ).also {
            it.macroStepDelayForTesting = { resumeDigits.await() }
            store.put("vm", it)
        }

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            val card = composeRule.onNodeWithTag("favorite_channels_card")
            val first = composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1")
            val second = composeRule.onNodeWithTag("fav_channel_chip_ch_cctv5")
            val keypad = composeRule.onNodeWithContentDescription(app.getString(R.string.screen_expand_numbers))
            fun bounds() = listOf(card, first, second, keypad).map { it.fetchSemanticsNode().boundsInRoot }
            val idle = bounds()
            assertEquals(idle[1].top, idle[2].top, 0f)
            card.captureScreenshot("src/test/screenshots/fav_channel_idle_dark.webp", options)

            composeRule.mainClock.autoAdvance = false
            first.performClick()
            repeat(4) {
                composeRule.mainClock.advanceTimeByFrame()
                assertEquals(idle, bounds())
            }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitUntil(5_000) { sent.size == 1 }
            val progress = app.getString(R.string.control_fav_channel_sending, "CCTV-1", "101", 1, 3)
            first.assertIsEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, progress))
            assertEquals(
                app.getString(R.string.control_fav_channel_stop),
                first.fetchSemanticsNode().config[SemanticsActions.OnClick].label
            )
            composeRule.onNodeWithText(progress).assertDoesNotExist()
            composeRule.onNodeWithTag("fav_channel_active_banner").assertDoesNotExist()
            assertEquals(idle, bounds())
            card.captureScreenshot("src/test/screenshots/fav_channel_tuning_dark.webp", options)

            second.assertIsEnabled().performClick()
            composeRule.waitUntil(5_000) { sent.size == 2 }
            first.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            second.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
            assertEquals(idle, bounds())
            second.performClick()
            composeRule.waitUntil(5_000) { vm.activeChannelMacro.value == null }
            resumeDigits.complete(Unit)
            second.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            assertEquals(listOf(3010, 3050), sent.toList())
            assertEquals(idle, bounds())
            card.captureScreenshot("src/test/screenshots/fav_channel_stopped_dark.webp", options)
        } finally {
            composeRule.mainClock.autoAdvance = true
            composeRule.runOnIdle { store.clear() }
        }
    }

    @Test
    fun stbMenuKeepsPanelEditingWithoutDeviceLinkingInDarkTheme() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("roborazzi-stb-menu-").toFile()
        val ctx = object : ContextWrapper(app) {
            override fun getFilesDir(): File = dir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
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
            val vm = RemoteControlViewModel(
                remoteId = stb.id,
                repository = repo,
                initialProfile = stb
            ).also { store.put("vm", it) }

            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("control_combo_menu_item").assertDoesNotExist()
            val edit = composeRule.onNodeWithText(app.getString(R.string.control_edit_panel))
            edit.assertIsDisplayed()
            composeRule.onNode(isPopup()).captureScreenshot(
                "src/test/screenshots/stb_menu_dark.webp",
                options
            )
            edit.performClick()
            composeRule.waitForIdle()
            composeRule.onNode(isPopup()).assertDoesNotExist()
        } finally {
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun longPressOpensScrollableEditorAndCancelKeepsChannelAtDoubleFontScale() {
        val app = RuntimeEnvironment.getApplication()
        val originalFontScale = app.resources.configuration.fontScale
        val store = ViewModelStore()
        try {
            RuntimeEnvironment.setFontScale(2f)
            AppStrings.initialize(app)
            val stb = sampleRemotes().third
            val vm = RemoteControlViewModel(remoteId = stb.id, initialProfile = stb)
                .also { store.put("vm", it) }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            val first = composeRule.onNodeWithTag("fav_channel_chip_ch_cctv1")
            first.assertIsDisplayed().performTouchInput { longClick() }
            assertDialogFontScale(R.string.control_fav_channel_dialog_edit_title, 2f)
            composeRule.onNodeWithTag("fav_channel_delete_button").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_save_button").assertIsDisplayed()
            composeRule.onNode(isDialog()).captureScreenshot("src/test/screenshots/fav_channel_edit_narrow_dark.webp", options)
            composeRule.onNodeWithTag("fav_channel_cancel_button").assertIsDisplayed().performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            first.assertIsDisplayed()
            assertEquals(stb.favoriteChannels, vm.remoteProfile.value?.favoriteChannels)
        } finally {
            composeRule.runOnUiThread { store.clear() }
            RuntimeEnvironment.setFontScale(originalFontScale)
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
            val card = composeRule.onNodeWithTag("favorite_channels_card")
            val add = composeRule.onNodeWithContentDescription(app.getString(R.string.control_fav_channels_add))
            val title = composeRule.onNodeWithText(app.getString(R.string.control_fav_channels_title))
            composeRule.onAllNodes(
                hasAnyAncestor(hasTestTag("favorite_channels_card")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true
            ).assertCountEquals(1)
            val addBounds = add.assertIsDisplayed().assertIsEnabled()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
            val titleBounds = title.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(addBounds.left >= titleBounds.right)
            assertEquals(titleBounds.center.y, addBounds.center.y, 1f)
            card.captureScreenshot("src/test/screenshots/fav_channel_empty_large_font.webp", options)
            add.performClick()
            assertDialogFontScale(R.string.control_fav_channel_dialog_add_title, 1.5f)

            composeRule.onNodeWithTag("fav_channel_name_input").performScrollTo().performTextInput("CCTV-6")
            composeRule.onNodeWithTag("fav_channel_digits_input").performScrollTo().performTextInput("606")
            composeRule.onNodeWithTag("fav_channel_delay_slow").performScrollTo().performClick().assertIsOn()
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
            val saved = runBlocking { repo.getRemote(emptyMacroStb.id)!!.favoriteChannels.single() }
            assertEquals("606", saved.digits)
            assertEquals(FavoriteChannelMacro.SLOW_STEP_DELAY_MS, saved.stepDelayMs)
            assertEquals(addBounds.left, add.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left, 0f)
            composeRule.onNodeWithTag("fav_channel_manage_button").assertDoesNotExist()
            card.captureScreenshot("src/test/screenshots/fav_channel_saved_large_font.webp", options)

            composeRule.onNodeWithText("CCTV-6").assertIsDisplayed().performTouchInput { longClick() }
            assertDialogFontScale(R.string.control_fav_channel_dialog_edit_title, 1.5f)
            val delete = composeRule.onNodeWithTag("fav_channel_delete_button").performScrollTo().assertIsDisplayed()
            composeRule.onNode(isDialog()).captureScreenshot("src/test/screenshots/fav_channel_edit_large_font.webp", options)
            delete.performClick()
            composeRule.waitUntil(5_000) {
                runBlocking { repo.getRemote(emptyMacroStb.id)?.favoriteChannels?.isEmpty() == true }
            }
            composeRule.onNodeWithText("CCTV-6").assertDoesNotExist()
            add.assertIsDisplayed().assertIsEnabled()
        } finally {
            composeRule.runOnUiThread { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
            RuntimeEnvironment.setFontScale(originalFontScale)
        }
    }

    @Test
    fun saveFavoriteChannelLimitFailureKeepsEditorOpenAndShowsErrorDialog() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val baseStb = sampleRemotes().third
        val existing = (1 until FavoriteChannelMacro.MAX_MACROS_PER_REMOTE).map { index ->
            FavoriteChannelMacro(id = "ch_$index", name = "CH-$index", digits = index.toString())
        }
        val stb = baseStb.copy(panelLayout = RemotePanelLayout(favoriteChannels = existing))
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(remoteId = stb.id, initialProfile = stb)
            .also { store.put("vm", it) }

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.onNode(hasScrollAction()).performScrollToKey("tv_favorite_channels")
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_fav_channels_add))
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("fav_channel_name_input").performScrollTo().performTextInput("CCTV-32")
            composeRule.onNodeWithTag("fav_channel_digits_input").performScrollTo().performTextInput("32")

            // Fill the last slot concurrently while the add dialog is open.
            val fullList = existing + FavoriteChannelMacro(id = "ch_last", name = "CH-LAST", digits = "99")
            vm.setProfileForTesting(stb.copy(panelLayout = RemotePanelLayout(favoriteChannels = fullList)))
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("fav_channel_save_button").performClick()
            composeRule.waitForIdle()

            val expectedMessage = app.getString(
                R.string.control_fav_channel_limit_reached,
                FavoriteChannelMacro.MAX_MACROS_PER_REMOTE
            )
            composeRule.onNodeWithTag("fav_channel_save_error_dialog").assertIsDisplayed()
            composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
            composeRule.onNodeWithTag("fav_channel_save_error_dialog").captureScreenshot(
                "src/test/screenshots/fav_channel_save_limit_error.webp",
                options
            )

            composeRule.onNodeWithTag("fav_channel_save_error_close").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("fav_channel_save_error_dialog").assertDoesNotExist()
            composeRule.onNodeWithTag("fav_channel_name_input").assertIsDisplayed().assertTextContains("CCTV-32")
            assertEquals(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE, vm.remoteProfile.value?.favoriteChannels?.size)
        } finally {
            composeRule.runOnIdle { store.clear() }
        }
    }

    private fun assertDialogFontScale(titleRes: Int, expected: Float) {
        val layouts = mutableListOf<TextLayoutResult>()
        val title = RuntimeEnvironment.getApplication().getString(titleRes)
        composeRule.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(expected, layouts.single().layoutInput.density.fontScale, 0.001f)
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
