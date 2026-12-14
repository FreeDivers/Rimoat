package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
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
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RoomRemoveDialogRoborazziTest {
    @get:Rule val composeRule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = ViewModelStore()
    private val app get() = RuntimeEnvironment.getApplication()
    private val repositoryLazy = lazy { RemoteRepository(app, scope) }
    private val repository by repositoryLazy
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun release() {
        if (repositoryLazy.isInitialized()) repository.beforeWriteForTest = null
        composeRule.runOnIdle { store.clear() }
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        if (repositoryLazy.isInitialized()) repository.close()
    }

    private fun waitFor(condition: () -> Boolean) =
        composeRule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); condition() }

    private fun capture(name: String, dialog: Boolean = false) {
        composeRule.waitForIdle()
        val target = if (dialog) composeRule.onNode(isDialog()) else composeRule.onRoot()
        target.captureRoboImage(
            "src/test/screenshots/room_remove_dialog_$name.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun removeDialogPreventsDoubleClickAndRecoversFromError() {
        AppStrings.initialize(app)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
            repository.editRoom(null, "卧室")
        }
        var completedEdits = 0
        val roomViewModel = RoomViewModel(repository) { _, _ -> completedEdits++ }
            .also { store.put("rooms", it) }

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RoomManagementScreen(roomViewModel) {}
            }
        }
        composeRule.waitForIdle()

        // Enter room detail and open the remove confirmation dialog.
        composeRule.onNodeWithText("书房").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).performClick()
        composeRule.waitForIdle()

        val removeButton = composeRule.onNode(hasText(app.getString(R.string.screen_remove)) and hasAnyAncestor(isDialog()))
        val cancelButton = composeRule.onNode(hasText(app.getString(R.string.screen_cancel)) and hasAnyAncestor(isDialog()))
        removeButton.assertIsDisplayed().assertIsEnabled()
        cancelButton.assertIsDisplayed().assertIsEnabled()
        capture("before", dialog = true)

        val storageLock = RemoteRepository::class.java.getDeclaredField("mutex")
            .apply { isAccessible = true }
            .get(repository) as Mutex

        // 1. Simulate a storage failure: confirm button disables while busy, then re-enables with inline error.
        repository.beforeWriteForTest = { throw IOException("Simulated storage error") }
        runBlocking { storageLock.lock() }
        try {
            removeButton.performClick()
            removeButton.assertIsNotEnabled()
            cancelButton.assertIsNotEnabled()
            // Repeated click while in-flight must be ignored.
            removeButton.performClick()
        } finally {
            storageLock.unlock()
        }

        waitFor {
            runCatching { removeButton.assertIsEnabled() }.isSuccess
        }
        cancelButton.assertIsEnabled()
        assertEquals(0, completedEdits)
        assertEquals(listOf("书房", "卧室"), repository.rooms.value)
        capture("error", dialog = true)

        // 2. Clear the storage fault, lock IO to verify busy state + double-click guard, then allow completion.
        repository.beforeWriteForTest = null
        runBlocking { storageLock.lock() }
        try {
            removeButton.performClick()
            removeButton.assertIsNotEnabled()
            cancelButton.assertIsNotEnabled()
            capture("busy", dialog = true)
            // Rapid double-click must not enqueue a second removal that would fail with "room missing".
            removeButton.performClick()
        } finally {
            storageLock.unlock()
        }

        waitFor {
            repository.rooms.value == listOf("卧室") &&
                composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
        assertEquals(1, completedEdits)
        assertNull(roomViewModel.errorMessage.value)
        composeRule.onNodeWithText(app.getString(R.string.screen_manage_rooms)).assertIsDisplayed()
        capture("after")

        // 3. Reopening the dialog for another room starts with fresh enabled state.
        composeRule.onNodeWithText("卧室").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_remove_room)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText(app.getString(R.string.screen_remove)) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
            .assertIsEnabled()
    }
}
