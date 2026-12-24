package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeLastRemoteTransitionRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val store = ViewModelStore()
    private lateinit var manager: IrTransmitterManager
    private val soleRemote = RemoteProfile(
        id = "sole_tv",
        name = "客厅电视",
        brand = "索尼",
        room = "客厅",
        category = DeviceCategory.TV
    )
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun cleanup() {
        compose.runOnUiThread { store.clear() }
        if (::manager.isInitialized) manager.release()
        runBlocking { job.cancelAndJoin() }
    }

    private fun showHome(
        profiles: List<RemoteProfile> = listOf(soleRemote),
        dark: Boolean = false,
        pureBlackBackground: Boolean = false
    ): PageViewModelFixture {
        AppStrings.initialize(app)
        app.filesDir.resolve("remotes").deleteRecursively()
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            profiles.forEach { repository.saveRemote(it) }
        }
        manager = IrTransmitterManager(app, scope)
        val vm = PageViewModelFixture(
            repository,
            manager,
            ThemePreferences(app),
            BackupFileStore(app)
        )
        store.put("home", vm)
        compose.setContent {
            IrRemoteTheme(
                darkTheme = dark,
                dynamicColor = false,
                pureBlackBackground = pureBlackBackground
            ) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == profiles.size
        }
        compose.waitForIdle()
        return vm
    }

    private fun settleAnimations() {
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        compose.waitForIdle()
    }

    private fun waitConditionManual(condition: () -> Boolean) {
        runBlocking {
            withTimeout(5_000) {
                while (!condition()) {
                    compose.mainClock.advanceTimeByFrame()
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
        }
    }

    private fun capture(name: String) = screenshotDifferences.collectScreenshotDifference {
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/home_last_transition_$name.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun portraitRemoveLastRemoteAndUndoAnimatesFloatingToolbarAndCardSmoothly() {
        val vm = showHome()
        compose.onNodeWithText(soleRemote.name).assertIsDisplayed()
        val initialToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        capture("portrait_before")

        // Delete the sole remote via card menu and inspect intermediate frames manually.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, soleRemote.name)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
        waitConditionManual { vm.home.allRemotes.value.isEmpty() && vm.home.filteredRemotes.value.isEmpty() }

        // Advance ~64ms into the slide+fade exit animation: floating toolbar must be mid-exit, not snapped gone.
        repeat(4) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        val exitingToolbarNodes = compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes()
        assertTrue(
            "Floating toolbar should stay mounted and slide downward mid-exit",
            exitingToolbarNodes.isNotEmpty() && exitingToolbarNodes.first().boundsInRoot.top > initialToolbarTop + 1f
        )
        capture("portrait_exiting_mid")

        settleAnimations()
        assertEquals(
            "Floating toolbar should unmount once exit animation settles",
            0,
            compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes().size
        )
        assertEquals(
            "FAB menu should unmount once exit animation settles",
            0,
            compose.onAllNodesWithTag("home_fab_toggle").fetchSemanticsNodes().size
        )
        compose.onNodeWithText(app.getString(R.string.screen_no_saved_remotes)).assertIsDisplayed()
        val undoLabel = app.getString(R.string.screen_undo)
        compose.onNodeWithText(undoLabel).assertIsDisplayed()
        capture("portrait_empty")

        // Click Undo and verify floating toolbar rises smoothly, empty state never flashes filter-empty text,
        // and the restored card animates in rather than snapping at full opacity on frame 1.
        compose.onNodeWithText(undoLabel).performClick()
        waitConditionManual { vm.home.allRemotes.value.size == 1 && vm.home.filteredRemotes.value.size == 1 }
        waitConditionManual {
            compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(soleRemote.name).fetchSemanticsNodes().isNotEmpty()
        }

        // Advance ~48ms into the restore animation.
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        val enteringToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Floating toolbar should glide upward on undo (mid=$enteringToolbarTop vs resting=$initialToolbarTop)",
            enteringToolbarTop > initialToolbarTop + 1f
        )
        assertEquals(
            "Empty state must not flash filter-empty copy while fading out on undo",
            0,
            compose.onAllNodesWithText(app.getString(R.string.screen_filter_empty)).fetchSemanticsNodes().size
        )
        val midRestoreCardBitmap = compose.onNodeWithText(soleRemote.name).captureToImage().asAndroidBitmap()
        capture("portrait_restoring_mid")

        settleAnimations()
        val restoredToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        assertEquals("Floating toolbar should return to resting vertical position", initialToolbarTop, restoredToolbarTop, 1f)
        compose.onNodeWithText(soleRemote.name).assertIsDisplayed()
        val settledCardBitmap = compose.onNodeWithText(soleRemote.name).captureToImage().asAndroidBitmap()
        val cardDelta = meanRgbDifference(midRestoreCardBitmap, settledCardBitmap)
        assertTrue(
            "Restored card should visibly fade in instead of snapping directly to final appearance (delta=$cardDelta)",
            cardDelta > 2.0
        )
        capture("portrait_restored")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeRemoveLastRemoteAndUndoAnimatesFloatingToolbarAndCardSmoothly() {
        val vm = showHome(dark = true, pureBlackBackground = true)
        compose.onNodeWithText(soleRemote.name).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("two_pane_primary").fetchSemanticsNodes().size)
        val initialToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        capture("landscape_before")

        // Delete the sole remote via card menu.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, soleRemote.name)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
        waitConditionManual { vm.home.allRemotes.value.isEmpty() && vm.home.filteredRemotes.value.isEmpty() }

        repeat(4) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        val exitingToolbarNodes = compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes()
        assertTrue(
            "Landscape floating toolbar should exit smoothly (nodes=${exitingToolbarNodes.size})",
            exitingToolbarNodes.isNotEmpty() && exitingToolbarNodes.first().boundsInRoot.top > initialToolbarTop + 1f
        )
        capture("landscape_exiting_mid")

        settleAnimations()
        assertEquals(0, compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("home_fab_toggle").fetchSemanticsNodes().size)
        compose.onNodeWithText(app.getString(R.string.screen_no_saved_remotes)).assertIsDisplayed()
        capture("landscape_empty")

        // Undo and check smooth toolbar restore + card fade-in.
        val undoLabel = app.getString(R.string.screen_undo)
        compose.onNodeWithText(undoLabel).performClick()
        waitConditionManual { vm.home.allRemotes.value.size == 1 && vm.home.filteredRemotes.value.size == 1 }
        waitConditionManual {
            compose.onAllNodesWithTag("home_floating_toolbar").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(soleRemote.name).fetchSemanticsNodes().isNotEmpty()
        }

        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        val enteringToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Landscape floating toolbar should glide upward on undo (mid=$enteringToolbarTop vs initial=$initialToolbarTop)",
            enteringToolbarTop > initialToolbarTop + 1f
        )
        val midRestoreCardBitmap = compose.onNodeWithText(soleRemote.name).captureToImage().asAndroidBitmap()
        capture("landscape_restoring_mid")

        settleAnimations()
        val restoredToolbarTop = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot.top
        assertEquals("Landscape floating toolbar should restore resting position", initialToolbarTop, restoredToolbarTop, 1f)
        compose.onNodeWithText(soleRemote.name).assertIsDisplayed()
        val settledCardBitmap = compose.onNodeWithText(soleRemote.name).captureToImage().asAndroidBitmap()
        val cardDelta = meanRgbDifference(midRestoreCardBitmap, settledCardBitmap)
        assertTrue(
            "Landscape restored card should visibly fade in instead of snapping (delta=$cardDelta)",
            cardDelta > 2.0
        )
        capture("landscape_restored")
    }

    private fun meanRgbDifference(a: Bitmap, b: Bitmap): Double {
        val width = minOf(a.width, b.width)
        val height = minOf(a.height, b.height)
        if (width <= 0 || height <= 0) return 0.0
        var total = 0L
        val count = width * height
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pa = a.getPixel(x, y)
                val pb = b.getPixel(x, y)
                total += abs(Color.red(pa) - Color.red(pb)) +
                    abs(Color.green(pa) - Color.green(pb)) +
                    abs(Color.blue(pa) - Color.blue(pb))
            }
        }
        return total.toDouble() / (count * 3.0)
    }
}
