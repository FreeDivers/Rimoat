package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.*
import java.util.TimeZone
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.ErrorCollector
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState
import org.qinyan.rimoat.ui.learning.KeyLearnStatus
import org.qinyan.rimoat.ui.learning.LearningReviewContent
import org.qinyan.rimoat.ui.learning.WizardKeyItem
import org.qinyan.rimoat.ui.learning.WizardStep
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w640dp-h360dp-land-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ManagementLandscapeRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = RuntimeEnvironment.getApplication()
    private val originalTimeZone = TimeZone.getDefault()
    private val repositoryLazy = lazy { RemoteRepository(app, scope) }
    private val repository by repositoryLazy
    private val transmitter by lazy { IrTransmitterManager(app, scope) }
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))

    @After fun release() {
        TimeZone.setDefault(originalTimeZone)
        transmitter.release()
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        if (repositoryLazy.isInitialized()) repository.close()
    }

    private fun viewModel(): PageViewModelFixture {
        AppStrings.initialize(app)
        runBlocking { repository.awaitLoaded() }
        return PageViewModelFixture(repository, transmitter, ThemePreferences(app), BackupFileStore(app))
    }
    private fun capture(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage("src/test/screenshots/management_landscape_$name.webp", roborazziOptions = options)
        }
    }
    private fun captureDialog(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog()).captureRoboImage("src/test/screenshots/management_landscape_$name.webp", roborazziOptions = options)
        }
    }
    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); condition() }
    private fun assertPanes() {
        val left = composeRule.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
        val right = composeRule.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
        assertTrue(left.right < right.left)
        assertEquals(left.top, right.top, .1f)
    }

    @Test fun roomSelectionAndAssignmentUpdateBothPanes() {
        val vm = viewModel()
        runBlocking {
            repository.saveRemote(RemoteProfile("room_tv", "客厅电视", room = "客厅", category = DeviceCategory.TV))
            repository.saveRemote(RemoteProfile("room_fan", "卧室风扇", room = "卧室", category = DeviceCategory.FAN))
        }
        composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) { RoomManagementScreen(vm.rooms) {} } }
        composeRule.waitForIdle()
        assertPanes()
        composeRule.onAllNodesWithText(app.getString(R.string.screen_new_room))
            .filter(hasAnyAncestor(hasTestTag("two_pane_primary"))).assertCountEquals(1).onFirst().assertIsDisplayed().assertHasClickAction()
        composeRule.onAllNodesWithText("卧室").filter(hasAnyAncestor(hasTestTag("two_pane_primary"))).onFirst().performClick()
        composeRule.onNodeWithText("卧室风扇").assertIsDisplayed()
        capture("rooms_before")
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("客厅电视").performScrollTo().performClick()
        waitFor { repository.remotes.value.firstOrNull { it.id == "room_tv" }?.room == "卧室" }
        composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText("客厅电视").performScrollTo().assertIsDisplayed()
        capture("rooms_assigned")
    }

    @Test fun trashKeepsDistinctHistoryAndSelectsRemainingEntryAfterRestore() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val vm = viewModel()
        runBlocking {
            repository.saveRemote(RemoteProfile("history_remote", "第一份遥控器"))
            repository.deleteRemote("history_remote")
            repository.saveRemote(RemoteProfile("history_remote", "第二份遥控器"))
            repository.deleteRemote("history_remote")
        }
        val deleted = runBlocking { repository.deletedEntries() }
        assertEquals(2, deleted.size)
        runBlocking {
            deleted.forEach { entry ->
                val deletedAt = if (entry.profile.name == "第一份遥控器") {
                    1_600_000_000_000L
                } else {
                    1_600_000_060_000L
                }
                repository.setTrashDeletedAtForTest(entry.entryId, deletedAt)
            }
        }
        composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) { TrashScreen(vm.trashModel) {} } }
        waitFor { vm.trashModel.trash.value?.size == 2 }
        assertPanes()
        composeRule.onAllNodesWithText("第二份遥控器").filter(hasAnyAncestor(hasTestTag("two_pane_primary"))).onFirst().performClick()
        composeRule.onNode(hasText("第二份遥控器") and hasAnyAncestor(hasTestTag("two_pane_primary")))
            .assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        composeRule.onNode(hasText("第一份遥控器") and hasAnyAncestor(hasTestTag("two_pane_primary"))).assertIsNotSelected()
        capture("trash_before")
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_restore_name, "第二份遥控器")).performClick()
        waitFor { vm.trashModel.trash.value?.size == 1 }
        assertEquals("第二份遥控器", repository.remotes.value.firstOrNull { it.id == "history_remote" }?.name)
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_restore_name, "第一份遥控器")).assertIsDisplayed()
        capture("trash_restored")
    }

    @Test fun restoreAndDeleteShareSubmissionGate() {
        val vm = viewModel()
        runBlocking {
            repository.saveRemote(RemoteProfile("busy_remote", "保留的遥控器"))
            repository.deleteRemote("busy_remote")
        }
        val entry = runBlocking { repository.deletedEntries().single() }
        var deletes = 0
        composeRule.runOnUiThread {
            vm.trashModel.restoreDeleted(entry.profile.id, entry.entryId)
            assertTrue(vm.trashModel.trashBusy.value)
            vm.trashModel.permanentlyDelete(entry.entryId) { deletes++ }
            vm.trashModel.emptyTrash { deletes++ }
        }
        waitFor { !vm.trashModel.trashBusy.value }
        assertEquals(0, deletes)
        assertEquals("保留的遥控器", repository.remotes.value.single().name)
    }

    @Test fun roomAssignmentStaysAnchoredWithManyMembersAndMenusDescribeActions() {
        val vm = viewModel()
        runBlocking {
            repeat(20) { repository.saveRemote(RemoteProfile("member_$it", "Remote $it", room = "Study")) }
        }
        composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) { RoomManagementScreen(vm.rooms) {} } }
        composeRule.waitForIdle()
        val assign = composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes))
        assign.assertIsDisplayed().assertHeightIsAtLeast(52.dp)
        val before = assign.fetchSemanticsNode().boundsInRoot
        capture("rooms_many_before")
        fun scrollToLastMember() {
            composeRule.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("two_pane_secondary")))
                .performScrollToNode(hasText("Remote 0"))
        }
        scrollToLastMember()
        assertEquals(before, assign.fetchSemanticsNode().boundsInRoot)
        assign.performClick()
        composeRule.onNode(hasText("Study") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        scrollToLastMember()
        capture("rooms_many_assigning")
        composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed().performClick()
        scrollToLastMember()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, "Remote 0")).performClick()
        composeRule.onNodeWithText(app.getString(R.string.room_action_move)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.room_action_remove)).assertIsDisplayed()
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isPopup()).captureRoboImage("src/test/screenshots/management_landscape_rooms_member_menu.webp", roborazziOptions = options)
        }
        composeRule.onNodeWithText(app.getString(R.string.room_action_remove)).performClick()
        waitFor { repository.remotes.value.first { it.id == "member_0" }.room.isEmpty() }
        assign.assertIsDisplayed()
    }

    @Test fun trashEmptyDisablesDialogUntilStorageCompletes() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val vm = viewModel()
        runBlocking {
            repository.saveRemote(RemoteProfile("deleted", "Remote"))
            repository.deleteRemote("deleted")
        }
        val entry = runBlocking { repository.deletedEntries().single() }
        runBlocking { repository.setTrashDeletedAtForTest(entry.entryId, 1_600_000_000_000L) }
        composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) { TrashScreen(vm.trashModel) {} } }
        waitFor { vm.trashModel.trash.value?.size == 1 }
        composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).performClick()
        val storageLock = RemoteRepository::class.java.getDeclaredField("mutex").apply { isAccessible = true }
            .get(repository) as kotlinx.coroutines.sync.Mutex
        runBlocking { storageLock.lock() }
        try {
            composeRule.onNode(hasText(app.getString(R.string.trash_action_empty)) and hasAnyAncestor(isDialog())).performClick()
            composeRule.onNodeWithText(app.getString(R.string.screen_deleting)).assertIsNotEnabled().performClick()
            composeRule.onNodeWithText(app.getString(R.string.screen_cancel)).assertIsNotEnabled()
            composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).assertIsNotEnabled()
            assertTrue(vm.trashModel.trashBusy.value)
            assertEquals(1, vm.trashModel.trash.value!!.size)
            captureDialog("trash_empty_busy_before")
        } finally { storageLock.unlock() }
        waitFor { vm.trashModel.trash.value?.isEmpty() == true && !vm.trashModel.trashBusy.value }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.screen_trash_empty)).assertIsDisplayed()
        capture("trash_empty_busy_after")
    }

    @Test @Config(qualifiers = "en-w320dp-h740dp-port-mdpi")
    fun roomsAndTrashNarrowLargeLight() = exerciseRoomsAndTrash("light")

    @Test @Config(qualifiers = "ja-w320dp-h740dp-port-mdpi")
    fun roomsAndTrashNarrowLargeDark() = exerciseRoomsAndTrash("dark", dark = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi")
    fun roomsAndTrashNarrowLargeAmoled() = exerciseRoomsAndTrash("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h740dp-port-mdpi")
    fun roomsAndTrashNarrowLargeDynamic() = exerciseRoomsAndTrash("dynamic", dynamic = true)

    private fun exerciseRoomsAndTrash(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val vm = viewModel()
        runBlocking {
            repository.saveRemote(RemoteProfile("moving", "Remote", room = "Study"))
            repository.editRoom(null, "Bedroom")
        }
        var trashPage by mutableStateOf(false)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                if (trashPage) TrashScreen(vm.trashModel) {} else RoomManagementScreen(vm.rooms) {}
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        composeRule.onNodeWithText("Study").performClick()
        composeRule.onNode(hasText(app.getString(R.string.screen_remote_count, 1)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText(app.getString(R.string.screen_assign_remotes)).performClick()
        composeRule.onNode(hasText("Study") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        composeRule.onNode(hasText("Remote") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertIsOn()
        capture("rooms_assignment_$name")
        composeRule.onNodeWithText(app.getString(R.string.screen_done)).performClick()
        fun openMove() {
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, "Remote")).performScrollTo().performClick()
            composeRule.onNodeWithText(app.getString(R.string.room_action_move)).performClick()
        }
        openMove()
        val current = composeRule.onNode(hasText("Study") and hasAnyAncestor(isDialog()))
        current.assertIsSelected().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        val original = repository.remotes.value.single()
        captureDialog("rooms_move_${name}_before")
        current.performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(original, repository.remotes.value.single())
        openMove()
        composeRule.onNode(hasText("Bedroom") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor { repository.remotes.value.single().room == "Bedroom" }
        capture("rooms_move_${name}_after")
        runBlocking { repository.deleteRemote("moving") }
        val entry = runBlocking { repository.deletedEntries().single() }
        runBlocking { repository.setTrashDeletedAtForTest(entry.entryId, 1_600_000_000_000L) }
        composeRule.runOnIdle { trashPage = true }
        waitFor { vm.trashModel.trash.value?.size == 1 }
        composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).performClick()
        composeRule.onNodeWithText(app.getString(R.string.screen_cancel)).performClick()
        assertEquals(1, runBlocking { repository.deletedEntries().size })
        composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).performClick()
        val empty = composeRule.onNode(hasText(app.getString(R.string.trash_action_empty)) and hasAnyAncestor(isDialog()))
        empty.assertIsDisplayed()
        captureDialog("trash_empty_${name}_before")
        empty.performClick()
        waitFor { vm.trashModel.trash.value?.isEmpty() == true && !vm.trashModel.trashBusy.value }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).assertIsNotEnabled()
        composeRule.onNodeWithText(app.getString(R.string.screen_trash_empty)).assertIsDisplayed()
        assertEquals(setOf("Study", "Bedroom"), repository.rooms.value.toSet())
        capture("trash_empty_${name}_after")
    }

    @Test fun licensesSearchSelectsMatchingTextWithoutLeavingTwoPanes() {
        AppStrings.initialize(app)
        var selected by mutableStateOf<String?>(null)
        composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
            OpenSourceLicensesScreen(onBack = {}, onLibraryClick = { selected = it }, libraryId = selected)
        } }
        waitFor { composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        assertPanes()
        assertNull(selected)
        capture("licenses_before")
        composeRule.onNode(hasSetTextAction()).performTextInput("mik3y")
        composeRule.waitForIdle()
        assertNull(selected)
        composeRule.onNode(hasText("usb-serial-for-android") and hasAnyAncestor(hasTestTag("two_pane_primary")))
            .assertIsSelected()
        composeRule.onAllNodesWithText("usb-serial-for-android").assertCountEquals(2)
        composeRule.onNode(hasText("com.github.mik3y:usb-serial-for-android:3.9.0") and hasAnyAncestor(hasTestTag("two_pane_secondary"))).assertIsDisplayed()
        capture("licenses_filtered")
        composeRule.onNode(hasText("usb-serial-for-android") and hasAnyAncestor(hasTestTag("two_pane_primary"))).performClick()
        assertEquals("com.github.mik3y:usb-serial-for-android:3.9.0", selected)
        composeRule.onNode(hasSetTextAction()).performTextReplacement("no_matching_library")
        composeRule.onAllNodesWithText(app.getString(R.string.licenses_empty)).assertCountEquals(2)
        composeRule.onNode(hasText(app.getString(R.string.licenses_empty)) and hasAnyAncestor(hasTestTag("two_pane_primary")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        capture("licenses_empty")
    }

    @Test fun automaticLicenseSelectionNeverNavigatesAcrossRecreation() {
        AppStrings.initialize(app)
        var portrait = false
        var route by mutableStateOf<String?>(null)
        var clicks = 0
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = if (portrait) 320 else 640
                screenHeightDp = if (portrait) 640 else 360
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalInspectionMode provides true) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    OpenSourceLicensesScreen({}, { route = it; clicks++ }, route)
                }
            }
        }
        fun waitForSearch() = waitFor { composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        waitForSearch()
        assertNull(route)
        composeRule.onNode(hasSetTextAction()).performTextInput("mik3y")
        composeRule.waitForIdle()
        assertNull(route)
        portrait = true
        restoration.emulateSavedInstanceStateRestore()
        waitForSearch()
        composeRule.onNodeWithTag("two_pane_secondary").assertDoesNotExist()
        composeRule.onNodeWithText("usb-serial-for-android").assertIsDisplayed()
        assertEquals(0, clicks)
        assertNull(route)
        portrait = false
        restoration.emulateSavedInstanceStateRestore()
        waitForSearch()
        composeRule.onNode(hasText("usb-serial-for-android") and hasAnyAncestor(hasTestTag("two_pane_primary")))
            .performClick()
        assertEquals(1, clicks)
        portrait = true
        restoration.emulateSavedInstanceStateRestore()
        waitFor { composeRule.onAllNodesWithText("com.github.mik3y:usb-serial-for-android:3.9.0").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(1, clicks)
    }

    @Test @Config(qualifiers = "en-rUS-w480dp-h320dp-land-mdpi")
    fun aboutLinksRemainReachableAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var opened = 0
        composeRule.setContent { IrRemoteTheme(darkTheme = true, dynamicColor = false) { AboutScreen({}, { opened++ }) } }
        assertPanes()
        composeRule.onNodeWithContentDescription(app.getString(R.string.app_name)).assertIsDisplayed()
        composeRule.onAllNodesWithText(app.getString(R.string.app_name)).assertCountEquals(0)
        val repository = composeRule.onNodeWithContentDescription(app.getString(R.string.about_repository_url))
        repository.assertHeightIsAtLeast(64.dp)
        capture("about_large_before")
        repository.performTouchInput { longClick() }
        assertEquals(app.getString(R.string.about_repository_url), app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        composeRule.onNodeWithText(app.getString(R.string.about_license)).performScrollTo().performClick()
        assertEquals(1, opened)
        capture("about_large_scrolled")
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-port-mdpi")
    fun aboutNarrowLargeLight() = exerciseAbout("light")

    @Test @Config(qualifiers = "ja-w320dp-h640dp-port-mdpi")
    fun aboutNarrowLargeDark() = exerciseAbout("dark", dark = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun aboutNarrowLargeAmoled() = exerciseAbout("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h640dp-port-mdpi")
    fun aboutNarrowLargeDynamic() = exerciseAbout("dynamic", dynamic = true)

    private fun exerciseAbout(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var opened = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                AboutScreen({}, { opened++ })
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        composeRule.onNodeWithContentDescription(app.getString(R.string.app_name)).assertIsDisplayed()
        composeRule.onAllNodesWithText(app.getString(R.string.app_name)).assertCountEquals(0)
        capture("about_narrow_${name}_before")
        val repository = composeRule.onNodeWithContentDescription(app.getString(R.string.about_repository_url))
        repository.performScrollTo().assertHeightIsAtLeast(64.dp).performTouchInput { longClick() }
        assertEquals(app.getString(R.string.about_repository_url), app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        composeRule.onNodeWithText(app.getString(R.string.about_license)).performScrollTo().performClick()
        assertEquals(1, opened)
        capture("about_narrow_${name}_after")
    }

    @Test
    @Config(sdk = [32], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun aboutCopyShowsSnackbarOnApi32() {
        AppStrings.initialize(app)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                AboutScreen(onBack = {}, onLicensesClick = {})
            }
        }
        val repository = composeRule.onNodeWithContentDescription(app.getString(R.string.about_repository_url))
        repository.performScrollTo().performTouchInput { longClick() }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(app.getString(R.string.about_repository_copied)).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            app.getString(R.string.about_repository_url),
            app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        )
        composeRule.onNodeWithText(app.getString(R.string.about_repository_copied)).assertIsDisplayed()
        capture("about_copy_api32_snackbar")
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun aboutCopyHandlesMissingClipboardWithFeedback() {
        AppStrings.initialize(app)
        val noClipboardContext = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides noClipboardContext) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AboutScreen(onBack = {}, onLicensesClick = {})
                }
            }
        }
        val repository = composeRule.onNodeWithContentDescription(app.getString(R.string.about_repository_url))
        repository.performScrollTo().performTouchInput { longClick() }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(app.getString(R.string.about_repository_copy_failed)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(app.getString(R.string.about_repository_copy_failed)).assertIsDisplayed()
        capture("about_copy_failed_snackbar")
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-port-mdpi")
    fun learningBrandNarrowLargeLight() = exerciseLearningBrand("light")

    @Test @Config(qualifiers = "ja-w320dp-h640dp-port-mdpi")
    fun learningBrandNarrowLargeDark() = exerciseLearningBrand("dark", dark = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun learningBrandNarrowLargeAmoled() = exerciseLearningBrand("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h640dp-port-mdpi")
    fun learningBrandNarrowLargeDynamic() = exerciseLearningBrand("dynamic", dynamic = true)

    private fun exerciseLearningBrand(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var page by mutableStateOf(
            CustomRemoteWizardUiState(
                step = WizardStep.REVIEW,
                remoteName = "Living room",
                category = DeviceCategory.TV,
                keyQueue = listOf(
                    WizardKeyItem(
                        id = "power",
                        label = "Power",
                        status = KeyLearnStatus.LEARNED,
                        capturedSignal = org.qinyan.rimoat.hardware.IrSignal.Raw(38000, intArrayOf(9000, 4500, 560))
                    )
                )
            )
        )
        var picking by mutableStateOf(false)
        var clicks = 0
        val brand = IrBrand(1, "Example", "Example", "example", 1)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        if (picking) {
                            BrandSelectionView(listOf(brand), rememberLazyListState(), "", IrCategory(1, "TV", "TV", "tv"), false,
                                {}, { page = page.copy(brand = "Example"); picking = false })
                        } else {
                            LearningReviewContent(
                                page = page,
                                onContinue = {},
                                onSave = {},
                                onNameChange = { page = page.copy(remoteName = it) },
                                onBrandChange = { page = page.copy(brand = it) },
                                onPickBrand = { clicks++; picking = true }
                            )
                        }
                    }
                }
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        val editBrand = composeRule.onNodeWithText(app.getString(R.string.screen_edit_brand_optional))
        editBrand.performScrollTo().assertIsDisplayed()
        capture("learning_brand_${name}_before")
        editBrand.performClick()
        assertEquals(1, clicks)
        composeRule.onNodeWithText("Example").performScrollTo().performClick()
        editBrand.performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Example").assertIsDisplayed()
        assertEquals("Example", page.brand)
        capture("learning_brand_${name}_after")
    }
}
