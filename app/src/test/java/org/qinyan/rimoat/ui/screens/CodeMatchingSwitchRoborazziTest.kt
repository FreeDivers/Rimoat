package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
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
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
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
            repeat(2) {
                next.assertIsEnabled().performClick()
                compose.waitForIdle()
            }
            assertEquals(models[2], vm.uiState.value.currentRemote)
            assertEquals(listOf("tv_3_source", "tv_3_ok"), vm.uiState.value.distinguishingKeys.toList())
            assertTrue(vm.uiState.value.verifiedFunctions.isEmpty())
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
            scope.cancel()
        }
    }
}
