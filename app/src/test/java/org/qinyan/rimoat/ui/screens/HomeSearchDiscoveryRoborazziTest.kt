package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import java.util.Locale
import kotlin.math.abs
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.hardware.ControllerTestUsbManagerShadow
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.learning.KeyLearnStatus
import org.qinyan.rimoat.ui.learning.WizardStep
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = Application::class,
    shadows = [ControllerTestUsbManagerShadow::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeSearchDiscoveryRoborazziTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val learners = mutableListOf<IrLearnerManager>()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private class FakeIrLearner(
        override val type: LearnerType,
        available: Boolean = true
    ) : IrLearner {
        private val _available = MutableStateFlow(available)
        override val isAvailable: StateFlow<Boolean> = _available
        override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
        fun setAvailable(value: Boolean) {
            _available.value = value
        }
        override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> =
            Result.success(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        override fun cancel() {}
    }

    private fun fakeTiqiaaDevice(
        deviceName: String = "/dev/bus/usb/001/001",
        productName: String = "Tiqiaa IR"
    ): UsbDevice = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
        ReflectionHelpers.setField(dev, "mName", deviceName)
        ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
        ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
        ReflectionHelpers.setField(dev, "mProductName", productName)
    }

    @After
    fun cleanup() {
        RuntimeEnvironment.setFontScale(1f)
        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        Shadow.extract<ControllerTestUsbManagerShadow>(usbManager).reset()
        learners.forEach { it.unregisterReceiver() }
        learners.clear()
        managers.forEach { it.release() }
        managers.clear()
        runBlocking { job.cancelAndJoin() }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/home_search_discovery_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun captureFilterChipsGroupedResultsRoomSubViewAndPopularBrands() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val dynamicReceiver = FakeIrLearner(LearnerType.HUAWEI_OEM, available = false)
        val learnerManager = IrLearnerManager(app, scope) { dynamicReceiver }.also { learners += it }
        val popularBrands = listOf(
            IrBrand(483, "小米", "Xiaomi", "xiaomi", 25),
            IrBrand(25, "格力", "Gree", "geli", 13),
            IrBrand(40, "美的", "Midea", "meidi", 24),
            IrBrand(59, "索尼", "Sony", "suoni", 158),
            IrBrand(48, "松下", "Panasonic", "songxia", 76)
        )
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            loadBrands = { ids -> popularBrands.filter { it.brandIdx in ids }.associateBy { it.brandIdx } },
            searchCatalogBrands = { query, _ ->
                popularBrands.filter {
                    it.nameCn.contains(query, ignoreCase = true) ||
                        it.nameEn.contains(query, ignoreCase = true) ||
                        it.pinyin.contains(query, ignoreCase = true)
                }
            },
            loadPopularBrands = { popularBrands },
            brandSearchDebounceMs = 0L,
            learnerManager = learnerManager
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)
        var clickedBrand: IrBrand? = null
        var learnClickedBrand: IrBrand? = null
        var manageRoomsClicks = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onBrandClick = { clickedBrand = it },
                    onLearnBrandClick = { learnClickedBrand = it },
                    onManageRoomsClick = { manageRoomsClicks++ },
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }

        // 1. Expand search bar (empty query -> FilterChips + all remotes).
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed()
        capture("chips_empty_query")

        // 2. Search "格力" -> shows Remotes section + Brands section.
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("格力")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value == "格力" &&
                homeVm.searchResults.value.size == 1 &&
                homeVm.brandSearchResults.value.size == 1
        }
        compose.onAllNodesWithContentDescription(app.getString(R.string.control_more_options)).assertCountEquals(1)
        capture("grouped_results")

        // 3. Clear query & tap Rooms chip -> shows all rooms including empty room ("书房").
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithText("书房").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.search_room_empty_short)).assertIsDisplayed()
        capture("rooms_chip")

        // 4. Tap "客厅" -> enters room sub-view with "管理房间" button.
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == "客厅" && homeVm.activeRoomRemotes.value.size == 2
        }
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview")

        // Return from room sub-view, switch to Brands chip -> shows popular brands.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == null
        }
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        capture("brands_chip")

        // Open MoreVert overflow menu on the first brand row (Xiaomi, 483) without learning hardware:
        // "Match remote" is enabled while "Learn remote" is disabled with SensorsOff & reason custom action.
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        val reasonActionLabel = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonActionLabel } == true
        }
        val noReceiverMsg = app.getString(R.string.home_learn_unavailable_no_receiver)
        val moreDesc = app.getString(R.string.control_more_options)
        compose.onAllNodesWithContentDescription(moreDesc)[0].assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed().assertIsEnabled()
        val disabledLearnItem = compose.onNodeWithTag("home_search_brand_learn_remote")
        disabledLearnItem.assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction)
        capture("brand_overflow_menu_disabled")

        // Tapping disabled "Learn remote" twice keeps menu open without navigating; 3rd tap shows snackbar inside search overlay.
        disabledLearnItem.performClick()
        compose.waitForIdle()
        disabledLearnItem.assertIsDisplayed()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)
        disabledLearnItem.performClick()
        compose.waitForIdle()
        disabledLearnItem.assertIsDisplayed()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)
        disabledLearnItem.performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(
                hasText(noReceiverMsg) and hasAnyAncestor(hasTestTag("home_search_snackbar_host"))
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(null, learnClickedBrand)
        compose.onNode(
            hasText(noReceiverMsg) and hasAnyAncestor(isDialog()) and hasAnyAncestor(hasTestTag("home_search_snackbar_host"))
        ).assertIsDisplayed()
        capture("brand_overflow_disabled_hint")
        compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
        compose.waitForIdle()

        // Enable learning receiver hardware -> "Learn remote" becomes enabled and navigates on click.
        dynamicReceiver.setAvailable(true)
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.homeHardwareState.value.receive is HomeReceiveCapability.Ready
        }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(moreDesc)[0].assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_search_brand_learn_remote").assertIsDisplayed().assertIsEnabled()
        capture("brand_overflow_menu")

        // Tap "Learn remote" in menu -> invokes onLearnBrandClick and clears search filters on collapse.
        compose.onNodeWithTag("home_search_brand_learn_remote").performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(483, learnClickedBrand?.brandIdx)
        assertEquals(null, clickedBrand)

        // Re-open search, re-select Brands chip, open menu for Gree (second brand row, 25), tap "Match remote".
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        compose.onAllNodesWithContentDescription(moreDesc)[1].assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(25, clickedBrand?.brandIdx)

        // Re-open search, re-select Brands chip, tap brand row directly -> invokes onBrandClick.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        compose.onNodeWithText("小米").performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(483, clickedBrand?.brandIdx)
        assertEquals(0, manageRoomsClicks)
    }

    @Test
    fun roomSubViewSyncsWhenRoomRenamedOrDeleted() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val roomVm = RoomViewModel(repository, homeVm::onRoomEdited)
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }

        // Expand search, switch to Rooms chip, and open "客厅" room sub-view.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == "客厅" && homeVm.activeRoomRemotes.value.size == 2
        }
        compose.onNode(hasText("客厅") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("客厅电视") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview_before_edit")

        // Rename "客厅" -> "起居室" via RoomViewModel callback; sub-view updates to new room name and keeps remotes.
        var renamed = false
        roomVm.editRoom("客厅", "起居室") { renamed = true }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            renamed && homeVm.activeSearchRoom.value == "起居室" &&
                homeVm.activeRoomRemotes.value.size == 2 &&
                homeVm.activeRoomRemotes.value.all { it.room == "起居室" }
        }
        compose.waitForIdle()
        compose.onNode(hasText("起居室") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("客厅电视") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview_after_rename")

        // Delete "起居室" via RoomViewModel callback; activeSearchRoom resets to null and exits to search results.
        var deleted = false
        roomVm.editRoom("起居室", null) { deleted = true }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            deleted && homeVm.activeSearchRoom.value == null &&
                homeVm.roomSearchResults.value.map { it.name } == listOf("书房")
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed()
        compose.onNode(hasText("书房") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onAllNodes(hasText("起居室") and hasAnyAncestor(isDialog())).assertCountEquals(0)
        capture("room_subview_after_delete")
    }

    @Test
    fun prefilledBrandWizardShowsNormalAndOtherTitlesAndSavesBrandIdx() {
        AppStrings.initialize(app)
        ThemePreferences(app).setSuppressRotationPrompt(true)
        val sony = IrBrand(59, "索尼", "Sony", "suoni", 158)
        val otherBrand = IrBrand(0, "其他", "Other", "qita", 10)
        val learnerManager = IrLearnerManager(context = null).apply {
            mockLearner.setSimulatedDelayMs(0L)
        }
        val store = ViewModelStore()
        val normalVm = CustomRemoteWizardViewModel(
            learnerManager = learnerManager,
            initialBrand = sony
        ).also { store.put("normal", it) }
        val otherVm = CustomRemoteWizardViewModel(
            learnerManager = learnerManager,
            initialBrand = otherBrand
        ).also { store.put("other", it) }

        var activeVm by mutableStateOf(normalVm)
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CustomRemoteWizardScreen(
                        viewModel = activeVm,
                        onBack = {},
                        onRemoteCreated = {}
                    )
                }
            }
            compose.waitForIdle()

            // Normal brand: Step 1 title uses screen_choose_brand_category_for, no default selection, silent exit ready.
            compose.onNodeWithText(app.getString(R.string.screen_choose_brand_category_for, "索尼")).assertIsDisplayed()
            compose.onAllNodes(isSelected()).assertCountEquals(0)
            assertFalse(normalVm.uiState.value.hasDraftProgress)
            capture("wizard_prefilled_brand_setup")

            // Learn one key and verify Step 3 review prefills brand and writes brandIdx on save.
            normalVm.selectApplianceTypeAndStart(ApplianceType.TV)
            val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))
            learnerManager.attachTestReceiver(signal)
            normalVm.startLearningCurrentKey()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                normalVm.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED
            }
            normalVm.confirmCurrentKey()
            normalVm.finishEarly()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                normalVm.uiState.value.step == WizardStep.REVIEW
            }
            compose.onNodeWithText("索尼 电视").assertIsDisplayed()
            compose.onNodeWithContentDescription("索尼").assertIsDisplayed()
            normalVm.setRemoteName("客厅索尼电视")
            var saved: RemoteProfile? = null
            normalVm.saveRemote { saved = it }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                saved != null
            }
            assertEquals("索尼", saved?.brand)
            assertEquals(59, saved?.brandIdx)

            // "Other" brand: Step 1 title uses screen_choose_other_brand_category, silent exit ready.
            activeVm = otherVm
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_choose_other_brand_category)).assertIsDisplayed()
            compose.onAllNodes(isSelected()).assertCountEquals(0)
            assertFalse(otherVm.uiState.value.hasDraftProgress)
            capture("wizard_prefilled_other_brand_setup")
        } finally {
            learnerManager.cancel()
            store.clear()
        }
    }

    @Test
    fun darkSearchFilterChipsToggleAndKeepContrast() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_rooms").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_brands").assertIsNotSelected()

        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithTag("home_search_chip_rooms").assertIsSelected()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_brands").assertIsNotSelected()
        capture("dark_chips")
    }

    @Test
    fun applianceTypeFilterMenuAndSearchIsolateSubtypesRestoreFocusAndPreserveNames() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val stb = RemoteProfile(
            id = "stb_1",
            name = "客厅盒子",
            brand = "小米",
            brandIdx = 483,
            room = "客厅",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX
        )
        val tv = RemoteProfile(
            id = "tv_1",
            name = "客厅电视",
            brand = "索尼",
            brandIdx = 59,
            room = "客厅",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV
        )
        val cam = RemoteProfile(
            id = "cam_1",
            name = "书房快门",
            brand = "佳能",
            room = "书房",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.CAMERA,
            isFavorite = true
        )
        val emptyCustom = RemoteProfile(
            id = "custom_1",
            name = "书房万能",
            room = "书房",
            category = DeviceCategory.CUSTOM,
            applianceType = null
        )
        listOf(stb, tv, cam, emptyCustom).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 4
        }

        // 1. Home cascading menu exposes ONLY actually added appliance types, flat without icons.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_category_all").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_tv").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_stb").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_cam").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_custom").assertIsDisplayed()
        compose.onAllNodesWithTag("home_filter_appliance_air").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_fan").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_pjt").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_amp").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_dvd").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_ipt").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_box").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_light").assertCountEquals(0)
        val tvLabelLeft = compose.onNode(
            hasText(app.getString(R.string.screen_category_tv)) and hasAnyAncestor(hasTestTag("home_filter_appliance_tv")),
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot.left
        val stbLabelLeft = compose.onNode(
            hasText(app.getString(R.string.screen_category_set_top_box)) and hasAnyAncestor(hasTestTag("home_filter_appliance_stb")),
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Expected flat icon-free alignment between TV and STB filter items (tvLeft=$tvLabelLeft, stbLeft=$stbLabelLeft)",
            abs(tvLabelLeft - stbLabelLeft) <= 1f
        )
        capture("appliance_filter_menu")

        // Select SET_TOP_BOX -> isolates from same-room TV and shows clean subtitle without U+00B7.
        compose.onNodeWithTag("home_filter_appliance_stb").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.map { it.id } == listOf("stb_1")
        }
        compose.onNodeWithText("客厅盒子").assertIsDisplayed()
        compose.onNodeWithText("客厅电视").assertDoesNotExist()
        val expectedTypeSubtitle = app.getString(
            R.string.home_subtitle_filtered,
            app.getString(R.string.screen_category_set_top_box),
            app.getString(R.string.screen_remote_count, 1)
        )
        assertFalse(expectedTypeSubtitle.contains('\u00B7'))
        compose.onNodeWithText(expectedTypeSubtitle).assertIsDisplayed()

        // Add room scope "客厅" -> still keeps ONLY "客厅盒子" and excludes same-room "客厅电视".
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_room").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.selectedRoom.value == "客厅" && homeVm.filteredRemotes.value.map { it.id } == listOf("stb_1")
        }
        val expectedRoomTypeSubtitle = app.getString(
            R.string.home_subtitle_filtered,
            app.getString(R.string.home_subtitle_filtered, "客厅", app.getString(R.string.screen_category_set_top_box)),
            app.getString(R.string.screen_remote_count, 1)
        )
        assertFalse(expectedRoomTypeSubtitle.contains('\u00B7'))
        compose.onNodeWithText(expectedRoomTypeSubtitle).assertIsDisplayed()
        capture("appliance_filtered_home")

        // Reset via cascading menu clears room, category, and specific appliance type.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_reset_item").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.selectedRoom.value == null &&
                homeVm.selectedCategory.value == null &&
                homeVm.selectedApplianceType.value == null &&
                homeVm.filteredRemotes.value.size == 4
        }

        // 2. Full-screen search: chips only keep Remotes, Rooms, and Brands (no appliance type chips),
        // while typing "机顶盒" or "客厅盒子" still hits once and excludes same-room TV.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsDisplayed()
        compose.onNodeWithTag("home_search_chip_rooms").assertIsDisplayed()
        compose.onNodeWithTag("home_search_chip_brands").assertIsDisplayed()
        compose.onAllNodesWithTag("home_search_chip_appliance_stb").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_chip_appliance_cam").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_chip_appliance_box").assertCountEquals(0)

        compose.onNodeWithTag("home_search_expanded_input").performTextInput("机顶盒")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchResults.value.map { it.id } == listOf("stb_1")
        }
        compose.onAllNodes(hasText("客厅盒子") and hasAnyAncestor(hasTestTag("home_search_results"))).assertCountEquals(1)
        compose.onAllNodes(hasText("客厅电视") and hasAnyAncestor(hasTestTag("home_search_results"))).assertCountEquals(0)
        capture("search_query_set_top_box")

        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("客厅盒子")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchResults.value.map { it.id } == listOf("stb_1")
        }
        compose.onAllNodes(hasText("客厅盒子") and hasAnyAncestor(hasTestTag("home_search_results"))).assertCountEquals(1)

        // Clear query and select the Remotes scope chip; only the three core chips are shown.
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.selectedSearchFilters.value == setOf(org.qinyan.rimoat.ui.viewmodel.HomeSearchFilter.REMOTES) &&
                homeVm.searchResults.value.size == 4
        }
        compose.onNodeWithTag("home_search_chip_remotes").assertIsSelected()
        capture("search_chip_set_top_box")

        // Close search via back button -> clears query & chips, restores focus cleanly, preserves saved names.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value.isEmpty() &&
                homeVm.selectedSearchFilters.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
        assertEquals("客厅盒子", repository.remotes.value.first { it.id == "stb_1" }.name)
    }

    @Test
    fun applianceSearchUpdatesDynamicallyOnLocaleChangeWithoutMutatingNames() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val stb = RemoteProfile(
            id = "stb_1",
            name = "客厅盒子",
            room = "客厅",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX
        )
        val cam = RemoteProfile(
            id = "cam_1",
            name = "书房快门",
            room = "书房",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.CAMERA
        )
        listOf(stb, cam).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)
        var currentLocale by mutableStateOf(Locale.forLanguageTag("zh-CN"))

        compose.setContent {
            val activity = compose.activity
            val localizedConfig = Configuration(app.resources.configuration).apply {
                setLocale(currentLocale)
            }
            val localizedContext = app.createConfigurationContext(localizedConfig)
            CompositionLocalProvider(
                LocalConfiguration provides localizedConfig,
                LocalContext provides localizedContext,
                LocalResources provides localizedContext.resources,
                LocalActivityResultRegistryOwner provides activity,
                LocalOnBackPressedDispatcherOwner provides activity
            ) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = homeVm,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        backupViewModel = backupVm
                    )
                }
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 2
        }

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("机顶盒")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchResults.value.map { it.id } == listOf("stb_1")
        }

        // Switch live locale to English: Chinese type label stops matching, English label matches,
        // and search chips stay restricted to Remotes, Rooms, and Brands.
        compose.runOnIdle { currentLocale = Locale.ENGLISH }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value == "机顶盒" && homeVm.searchResults.value.isEmpty()
        }
        compose.onNode(hasText("Remotes") and hasAnyAncestor(hasTestTag("home_search_filter_chips"))).assertIsDisplayed()
        compose.onNode(hasText("Rooms") and hasAnyAncestor(hasTestTag("home_search_filter_chips"))).assertIsDisplayed()
        compose.onNode(hasText("Brands") and hasAnyAncestor(hasTestTag("home_search_filter_chips"))).assertIsDisplayed()
        compose.onAllNodes(hasText("Set-top box") and hasAnyAncestor(hasTestTag("home_search_filter_chips"))).assertCountEquals(0)
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("Set-top box")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchResults.value.map { it.id } == listOf("stb_1")
        }
        compose.onAllNodes(hasText("客厅盒子") and hasAnyAncestor(hasTestTag("home_search_results"))).assertCountEquals(1)

        // Close search via localized Back button.
        val englishContext = app.createConfigurationContext(
            Configuration(app.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        compose.onNodeWithContentDescription(englishContext.getString(R.string.screen_back)).performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value.isEmpty() && homeVm.selectedSearchFilters.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
        assertEquals("客厅盒子", repository.remotes.value.first { it.id == "stb_1" }.name)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w360dp-h800dp-port-mdpi")
    fun largeFont200ApplianceFilterMenuAndSearchChipsRemainReadableAndClickable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val profiles = listOf(
            RemoteProfile("stb_1", "客厅盒子", brand = "小米", room = "客厅", category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX),
            RemoteProfile("tv_1", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV, applianceType = ApplianceType.TV),
            RemoteProfile("box_1", "卧室盒子", brand = "当贝", room = "卧室", category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX),
            RemoteProfile("cam_1", "书房快门", brand = "佳能", room = "书房", category = DeviceCategory.CUSTOM, applianceType = ApplianceType.CAMERA, isFavorite = true)
        )
        profiles.forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 4
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)

        // Open cascading filter menu at 200% font scale: only added types appear, without icons.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_category_all").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_tv").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_stb").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_box").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("home_filter_appliance_cam").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithTag("home_filter_appliance_air").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_fan").assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_appliance_custom").assertCountEquals(0)
        capture("large_font_filter_menu")

        compose.onNodeWithTag("home_filter_appliance_stb").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.map { it.id } == listOf("stb_1")
        }
        compose.onNodeWithText("客厅盒子").assertIsDisplayed()

        // Reset filters and open full-screen search at 200% font scale: only Remotes/Rooms/Brands chips exist.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_reset_item").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.selectedApplianceType.value == null && homeVm.filteredRemotes.value.size == 4
        }

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_chip_appliance_box").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_chip_appliance_stb").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_chip_appliance_cam").assertCountEquals(0)
        compose.onNodeWithTag("home_search_chip_remotes").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.selectedSearchFilters.value == setOf(org.qinyan.rimoat.ui.viewmodel.HomeSearchFilter.REMOTES) &&
                homeVm.searchResults.value.size == 4
        }
        compose.onNodeWithTag("home_search_chip_remotes").assertIsSelected()
        compose.onNodeWithTag("home_search_chip_rooms").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("home_search_chip_brands").performScrollTo().assertIsDisplayed()
        capture("large_font_search_chips")

        assertTrue(homeVm.allRemotes.value.first { it.id == "stb_1" }.name == "客厅盒子")
    }

    @Test
    fun searchBrandLearnShowsUsbPermissionReasonInsideSearchOverlay() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        remotesDir.resolve("${tv.id}.json").writeText(Json.encodeToString(RemoteProfile.serializer(), tv))
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }

        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val shadowUsb = Shadow.extract<ControllerTestUsbManagerShadow>(usbManager)
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = false

        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val learnerManager = IrLearnerManager(app, scope).also { learners += it }
        val popularBrands = listOf(
            IrBrand(483, "小米", "Xiaomi", "xiaomi", 25),
            IrBrand(25, "格力", "Gree", "geli", 13)
        )
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            loadPopularBrands = { popularBrands },
            brandSearchDebounceMs = 0L,
            learnerManager = learnerManager
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)
        var learnClickedBrand: IrBrand? = null

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnBrandClick = { learnClickedBrand = it },
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 1 &&
                homeVm.homeHardwareState.value.receive == HomeReceiveCapability.UsbPermissionRequired
        }
        compose.waitForIdle()

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }

        val reasonActionLabel = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonActionLabel } == true
        }
        val usbPermMsg = app.getString(R.string.home_learn_unavailable_usb_permission_required)
        val moreDesc = app.getString(R.string.control_more_options)

        compose.onAllNodesWithContentDescription(moreDesc)[0].assertIsDisplayed().performClick()
        compose.waitForIdle()
        val learnNode = compose.onNodeWithTag("home_search_brand_learn_remote")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assert(hasReasonAction)
            .fetchSemanticsNode()

        // TalkBack custom action displays the USB-permission reason directly inside the search overlay.
        val reasonAction = learnNode.config[SemanticsActions.CustomActions].first { it.label == reasonActionLabel }
        compose.runOnIdle { assertTrue(reasonAction.action()) }
        compose.waitUntil(5_000) {
            compose.onAllNodes(
                hasText(usbPermMsg) and hasAnyAncestor(isDialog()) and hasAnyAncestor(hasTestTag("home_search_snackbar_host"))
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertNull(learnClickedBrand)
        compose.onNode(
            hasText(usbPermMsg) and hasAnyAncestor(isDialog()) and hasAnyAncestor(hasTestTag("home_search_snackbar_host"))
        ).assertIsDisplayed()
        capture("brand_overflow_usb_permission_hint")
    }
}
