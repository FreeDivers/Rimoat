package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.IOException
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.TrashReadFaultInjector
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class TrashEmptyErrorRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = RuntimeEnvironment.getApplication()
    private val originalTimeZone = TimeZone.getDefault()
    private val repositoryLazy = lazy { RemoteRepository(app, scope) }
    private val repository by repositoryLazy
    private val transmitter by lazy { IrTransmitterManager(app, scope) }
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun release() {
        TimeZone.setDefault(originalTimeZone)
        if (repositoryLazy.isInitialized()) repository.beforeWriteForTest = null
        transmitter.release()
        runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        if (repositoryLazy.isInitialized()) repository.close()
    }

    private fun capture(name: String, dialog: Boolean = false) {
        composeRule.waitForIdle()
        val node = if (dialog) composeRule.onNode(isDialog()) else composeRule.onRoot()
        screenshotDifferences.collectScreenshotDifference {
            node.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    @Test
    fun emptyTrashDoubleFailureKeepsListShowsErrorAndAllowsRetry() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        AppStrings.initialize(app)
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(RemoteProfile("living_tv", "客厅电视"))
            repository.deleteRemote("living_tv")
            val entry = repository.deletedEntries().single()
            repository.setTrashDeletedAtForTest(entry.entryId, 1_600_000_000_000L)
        }
        val vm = PageViewModelFixture(repository, transmitter, ThemePreferences(app))
        val injector = TrashReadFaultInjector(repository)
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    TrashScreen(vm.trashModel) {}
                }
            }
            waitFor { vm.trashModel.trash.value?.size == 1 }
            composeRule.onNodeWithText("客厅电视").assertIsDisplayed()
            capture("trash_empty_recovery_before")

            composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).performClick()
            val confirmButton = composeRule.onNode(
                hasText(app.getString(R.string.trash_action_empty)) and hasAnyAncestor(isDialog())
            )
            val cancelButton = composeRule.onNode(
                hasText(app.getString(R.string.screen_cancel)) and hasAnyAncestor(isDialog())
            )
            confirmButton.assertIsDisplayed().assertIsEnabled()

            // Inject failure for both emptyTrash() and the secondary deletedEntries() refresh.
            val primaryError = IOException("empty failed")
            val secondaryError = IOException("refresh failed")
            repository.beforeWriteForTest = { throw primaryError }
            injector.enqueueFailure(secondaryError)
            injector.readAttempts.set(0)
            ShadowLog.clear()

            confirmButton.performClick()
            waitFor { !vm.trashModel.trashBusy.value && injector.readAttempts.get() >= 1 }

            // Error is surfaced, list stays intact, dialog remains open, and controls recover.
            val loggedThrowable = ShadowLog.getLogsForTag("AppError").last().throwable
            assertEquals(1, vm.trashModel.trash.value?.size)
            assertTrue(loggedThrowable === primaryError || loggedThrowable.cause === primaryError)
            assertEquals(1, loggedThrowable.suppressed.size)
            val suppressed = loggedThrowable.suppressed.single()
            assertTrue(suppressed === secondaryError || suppressed.cause === secondaryError)
            assertFalse(vm.trashModel.trashBusy.value)
            confirmButton.assertIsDisplayed().assertIsEnabled()
            cancelButton.assertIsDisplayed().assertIsEnabled()
            val expectedSnackbar = app.getString(
                R.string.msg_permanent_delete_failed,
                app.getString(R.string.msg_storage_unavailable)
            )
            capture("trash_empty_recovery_error_dialog", dialog = true)

            cancelButton.performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText("客厅电视").assertIsDisplayed()
            composeRule.onNodeWithText(expectedSnackbar).assertIsDisplayed()
            capture("trash_empty_recovery_error_snackbar")

            // After storage recovers, retrying empty succeeds and displays empty state.
            repository.beforeWriteForTest = null
            injector.clearPendingReads()
            composeRule.onNodeWithText(app.getString(R.string.trash_action_empty)).performClick()
            composeRule.onNode(
                hasText(app.getString(R.string.trash_action_empty)) and hasAnyAncestor(isDialog())
            ).performClick()
            waitFor { vm.trashModel.trash.value?.isEmpty() == true && !vm.trashModel.trashBusy.value }
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.screen_trash_empty)).assertIsDisplayed()
            assertTrue(runBlocking { repository.deletedEntries().isEmpty() })
            capture("trash_empty_recovery_after")
        } finally {
            injector.close()
        }
    }
}
