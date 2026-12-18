package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.prepareStatefulAcTrialStep
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AcTrialStatus
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.PairingCandidateStatus
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.activePairingStageButton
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

    private fun cycleToButton(targetLabel: String, maxSteps: Int = 12) {
        repeat(maxSteps) {
            if (compose.onAllNodes(hasContentDescription(targetLabel)).fetchSemanticsNodes().isNotEmpty()) {
                return
            }
            compose.onNodeWithTag("pairing_switch_key_button").assertIsDisplayed().performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription(targetLabel).assertIsDisplayed()
    }

    @Test
    fun balancedSourceRanksFirstOnSingleKeyStageAndAdvancesAutomaticallyAfterConfirmation() {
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
            val chUpLabel = localizedButtonLabel(first[7], app)
            val next = compose.onNodeWithContentDescription(app.getString(R.string.screen_next_code))

            assertEquals(models, vm.uiState.value.remotes)
            assertEquals(listOf("tv_1_source", "tv_1_ok"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("tv_1_source", vm.uiState.value.recommendedKeyId)

            // Only the top recommended key is shown on stage; no "Recommended:" text or "Test keys / All keys" tabs.
            source.assertIsDisplayed()
            ok.assertDoesNotExist()
            power.assertDoesNotExist()
            compose.onNodeWithTag("pairing_recommended_next_key").assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_test_keys)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_all_keys)).assertDoesNotExist()
            compose.onNodeWithTag("pairing_switch_key_button").assertIsDisplayed()

            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ranked_before.webp",
                roborazziOptions = screenshotOptions
            )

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
            compose.waitForIdle()

            // Bottom bar swaps cleanly in-place to response confirmation without stacking "Use this code set" underneath.
            compose.onNodeWithTag("pairing_answers_group").assertIsDisplayed()
            compose.onNodeWithTag("pairing_confirmation_toolbar").assertDoesNotExist()

            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_1_source"), vm.uiState.value.verifiedFunctions)
            assertEquals(setOf("tv_1", "tv_2"), vm.uiState.value.activeCandidateIds)

            // Stage automatically advances to the next recommended key (Power/VolUp) and bottom bar returns to "Use this code set".
            compose.onNodeWithTag("pairing_confirmation_toolbar").assertIsDisplayed()
            compose.onNodeWithTag("pairing_answers_group").assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ranked_confirmed.webp",
                roborazziOptions = screenshotOptions
            )

            // Lightweight "Try another key" cycles through the scheme's keys cleanly.
            cycleToButton(chUpLabel)
            node(first[7]).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                received.size == 2 && vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            assertEquals(first[7].toIrSignal(), received.last())
            assertEquals("tv_1_ch_up", vm.uiState.value.testedButton?.id)
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()

            // With activeCandidateIds = {tv_1, tv_2}, Next cycles within active candidates and skips excluded tv_3/tv_4.
            next.assertIsEnabled().performClick()
            compose.waitForIdle()
            assertEquals(models[1], vm.uiState.value.currentRemote)
            next.assertIsEnabled().performClick()
            compose.waitForIdle()
            assertEquals(models[0], vm.uiState.value.currentRemote)

            // Manual picker can still open excluded tv_3, reusing derived CH_UP conclusion.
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
        } finally {
            release.complete(Unit)
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
        }
    }

    @Test
    fun switchingSchemeStaysEnabledDuringFastLoadAndResetsStageKeyOnReturn() {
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
            val powerLabel = localizedButtonLabel(buttonsFor("sony_1")[0], app)
            val volUpLabel = localizedButtonLabel(buttonsFor("sony_2")[1], app)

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

            // Cycle to Volume+ on scheme 2, then switch back to scheme 1 and confirm scheme 1 starts at its recommended key.
            compose.onNodeWithTag("pairing_switch_key_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(volUpLabel).assertIsDisplayed()

            compose.onNodeWithContentDescription(prevLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemoteIndex == 0
            }
            compose.waitForIdle()
            compose.onNodeWithText(pos1).assertExists()
            compose.onNodeWithContentDescription(powerLabel).assertIsDisplayed()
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
    fun feedbackFlowCoversAutoAdvanceAllUnresponsiveDialogManualPickerValidAndSave() {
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
                RemoteProfile(
                    model.remoteId,
                    customName?.takeIf { it.isNotBlank() } ?: model.modelName,
                    buttons = buttons.getValue(model.remoteId)
                )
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

            // 1. Test SOURCE -> No response -> cascades {tv_1, tv_2} and auto-advances straight to tv_3 with zero status clutter.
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
            compose.onNodeWithContentDescription(okLabel).assertIsDisplayed()
            compose.onNodeWithTag("pairing_auto_advance_notice").assertDoesNotExist()
            compose.onNodeWithTag("pairing_candidate_status_notice").assertDoesNotExist()
            compose.onNodeWithTag("pairing_undo_feedback").assertDoesNotExist()
            compose.onNodeWithTag("pairing_restore_candidates").assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_feedback_no_response.webp",
                roborazziOptions = screenshotOptions
            )

            // 2. Open manual scheme picker -> clean grouped rows without noisy inline subtitles.
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_scheme_list").assertIsDisplayed()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_manual_scheme_dialog.webp",
                roborazziOptions = screenshotOptions
            )
            compose.onNodeWithText(app.getString(R.string.screen_cancel)).performClick()
            compose.waitForIdle()

            // 3. Exhaust remaining candidates (tv_3 OK -> No response -> tv_4 Power -> No response) -> guided dialog appears.
            compose.onNodeWithContentDescription(okLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_4" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            assertEquals("tv_4_source", vm.uiState.value.recommendedKeyId)
            compose.onNodeWithContentDescription(sourceLabel).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitForIdle()
            assertEquals(PairingCandidateStatus.ALL_NO_RESPONSE, vm.uiState.value.candidateStatus)
            compose.onNodeWithTag("pairing_all_unresponsive_dialog").assertIsDisplayed()
            compose.onNodeWithTag("pairing_candidate_status_notice").assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_all_unresponsive_dialog.webp",
                roborazziOptions = screenshotOptions
            )

            // Restart from the guided dialog -> clears observations and returns cleanly to tv_1.
            compose.onNodeWithTag("pairing_all_unresponsive_restart").performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "tv_1" &&
                    vm.uiState.value.observations.isEmpty() &&
                    !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_all_unresponsive_dialog").assertDoesNotExist()

            // 4. Test SOURCE -> No response -> jumps to tv_3 -> confirm OK = VALID -> auto-advances to next key and highlights Save.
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

            compose.onNodeWithContentDescription(okLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(setOf("tv_3"), vm.uiState.value.activeCandidateIds)
            assertTrue(vm.uiState.value.isConvergedReadyToSave)
            assertEquals("tv_3_source", vm.uiState.value.recommendedKeyId)
            compose.onNodeWithContentDescription(sourceLabel).assertIsDisplayed()
            compose.onNodeWithTag("pairing_converged_save_banner").assertDoesNotExist()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_next_code)).assertIsNotEnabled()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_previous_code)).assertIsNotEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_feedback_narrowed_valid.webp",
                roborazziOptions = screenshotOptions
            )

            // Switch to POWER -> confirm VALID -> Use this code set -> Save remote profile.
            cycleToButton(powerLabel)
            compose.onNodeWithContentDescription(powerLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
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

            val switchKeyBounds = compose.onNodeWithTag("pairing_switch_key_button")
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
            assertTrue("pairing_switch_key_button height >= 48dp", switchKeyBounds.height >= minTouch - 1f)

            val useCodeBounds = compose.onNodeWithTag("pairing_confirmation_toolbar")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
            assertTrue("pairing_confirmation_toolbar height >= 48dp", useCodeBounds.height >= minTouch - 1f)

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

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun narrowSweepPausesAndReturnsToTheEarlierAcTrialWithoutSendingAgain() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val (brand, catalog, _) = createAcWizardFixture()
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val firstSend = CompletableDeferred<Unit>()
        val sent = mutableListOf<List<IrSignal>>()
        val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { signals, _ ->
            sent += signals
            firstSend.await()
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("sweep", it) }
        try {
            assertEquals(2f, app.resources.configuration.fontScale, 0.01f)
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            val looper = Shadows.shadowOf(Looper.getMainLooper())
            fun waitForState(condition: () -> Boolean) {
                compose.waitUntil(5_000) {
                    looper.idle()
                    condition()
                }
                compose.waitForIdle()
            }
            val toggle = compose.onNodeWithTag("pairing_auto_sweep_toggle")
            val previous = compose.onNodeWithTag("pairing_sweep_previous")
            waitForState { vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading }
            previous.assertDoesNotExist()
            toggle.assertIsDisplayed().assertIsEnabled().performClick()
            waitForState { vm.uiState.value.isSendingTest && sent.size == 1 }
            compose.onNodeWithTag("pairing_auto_sweep_hint").assertIsDisplayed()
            toggle.assertIsEnabled().performClick()
            waitForState { !vm.uiState.value.isAutoSweeping }
            toggle.assertIsNotEnabled()
            firstSend.complete(Unit)
            waitForState { vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest }
            val first = checkNotNull(vm.uiState.value.acTrialState)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, first.status)
            assertTrue(first.settings.powerOn)
            previous.assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_sweep_paused_narrow_large.webp",
                roborazziOptions = screenshotOptions
            )
            toggle.assertIsEnabled().performClick()
            looper.idleFor(java.time.Duration.ofMillis(1_500))
            waitForState { vm.uiState.value.autoSweepComplete }
            assertEquals(2, sent.size)
            assertEquals("ac_2", vm.uiState.value.currentRemote?.remoteId)
            toggle.assertIsNotEnabled()
            previous.assertIsDisplayed().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_sweep_last_narrow_large.webp",
                roborazziOptions = screenshotOptions
            )
            previous.performClick()
            waitForState { vm.uiState.value.currentRemote?.remoteId == "ac_1" && vm.uiState.value.canConfirmTest }
            assertEquals(first, vm.uiState.value.acTrialState)
            assertEquals(2, sent.size)
            previous.assertDoesNotExist()
            compose.onNodeWithTag("pairing_answers_group").assertIsDisplayed()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_sweep_return_narrow_large.webp",
                roborazziOptions = screenshotOptions
            )
            compose.onNodeWithText(app.getString(R.string.screen_responded)).assertIsDisplayed().performClick()
            waitForState { vm.uiState.value.acTrialState?.status == AcTrialStatus.CONFIRMED_EFFECTIVE }
            assertEquals(first.settings, vm.uiState.value.acTrialState?.settings)
            assertEquals(2, sent.size)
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
    fun acPairingEncodesTargetSettingsOnCleanSingleKeyStageWithoutTrialStatusCard() {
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

            val buttons = vm.uiState.value.allPreviewButtons
            val tempUpLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.TEMP_UP }, app)
            val tempDownLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.TEMP_DOWN }, app)
            val powerOffLabel = localizedButtonLabel(buttons.single { it.acAction == AcAction.POWER_OFF }, app)
            val nextLabel = app.getString(R.string.screen_next_code)
            val prevLabel = app.getString(R.string.screen_previous_code)

            // Initial display omits the AC trial status/settings card while keeping 26°C baseline internally.
            assertEquals(0, transmitted.size)
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)
            compose.onNodeWithTag("pairing_ac_trial_card").assertDoesNotExist()
            compose.onNodeWithTag("pairing_ac_trial_status").assertDoesNotExist()
            compose.onNodeWithTag("pairing_ac_trial_summary").assertDoesNotExist()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_initial.webp",
                roborazziOptions = screenshotOptions
            )

            // 1. Cycle to Temp Up and tap -> encodes 27°C and swaps bottom bar to confirmation.
            cycleToButton(tempUpLabel)
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 1 && !vm.uiState.value.isSendingTest && vm.uiState.value.canConfirmTest
            }
            compose.waitForIdle()
            assertEquals(27, encodedCalls.last().first.temperature)
            assertEquals(628 * 10_000 + 1_000 + 27 * 10 + 0, (transmitted.last().single() as IrSignal.Raw).patternMicros[2])
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_sent_unconfirmed.webp",
                roborazziOptions = screenshotOptions
            )

            // Confirm Responded -> stage auto-advances to next key without extra transmit, ac_2 is excluded.
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(1, transmitted.size)
            assertEquals(AcTrialStatus.CONFIRMED_EFFECTIVE, vm.uiState.value.acTrialState?.status)
            assertNotEquals("ac_1_temp_up", activePairingStageButton(vm.uiState.value)?.id)
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_confirmed.webp",
                roborazziOptions = screenshotOptions
            )

            // 2. Step Temp Up to 28°C, then Temp Down to 27°C -> mark No response -> reverts baseline to 28°C.
            cycleToButton(tempUpLabel)
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 2 && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertEquals(28, vm.uiState.value.acTrialState?.settings?.temperature)

            cycleToButton(tempDownLabel)
            compose.onNodeWithContentDescription(tempDownLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 3 && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_no_response)).performClick()
            compose.waitForIdle()
            assertEquals(28, vm.uiState.value.acTrialState?.settings?.temperature)

            // 3. Step up twice more to 30°C upper bound -> once confirmed at 30°C, Temp Up is automatically skipped on stage.
            repeat(2) { step ->
                val expectedCount = 4 + step
                cycleToButton(tempUpLabel)
                compose.onNodeWithContentDescription(tempUpLabel).performClick()
                compose.waitUntil(5_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    transmitted.size == expectedCount && !vm.uiState.value.isSendingTest
                }
                compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
                compose.waitForIdle()
            }
            assertEquals(30, vm.uiState.value.acTrialState?.settings?.temperature)
            assertNotEquals("ac_1_temp_up", activePairingStageButton(vm.uiState.value)?.id)

            // 4. Tap Power Off -> encodes powerOn=false.
            cycleToButton(powerOffLabel)
            compose.onNodeWithContentDescription(powerOffLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 6 && !vm.uiState.value.isSendingTest
            }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertFalse(encodedCalls.last().first.powerOn)

            // 5. Open scheme picker to inspect ac_2, then prev returns directly to active ac_1.
            compose.onNodeWithContentDescription(nextLabel).assertIsNotEnabled()
            compose.onNodeWithTag("pairing_select_scheme_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_code_position, 2, 2)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "ac_2" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(6, transmitted.size)
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)

            compose.onNodeWithContentDescription(prevLabel).assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.currentRemote?.remoteId == "ac_1" && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertEquals(6, transmitted.size)
            assertEquals(false, vm.uiState.value.acTrialState?.settings?.powerOn)

            // 6. Demo channel isolates state and does not enter confirmation state.
            compose.runOnIdle { manager.setForceMockMode(true) }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.acTrialState?.simulated == true
            }
            compose.waitForIdle()
            cycleToButton(tempUpLabel)
            compose.onNodeWithContentDescription(tempUpLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                transmitted.size == 7 && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            assertEquals(27, encodedCalls.last().first.temperature)
            assertFalse(vm.uiState.value.canConfirmTest)
            assertEquals(AcTrialStatus.SIMULATED, vm.uiState.value.acTrialState?.status)
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/code_matching_ac_trial_demo.webp",
                roborazziOptions = screenshotOptions
            )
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
    fun acPairingSingleKeyStageRemainsReadableAtNarrowWidthAndDoubleFontScale() {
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
            val stageKey = checkNotNull(activePairingStageButton(vm.uiState.value))
            val stageLabel = localizedButtonLabel(stageKey, app)
            compose.onNodeWithTag("pairing_ac_trial_card").assertDoesNotExist()
            compose.onNodeWithContentDescription(stageLabel).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest
            }
            compose.waitForIdle()
            compose.onNodeWithTag("pairing_answers_group").assertIsDisplayed()
            compose.onNodeWithTag("pairing_confirmation_toolbar").assertDoesNotExist()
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
