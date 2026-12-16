package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AcTrialStatus
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.PairingCandidateStatus
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class CodeMatchingSwitchRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun buttonsFor(prefix: String): List<RemoteButton> = listOf(
        RemoteButton("${prefix}_power", "电源", key = ButtonKey.POWER, iconName = "power", rawPattern = listOf(9000, 4500, 560)),
        RemoteButton("${prefix}_vol_up", "音量+", key = ButtonKey.VOLUME_UP, iconName = "volume_up", rawPattern = listOf(9000, 4500, 570)),
        RemoteButton("${prefix}_vol_down", "音量-", key = ButtonKey.VOLUME_DOWN, iconName = "volume_down", rawPattern = listOf(9000, 4500, 580)),
        RemoteButton("${prefix}_mute", "静音", key = ButtonKey.MUTE, iconName = "mute", rawPattern = listOf(9000, 4500, 590)),
        RemoteButton("${prefix}_menu", "菜单", key = ButtonKey.MENU, iconName = "menu", rawPattern = listOf(9000, 4500, 600)),
        RemoteButton("${prefix}_home", "主页", key = ButtonKey.HOME, iconName = "home", rawPattern = listOf(9000, 4500, 610)),
        RemoteButton("${prefix}_back", "返回", key = ButtonKey.BACK, iconName = "back", rawPattern = listOf(9000, 4500, 620)),
        RemoteButton("${prefix}_ch_up", "频道+", key = ButtonKey.CHANNEL_UP, iconName = "channel_up", rawPattern = listOf(9000, 4500, 630))
    )

    @Test
    fun balancedSourceRanksFirstAndUsesOriginalButtonWhenSwitchingSchemes() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "示例", "Example", "example", 4)
        val models = (1..4).map { IrRemoteModel("tv_$it", 1, "电视", 1, "示例", "Example", it, "方案$it", 10) }
        val buttons = models.associate { model ->
            val id = model.remoteId
            id to buttonsFor(id) + listOf(
                RemoteButton("${id}_ok", "OK", key = ButtonKey.OK,
                    rawPattern = listOf(9000, 4500, if (model.modelId == 4) 640 else 650)),
                RemoteButton("${id}_source", "信源", key = ButtonKey.SOURCE, iconName = "input",
                    rawPattern = listOf(9000, 4500, if (model.modelId > 2) 660 else 670))
            )
        }
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = buttons.getValue(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(model.remoteId, model.modelName, buttons = buttons.getValue(model.remoteId))
        }
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val received = mutableListOf<IrSignal>()
        val release = CompletableDeferred<Unit>()
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { signals, _ ->
            received.addAll(signals)
            release.await()
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("add", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val first = buttons.getValue("tv_1")
            fun node(button: RemoteButton) = compose.onNodeWithContentDescription(localizedButtonLabel(button, app))
            val source = node(first.last())
            val ok = node(first[first.lastIndex - 1])
            val power = node(first.first())
            val next = compose.onNodeWithContentDescription(app.getString(R.string.screen_next_code))
            assertEquals(models, vm.uiState.value.remotes)
            assertEquals(first, vm.uiState.value.allPreviewButtons)
            assertEquals(listOf("tv_1_source", "tv_1_ok"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("tv_1_source", vm.uiState.value.recommendedKeyId)
            assertTrue(source.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left < ok.fetchSemanticsNode().boundsInRoot.left)
            assertTrue(ok.fetchSemanticsNode().boundsInRoot.left < power.fetchSemanticsNode().boundsInRoot.left)
            compose.onRoot().captureRoboImage("src/test/screenshots/code_matching_ranked_before.webp",
                roborazziOptions = screenshotOptions)
            source.performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                received.isNotEmpty()
            }
            assertEquals(listOf(first.last().toIrSignal()), received)
            assertEquals(first.last(), vm.uiState.value.testedButton)
            source.assertIsNotEnabled()
            next.assertIsNotEnabled()
            release.complete(Unit)
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_1_source"), vm.uiState.value.verifiedFunctions)
            assertEquals(setOf("tv_1", "tv_2"), vm.uiState.value.activeCandidateIds)
            compose.onRoot().captureRoboImage("src/test/screenshots/code_matching_ranked_confirmed.webp",
                roborazziOptions = screenshotOptions)
            compose.onNodeWithText(app.getString(R.string.screen_all_keys)).performClick()
            compose.waitForIdle()
            node(first[7]).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                received.size == 2 && vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(first[7].toIrSignal(), received.last())
            assertEquals("tv_1_ch_up", vm.uiState.value.testedButton?.id)
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.onNodeWithText(app.getString(R.string.screen_test_keys)).performClick()
            // With activeCandidateIds = {tv_1, tv_2}, Next cycles within active candidates and skips excluded tv_3/tv_4.
            next.assertIsEnabled().performClick()
            compose.waitForIdle()
            assertEquals(models[1], vm.uiState.value.currentRemote)
            next.assertIsEnabled().performClick()
            compose.waitForIdle()
            assertEquals(models[0], vm.uiState.value.currentRemote)

            // Manual picker can still open excluded tv_3, reusing derived CH_UP conclusion and letting user restore all candidates.
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_code_position, 3, 4)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote == models[2] && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(models[2], vm.uiState.value.currentRemote)
            assertEquals(2, received.size)
            assertEquals(setOf("tv_3_ch_up"), vm.uiState.value.verifiedFunctions)
            assertEquals("tv_1_ch_up", vm.uiState.value.observations["tv_3_ch_up"]?.derivedFrom?.buttonId)

            compose.onNodeWithTag("pairing_restore_candidates").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_1", "tv_2", "tv_3", "tv_4"), vm.uiState.value.activeCandidateIds)
            assertEquals(listOf("tv_3_source", "tv_3_ok"), vm.uiState.value.distinguishingKeys.toList())
            source.performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                received.size == 3 && !vm.uiState.value.isSendingTest
            }
            assertEquals(buttons.getValue("tv_3").last().toIrSignal(), received.last())
            assertEquals("tv_3_source", vm.uiState.value.testedButton?.id)
        } finally {
            release.complete(Unit)
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
        }
    }

    @Test
    fun switchingSchemeStaysEnabledDuringFastLoadAndPreservesAllKeysTabOnReturn() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "索尼", "Sony", "suoni", 3)
        val models = listOf(
            IrRemoteModel("sony_1", 1, "电视", 1, "索尼", "Sony", 1, "方案1", 1),
            IrRemoteModel("sony_2", 1, "电视", 1, "索尼", "Sony", 2, "方案2", 2),
            IrRemoteModel("sony_3", 1, "电视", 1, "索尼", "Sony", 3, "方案3", 3)
        )
        val model2Gate = CompletableDeferred<Unit>()
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                if (remoteId == "sony_2") model2Gate.await()
                val keys = buttonsFor(remoteId)
                return keys[0] to keys[1]
            }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
                RemoteProfile(model.remoteId, customName ?: model.remoteId, buttons = buttonsFor(model.remoteId))
        }
        val repo = RemoteRepository(app, scope)
        val manager = IrTransmitterManager(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager).also { store.put("add", it) }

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
            compose.runOnIdle { vm.selectCategory(category) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.BRAND && vm.uiState.value.brands.isNotEmpty()
            }
            compose.runOnIdle { vm.selectBrand(brand) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            val pos1 = app.getString(R.string.screen_code_position, 1, 3)
            val pos2 = app.getString(R.string.screen_code_position, 2, 3)
            val nextLabel = app.getString(R.string.screen_next_code)
            val prevLabel = app.getString(R.string.screen_previous_code)
            val useCode = app.getString(R.string.screen_use_code)
            val allKeysLabel = app.getString(R.string.screen_all_keys)
            val powerLabel = localizedButtonLabel(buttonsFor("sony_1")[0], app)

            compose.onNodeWithText(pos1).assertExists()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_switch_before.webp",
                roborazziOptions = screenshotOptions
            )

            // Trigger switch to scheme 2 while DB query is briefly in flight (< 180ms).
            compose.onNodeWithContentDescription(nextLabel).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(32L)

            // Controls must stay enabled instead of flashing disabled gray.
            assertFalse(vm.uiState.value.isLoading)
            compose.onNodeWithText(useCode).assertIsEnabled()
            compose.onNodeWithContentDescription(nextLabel).assertIsEnabled()
            compose.onNodeWithContentDescription(powerLabel).assertIsEnabled()

            // Complete DB load and verify smooth arrival at scheme 2.
            model2Gate.complete(Unit)
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemoteIndex == 1
            }
            compose.waitForIdle()
            compose.onNodeWithText(pos2).assertExists()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_switch_after.webp",
                roborazziOptions = screenshotOptions
            )

            // Switch to "All keys" tab on scheme 2, then return to scheme 1 and confirm the tab stays on "All keys".
            compose.onNodeWithText(allKeysLabel).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(allKeysLabel).assertIsSelected()

            compose.onNodeWithContentDescription(prevLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemoteIndex == 0
            }
            compose.waitForIdle()
            compose.onNodeWithText(pos1).assertExists()
            compose.onNodeWithText(allKeysLabel).assertIsSelected()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_switch_return_all_keys.webp",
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
    fun feedbackFlowCoversInvalidRetrySkipManualPickerUndoValidAndSave() {
        AppStrings.initialize(app)
        val tempDir = Files.createTempDirectory("roborazzi_pairing_save_").toFile()
        val isolatedContext = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir() = tempDir
            override fun getDatabasePath(name: String) = java.io.File(tempDir, "db/$name").apply { parentFile?.mkdirs() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "示例", "Example", "example", 4)
        val models = (1..4).map { IrRemoteModel("tv_$it", 1, "电视", 1, "示例", "Example", it, "方案$it", 10) }
        val buttons = models.associate { model ->
            val id = model.remoteId
            id to buttonsFor(id) + listOf(
                RemoteButton("${id}_ok", "OK", key = ButtonKey.OK,
                    rawPattern = listOf(9000, 4500, 640 + model.modelId)),
                RemoteButton("${id}_source", "信源", key = ButtonKey.SOURCE, iconName = "input",
                    rawPattern = listOf(9000, 4500, if (model.modelId > 2) 660 else 670))
            )
        }
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = buttons.getValue(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(model.remoteId, customName?.takeIf { it.isNotBlank() } ?: model.modelName,
                    buttons = buttons.getValue(model.remoteId))
        }
        val manager = IrTransmitterManager(isolatedContext, scope)
        val repo = RemoteRepository(isolatedContext, scope)
        val received = mutableListOf<IrSignal>()
        var savedProfile: RemoteProfile? = null
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { signals, _ ->
            received.addAll(signals)
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("add", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(
                        viewModel = vm,
                        onBack = {},
                        onRemoteCreated = { savedProfile = it }
                    )
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            val first = buttons.getValue("tv_1")
            val sourceLabel = localizedButtonLabel(first.last(), app)
            val okLabel = localizedButtonLabel(first[first.lastIndex - 1], app)
            val powerLabel = localizedButtonLabel(first.first(), app)

            // 1. Test SOURCE -> confirm No response -> cascades {tv_1, tv_2} and auto-advances straight to tv_3 with Undo available.
            compose.onNodeWithContentDescription(sourceLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(1, received.size)
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals("tv_3", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(setOf("tv_3", "tv_4"), vm.uiState.value.activeCandidateIds)
            assertEquals(PairingCandidateStatus.NARROWED, vm.uiState.value.candidateStatus)
            compose.onNodeWithTag("pairing_auto_advance_notice").assertIsDisplayed()
            compose.onNodeWithTag("pairing_undo_feedback").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("pairing_restore_candidates").assertIsDisplayed().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_feedback_no_response.webp",
                roborazziOptions = screenshotOptions
            )

            // 2. Undo last feedback -> restores all 4 candidates, returns to tv_1, and resets SOURCE to untested without transmitting.
            compose.onNodeWithTag("pairing_undo_feedback").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_1" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(1, received.size)
            assertEquals(setOf("tv_1", "tv_2", "tv_3", "tv_4"), vm.uiState.value.activeCandidateIds)
            assertEquals("tv_1_source", vm.uiState.value.recommendedKeyId)
            compose.onNode(
                hasContentDescription(sourceLabel) and SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    app.getString(R.string.pairing_result_untested)
                )
            ).assertIsDisplayed()

            // 3. Re-test SOURCE -> No response -> immediately auto-advances to tv_3 (skipping tv_2) without auto-transmit.
            compose.onNodeWithContentDescription(sourceLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(2, received.size)
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(2, received.size)
            assertEquals("tv_3_ok", vm.uiState.value.recommendedKeyId)
            assertEquals(listOf("tv_3_ok"), vm.uiState.value.distinguishingKeys.toList())

            // 4. Open manual scheme picker -> inspect candidate statuses and verify derived state on tv_2.
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_scheme_list").assertIsDisplayed()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_manual_scheme_dialog.webp",
                roborazziOptions = screenshotOptions
            )
            compose.onNodeWithText(app.getString(R.string.screen_code_position, 2, 4)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_2" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(2, received.size)
            assertEquals(PairingResult.INVALID, vm.uiState.value.observations["tv_2_source"]?.result)
            assertEquals("tv_1", vm.uiState.value.observations["tv_2_source"]?.derivedFrom?.remoteId)

            // Return to tv_3 via manual scheme picker.
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_code_position, 3, 4)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            // 5. Confirm OK = VALID -> narrows to {tv_3}, next recommended key becomes untested distinguishing SOURCE or POWER.
            compose.onNodeWithContentDescription(okLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(3, received.size)
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_3"), vm.uiState.value.activeCandidateIds)
            assertTrue(vm.uiState.value.isConvergedReadyToSave)
            assertEquals("tv_3_source", vm.uiState.value.recommendedKeyId)
            compose.onNodeWithTag("pairing_converged_save_banner").assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_next_code)).assertIsNotEnabled()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_previous_code)).assertIsNotEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_feedback_narrowed_valid.webp",
                roborazziOptions = screenshotOptions
            )

            // Confirm POWER = VALID -> Use this code set -> Save remote profile.
            compose.onNodeWithContentDescription(powerLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(4, received.size)
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_3_ok", "tv_3_power"), vm.uiState.value.verifiedFunctions)

            compose.onNodeWithText(app.getString(R.string.screen_use_code)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.CONFIRM
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                savedProfile != null
            }
            assertEquals("tv_3", savedProfile?.id)
            assertTrue(savedProfile!!.verifiedFunctions.containsAll(listOf(ButtonKey.OK.name, ButtonKey.POWER.name)))
        } finally {
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun feedbackControlsRemainReachableAtNarrowWidthAndDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "示例", "Example", "example", 4)
        val models = (1..4).map { IrRemoteModel("tv_$it", 1, "电视", 1, "示例", "Example", it, "方案$it", 4) }
        val buttons = models.associate { model ->
            val id = model.remoteId
            id to listOf(
                RemoteButton("${id}_power", "电源", key = ButtonKey.POWER, iconName = "power", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("${id}_ok", "OK", key = ButtonKey.OK, rawPattern = listOf(9000, 4500, 640 + model.modelId)),
                RemoteButton("${id}_source", "信源", key = ButtonKey.SOURCE, iconName = "input",
                    rawPattern = listOf(9000, 4500, if (model.modelId > 2) 660 else 670))
            )
        }
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = buttons.getValue(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(model.remoteId, model.modelName, buttons = buttons.getValue(model.remoteId))
        }
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("narrow", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val sourceLabel = localizedButtonLabel(buttons.getValue("tv_1").last(), app)
            compose.onNodeWithContentDescription(sourceLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_3" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val minTouch = with(compose.density) { 48f * density }
            val schemeButtonBounds = compose.onNodeWithTag("pairing_select_scheme_button")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
            assertTrue("pairing_select_scheme_button height >= 48dp", schemeButtonBounds.height >= minTouch - 1f)
            compose.onNodeWithTag("pairing_auto_advance_notice").performScrollTo().assertIsDisplayed()
            for (tag in listOf(
                "pairing_undo_feedback",
                "pairing_restore_candidates"
            )) {
                val bounds = compose.onNodeWithTag(tag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .fetchSemanticsNode()
                    .boundsInRoot
                assertTrue("$tag height >= 48dp", bounds.height >= minTouch - 1f)
            }
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_feedback_narrow_large.webp",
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

    private fun createAcWizardFixture(): Triple<IrBrand, IrCatalog, MutableList<Pair<AcSettings, AcAction>>> {
        val category = IrCategory(2, "空调", "Air conditioner", "ac")
        val brand = IrBrand(20, "示例空调", "ExampleAC", "shilikongtiao", 2)
        val models = listOf(
            IrRemoteModel("ac_1", 2, "空调", 20, "示例空调", "ExampleAC", 1, "方案1", 6),
            IrRemoteModel("ac_2", 2, "空调", 20, "示例空调", "ExampleAC", 2, "方案2", 6)
        )
        val encodedCalls = mutableListOf<Pair<AcSettings, AcAction>>()
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String): Int? = when (sourceRemoteId) {
                "ac_1" -> 628
                "ac_2" -> 637
                else -> null
            }

            override suspend fun supportedModes(protocol: Int): List<AcMode> =
                listOf(AcMode.COOL, AcMode.HEAT, AcMode.FAN)

            override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean =
                !((action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) && settings.mode == AcMode.FAN)

            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
                encodedCalls += settings to action
                val marker = protocol * 10_000 +
                    (if (settings.powerOn) 1_000 else 0) +
                    settings.temperature * 10 +
                    (settings.counter and 1)
                return listOf(IrSignal.Raw(38000, intArrayOf(9000, 4500, marker)))
            }
        }
        fun acButtonsFor(remoteId: String): List<RemoteButton> = listOf(
            RemoteButton("${remoteId}_power_on", "开机", key = ButtonKey.POWER_ON, iconName = "power",
                sourceKeyType = AcAction.POWER_ON.keyType, acAction = AcAction.POWER_ON, rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("${remoteId}_temp_up", "升温", key = ButtonKey.TEMPERATURE_UP, iconName = "keyboard_arrow_up",
                sourceKeyType = AcAction.TEMP_UP.keyType, acAction = AcAction.TEMP_UP, rawPattern = listOf(9000, 4500, 561)),
            RemoteButton("${remoteId}_power_off", "关机", key = ButtonKey.POWER_OFF, iconName = "power",
                sourceKeyType = AcAction.POWER_OFF.keyType, acAction = AcAction.POWER_OFF, rawPattern = listOf(9000, 4500, 562)),
            RemoteButton("${remoteId}_temp_down", "降温", key = ButtonKey.TEMPERATURE_DOWN, iconName = "keyboard_arrow_down",
                sourceKeyType = AcAction.TEMP_DOWN.keyType, acAction = AcAction.TEMP_DOWN, rawPattern = listOf(9000, 4500, 563)),
            RemoteButton("${remoteId}_mode", "模式", key = ButtonKey.MODE, iconName = "tune",
                sourceKeyType = AcAction.MODE.keyType, acAction = AcAction.MODE, rawPattern = listOf(9000, 4500, 564)),
            RemoteButton("${remoteId}_fan", "风速", key = ButtonKey.FAN_SPEED, iconName = "air",
                sourceKeyType = AcAction.FAN.keyType, acAction = AcAction.FAN, rawPattern = listOf(9000, 4500, 565))
        )
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
            override suspend fun getTestKeysForRemote(remoteId: String) = acButtonsFor(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                RemoteProfile(
                    id = "saved_${model.remoteId}",
                    name = customName?.takeIf { it.isNotBlank() } ?: model.modelName,
                    category = DeviceCategory.AC,
                    sourceRemoteId = model.remoteId,
                    acProtocolId = encoder.protocolFor(model.remoteId),
                    buttons = acButtonsFor(model.remoteId)
                )
            override suspend fun initialAcTrialSettings(model: IrRemoteModel): AcSettings? =
                if (encoder.protocolFor(model.remoteId) != null) AcSettings() else null
            override suspend fun prepareAcTrialStep(
                model: IrRemoteModel,
                button: RemoteButton,
                currentSettings: AcSettings
            ): AcTrialStepResult = prepareStatefulAcTrialStep(
                encoder = encoder,
                protocol = checkNotNull(encoder.protocolFor(model.remoteId)),
                base = currentSettings,
                action = checkNotNull(button.acAction)
            )
        }
        return Triple(brand, catalog, encodedCalls)
    }

    @Test
    fun acPairingDisplaysTargetSettingDistinguishesConfirmationHandlesRetryUpperBoundDemoAndCandidateSwitch() {
        AppStrings.initialize(app)
        val tempDir = Files.createTempDirectory("roborazzi_ac_pairing_").toFile()
        val isolatedContext = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir() = tempDir
            override fun getDatabasePath(name: String) = java.io.File(tempDir, "db/$name").apply { parentFile?.mkdirs() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val (brand, catalog, encodedCalls) = createAcWizardFixture()
        val manager = IrTransmitterManager(isolatedContext, scope)
        val repo = RemoteRepository(isolatedContext, scope)
        val transmitted = mutableListOf<List<IrSignal>>()
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { signals, _ ->
            transmitted += signals
            Result.success(TransmissionReceipt(simulated = manager.forceMockMode.value))
        }.also { store.put("ac_wizard", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            encodedCalls.clear()

            val coolLabel = app.getString(AcMode.COOL.labelRes)
            val autoFanLabel = app.getString(R.string.control_fan_label, app.getString(AcFanSpeed.AUTO.labelRes))
            fun currentOnText(temp: Int) = app.getString(R.string.pairing_ac_trial_current_on, temp, coolLabel, autoFanLabel)
            fun targetOnText(temp: Int) = app.getString(R.string.pairing_ac_trial_target_on, temp, coolLabel, autoFanLabel)

            val buttons = vm.uiState.value.allPreviewButtons
            val tempUpLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.TEMP_UP }, app)
            val tempDownLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.TEMP_DOWN }, app)
            val powerOffLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.POWER_OFF }, app)
            val nextLabel = app.getString(R.string.screen_next_code)
            val prevLabel = app.getString(R.string.screen_previous_code)

            // Initial display shows 26°C baseline with 0 transmissions.
            assertEquals(0, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertIsDisplayed()
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_initial))
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertIsDisplayed()
                .assertTextEquals(currentOnText(26))
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_initial.webp",
                roborazziOptions = screenshotOptions
            )

            // 1. Tap Temp Up -> encodes 27°C, shows Sent awaiting confirmation (not confirmed yet).
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 1 && !vm.uiState.value.isSendingTest && vm.uiState.value.canConfirmTest
            }
            compose.waitForIdle()
            assertEquals(27, encodedCalls.last().first.temperature)
            assertEquals(628 * 10_000 + 1_000 + 27 * 10 + 0, (transmitted.last().single() as IrSignal.Raw).patternMicros[2])
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_sent))
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(targetOnText(27))
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_sent_unconfirmed.webp",
                roborazziOptions = screenshotOptions
            )

            // Confirm Responded -> status clearly updates to Confirmed effective without extra transmit.
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(1, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_confirmed))
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(targetOnText(27))
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_confirmed.webp",
                roborazziOptions = screenshotOptions
            )

            // 2. Tap Temp Up again -> 28°C, then Temp Down -> 27°C (checks 27, 28, 27°C sequence).
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 2 && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(targetOnText(28))

            compose.onNodeWithContentDescription(tempDownLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 3 && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            assertEquals(listOf(27, 28, 27), encodedCalls.map { it.first.temperature })
            assertEquals(listOf(0, 1, 0), encodedCalls.map { it.first.counter })
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(targetOnText(27))

            // 3. Mark No response on 27°C -> reverts displayed baseline to 28°C and allows Retry.
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_no_response))
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(currentOnText(28))
            compose.onNodeWithTag("pairing_retry_no_response").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 4 && !vm.uiState.value.isSendingTest && vm.uiState.value.canConfirmTest
            }
            compose.waitForIdle()
            assertEquals(27, encodedCalls.last().first.temperature)
            assertEquals(1, encodedCalls.last().first.counter)
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(targetOnText(27))
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()

            // 4. Step up to 30°C upper bound -> Temp Up disables and sends nothing further.
            repeat(3) { step ->
                val expectedCount = 5 + step
                compose.onNodeWithContentDescription(tempUpLabel).performClick()
                compose.waitUntil(5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    transmitted.size == expectedCount && !vm.uiState.value.isSendingTest
                }
                compose.waitForIdle()
            }
            assertEquals(30, encodedCalls.last().first.temperature)
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(targetOnText(30))
            compose.onNodeWithContentDescription(tempUpLabel).assertIsNotEnabled()
            assertEquals(7, transmitted.size)

            // 5. Tap Power Off -> encodes powerOn=false and shows Target setting: Off.
            compose.onNodeWithContentDescription(powerOffLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 8 && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            assertFalse(encodedCalls.last().first.powerOn)
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_target_off))

            // 6. ac_2 was excluded when ac_1 matched; open scheme picker to inspect ac_2 (starts fresh at 26°C, 0 auto-transmits),
            // then prev returns directly to active ac_1 (restores Off).
            compose.onNodeWithContentDescription(nextLabel).assertIsNotEnabled()
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_code_position, 2, 2)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "ac_2" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(8, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_initial))
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(currentOnText(26))

            compose.onNodeWithContentDescription(prevLabel).assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "ac_1" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(8, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_target_off))

            // 7. Demo channel isolates state (starts at 26°C, shows simulated status, cannot confirm, 0 auto-transmits).
            compose.runOnIdle { manager.setForceMockMode(true) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.acTrialState?.simulated == true
            }
            compose.waitForIdle()
            assertEquals(8, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_initial_demo))
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(currentOnText(26))

            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 9 && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            assertEquals(27, encodedCalls.last().first.temperature)
            assertFalse(vm.uiState.value.canConfirmTest)
            assertEquals(AcTrialStatus.SIMULATED, vm.uiState.value.acTrialState?.status)
            compose.onNodeWithTag("pairing_ac_trial_status")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_status_simulated))
            compose.onNodeWithTag("pairing_ac_trial_summary").assertTextEquals(targetOnText(27))
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_demo.webp",
                roborazziOptions = screenshotOptions
            )

            // Switch back to real channel -> restores real candidate state with 0 auto-transmits.
            compose.runOnIdle { manager.setForceMockMode(false) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.acTrialState?.simulated == false
            }
            compose.waitForIdle()
            assertEquals(9, transmitted.size)
            compose.onNodeWithTag("pairing_ac_trial_summary")
                .assertTextEquals(app.getString(R.string.pairing_ac_trial_target_off))
        } finally {
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun acPairingTrialSummaryRemainsReadableAtNarrowWidthAndDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val (brand, catalog, _) = createAcWizardFixture()
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("ac_narrow", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val tempUpLabel = localizedButtonLabel(
                vm.uiState.value.allPreviewButtons.single { it.acAction == AcAction.TEMP_UP },
                app
            )
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_ac_trial_status").assertIsDisplayed()
            compose.onNodeWithTag("pairing_ac_trial_summary").assertIsDisplayed()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_narrow_large.webp",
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
