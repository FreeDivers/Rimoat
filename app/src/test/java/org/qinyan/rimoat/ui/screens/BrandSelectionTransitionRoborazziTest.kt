package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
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
class BrandSelectionTransitionRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun testButtons(): List<RemoteButton> = listOf(
        RemoteButton("power", "电源", key = ButtonKey.POWER, iconName = "power", rawPattern = listOf(9000, 4500, 560)),
        RemoteButton("vol_up", "音量+", key = ButtonKey.VOLUME_UP, iconName = "volume_up", rawPattern = listOf(9000, 4500, 570)),
        RemoteButton("vol_down", "音量-", key = ButtonKey.VOLUME_DOWN, iconName = "volume_down", rawPattern = listOf(9000, 4500, 580)),
        RemoteButton("mute", "静音", key = ButtonKey.MUTE, iconName = "mute", rawPattern = listOf(9000, 4500, 590))
    )

    @Test
    fun selectingPopularBrandDoesNotFlashOrGrayOutCardsDuringTransition() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val category = IrCategory(1, "电视", "TV", "tv")
        val brands = listOf(
            IrBrand(483, "小米", "Xiaomi", "xiaomi", 5),
            IrBrand(58, "索尼", "Sony", "suoni", 4),
            IrBrand(27, "海信", "Hisense", "haixin", 4),
            IrBrand(59, "TCL", "TCL", "tcl", 3),
            IrBrand(60, "创维", "Skyworth", "chuangwei", 3),
            IrBrand(49, "三星", "Samsung", "sanxing", 3)
        )
        val remotesGate = CompletableDeferred<Unit>()
        val model = IrRemoteModel("xiaomi_tv_1", 1, "电视", 483, "小米", "Xiaomi", 1, "方案1", 1)
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = brands
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> {
                remotesGate.await()
                return listOf(model)
            }
            override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                val buttons = testButtons()
                return buttons[0] to buttons[1]
            }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
                RemoteProfile(model.remoteId, customName ?: model.remoteId, buttons = testButtons())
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
                vm.uiState.value.step == AddRemoteStep.BRAND &&
                    vm.uiState.value.brands.isNotEmpty() &&
                    !vm.uiState.value.isLoading
            }
            compose.waitForIdle()

            val popularHeading = app.getString(R.string.screen_popular_brands)
            compose.onNodeWithText(popularHeading).assertExists()
            compose.onAllNodesWithText("小米").onFirst().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/brand_selection_transition_before.webp",
                roborazziOptions = screenshotOptions
            )

            // Click popular brand card while DB query is briefly in flight (< 180ms).
            compose.onAllNodesWithText("小米").onFirst().performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(32L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
            assertFalse("Fast brand selection must not flash isLoading=true", vm.uiState.value.isLoading)
            compose.onAllNodesWithText("小米").onFirst().assertIsEnabled()
            compose.onAllNodesWithText("索尼").onFirst().assertIsEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/brand_selection_transition_fast_loading.webp",
                roborazziOptions = screenshotOptions
            )

            // Advance past the 180ms threshold to verify even slow loading keeps popular cards crisp (no gray wash).
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            assertTrue(vm.uiState.value.isLoading)
            compose.onAllNodesWithText("小米").onFirst().assertIsNotEnabled()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/brand_selection_transition_slow_loading.webp",
                roborazziOptions = screenshotOptions
            )

            // Release DB load and confirm smooth arrival on the code matching wizard.
            remotesGate.complete(Unit)
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val matchTitle = app.getString(R.string.screen_match_brand, "小米")
            compose.onNodeWithText(matchTitle).assertExists()
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/brand_selection_transition_after.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            compose.runOnIdle { store.clear() }
            scope.cancel()
        }
    }
}
