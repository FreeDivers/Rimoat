package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.CatalogUpgrade
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.activePairingStageButton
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
class OpenIrdbCatalogRoborazziTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val stores = mutableListOf<ViewModelStore>()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        RuntimeEnvironment.setFontScale(1f)
        AppStrings.initialize(app)
        ThemePreferences(app).setSuppressRotationPrompt(true)
        app.getDatabasePath("catalog_v1.db").delete()
        app.getSharedPreferences("ir_db_meta", Application.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        stores.forEach { it.clear() }
        managers.forEach { it.release() }
        runBlocking { job.cancelAndJoin() }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/open_irdb_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun homeGlobalSearchHitsRealModelsAcrossLightDarkAndJumpsIntoWizard() {
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(
                RemoteProfile(
                    id = "living_tv",
                    name = "客厅电视",
                    brand = "索尼",
                    brandIdx = 59,
                    room = "客厅",
                    category = DeviceCategory.TV,
                    applianceType = ApplianceType.TV
                )
            )
        }
        val catalog = IrDatabaseRepository(app)
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val store = ViewModelStore().also { stores += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            loadBrands = catalog::getBrandsById,
            searchCatalogBrands = catalog::searchBrands,
            loadPopularBrands = catalog::getPopularBrands,
            brandSearchDebounceMs = 0L,
            searchCatalogModels = { query, limit -> catalog.searchModels(searchQuery = query, limit = limit) }
        ).also { store.put("home", it) }
        val backupVm = BackupViewModel(
            repository,
            BackupFileStore(app),
            ThemePreferences(app).isDynamicColorSupported
        ).also { store.put("backup", it) }

        var darkMode by mutableStateOf(false)
        var activePairingVm by mutableStateOf<AddRemoteViewModel?>(null)
        var clickedCatalogModel: IrRemoteModel? = null

        compose.setContent {
            IrRemoteTheme(darkTheme = darkMode, dynamicColor = false) {
                val pairingVm = activePairingVm
                if (pairingVm == null) {
                    RemoteListScreen(
                        viewModel = homeVm,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        onCatalogModelClick = { model ->
                            clickedCatalogModel = model
                            activePairingVm = AddRemoteViewModel(
                                irDbRepository = catalog,
                                remoteRepository = repository,
                                transmitterManager = manager,
                                initialBrand = model.toCatalogBrand(),
                                initialCategoryId = model.categoryId,
                                initialRemoteId = model.remoteId
                            ).also { store.put("pairing_${model.remoteId}", it) }
                        },
                        backupViewModel = backupVm
                    )
                } else {
                    AddRemoteScreen(
                        viewModel = pairingVm,
                        onBack = { activePairingVm = null },
                        onRemoteCreated = {}
                    )
                }
            }
        }

        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 1
        }

        // 1. Expand Home global search and query Dyson real model "HP10" in Light theme.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("HP10")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.catalogModelSearchResults.value.any { it.remoteId == "R_spec_purifier_12479_open_1" } &&
                homeVm.brandSearchResults.value.any { it.brandIdx == 12479 }
        }
        compose.onNodeWithText(app.getString(R.string.search_section_catalog_models)).assertIsDisplayed()
        compose.onNodeWithTag("home_search_catalog_model_R_spec_purifier_12479_open_1").assertIsDisplayed()
        compose.onNodeWithText("戴森 HotCool HP10").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_category_air_purifier)).assertIsDisplayed()
        assertTrue(homeVm.catalogModelSearchResults.value.none { it.modelName.contains("_型号") || it.modelName.contains("_方案") })
        capture("home_search_hp10_light")

        // 2. Switch to Dark theme and query iRobot real model "Roomba".
        compose.runOnIdle { darkMode = true }
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("Roomba")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.catalogModelSearchResults.value.any { it.remoteId == "R_spec_vacuum_22851_open_1" }
        }
        compose.onNodeWithTag("home_search_catalog_model_R_spec_vacuum_22851_open_1").assertIsDisplayed()
        compose.onNodeWithText("iRobot Roomba Combo (R1118)").assertIsDisplayed()
        compose.onNodeWithText("iRobot Roomba Discovery 4220").assertIsDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.screen_category_robot_vacuum))[0].assertIsDisplayed()
        capture("home_search_roomba_dark")

        // 3. Click the matched Roomba model row -> jumps directly into Pairing Wizard on that exact model.
        compose.runOnIdle { darkMode = false }
        compose.onNodeWithTag("home_search_catalog_model_R_spec_vacuum_22851_open_1").performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val pvm = activePairingVm
            pvm != null &&
                !pvm.uiState.value.isLoading &&
                pvm.uiState.value.step == AddRemoteStep.WIZARD &&
                pvm.uiState.value.currentRemote?.remoteId == "R_spec_vacuum_22851_open_1"
        }
        assertEquals("R_spec_vacuum_22851_open_1", clickedCatalogModel?.remoteId)
        compose.onNodeWithTag("pairing_current_model_name", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Roomba Combo (R1118)", substring = true).assertIsDisplayed()
        capture("home_search_jump_wizard_roomba")
    }

    @Test
    fun newCategoriesAndBrandModelSearchCompletePairingWizardAndSaveFlow() {
        RuntimeEnvironment.setFontScale(1.15f)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val catalog = IrDatabaseRepository(app)
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val store = ViewModelStore().also { stores += it }
        val vm = AddRemoteViewModel(
            irDbRepository = catalog,
            remoteRepository = repository,
            transmitterManager = manager
        ) { _, _ ->
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("pairing", it) }

        var savedProfile: RemoteProfile? = null

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                AddRemoteScreen(
                    viewModel = vm,
                    onBack = {},
                    onRemoteCreated = { savedProfile = it }
                )
            }
        }

        // 1. Category Selection grid automatically exposes categories 12 (空气净化器), 13 (热水器), 14 (扫地机器人).
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading && vm.uiState.value.categories.size >= 13
        }
        val categoryCodes = vm.uiState.value.categories.map { it.code }
        assertTrue("purifier" in categoryCodes)
        assertTrue("heater" in categoryCodes)
        assertTrue("vacuum" in categoryCodes)

        val purifierLabel = app.getString(R.string.screen_category_air_purifier)
        val heaterLabel = app.getString(R.string.screen_category_water_heater)
        val vacuumLabel = app.getString(R.string.screen_category_robot_vacuum)

        // Scroll category grid if needed so new categories at the end are visible on screen.
        val lastIdx = vm.uiState.value.categories.lastIndex
        compose.onNode(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex
            )
        ).performScrollToIndex(lastIdx)
        compose.waitForIdle()
        compose.onNodeWithText(purifierLabel).assertIsDisplayed()
        compose.onNodeWithText(heaterLabel).assertIsDisplayed()
        compose.onNodeWithText(vacuumLabel).assertIsDisplayed()
        capture("pairing_new_categories_grid")

        // 2. Tap "空气净化器" -> Brand selection -> search real model "PH04".
        compose.onNodeWithText(purifierLabel).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading &&
                vm.uiState.value.step == AddRemoteStep.BRAND &&
                vm.uiState.value.brands.isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("PH04")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading &&
                vm.uiState.value.matchingModels.map { it.remoteId } == listOf("R_spec_purifier_12479_open_2")
        }
        compose.onNodeWithTag("pairing_matched_models_section").assertIsDisplayed()
        compose.onNodeWithTag("pairing_matched_model_R_spec_purifier_12479_open_2").assertIsDisplayed()
        compose.onNodeWithText("戴森 Purify Humidify PH04").assertIsDisplayed()
        capture("pairing_brand_search_ph04")

        // 3. Tap matched model row -> opens Wizard directly on scheme 2/2 ("Purify Humidify PH04").
        compose.onNodeWithTag("pairing_matched_model_R_spec_purifier_12479_open_2").performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading &&
                vm.uiState.value.step == AddRemoteStep.WIZARD &&
                vm.uiState.value.currentRemote?.remoteId == "R_spec_purifier_12479_open_2"
        }
        compose.onNodeWithTag("pairing_current_model_name", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Purify Humidify PH04", substring = true).assertIsDisplayed()

        // Open scheme selector dialog -> shows clean real model subtitles without placeholder garbage.
        compose.onNodeWithTag("pairing_select_scheme_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("pairing_scheme_list").assertIsDisplayed()
        compose.onNode(hasText("HotCool HP10") and hasAnyAncestor(hasTestTag("pairing_scheme_list"))).assertIsDisplayed()
        compose.onNode(hasText("Purify Humidify PH04") and hasAnyAncestor(hasTestTag("pairing_scheme_list"))).assertIsDisplayed()
        capture("pairing_scheme_dialog_dyson")

        // Close dialog via Cancel, test active stage key, confirm responded, proceed to Confirm & Save.
        compose.onNodeWithText(app.getString(R.string.screen_cancel)).performClick()
        compose.waitForIdle()
        val stageBtn = activePairingStageButton(vm.uiState.value)
        assertNotNull(stageBtn)
        compose.runOnIdle { vm.testSignal(stageBtn!!) }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.uiState.value.canConfirmTest
        }
        compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.uiState.value.verifiedCount == 1 && !vm.uiState.value.canConfirmTest
        }
        compose.runOnIdle { vm.proceedToConfirm() }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.uiState.value.step == AddRemoteStep.CONFIRM
        }
        compose.onNodeWithText("戴森 Purify Humidify PH04").assertIsDisplayed()
        compose.onAllNodesWithTag("confirm_summary_verified").assertCountEquals(1)
        capture("pairing_confirm_dyson_ph04")

        compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            savedProfile != null
        }
        val created = savedProfile!!
        assertEquals(ApplianceType.AIR_PURIFIER, created.applianceType)
        assertEquals(DeviceCategory.FAN, created.category)
        assertEquals("戴森 Purify Humidify PH04", created.name)
        assertEquals("R_spec_purifier_12479_open_2", created.sourceRemoteId)
        assertEquals(CatalogUpgrade.VERSION, created.catalogVersion)
        assertFalse(created.name.contains("_方案"))
    }

    @Test
    fun largeFont200ScaleRendersModelSearchAndWizardCleanly() {
        RuntimeEnvironment.setFontScale(2.0f)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val catalog = IrDatabaseRepository(app)
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val store = ViewModelStore().also { stores += it }
        val vm = AddRemoteViewModel(
            irDbRepository = catalog,
            remoteRepository = repository,
            transmitterManager = manager
        ).also { store.put("pairing_font200", it) }

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                AddRemoteScreen(
                    viewModel = vm,
                    onBack = {},
                    onRemoteCreated = {}
                )
            }
        }

        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading && vm.uiState.value.categories.isNotEmpty()
        }
        assertEquals(2.0f, app.resources.configuration.fontScale, 0.01f)

        val audioCategory = vm.uiState.value.categories.first { it.code == "amp" }
        compose.runOnIdle { vm.selectCategory(audioCategory) }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading && vm.uiState.value.step == AddRemoteStep.BRAND
        }
        compose.onNode(hasSetTextAction()).performTextInput("STR-DN1080")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading &&
                vm.uiState.value.matchingModels.any { it.remoteId == "R_spec_amp_59_open_4" }
        }
        compose.onNodeWithTag("pairing_matched_model_R_spec_amp_59_open_4").assertIsDisplayed()
        capture("pairing_brand_search_sony_dark_font200")

        compose.onNodeWithTag("pairing_matched_model_R_spec_amp_59_open_4").performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !vm.uiState.value.isLoading &&
                vm.uiState.value.step == AddRemoteStep.WIZARD &&
                vm.uiState.value.currentRemote?.remoteId == "R_spec_amp_59_open_4"
        }
        compose.onNodeWithTag("pairing_current_model_name", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("STR-DN1080", substring = true).assertIsDisplayed()
        capture("pairing_wizard_sony_dark_font200")
    }

    @Test
    fun multiSourceLircAndSmartIrRealModelsSearchAndOpenWizardAcrossCategories() {
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(
                RemoteProfile(
                    id = "bedroom_fan",
                    name = "卧室风扇",
                    brand = "戴森",
                    brandIdx = 12479,
                    room = "主卧",
                    category = DeviceCategory.FAN,
                    applianceType = ApplianceType.FAN
                )
            )
        }
        val catalog = IrDatabaseRepository(app)
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val store = ViewModelStore().also { stores += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            loadBrands = catalog::getBrandsById,
            searchCatalogBrands = catalog::searchBrands,
            loadPopularBrands = catalog::getPopularBrands,
            brandSearchDebounceMs = 0L,
            searchCatalogModels = { query, limit -> catalog.searchModels(searchQuery = query, limit = limit) }
        ).also { store.put("home_multisource", it) }
        val backupVm = BackupViewModel(
            repository,
            BackupFileStore(app),
            ThemePreferences(app).isDynamicColorSupported
        ).also { store.put("backup_multisource", it) }

        var darkMode by mutableStateOf(false)
        var activePairingVm by mutableStateOf<AddRemoteViewModel?>(null)

        compose.setContent {
            IrRemoteTheme(darkTheme = darkMode, dynamicColor = false) {
                val pairingVm = activePairingVm
                if (pairingVm == null) {
                    RemoteListScreen(
                        viewModel = homeVm,
                        onRemoteClick = {},
                        onAddRemoteClick = {
                            activePairingVm = AddRemoteViewModel(
                                irDbRepository = catalog,
                                remoteRepository = repository,
                                transmitterManager = manager
                            ).also { store.put("pairing_heater", it) }
                        },
                        onCatalogModelClick = { model ->
                            activePairingVm = AddRemoteViewModel(
                                irDbRepository = catalog,
                                remoteRepository = repository,
                                transmitterManager = manager,
                                initialBrand = model.toCatalogBrand(),
                                initialCategoryId = model.categoryId,
                                initialRemoteId = model.remoteId
                            ).also { store.put("pairing_${model.remoteId}", it) }
                        },
                        backupViewModel = backupVm
                    )
                } else {
                    AddRemoteScreen(
                        viewModel = pairingVm,
                        onBack = { activePairingVm = null },
                        onRemoteCreated = {}
                    )
                }
            }
        }

        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.filteredRemotes.value.size == 1
        }

        // 1. Home global search hits LIRC Sony Bravia TV remote "RM-ED006" in Light theme.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("RM-ED006")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.catalogModelSearchResults.value.any { it.remoteId == "R_spec_tv_59_open_32" }
        }
        compose.onNodeWithTag("home_search_catalog_model_R_spec_tv_59_open_32").assertIsDisplayed()
        compose.onNodeWithText("索尼 RM-ED006").assertIsDisplayed()
        capture("home_search_lirc_sony_rm_ed006_light")

        // 2. Switch to Dark theme and search SmartIR Xiaomi OTT Box "MiBox".
        compose.runOnIdle { darkMode = true }
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("MiBox")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.catalogModelSearchResults.value.any { it.remoteId == "R_spec_box_483_open_1" }
        }
        compose.onNodeWithTag("home_search_catalog_model_R_spec_box_483_open_1").assertIsDisplayed()
        compose.onNodeWithText("小米 MiBox / MItv").assertIsDisplayed()
        capture("home_search_smartir_xiaomi_mibox_dark")

        // 3. Search LIRC Sony "RM-ED006" again and jump directly into Pairing Wizard (40 kHz SIRC).
        compose.runOnIdle { darkMode = false }
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("RM-ED006")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.catalogModelSearchResults.value.any { it.remoteId == "R_spec_tv_59_open_32" }
        }
        compose.onNodeWithTag("home_search_catalog_model_R_spec_tv_59_open_32").performClick()
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val pvm = activePairingVm
            pvm != null &&
                !pvm.uiState.value.isLoading &&
                pvm.uiState.value.step == AddRemoteStep.WIZARD &&
                pvm.uiState.value.currentRemote?.remoteId == "R_spec_tv_59_open_32"
        }
        compose.onNodeWithTag("pairing_current_model_name", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("RM-ED006", substring = true).assertIsDisplayed()
        capture("pairing_wizard_lirc_sony_rm_ed006")

        // 4. Open Heater category brand search for SmartIR Rinnai ("Enduro 13") and verify localized "林内" display.
        val heaterVm = AddRemoteViewModel(
            irDbRepository = catalog,
            remoteRepository = repository,
            transmitterManager = manager
        ).also { store.put("pairing_rinnai_heater", it) }
        compose.runOnIdle { activePairingVm = heaterVm }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !heaterVm.uiState.value.isLoading && heaterVm.uiState.value.categories.any { it.code == "heater" }
        }
        val heaterCat = heaterVm.uiState.value.categories.first { it.code == "heater" }
        compose.runOnIdle { heaterVm.selectCategory(heaterCat) }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !heaterVm.uiState.value.isLoading && heaterVm.uiState.value.step == AddRemoteStep.BRAND
        }
        compose.onNode(hasSetTextAction()).performTextInput("Enduro 13")
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !heaterVm.uiState.value.isLoading &&
                heaterVm.uiState.value.matchingModels.any { it.remoteId == "R_spec_heater_12718_open_1" }
        }
        compose.onNodeWithTag("pairing_matched_model_R_spec_heater_12718_open_1").assertIsDisplayed()
        compose.onNodeWithText("林内 Enduro 13 / Dynamo 15 / Avenger 25").assertIsDisplayed()
        capture("pairing_brand_search_smartir_rinnai_heater")
    }
}
