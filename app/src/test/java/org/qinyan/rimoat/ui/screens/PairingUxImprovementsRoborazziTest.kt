package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.BrandKindFilter
import org.qinyan.rimoat.ui.viewmodel.CaptureMatchState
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
class PairingUxImprovementsRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private class FakePhysicalIrLearner(
        override val type: LearnerType = LearnerType.HUAWEI_OEM,
        private val captureGate: CompletableDeferred<Result<IrSignal.Raw>>
    ) : IrLearner {
        override val isAvailable = MutableStateFlow(true)
        override val state = MutableStateFlow<LearningState>(LearningState.Idle)

        override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
            state.value = LearningState.Listening(remainingSeconds = timeoutSeconds, totalSeconds = timeoutSeconds)
            return try {
                captureGate.await()
            } finally {
                state.value = LearningState.Idle
            }
        }

        override fun cancel() {
            state.value = LearningState.Idle
            captureGate.cancel()
        }
    }

    @Test
    fun emptyCategoriesFilteredAndStbBrandKindToggleSwitchesCleanly() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val tvCat = IrCategory(1, "电视", "TV", "tv")
        val stbCat = IrCategory(5, "机顶盒", "STB", "stb")
        val iptvCat = IrCategory(10, "IPTV", "IPTV", "ipt")
        val emptyPurifier = IrCategory(12, "空气净化器", "Air Purifier", "purifier")
        val customCat = IrCategory(99, "自定义", "Custom", "custom")
        val stbBrands = listOf(
            IrBrand(130, "广东", "Guangdong", "guangdong", 53),
            IrBrand(109, "山东", "Shandong", "shandong", 39),
            IrBrand(128, "浙江", "Zhejiang", "zhejiang", 30),
            IrBrand(58, "创维", "Skyworth", "chuangwei", 32),
            IrBrand(30, "华为", "Huawei", "huawei", 17),
            IrBrand(67, "同洲", "Coship", "tongzhou", 27)
        )
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(tvCat, stbCat, iptvCat, emptyPurifier, customCat)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = when (categoryId) {
                5, 10 -> stbBrands
                1 -> listOf(IrBrand(58, "创维", "Skyworth", "chuangwei", 5))
                else -> emptyList()
            }
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = emptyList<IrRemoteModel>()
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(model.remoteId, "test")
        }
        val repo = RemoteRepository(app, scope)
        val manager = IrTransmitterManager(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager).also { store.put("stb_filter", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty() && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            // Empty purifier and pure custom categories must not appear.
            assertEquals(listOf(tvCat, stbCat, iptvCat), vm.uiState.value.categories)
            compose.onNodeWithText(app.getString(R.string.screen_category_set_top_box)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_category_custom)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_category_air_purifier)).assertDoesNotExist()
            compose.onNodeWithTag("pairing_capture_match_entry").assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_categories_filtered_light.webp",
                roborazziOptions = screenshotOptions
            )

            // Open STB brands -> ToggleButton bar appears with All selected.
            compose.onNodeWithText(app.getString(R.string.screen_category_set_top_box)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.BRAND && vm.uiState.value.brands.isNotEmpty() && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_brand_kind_filter_bar").assertIsDisplayed()
            compose.onNodeWithTag("pairing_brand_filter_all").assertIsSelected()
            compose.onNodeWithTag("pairing_brand_filter_broadcast").assertIsNotSelected()
            compose.onNodeWithTag("pairing_brand_filter_hardware").assertIsNotSelected()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_stb_brands_all_light.webp",
                roborazziOptions = screenshotOptions
            )

            // Switch to Regional TV broadcast operators.
            compose.onNodeWithTag("pairing_brand_filter_broadcast").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.brandKindFilter == BrandKindFilter.BROADCAST_OPERATOR && vm.uiState.value.brands.size == 3
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_brand_filter_broadcast").assertIsSelected()
            assertTrue(vm.uiState.value.brands.all { it.isBroadcastOperator })
            compose.onAllNodesWithText("广东").onFirst().assertIsDisplayed()
            compose.onAllNodesWithText("创维").assertCountEquals(0)
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_stb_brands_broadcast_light.webp",
                roborazziOptions = screenshotOptions
            )

            // Switch to Hardware device brands.
            compose.onNodeWithTag("pairing_brand_filter_hardware").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.brandKindFilter == BrandKindFilter.HARDWARE_MANUFACTURER && vm.uiState.value.brands.size == 3
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_brand_filter_hardware").assertIsSelected()
            assertTrue(vm.uiState.value.brands.all { it.brandKind == IrBrandKind.HARDWARE_MANUFACTURER })
            compose.onAllNodesWithText("华为").onFirst().assertIsDisplayed()
            compose.onAllNodesWithText("广东").assertCountEquals(0)
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_stb_brands_hardware_light.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-port-mdpi")
    fun fullCatalogSwitchKeepsLocalizedSetTopBoxProfile() = replayCapturedIdentity(customName = null)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun narrowCapturedIdentityKeepsEditedNameAtDoubleFontScale() = replayCapturedIdentity(customName = "客厅盒子")

    private fun replayCapturedIdentity(customName: String?) {
        val dark = customName != null
        RuntimeEnvironment.setFontScale(if (dark) 2f else 1f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val catalog = IrDatabaseRepository(app)
        val tvId = "R_tv_58_80_66"
        val boxId = "R_compat_stb_2_3"
        val key = runBlocking { requireNotNull(catalog.getTestKeysForRemote(tvId).first) }
        val gate = CompletableDeferred<Result<IrSignal.Raw>>()
        val receiver = FakePhysicalIrLearner(LearnerType.USB_TIQIAA, gate)
        val learner = IrLearnerManager(null, scope) { receiver }
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager, learnerManager = learner) { _, _ ->
            error("Selecting and saving must not transmit")
        }.also { store.put("identity", it) }
        val persisted = androidx.compose.runtime.mutableStateOf<RemoteProfile?>(null)
        var saved: RemoteProfile? = null
        fun awaitState(check: () -> Boolean) {
            compose.waitUntil(120_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                check()
            }
            compose.waitForIdle()
        }
        fun capture(step: String) {
            val variant = if (dark) "narrow_dark" else "light"
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_identity_${step}_$variant.webp", roborazziOptions = screenshotOptions
            )
        }
        fun select(id: String) {
            val models = vm.uiState.value.remotes
            val index = models.indexOfFirst { it.remoteId == id }
            assertTrue(id, index >= 0)
            compose.onNodeWithTag("pairing_select_scheme_button").assertIsEnabled().performClick()
            compose.onNodeWithTag("pairing_scheme_list").performScrollToIndex(index)
            val position = app.getString(R.string.screen_code_position, index + 1, models.size)
            compose.onNode(hasText(position) and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
            awaitState { vm.uiState.value.currentRemote?.remoteId == id && !vm.uiState.value.isLoading }
            val title = app.getString(R.string.screen_match_brand, models[index].brandDisplayName(app))
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(title, layouts.single().hasVisualOverflow)
        }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    val result = persisted.value
                    if (result == null) {
                        AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = { saved = it })
                    } else {
                        androidx.compose.material3.Surface {
                            RemoteCard(result, onClick = {}, onToggleFavorite = {}, onDelete = {},
                                catalogBrand = vm.uiState.value.selectedBrand)
                        }
                    }
                }
            }
            awaitState { !vm.uiState.value.isLoading && learner.isAvailable.value && learner.learnerType.value == receiver.type }
            compose.onNodeWithTag("pairing_capture_match_entry").assertIsEnabled().performClick()
            gate.complete(Result.success(IrSignal.Raw(key.frequencyHz, key.rawPattern.toIntArray(), CaptureSource.HARDWARE)))
            awaitState { vm.uiState.value.isCaptureMatchedSession && !vm.uiState.value.isLoading }
            select(tvId)
            assertEquals("tv", vm.uiState.value.selectedCategory?.code)
            capture("tv")
            select(boxId)
            val state = vm.uiState.value
            val box = requireNotNull(state.currentRemote)
            assertEquals(2, box.brandIdx)
            assertEquals(3, box.modelId)
            assertEquals("stb", state.selectedCategory?.code)
            assertEquals(box.brandIdx, state.selectedBrand?.brandIdx)
            val defaultName = app.getString(R.string.screen_default_remote_name,
                box.brandDisplayName(app), app.getString(R.string.screen_category_set_top_box))
            assertEquals(defaultName, state.defaultRemoteName?.resolve(app))
            val english = app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration).apply {
                setLocale(java.util.Locale.US)
            })
            assertEquals("DigiVision Set-top box", state.defaultRemoteName?.resolve(english))
            capture("box")
            compose.onNodeWithText(app.getString(R.string.screen_use_code)).assertIsEnabled().performClick()
            awaitState { vm.uiState.value.step == AddRemoteStep.CONFIRM }
            compose.onNodeWithText(defaultName).assertIsDisplayed()
            if (customName != null) {
                compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performScrollTo().performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement(customName)
                compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performScrollTo().performClick()
                awaitState { vm.uiState.value.customRemoteName == customName }
                compose.onNodeWithText(customName).assertIsDisplayed()
            }
            capture("confirm")
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitState { saved != null }
            val result = runBlocking { repo.loadAllRemotes().single { it.id == saved!!.id } }
            assertEquals(customName ?: defaultName, result.name)
            assertEquals(box.brandCn, result.brand)
            assertEquals(box.brandIdx, result.brandIdx)
            assertEquals(ApplianceType.SET_TOP_BOX, result.applianceType)
            assertEquals(ApplianceType.SET_TOP_BOX.category, result.category)
            assertEquals(boxId, result.sourceRemoteId)
            assertTrue(result.buttons.isNotEmpty() && result.buttons.all { it.id.startsWith(boxId) })
            compose.runOnIdle { persisted.value = result }
            compose.onNodeWithText(result.name).assertIsDisplayed()
            capture("saved")
        } finally {
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun captureAnotherKeyRecoverAndSaveAtDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val catalog = IrDatabaseRepository(app)
        val targetId = "R_tv_58_80_66"
        val brand = runBlocking { catalog.getBrandsForCategory(1).single { it.brandIdx == 58 } }
        val target = runBlocking { catalog.getRemotesForBrand(1, 58).single { it.remoteId == targetId } }
        val buttons = runBlocking { catalog.buildRemoteProfile(target).buttons }
        fun signal(type: Int) = buttons.single { it.sourceKeyType == type }.let {
            IrSignal.Raw(it.frequencyHz, it.rawPattern.toIntArray(), CaptureSource.HARDWARE)
        }
        val inputs = kotlinx.coroutines.channels.Channel<IrSignal.Raw>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val receiver = object : IrLearner {
            override val type = LearnerType.USB_TIQIAA
            override val isAvailable = MutableStateFlow(true)
            override val state = MutableStateFlow<LearningState>(LearningState.Idle)
            override suspend fun startLearning(timeoutSeconds: Int) = Result.success(inputs.receive())
            override fun cancel() = Unit
        }
        val learner = IrLearnerManager(null, scope) { receiver }
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand, initialCategoryId = 1,
            learnerManager = learner) { _, _ -> error("Capture and save must not transmit") }
            .also { store.put("multikey", it) }
        var saved: RemoteProfile? = null
        fun awaitState(done: () -> Boolean) {
            compose.waitUntil(60_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                done() && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
        }
        fun capture(name: String, dialog: Boolean = false) {
            val root = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            root.captureRoboImage("src/test/screenshots/pairing_multikey_$name.webp", roborazziOptions = screenshotOptions)
        }
        fun touchAction(tag: String) {
            val node = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
            node.performTouchInput { click() }
            compose.waitForIdle()
        }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = { saved = it })
                }
            }
            awaitState { vm.uiState.value.step == AddRemoteStep.WIZARD && learner.isAvailable.value &&
                learner.learnerType.value == receiver.type }
            compose.onNodeWithContentDescription(app.getString(R.string.pairing_capture_match_title)).performClick()
            inputs.trySend(signal(800)).getOrThrow()
            awaitState { vm.uiState.value.captureSession != null }
            val first = requireNotNull(vm.uiState.value.captureSession)
            assertTrue(first.models.size >= 44)
            val volume = first.suggestedKeyTypes.indexOf(809)
            assertTrue(volume >= 0)
            val action = compose.onNodeWithTag("pairing_capture_add").performScrollTo().assertIsDisplayed()
            assertEquals(2f, action.fetchSemanticsNode().layoutInfo.density.fontScale, 0f)
            capture("suggested")
            repeat(volume) { touchAction("pairing_capture_change") }
            action.assertTextContains(app.getString(R.string.control_volume_up), substring = true)
            touchAction("pairing_capture_add")
            awaitState { vm.uiState.value.captureMatchState is CaptureMatchState.Listening }
            val dialog = compose.onNode(isDialog())
            assertEquals(2f, dialog.fetchSemanticsNode().layoutInfo.density.fontScale, 0f)
            action.assertIsNotEnabled()
            compose.onNode(hasText(app.getString(R.string.control_volume_up), substring = true) and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsDisplayed()
            capture("listen", dialog = true)
            inputs.trySend(signal(800)).getOrThrow()
            awaitState { vm.uiState.value.captureMatchState == CaptureMatchState.NoMatch }
            assertEquals(first, vm.uiState.value.captureSession)
            compose.onNodeWithTag("pairing_capture_match_retry").assertIsDisplayed().assertIsEnabled()
            capture("retry", dialog = true)
            compose.onNodeWithTag("pairing_capture_match_retry").performClick()
            inputs.trySend(signal(809)).getOrThrow()
            awaitState { vm.uiState.value.remotes == listOf(target) }
            assertEquals(0, vm.uiState.value.verifiedCount)
            compose.onNodeWithTag("pairing_capture_undo").performScrollTo().assertIsDisplayed()
            capture("narrowed")
            touchAction("pairing_capture_undo")
            awaitState { vm.uiState.value.captureSession == first }
            capture("restored")
            touchAction("pairing_capture_skip")
            compose.onNodeWithTag("pairing_capture_add").assertDoesNotExist()
            compose.onNodeWithTag("pairing_select_scheme_button").assertIsEnabled().performClick()
            val index = first.models.indexOf(target)
            compose.onNodeWithTag("pairing_scheme_list").performScrollToIndex(index)
            val position = app.getString(R.string.screen_code_position, index + 1, first.models.size)
            compose.onNode(hasText(position) and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
            awaitState { vm.uiState.value.currentRemote == target }
            capture("manual")
            compose.onNodeWithText(app.getString(R.string.screen_use_code)).assertIsEnabled().performClick()
            awaitState { vm.uiState.value.step == AddRemoteStep.CONFIRM }
            capture("confirm")
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitState { saved != null }
            val read = runBlocking { repo.loadAllRemotes().single { it.id == saved!!.id } }
            assertEquals(targetId, read.sourceRemoteId)
            assertTrue(read.verifiedFunctions.isEmpty())
            assertTrue(read.buttons.none { it.matchConclusion != null })
        } finally {
            compose.runOnIdle { store.clear() }
            inputs.close()
            manager.release()
            scope.cancel()
            repo.close()
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    fun captureToMatchFlowWithPhysicalReceiverEntersWizardAndSupportsDarkTheme() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val captureGate = CompletableDeferred<Result<IrSignal.Raw>>()
        val physicalLearner = FakePhysicalIrLearner(LearnerType.USB_TIQIAA, captureGate)
        val learnerManager = IrLearnerManager(
            context = null,
            scope = scope,
            builtInLearnerProvider = { physicalLearner }
        )
        val tvCat = IrCategory(1, "电视", "TV", "tv")
        val stbCat = IrCategory(5, "机顶盒", "STB", "stb")
        val brand = IrBrand(58, "创维", "Skyworth", "chuangwei", 2)
        val models = listOf(
            IrRemoteModel("tv_58_1", 1, "电视", 58, "创维", "Skyworth", 1, "方案1", 3),
            IrRemoteModel("tv_58_2", 1, "电视", 58, "创维", "Skyworth", 2, "方案2", 3)
        )
        fun keysFor(remoteId: String) = listOf(
            RemoteButton("${remoteId}_power", "电源", key = ButtonKey.POWER, iconName = "power",
                rawPattern = listOf(9000, 4500, if (remoteId.endsWith("1")) 560 else 580)),
            RemoteButton("${remoteId}_vol_up", "音量+", key = ButtonKey.VOLUME_UP, iconName = "volume_up",
                rawPattern = listOf(9000, 4500, 570)),
            RemoteButton("${remoteId}_source", "信源", key = ButtonKey.SOURCE, iconName = "input",
                rawPattern = listOf(9000, 4500, if (remoteId.endsWith("1")) 600 else 610))
        )
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(tvCat, stbCat)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = keysFor(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = customName ?: model.modelName,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                category = DeviceCategory.TV,
                sourceRemoteId = model.remoteId,
                buttons = keysFor(model.remoteId)
            )
            override suspend fun matchCapturedSignal(
                signal: IrSignal.Raw,
                categoryId: Int?,
                brandIdx: Int?,
                limit: Int
            ): List<IrSignalMatchCandidate> = models.mapIndexed { idx, model ->
                IrSignalMatchCandidate(model, 0.99f - idx * 0.04f, "电源", 800)
            }
        }
        val repo = RemoteRepository(app, scope)
        val manager = IrTransmitterManager(app, scope)
        val vm = AddRemoteViewModel(
            irDbRepository = catalog,
            remoteRepository = repo,
            transmitterManager = manager,
            learnerManager = learnerManager
        ) { _, _ -> Result.success(TransmissionReceipt(simulated = false)) }.also { store.put("capture_dark", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty() &&
                    !vm.uiState.value.isLoading &&
                    learnerManager.learnerType.value == LearnerType.USB_TIQIAA &&
                    learnerManager.isAvailable.value
            }
            compose.waitForIdle()

            // Physical receiver entry card is visible on Category page in dark mode.
            compose.onNodeWithTag("pairing_capture_match_entry").assertIsDisplayed().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_capture_entry_dark.webp",
                roborazziOptions = screenshotOptions
            )

            // Tap entry -> CaptureMatchDialog opens in Listening state.
            compose.onNodeWithTag("pairing_capture_match_entry").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.captureMatchState is CaptureMatchState.Listening
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_capture_match_dialog").assertIsDisplayed()
            compose.onNodeWithTag("pairing_capture_match_cancel").assertIsDisplayed().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_capture_listening_dark.webp",
                roborazziOptions = screenshotOptions
            )

            // Deliver captured raw signal -> transitions directly to WIZARD with matched candidates.
            captureGate.complete(
                Result.success(
                    IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560), captureSource = CaptureSource.HARDWARE)
                )
            )
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertTrue(vm.uiState.value.isCaptureMatchedSession)
            assertEquals(models, vm.uiState.value.remotes)
            compose.onNodeWithContentDescription(app.getString(R.string.pairing_capture_match_title)).assertIsDisplayed()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_capture_matched_wizard_dark.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            captureGate.cancel()
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun stbBrandFilterAndAcCascadeConvergedBannerRemainReachableAtNarrowDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val stbCat = IrCategory(5, "机顶盒", "STB", "stb")
        val acCat = IrCategory(2, "空调", "Air conditioner", "air")
        val stbBrands = listOf(
            IrBrand(130, "广东", "Guangdong", "guangdong", 53),
            IrBrand(58, "创维", "Skyworth", "chuangwei", 32)
        )
        val acBrand = IrBrand(20, "示例空调", "ExampleAC", "shilikongtiao", 3)
        val acModels = listOf(
            IrRemoteModel("ac_1", 2, "空调", 20, "示例空调", "ExampleAC", 1, "方案1", 3),
            IrRemoteModel("ac_2", 2, "空调", 20, "示例空调", "ExampleAC", 2, "方案2", 3),
            IrRemoteModel("ac_3", 2, "空调", 20, "示例空调", "ExampleAC", 3, "方案3", 3)
        )
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = if (sourceRemoteId == "ac_3") 637 else 628
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT)
            override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction) = true
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                listOf(IrSignal.Raw(38000, intArrayOf(9000, 4500, protocol * 100 + action.ordinal)))
        }
        fun acButtons(remoteId: String) = listOf(
            RemoteButton("${remoteId}_ac_power_on", AcAction.POWER_ON.label, key = ButtonKey.POWER_ON, iconName = "power",
                sourceKeyType = AcAction.POWER_ON.keyType, acAction = AcAction.POWER_ON, rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("${remoteId}_ac_temp_up", AcAction.TEMP_UP.label, key = ButtonKey.TEMPERATURE_UP, iconName = "keyboard_arrow_up",
                sourceKeyType = AcAction.TEMP_UP.keyType, acAction = AcAction.TEMP_UP, rawPattern = listOf(9000, 4500, 561)),
            RemoteButton("${remoteId}_ac_power_off", AcAction.POWER_OFF.label, key = ButtonKey.POWER_OFF, iconName = "power",
                sourceKeyType = AcAction.POWER_OFF.keyType, acAction = AcAction.POWER_OFF, rawPattern = listOf(9000, 4500, 562))
        )
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(stbCat, acCat)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
                if (categoryId == 5) stbBrands else listOf(acBrand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = acModels
            override suspend fun getTestKeysForRemote(remoteId: String) = acButtons(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                category = DeviceCategory.AC,
                sourceRemoteId = model.remoteId,
                acProtocolId = encoder.protocolFor(model.remoteId),
                buttons = acButtons(model.remoteId)
            )
            override suspend fun initialAcTrialSettings(model: IrRemoteModel) = AcSettings(mode = AcMode.COOL)
            override suspend fun prepareAcTrialStep(
                model: IrRemoteModel,
                button: RemoteButton,
                currentSettings: AcSettings
            ) = prepareStatefulAcTrialStep(encoder, encoder.protocolFor(model.remoteId), currentSettings, checkNotNull(button.acAction))
        }
        val repo = RemoteRepository(app, scope)
        val manager = IrTransmitterManager(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager) { _, _ ->
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("narrow_large", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty() && !vm.uiState.value.isLoading
            }
            assertEquals(2f, app.resources.configuration.fontScale, 0f)

            // Verify STB filter ToggleButtons wrap cleanly with >= 48dp touch height at 320dp + 200% fontScale.
            compose.runOnIdle { vm.selectCategory(stbCat) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.BRAND && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val minTouch = with(compose.density) { 48f * density }
            for (tag in listOf("pairing_brand_filter_all", "pairing_brand_filter_broadcast", "pairing_brand_filter_hardware")) {
                val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue("$tag height >= 48dp", bounds.height >= minTouch - 1f)
            }
            compose.onNodeWithTag("pairing_brand_filter_broadcast").performClick()
            compose.waitForIdle()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_stb_filter_narrow_large.webp",
                roborazziOptions = screenshotOptions
            )

            // Navigate to AC cascade -> eliminate ac_1 & ac_2 -> auto-advance to ac_3 -> verify POWER_ON -> converged banner visible.
            compose.runOnIdle {
                vm.handleBack()
                vm.selectCategory(acCat)
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.BRAND && vm.uiState.value.selectedCategory == acCat && !vm.uiState.value.isLoading
            }
            compose.runOnIdle { vm.selectBrand(acBrand) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val powerOnLabel = localizedButtonLabel(acButtons("ac_1").first(), app)
            compose.onNodeWithContentDescription(powerOnLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "ac_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(setOf("ac_3"), vm.uiState.value.activeCandidateIds)
            compose.onNodeWithContentDescription(powerOnLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertTrue(vm.uiState.value.isConvergedReadyToSave)
            compose.onNodeWithTag("pairing_converged_save_banner").assertDoesNotExist()
            compose.onNodeWithTag("pairing_ac_trial_card").assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_use_code)).assertIsDisplayed().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/pairing_ac_converged_narrow_large.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
        }
    }
}
