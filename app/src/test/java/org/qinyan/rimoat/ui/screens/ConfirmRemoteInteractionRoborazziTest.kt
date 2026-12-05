package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ConfirmRemoteInteractionRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After fun resetFontScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/confirm_flow_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun confirmCardMenuStaysOpenOnBlankTapAndMoreVertIsDisabledSilently() {
        AppStrings.initialize(app)
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val model = IrRemoteModel("r_1", 1, "电视", 1, "索尼", "Sony", 1, "", 1)
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        val state = AddRemoteUiState(
            step = AddRemoteStep.CONFIRM,
            selectedCategory = tvCategory,
            remotes = listOf(model),
            defaultRemoteName = UiText.resource(
                R.string.screen_default_remote_name,
                UiText.CatalogBrand("索尼", "Sony"),
                tvCategory.displayText
            ),
            room = "客厅"
        )
        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ProvideExpressiveCanvas {
                        Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                            ConfirmRemoteView(state = state, onNameChange = {}, onSave = {})
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(isPopup()).assertCountEquals(0)
        compose.onNodeWithText("索尼 电视").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_remote_room_brand, "客厅", "索尼"))
            .assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, "索尼 电视"))
            .assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
        capture("preview_light")

        // Tapping blank canvas outside the card/action rows keeps both action rows visible silently.
        compose.onRoot().performTouchInput { click(Offset(20f, 40f)) }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
        assertEquals(0, clickSounds)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun confirmNarrowDarkLargeTextSupportsInlineEditAndRoomDialog() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val model = IrRemoteModel("r_1", 1, "电视", 1, "索尼", "Sony", 1, "", 1)
        var state by mutableStateOf(
            AddRemoteUiState(
                step = AddRemoteStep.CONFIRM,
                selectedCategory = tvCategory,
                remotes = listOf(model),
                customRemoteName = "客厅电视"
            )
        )
        var saves = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        ConfirmRemoteView(
                            state = state,
                            rooms = listOf("客厅", "卧室"),
                            onRoomChange = { state = state.copy(room = it) },
                            onNameChange = { state = state.copy(customRemoteName = it) },
                            onSave = { saves++ }
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("narrow_dark_large_preview")

        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.onNodeWithContentDescription("索尼").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).assertIsDisplayed()
        capture("narrow_dark_large_editing")

        // Blank input disables both Check and Save without snapping back to old name.
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().assertIsNotEnabled()

        // Commit valid name via Check button, menu re-expands.
        compose.onNode(hasSetTextAction()).performTextReplacement("书房电视")
        compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
        compose.waitForIdle()
        assertEquals("书房电视", state.customRemoteName)
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()

        // Edit room dialog: Cancel discards draft and re-expands menu.
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNode(hasText(app.getString(R.string.screen_edit_room)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_room_optional)).assertDoesNotExist()
        compose.onNodeWithText("卧室").performScrollTo().performClick()
        compose.onNode(hasText(app.getString(R.string.screen_cancel)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals("", state.room)
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()

        // Edit room dialog: Confirm applies room and re-expands menu.
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("客厅").performScrollTo().performClick()
        compose.onNodeWithText("客厅").assertIsSelected()
        compose.onNode(hasText(app.getString(R.string.screen_confirm)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        assertEquals("客厅", state.room)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_remote_room_brand, "客厅", "索尼"))
            .assertIsDisplayed()
        capture("narrow_dark_large_room_applied")

        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
        assertEquals(1, saves)
    }

    @Test
    fun systemBackExitsInlineNameEditBeforeLeavingConfirmStep() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitter = IrTransmitterManager(app, scope)
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "索尼", "Sony", "suoni", 1)
        val model = IrRemoteModel("R_tv_1", 1, "电视", 1, "索尼", "Sony", 1, "方案1", 1)
        val power = RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560))
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(model)
            override suspend fun getTestKeysForRemote(remoteId: String) = power to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(model.remoteId, customName ?: "索尼 电视", category = DeviceCategory.TV, buttons = listOf(power))
        }
        val store = ViewModelStore()
        val vm = AddRemoteViewModel(catalog, repository, transmitter).also { store.put("add", it) }
        val backOwner = androidx.activity.compose.LocalOnBackPressedDispatcherOwner
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        try {
            compose.setContent {
                dispatcher = backOwner.current?.onBackPressedDispatcher
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty()
            }
            compose.runOnIdle { vm.selectCategory(category) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.brands.isNotEmpty()
            }
            compose.runOnIdle { vm.selectBrand(brand) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD
            }
            compose.runOnIdle { vm.proceedToConfirm() }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.CONFIRM
            }
            compose.waitForIdle()

            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextReplacement("未提交名称")
            compose.waitForIdle()

            // First back exits inline editing without reverting to WIZARD.
            compose.runOnUiThread { dispatcher?.onBackPressed() }
            compose.waitForIdle()
            assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            compose.onNodeWithText("索尼 电视").assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()

            // Second back returns from CONFIRM to WIZARD.
            compose.runOnUiThread { dispatcher?.onBackPressed() }
            compose.waitUntil(5_000) { vm.uiState.value.step == AddRemoteStep.WIZARD }
            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun leavingConfirmWhileEditingNameDiscardsTransientStateOnReentry() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitter = IrTransmitterManager(app, scope)
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "索尼", "Sony", "suoni", 1)
        val model = IrRemoteModel("R_tv_1", 1, "电视", 1, "索尼", "Sony", 1, "方案1", 1)
        val power = RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560))
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(model)
            override suspend fun getTestKeysForRemote(remoteId: String) = power to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(model.remoteId, customName ?: "索尼 电视", category = DeviceCategory.TV, buttons = listOf(power))
        }
        val store = ViewModelStore()
        val vm = AddRemoteViewModel(catalog, repository, transmitter).also { store.put("add", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty()
            }
            compose.runOnIdle { vm.selectCategory(category) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.brands.isNotEmpty()
            }
            compose.runOnIdle { vm.selectBrand(brand) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD
            }
            compose.runOnIdle { vm.proceedToConfirm() }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.CONFIRM
            }
            compose.waitForIdle()

            // Enter inline name edit mode, then leave CONFIRM via top-bar back button.
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD
            }
            compose.waitForIdle()

            // Re-enter CONFIRM and verify inline edit state was discarded and dropdown menu is open.
            compose.onNodeWithText(app.getString(R.string.screen_use_code)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.CONFIRM
            }
            compose.waitForIdle()
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
            scope.cancel()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = IrRemoteApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ConfirmAndFlyInNavRoborazziTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication() as IrRemoteApplication
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/confirm_flyin_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun navigateFromEmptyHomeToCatalogConfirm(
        categoryText: String = app.getString(R.string.screen_category_tv),
        brandText: String = "索尼"
    ) {
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.home_action_match_remote)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(categoryText).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(categoryText).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(brandText).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(brandText).onFirst().performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.screen_use_code)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(app.getString(R.string.screen_use_code)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.screen_edit_name)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun navigateToCatalogConfirm(
        categoryText: String = app.getString(R.string.screen_category_tv),
        brandText: String = "索尼"
    ) {
        compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.home_action_match_remote)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(categoryText).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(categoryText).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(brandText).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(brandText).onFirst().performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.screen_use_code)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(app.getString(R.string.screen_use_code)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(app.getString(R.string.screen_edit_name)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun saveClearsConflictingHomeFiltersFliesCardToHomeAndHighlights() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val fan = RemoteProfile(
            id = "existing_fan",
            name = "卧室风扇",
            category = DeviceCategory.FAN,
            room = "卧室"
        )
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(fan)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(fan.name).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = ViewModelProvider(activity)[RemoteListViewModel::class.java]
            }
            compose.runOnIdle {
                homeVm.setSearchQuery("不匹配关键词")
                homeVm.selectCategory(DeviceCategory.FAN)
                homeVm.selectRoom("卧室")
            }
            compose.waitForIdle()

            navigateToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("全新客厅电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
                val ioDeadline = System.currentTimeMillis() + 10_000L
                while (
                    app.repository.remotes.value.none { it.name == "全新客厅电视" } ||
                    homeVm.filteredRemotes.value.none { it.name == "全新客厅电视" }
                ) {
                    if (System.currentTimeMillis() > ioDeadline) {
                        throw AssertionError("Timed out waiting for saved remote to enter filteredRemotes")
                    }
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.waitForIdle()
                    Thread.sleep(10)
                }
                val overlayDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty()) {
                    if (System.currentTimeMillis() > overlayDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to appear after saving")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                compose.mainClock.advanceTimeBy(80)
                compose.waitForIdle()
                assertEquals("", homeVm.searchQuery.value)
                assertEquals(null, homeVm.selectedCategory.value)
                assertEquals(null, homeVm.selectedRoom.value)
                compose.onNodeWithTag("shared_flight_card_overlay").assertIsDisplayed()
                capture("midflight")

                val landingDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isNotEmpty()) {
                    if (System.currentTimeMillis() > landingDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to complete flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
                compose.onNodeWithText("全新客厅电视").assertIsDisplayed()
                capture("landed_highlight")

                compose.mainClock.advanceTimeBy(1_400)
                compose.waitForIdle()
                capture("landed_settled")
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.waitForIdle()
            compose.onNodeWithText("全新客厅电视").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription(app.getString(R.string.screen_back))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodesWithContentDescription(app.getString(R.string.screen_back))
                .onFirst().assertIsDisplayed()
            compose.onNodeWithText("全新客厅电视").assertIsDisplayed()
        }
    }

    @Test
    fun longListWithRecentSortScrollsNewlySavedCardIntoSafeViewport() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val existing = (1..18).map { index ->
            RemoteProfile(
                id = "recent_$index",
                name = "常用电器 ${index.toString().padStart(2, '0')}",
                category = DeviceCategory.TV,
                lastUsedAt = 10_000L - index
            )
        }
        runBlocking {
            app.repository.awaitLoaded()
            existing.forEach { app.repository.saveRemote(it) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText("常用电器 01").fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = ViewModelProvider(activity)[RemoteListViewModel::class.java]
            }
            compose.runOnIdle { homeVm.setRecentFirst(true) }
            compose.waitForIdle()

            navigateToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("底部新电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()

            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithText("底部新电视").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            val cardBounds = compose.onNodeWithText("底部新电视").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val fabBounds = compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("New card must scroll above FAB: cardBottom=${cardBounds.bottom}, fabTop=${fabBounds.top}",
                cardBounds.bottom <= fabBounds.top)
            capture("long_list_recent_bottom_landed")
        }
    }

    @Test
    fun zeroAnimatorDurationScaleLandsDirectlyWithoutOverlayOrHighlight() {
        val originalScale = runCatching {
            Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            app.themePreferences.setColorMode(AppColorMode.DARK)
            val seed = RemoteProfile("seed_tv", "已有电视", category = DeviceCategory.TV)
            runBlocking {
                app.repository.awaitLoaded()
                app.repository.saveRemote(seed)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(10_000) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.onAllNodesWithText(seed.name).fetchSemanticsNodes().isNotEmpty()
                }
                navigateToCatalogConfirm()
                compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement("零动画电视")
                compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
                compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()

                compose.waitUntil(10_000) {
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText("零动画电视").fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
                compose.onNodeWithText("零动画电视").assertIsDisplayed()
                capture("zero_scale_dark_landed")
            }
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, originalScale)
        }
    }

    @Test
    fun secondAddFlowInSameSessionShowsConfirmDropdownMenu() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val seed = RemoteProfile("seed_tv", "已有电视", category = DeviceCategory.TV)
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(seed)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(seed.name).fetchSemanticsNodes().isNotEmpty()
            }

            // First add flow: navigate to CONFIRM and save.
            navigateToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()

            // Second add flow in the same session: navigate to CONFIRM again and verify dropdown menu is visible.
            navigateToCatalogConfirm()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
            capture("second_add_confirm_menu_visible")
        }
    }

    @Test
    fun learningSaveFliesPreviewCardDirectlyBackToHomeList() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        app.learnerManager.setForceMockMode(true)
        val existing = RemoteProfile(
            id = "seed_tv_learning_flight",
            name = "书房电视",
            category = DeviceCategory.TV,
            room = "书房"
        )
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(existing)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(existing.name).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = ViewModelProvider(activity)[RemoteListViewModel::class.java]
            }
            compose.runOnIdle {
                homeVm.selectCategory(DeviceCategory.TV)
                homeVm.selectRoom("书房")
            }
            compose.waitForIdle()

            // Open learning wizard from Home FAB menu.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_learn_remote)).performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_category_fan)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_category_fan)).performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_record_signal)).fetchSemanticsNodes().isNotEmpty()
            }

            // Record one key and finish early into REVIEW.
            compose.onNodeWithText(app.getString(R.string.screen_record_signal)).performClick()
            compose.waitForIdle()
            app.learnerManager.mockLearner.triggerManualSignal(
                org.qinyan.rimoat.hardware.IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))
            )
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_confirm_continue)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.learning_skip_remaining)).performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_edit_name)).fetchSemanticsNodes().isNotEmpty()
            }

            // Edit name inline and save; card should fly directly onto Home list (not RemoteControl).
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("学习落地风扇")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
                val ioDeadline = System.currentTimeMillis() + 10_000L
                while (
                    app.repository.remotes.value.none { it.name == "学习落地风扇" } ||
                    homeVm.filteredRemotes.value.none { it.name == "学习落地风扇" }
                ) {
                    if (System.currentTimeMillis() > ioDeadline) {
                        throw AssertionError("Timed out waiting for learned remote to enter filteredRemotes")
                    }
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.waitForIdle()
                    Thread.sleep(10)
                }
                val overlayDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty()) {
                    if (System.currentTimeMillis() > overlayDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to appear after learning save")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                compose.mainClock.advanceTimeBy(80)
                compose.waitForIdle()
                assertEquals(null, homeVm.selectedCategory.value)
                assertEquals(null, homeVm.selectedRoom.value)
                compose.onNodeWithTag("shared_flight_card_overlay").assertIsDisplayed()
                capture("learning_midflight")

                val landingDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isNotEmpty()) {
                    if (System.currentTimeMillis() > landingDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to complete learning flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
                compose.onNodeWithTag("home_results").assertIsDisplayed()
                compose.onNodeWithText("学习落地风扇").assertIsDisplayed()
                capture("learning_landed_highlight")
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test
    fun emptyHomeSaveFirstRemoteFliesDirectlyToFinalSlotWithoutFilterShiftOrJump() {
        app.themePreferences.setColorMode(AppColorMode.DARK)
        runBlocking { app.repository.awaitLoaded() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes)).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = ViewModelProvider(activity)[RemoteListViewModel::class.java]
            }

            navigateFromEmptyHomeToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("首台客厅电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
                val ioDeadline = System.currentTimeMillis() + 10_000L
                while (
                    app.repository.remotes.value.none { it.name == "首台客厅电视" } ||
                    homeVm.filteredRemotes.value.none { it.name == "首台客厅电视" }
                ) {
                    if (System.currentTimeMillis() > ioDeadline) {
                        throw AssertionError("Timed out waiting for first saved remote to enter filteredRemotes")
                    }
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.waitForIdle()
                    Thread.sleep(10)
                }
                val overlayDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty()) {
                    if (System.currentTimeMillis() > overlayDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to appear after saving first remote")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                // Wait until home_filters is mounted on the incoming home screen, then verify it starts at full height.
                val filterDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("home_filters", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
                    if (System.currentTimeMillis() > filterDeadline) {
                        throw AssertionError("Expected home_filters to be mounted immediately for first remote flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                val filtersHeightAtFlightStart = compose.onAllNodesWithTag("home_filters", useUnmergedTree = true)
                    .onFirst().fetchSemanticsNode().boundsInRoot.height
                assertEquals(
                    "Empty state must not flash behind card flight when saving first remote",
                    0,
                    compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes), useUnmergedTree = true)
                        .fetchSemanticsNodes().size
                )

                compose.mainClock.advanceTimeBy(80)
                compose.waitForIdle()
                compose.onNodeWithTag("shared_flight_card_overlay").assertIsDisplayed()
                capture("empty_first_midflight")

                var lastOverlayBounds = compose.onNodeWithTag("shared_flight_card_overlay")
                    .fetchSemanticsNode().boundsInRoot
                val landingDeadline = System.currentTimeMillis() + 5_000L
                while (true) {
                    val nodes = compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes()
                    if (nodes.isEmpty()) break
                    lastOverlayBounds = nodes.first().boundsInRoot
                    if (System.currentTimeMillis() > landingDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to complete first-remote flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }

                val landedCardBounds = compose.onNodeWithText("首台客厅电视").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                val settledFiltersHeight = compose.onAllNodesWithTag("home_filters", useUnmergedTree = true)
                    .onFirst().fetchSemanticsNode().boundsInRoot.height
                assertEquals(
                    "home_filters should already be at full height when card flight begins",
                    settledFiltersHeight,
                    filtersHeightAtFlightStart,
                    1f
                )
                assertEquals("Overlay landing left should match card left", landedCardBounds.left, lastOverlayBounds.left, 2f)
                assertEquals("Overlay landing top should match card top", landedCardBounds.top, lastOverlayBounds.top, 2f)
                assertEquals("Overlay landing right should match card right", landedCardBounds.right, lastOverlayBounds.right, 2f)
                assertEquals("Overlay landing bottom should match card bottom", landedCardBounds.bottom, lastOverlayBounds.bottom, 2f)
                capture("empty_first_landed_highlight")
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeEmptyHomeSaveFirstRemoteFliesDirectlyToSecondaryPaneWithoutShift() {
        app.themePreferences.setColorMode(AppColorMode.DARK)
        runBlocking { app.repository.awaitLoaded() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes)).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = ViewModelProvider(activity)[RemoteListViewModel::class.java]
            }

            navigateFromEmptyHomeToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("横屏首台电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
                val ioDeadline = System.currentTimeMillis() + 10_000L
                while (
                    app.repository.remotes.value.none { it.name == "横屏首台电视" } ||
                    homeVm.filteredRemotes.value.none { it.name == "横屏首台电视" }
                ) {
                    if (System.currentTimeMillis() > ioDeadline) {
                        throw AssertionError("Timed out waiting for landscape first remote to enter filteredRemotes")
                    }
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    compose.waitForIdle()
                    Thread.sleep(10)
                }
                val overlayDeadline = System.currentTimeMillis() + 5_000L
                while (compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes().isEmpty()) {
                    if (System.currentTimeMillis() > overlayDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to appear in landscape first-remote flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                val paneDeadline = System.currentTimeMillis() + 5_000L
                while (
                    compose.onAllNodesWithTag("two_pane_primary", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() ||
                    compose.onAllNodesWithTag("two_pane_secondary", useUnmergedTree = true)
                        .fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.left.let { it == null || it <= 0f }
                ) {
                    if (System.currentTimeMillis() > paneDeadline) {
                        throw AssertionError("Expected two_pane_primary and placed two_pane_secondary in landscape first-remote flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }
                val secondaryBoundsAtFlightStart = compose.onAllNodesWithTag("two_pane_secondary", useUnmergedTree = true)
                    .onFirst().fetchSemanticsNode().boundsInRoot

                compose.mainClock.advanceTimeBy(80)
                compose.waitForIdle()
                compose.onNodeWithTag("shared_flight_card_overlay").assertIsDisplayed()
                capture("landscape_empty_first_midflight")

                var lastOverlayBounds = compose.onNodeWithTag("shared_flight_card_overlay")
                    .fetchSemanticsNode().boundsInRoot
                val landingDeadline = System.currentTimeMillis() + 5_000L
                while (true) {
                    val nodes = compose.onAllNodesWithTag("shared_flight_card_overlay").fetchSemanticsNodes()
                    if (nodes.isEmpty()) break
                    lastOverlayBounds = nodes.first().boundsInRoot
                    if (System.currentTimeMillis() > landingDeadline) {
                        throw AssertionError("Expected shared_flight_card_overlay to complete landscape first-remote flight")
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                }

                val landedCardBounds = compose.onNodeWithText("横屏首台电视").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                val settledSecondaryBounds = compose.onAllNodesWithTag("two_pane_secondary", useUnmergedTree = true)
                    .onFirst().fetchSemanticsNode().boundsInRoot
                assertEquals(
                    "Landscape secondary pane left should already be settled when flight begins",
                    settledSecondaryBounds.left,
                    secondaryBoundsAtFlightStart.left,
                    1f
                )
                assertEquals(
                    "Landscape secondary pane width should already be settled when flight begins",
                    settledSecondaryBounds.width,
                    secondaryBoundsAtFlightStart.width,
                    1f
                )
                assertEquals("Landscape overlay landing left should match card left", landedCardBounds.left, lastOverlayBounds.left, 2f)
                assertEquals("Landscape overlay landing top should match card top", landedCardBounds.top, lastOverlayBounds.top, 2f)
                assertEquals("Landscape overlay landing right should match card right", landedCardBounds.right, lastOverlayBounds.right, 2f)
                assertEquals("Landscape overlay landing bottom should match card bottom", landedCardBounds.bottom, lastOverlayBounds.bottom, 2f)
                capture("landscape_empty_first_landed_highlight")
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }
}
