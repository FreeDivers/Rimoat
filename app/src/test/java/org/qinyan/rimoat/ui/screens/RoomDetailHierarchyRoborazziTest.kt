package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RoomDetailHierarchyRoborazziTest {
    @get:Rule val composeRule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = RuntimeEnvironment.getApplication()
    private val repository by lazy { RemoteRepository(app, scope) }
    private val transmitter by lazy { IrTransmitterManager(app, scope) }
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun release() {
        transmitter.release()
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
    }

    private fun fixture(): PageViewModelFixture {
        AppStrings.initialize(app)
        runBlocking { repository.awaitLoaded() }
        return PageViewModelFixture(repository, transmitter, ThemePreferences(app), BackupFileStore(app))
    }

    private fun waitFor(condition: () -> Boolean) =
        composeRule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); condition() }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        composeRule.onRoot().captureRoboImage(
            "src/test/screenshots/room_detail_hierarchy_$name.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun portraitEmptyRoomUsesTopBarActionsAndCenteredEmptyState() {
        val vm = fixture()
        runBlocking { repository.editRoom(null, "书房") }
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RoomManagementScreen(vm.rooms) {}
            }
        }
        composeRule.onNodeWithText("书房").performClick()
        composeRule.waitForIdle()

        // Top bar hosts direct rename and remove icon buttons; empty state centers copy + assign CTA.
        val renameAction = composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename))
        val removeAction = composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room))
        renameAction.assertIsDisplayed().assertHasClickAction()
        removeAction.assertIsDisplayed().assertHasClickAction()
        composeRule.onNodeWithText(app.getString(R.string.screen_remote_count, 0)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        val assignButton = composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes))
        assignButton.assertIsDisplayed().assertHasClickAction()
        capture("portrait_empty_light")

        // Enter assigning mode with zero remotes in library: top-bar room actions hide, centered empty state + Done bar remain.
        assignButton.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed()
        capture("portrait_assign_empty_light")
        composeRule.onNodeWithText(app.getString(R.string.screen_done)).performClick()
        composeRule.waitForIdle()

        // Rename via top bar icon updates the displayed title.
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("影音室")
        composeRule.onNodeWithText(app.getString(R.string.screen_save)).performClick()
        waitFor {
            repository.rooms.value == listOf("影音室") &&
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasText("影音室") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()

        // Remove via top bar icon opens confirmation and returns to room list.
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText(app.getString(R.string.screen_remove)) and hasAnyAncestor(isDialog())).performClick()
        waitFor { repository.rooms.value.isEmpty() }
        composeRule.onNodeWithText(app.getString(R.string.screen_manage_rooms)).assertIsDisplayed()

        // Unassigned empty room hides top-bar room actions and assign button.
        composeRule.onNodeWithText(app.getString(R.string.screen_unassigned)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        capture("portrait_unassigned_empty_light")
    }

    @Test
    fun portraitPopulatedRoomShowsCountHeaderAndCollapsesTopBarOnScroll() {
        val vm = fixture()
        runBlocking {
            repeat(18) { index ->
                repository.saveRemote(
                    RemoteProfile(
                        id = "living_$index",
                        name = "客厅设备 ${index + 1}",
                        category = if (index % 2 == 0) DeviceCategory.TV else DeviceCategory.AC,
                        room = "客厅"
                    )
                )
            }
        }
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RoomManagementScreen(vm.rooms) {}
            }
        }
        composeRule.onNodeWithText("客厅").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertIsDisplayed()
        composeRule.onNode(hasText(app.getString(R.string.screen_remote_count, 18)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).assertIsDisplayed().assertHeightIsAtLeast(52.dp)
        capture("portrait_populated_dark")

        val list = composeRule.onNode(hasScrollAction())
        val initialTop = list.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
        composeRule.waitForIdle()
        val collapsedTop = list.fetchSemanticsNode().boundsInRoot.top
        assertTrue("Expected portrait room detail MediumFlexibleTopAppBar to collapse on scroll", collapsedTop < initialTop)
        capture("portrait_populated_collapsed_dark")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w640dp-h360dp-land-mdpi")
    fun landscapeEmptyRoomAlignsTopBarActionsAndRightPaneEmptyState() {
        val vm = fixture()
        runBlocking { repository.editRoom(null, "书房") }
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RoomManagementScreen(vm.rooms) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText(app.getString(R.string.screen_new_room))
            .filter(hasAnyAncestor(hasTestTag("two_pane_primary"))).assertCountEquals(1).onFirst().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).assertIsDisplayed()
        capture("landscape_empty_light")

        // Switching to Unassigned hides top-bar room actions and assign button.
        composeRule.onAllNodesWithText(app.getString(R.string.screen_unassigned))
            .filter(hasAnyAncestor(hasTestTag("two_pane_primary"))).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        capture("landscape_unassigned_empty_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi")
    fun narrowLargeFontAmoledEmptyRoomKeepsControlsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        val vm = fixture()
        runBlocking { repository.editRoom(null, "客厅") }
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                RoomManagementScreen(vm.rooms) {}
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        composeRule.onNodeWithText("客厅").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rename)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_no_remotes)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).performScrollTo().assertIsDisplayed()
        capture("narrow_large_amoled_empty")
    }
}
