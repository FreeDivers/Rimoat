package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.i18n.R
import android.app.Application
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
import androidx.compose.ui.test.assertIsEnabled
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
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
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
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.themePreferences
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.NAV_VIEW_MODEL_STORE_KEY
import org.qinyan.rimoat.navContentKey
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.PairingObservation
import org.qinyan.rimoat.ui.viewmodel.PairingResult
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

    @Test
    fun confirmShowsPartialMatchSummaryForValidInvalidAndUntestedKeysAndAllowsSave() {
        AppStrings.initialize(app)
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val model = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "索尼", "Sony", 1, "TV-1", 7)
        val power = RemoteButton("tv_power", "电源", builtinLabel = "POWER", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))
        val source = RemoteButton("tv_source", "信源", builtinLabel = "SOURCE", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 620))
        val up = RemoteButton("tv_up", "上", builtinLabel = "UP", key = ButtonKey.UP, rawPattern = listOf(9000, 4500, 640))
        val down = RemoteButton("tv_down", "下", builtinLabel = "DOWN", key = ButtonKey.DOWN, rawPattern = listOf(9000, 4500, 650))
        val left = RemoteButton("tv_left", "左", builtinLabel = "LEFT", key = ButtonKey.LEFT, rawPattern = listOf(9000, 4500, 660))
        val right = RemoteButton("tv_right", "右", builtinLabel = "RIGHT", key = ButtonKey.RIGHT, rawPattern = listOf(9000, 4500, 670))
        val ok = RemoteButton("tv_ok", "OK", builtinLabel = "OK", key = ButtonKey.OK, rawPattern = listOf(9000, 4500, 680))
        val state = AddRemoteUiState(
            step = AddRemoteStep.CONFIRM,
            selectedCategory = tvCategory,
            remotes = listOf(model),
            primaryTestKey = power,
            secondaryTestKey = source,
            allPreviewButtons = listOf(power, source, up, down, left, right, ok),
            customRemoteName = "客厅索尼电视",
            room = "客厅",
            verifiedFunctions = setOf(power.id),
            observations = mapOf(
                power.id to PairingObservation(
                    fingerprint = "",
                    result = PairingResult.VALID,
                    sent = true,
                    signalVersion = power.signalVersion()
                ),
                source.id to PairingObservation(
                    fingerprint = "",
                    result = PairingResult.INVALID,
                    sent = true,
                    signalVersion = source.signalVersion()
                )
            )
        )
        var saves = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        ConfirmRemoteView(state = state, onNameChange = {}, onSave = { saves++ })
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("confirm_match_summary_card").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.match_summary_title)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.match_summary_verified_count, 1)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.match_summary_invalid_count, 1)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.match_summary_untested_count, 5)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.match_summary_invalid_keys, "信源")).assertIsDisplayed()
        capture("partial_match_summary_light")

        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
        assertEquals(1, saves)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun confirmPartialMatchSummaryNarrowDarkLargeTextStaysScrollableAndSaveable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val model = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "索尼", "Sony", 1, "TV-1", 7)
        val power = RemoteButton("tv_power", "电源", builtinLabel = "POWER", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))
        val source = RemoteButton("tv_source", "信源", builtinLabel = "SOURCE", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 620))
        val up = RemoteButton("tv_up", "上", builtinLabel = "UP", key = ButtonKey.UP, rawPattern = listOf(9000, 4500, 640))
        val down = RemoteButton("tv_down", "下", builtinLabel = "DOWN", key = ButtonKey.DOWN, rawPattern = listOf(9000, 4500, 650))
        val left = RemoteButton("tv_left", "左", builtinLabel = "LEFT", key = ButtonKey.LEFT, rawPattern = listOf(9000, 4500, 660))
        val right = RemoteButton("tv_right", "右", builtinLabel = "RIGHT", key = ButtonKey.RIGHT, rawPattern = listOf(9000, 4500, 670))
        val ok = RemoteButton("tv_ok", "OK", builtinLabel = "OK", key = ButtonKey.OK, rawPattern = listOf(9000, 4500, 680))
        val state = AddRemoteUiState(
            step = AddRemoteStep.CONFIRM,
            selectedCategory = tvCategory,
            remotes = listOf(model),
            primaryTestKey = power,
            secondaryTestKey = source,
            allPreviewButtons = listOf(power, source, up, down, left, right, ok),
            customRemoteName = "客厅索尼电视",
            verifiedFunctions = setOf(power.id),
            observations = mapOf(
                power.id to PairingObservation(
                    fingerprint = "",
                    result = PairingResult.VALID,
                    sent = true,
                    signalVersion = power.signalVersion()
                ),
                source.id to PairingObservation(
                    fingerprint = "",
                    result = PairingResult.INVALID,
                    sent = true,
                    signalVersion = source.signalVersion()
                )
            )
        )
        var saves = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        ConfirmRemoteView(state = state, onNameChange = {}, onSave = { saves++ })
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("confirm_match_summary_card").performScrollTo().assertIsDisplayed()
        capture("partial_match_summary_narrow_dark_large")
        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
        assertEquals(1, saves)
    }

    @Test
    fun codeMatchingWizardShowsAutoSkipHintUndoAndAutoSweepToggle() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitter = IrTransmitterManager(app, scope)
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "索尼", "Sony", "suoni", 3)
        val models = listOf(
            IrRemoteModel("tv_1", 1, "电视", 1, "索尼", "Sony", 1, "方案1", 2),
            IrRemoteModel("tv_2", 1, "电视", 1, "索尼", "Sony", 2, "方案2", 2),
            IrRemoteModel("tv_3", 1, "电视", 1, "索尼", "Sony", 3, "方案3", 2)
        )
        fun buttonsFor(id: String) = listOf(
            RemoteButton(
                id = "${id}_power",
                label = "电源",
                key = ButtonKey.POWER,
                iconName = "power",
                rawPattern = listOf(9000, 4500, if (id == "tv_3") 620 else 560)
            ),
            RemoteButton(
                id = "${id}_mute",
                label = "静音",
                key = ButtonKey.MUTE,
                iconName = "mute",
                rawPattern = listOf(9000, 4500, 580)
            )
        )
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = buttonsFor(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = customName ?: model.modelName,
                category = DeviceCategory.TV,
                buttons = buttonsFor(model.remoteId)
            )
        }
        val store = ViewModelStore()
        val vm = AddRemoteViewModel(
            irDbRepository = catalog,
            remoteRepository = repository,
            transmitterManager = transmitter,
            initialBrand = brand,
            autoSweepIntervalMs = 5_000L
        ) { _, _ -> Result.success(TransmissionReceipt(simulated = false)) }.also { store.put("wizard_ux", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_auto_sweep_toggle").assertIsDisplayed().assertIsEnabled()
            compose.onAllNodesWithTag("pairing_undo_feedback_button").assertCountEquals(0)
            compose.onAllNodesWithTag("pairing_auto_advance_hint").assertCountEquals(0)

            // 1. Test Power -> No response -> skips BOTH tv_1 and tv_2 (equivalent signal) -> lands on tv_3 with hint + Undo.
            val powerLabel = localizedButtonLabel(buttonsFor("tv_1").first(), app)
            compose.onNodeWithContentDescription(powerLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_auto_advance_hint").assertIsDisplayed()
            compose.onNodeWithText(
                app.resources.getQuantityString(R.plurals.pairing_auto_advanced_notice, 2, 2)
            ).assertIsDisplayed()
            compose.onNodeWithTag("pairing_undo_feedback_button").assertIsDisplayed().assertIsEnabled()
            capture("pairing_auto_skip_undo")

            // 2. Tap Undo -> restores all 3 candidates and returns cleanly to tv_1.
            compose.onNodeWithTag("pairing_undo_feedback_button").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_1" && !vm.uiState.value.canUndoFeedback
            }
            compose.waitForIdle()
            assertEquals(setOf("tv_1", "tv_2", "tv_3"), vm.uiState.value.activeCandidateIds)
            compose.onAllNodesWithTag("pairing_auto_advance_hint").assertCountEquals(0)
            compose.onAllNodesWithTag("pairing_undo_feedback_button").assertCountEquals(0)

            // Pause preserves the pending response and offers to resume with the next signal.
            compose.onNodeWithTag("pairing_auto_sweep_toggle").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.isAutoSweeping && vm.uiState.value.canConfirmTest
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_auto_sweep_hint").assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.pairing_action_stop_auto_sweep)).assertIsDisplayed()
            capture("pairing_auto_sweep_active")

            compose.onNodeWithTag("pairing_auto_sweep_toggle").performClick()
            compose.waitForIdle()
            assertFalse(vm.uiState.value.isAutoSweeping)
            compose.onAllNodesWithTag("pairing_auto_sweep_hint").assertCountEquals(0)
            compose.onNodeWithText(app.getString(R.string.pairing_action_resume_sweep)).assertIsDisplayed()
            assertTrue(vm.uiState.value.canConfirmTest)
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
                "src/test/screenshots/confirm_direct_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun pressBack(scenario: ActivityScenario<MainActivity>) {
        compose.runOnUiThread {
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
    }

    private fun awaitControlPanel(name: String) {
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithContentDescription(app.getString(R.string.control_more_options))
                    .fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitHomeResult(home: RemoteListViewModel, name: String) {
        // ResultEffect is delivered when the home entry re-enters composition.
        compose.waitUntil(10_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isNotEmpty() &&
                app.repository.remotes.value.any { it.name == name } &&
                home.filteredRemotes.value.any { it.name == name } &&
                compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun MainActivity.homeViewModel(): RemoteListViewModel {
        val stores = ViewModelStoreProvider(viewModelStore, NAV_VIEW_MODEL_STORE_KEY)
        val owner = stores.getOrCreateOwner(AppScreen.RemoteList.navContentKey())
        return ViewModelProvider(owner)[RemoteListViewModel::class.java]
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
    fun saveOpensRemoteControlDirectlyAndBackClearsConflictingHomeFilters() {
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
                homeVm = activity.homeViewModel()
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

            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitControlPanel("全新客厅电视")
            compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
            compose.onNodeWithText("全新客厅电视").assertIsDisplayed()
            capture("paired_control_panel")

            // Pressing Back from the newly opened RemoteControl returns directly to RemoteList with filters cleared.
            pressBack(scenario)
            awaitHomeResult(homeVm, "全新客厅电视")
            compose.waitForIdle()
            assertEquals("", homeVm.searchQuery.value)
            assertEquals(null, homeVm.selectedCategory.value)
            assertEquals(null, homeVm.selectedRoom.value)
            compose.onNodeWithText("全新客厅电视").assertIsDisplayed()
            capture("paired_back_home")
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
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(seed.name).fetchSemanticsNodes().isNotEmpty()
            }

            // First add flow: navigate to CONFIRM, save -> opens RemoteControl -> navigate Back to Home.
            navigateToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription(app.getString(R.string.control_more_options))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            pressBack(scenario)
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_results").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            // Second add flow in the same session: navigate to CONFIRM again and verify edit rows are visible.
            navigateToCatalogConfirm()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
            capture("second_add_confirm_menu_visible")
        }
    }

    @Test
    fun learningSaveOpensRemoteControlDirectlyAndBackReturnsToHomeList() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        app.themePreferences.setSuppressRotationPrompt(true)
        app.learnerManager.setForceMockMode(false)
        val existing = RemoteProfile(
            id = "seed_tv_learning_direct",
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
                homeVm = activity.homeViewModel()
            }
            compose.runOnIdle {
                homeVm.selectCategory(DeviceCategory.TV)
                homeVm.selectRoom("书房")
            }
            compose.waitForIdle()

            // Attach physical receiver before opening learning wizard so the FAB item is enabled.
            app.learnerManager.attachTestReceiver(
                org.qinyan.rimoat.hardware.IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))
            )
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
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_confirm_continue)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("learning_finish_early_button").performClick()
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_edit_name)).fetchSemanticsNodes().isNotEmpty()
            }

            // Edit name inline and save; should land directly on RemoteControl without flight overlay.
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("学习落地风扇")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            awaitControlPanel("学习落地风扇")
            compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
            compose.onNodeWithText("学习落地风扇").assertIsDisplayed()
            capture("learning_control_panel")

            pressBack(scenario)
            awaitHomeResult(homeVm, "学习落地风扇")
            compose.waitForIdle()
            assertEquals(null, homeVm.selectedCategory.value)
            assertEquals(null, homeVm.selectedRoom.value)
            compose.onNodeWithText("学习落地风扇").assertIsDisplayed()
            capture("learning_back_home")
        }
    }

    @Test
    fun emptyHomeSaveFirstRemoteOpensRemoteControlDirectlyInDarkTheme() {
        app.themePreferences.setColorMode(AppColorMode.DARK)
        runBlocking { app.repository.awaitLoaded() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes)).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = activity.homeViewModel()
            }

            navigateFromEmptyHomeToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("首台客厅电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitControlPanel("首台客厅电视")
            compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
            capture("empty_first_control_dark")

            pressBack(scenario)
            awaitHomeResult(homeVm, "首台客厅电视")
            compose.waitForIdle()
            compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes)).assertCountEquals(0)
            capture("empty_first_back_home_dark")
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeEmptyHomeSaveFirstRemoteOpensRemoteControlDirectly() {
        app.themePreferences.setColorMode(AppColorMode.DARK)
        runBlocking { app.repository.awaitLoaded() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_no_saved_remotes)).fetchSemanticsNodes().isNotEmpty()
            }
            lateinit var homeVm: RemoteListViewModel
            scenario.onActivity { activity ->
                homeVm = activity.homeViewModel()
            }

            navigateFromEmptyHomeToCatalogConfirm()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("横屏首台电视")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()

            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitControlPanel("横屏首台电视")
            compose.onAllNodesWithTag("shared_flight_card_overlay").assertCountEquals(0)
            capture("landscape_first_control_dark")

            pressBack(scenario)
            awaitHomeResult(homeVm, "横屏首台电视")
            compose.waitForIdle()
            compose.onNodeWithText("横屏首台电视").assertIsDisplayed()
            capture("landscape_first_back_home_dark")
        }
    }
}
