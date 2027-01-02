package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FlipperIrImporter
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.screens.settings.BackupSavedDialog
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormat
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormatDialog
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class IrFormatTransferRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Test
    fun exportFormatDialogSwitchesSelectionAndExportsFlipperIrFromRemoteList() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val outputFile = File(app.cacheDir, "客厅电视.ir").apply { delete() }
        try {
            val repository = RemoteRepository(app, scope)
            val remote = RemoteProfile(
                id = "tv_export_test",
                name = "客厅电视",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("power", "电源", signalType = SignalType.NEC, necAddress = 0x04, necCommand = 0x08)
                )
            )
            runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(remote)
            }
            val fixture = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        RemoteListScreen(
                            viewModel = fixture.home,
                            onRemoteClick = {},
                            onAddRemoteClick = {},
                            backupViewModel = fixture.backup
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Open card overflow menu and click Share or export
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, remote.name))
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.home_share_or_export_remote))
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            // Format selection dialog appears with JSON selected by default and Direct share / Save to device actions
            val jsonOption = app.getString(R.string.migration_export_format_json)
            val flipperOption = app.getString(R.string.migration_export_format_flipper_ir)
            composeRule.onNodeWithText(app.getString(R.string.home_share_dialog_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.home_share_direct)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.home_share_save_to_device)).assertIsDisplayed()
            composeRule.onNodeWithText(jsonOption)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .assertIsSelected()
            composeRule.onNodeWithText(flipperOption).assertIsNotSelected()
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/export_format_dialog_light.webp",
                roborazziOptions = screenshotOptions
            )

            // Select Flipper .ir and choose Save to device (SAF)
            composeRule.onNodeWithText(flipperOption).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(flipperOption).assertIsSelected()
            composeRule.onNodeWithText(jsonOption).assertIsNotSelected()
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/export_format_dialog_flipper_selected.webp",
                roborazziOptions = screenshotOptions
            )

            composeRule.onNodeWithText(app.getString(R.string.home_share_save_to_device)).performClick()
            composeRule.waitForIdle()

            assertTrue(picker.launchedContract is ActivityResultContracts.CreateDocument)
            assertEquals("客厅电视.ir", picker.launchedInput)

            // Complete file write and verify BackupSavedDialog + text/plain share MIME type
            val outputUri = Uri.Builder()
                .scheme("content")
                .authority("org.qinyan.rimoat.test.backups")
                .appendPath(outputFile.name)
                .build()
            Shadows.shadowOf(app.contentResolver).registerOutputStreamSupplier(outputUri) {
                outputFile.outputStream()
            }
            composeRule.runOnIdle { picker.select(outputUri) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !fixture.backup.transferBusy.value && (outputFile.length() > 0 || fixture.backup.errorMessage.value != null)
            }
            assertNull(fixture.backup.errorMessage.value)

            val exportedText = outputFile.readText(Charsets.UTF_8)
            val reimported = FlipperIrImporter.decode(exportedText, outputFile.name)
            assertEquals(1, reimported.backup.remotes.single().buttons.size)

            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved_file, "客厅电视.ir")).assertIsDisplayed()
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/backup_saved_dialog_flipper_ir.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            outputFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun exportFormatDialogRendersDarkAndLargeFontWithScrollableActions() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        var confirmed: RemoteExportFormat? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteExportFormatDialog(
                    onDismiss = {},
                    onConfirm = { confirmed = it }
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        val flipperOption = app.getString(R.string.migration_export_format_flipper_ir)
        composeRule.onNodeWithText(flipperOption).performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
            "src/test/screenshots/export_format_dialog_dark_large.webp",
            roborazziOptions = screenshotOptions
        )
        composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(RemoteExportFormat.FLIPPER_IR, confirmed) }
    }

    @Test
    fun settingsIrFormatsDialogShowsAllSupportedFormatsAndImportsLircConf() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val lircFile = File(app.cacheDir, "bedroom-fan.conf")
        try {
            lircFile.writeText(
                """
                begin remote
                  name 风扇遥控
                  frequency 38000
                  begin raw_codes
                    name 电源
                      2400 600 1200 600 600
                  end raw_codes
                end remote
                """.trimIndent()
            )
            val repository = RemoteRepository(app, scope)
            runBlocking { repository.awaitLoaded() }
            val fixture = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        SettingsScreen(viewModel = fixture.settings, onBack = {}, backupViewModel = fixture.backup)
                    }
                }
            }
            val backupHeader = app.getString(R.string.settings_group_data)
            val irImportAction = app.getString(R.string.migration_ir_import)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupHeader))
            composeRule.onNodeWithText(backupHeader).performClick()
            composeRule.waitForIdle()
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(irImportAction))
            composeRule.onNodeWithText(irImportAction).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.migration_ir_formats)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.migration_choose_file)).assertIsDisplayed()
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/settings_ir_formats_dialog_light.webp",
                roborazziOptions = screenshotOptions
            )

            val inputUri = Uri.Builder()
                .scheme("content")
                .authority("org.qinyan.rimoat.test.backups")
                .appendPath(lircFile.name)
                .build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { lircFile.inputStream() }
            composeRule.onNodeWithText(app.getString(R.string.migration_choose_file)).performClick()
            assertTrue(picker.launchedContract is ActivityResultContracts.OpenDocument)
            composeRule.runOnIdle { picker.select(inputUri) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !fixture.backup.transferBusy.value && fixture.backup.pendingImport.value != null
            }
            composeRule.onNodeWithText(app.getString(R.string.migration_import_title)).assertIsDisplayed()
            composeRule.onNodeWithText("风扇遥控").assertIsDisplayed()
        } finally {
            lircFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun settingsIrFormatsDialogDarkLargeFontKeepsButtonsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repository = RemoteRepository(app, scope)
            runBlocking { repository.awaitLoaded() }
            val fixture = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    SettingsScreen(viewModel = fixture.settings, onBack = {}, backupViewModel = fixture.backup)
                }
            }
            val backupHeader = app.getString(R.string.settings_group_data)
            val irImportAction = app.getString(R.string.migration_ir_import)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupHeader))
            composeRule.onNodeWithText(backupHeader).performClick()
            composeRule.waitForIdle()
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(irImportAction))
            composeRule.onNodeWithText(irImportAction).performClick()
            composeRule.waitForIdle()

            assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
            composeRule.onNodeWithText(app.getString(R.string.migration_choose_file)).assertIsDisplayed()
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/settings_ir_formats_dialog_dark_large.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun backupSavedDialogUsesPassedMimeTypeWhenSharingIrFile() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                BackupSavedDialog(
                    savedUri = "file:///storage/emulated/0/Documents/LivingRoomTV.ir",
                    onDismiss = {},
                    onError = {},
                    mimeType = "text/plain"
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved_file, "LivingRoomTV.ir")).assertIsDisplayed()
        composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
            "src/test/screenshots/backup_saved_dialog_flipper_ir_dark.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.onNodeWithText(app.getString(R.string.screen_share)).performClick()
        composeRule.waitForIdle()

        val startedIntent = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, startedIntent.action)
        @Suppress("DEPRECATION")
        val targetIntent = startedIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_SEND, targetIntent?.action)
        assertEquals("text/plain", targetIntent?.type)
    }

    private class TestDocumentPicker : ActivityResultRegistryOwner {
        var launchedContract: ActivityResultContract<*, *>? = null
            private set
        var launchedInput: Any? = null
            private set
        private var pendingRequestCode: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launchedContract = contract
                launchedInput = input
                pendingRequestCode = requestCode
            }
        }

        fun select(uri: Uri) {
            assertTrue(
                "ActivityResultRegistry failed to dispatch result",
                activityResultRegistry.dispatchResult(checkNotNull(pendingRequestCode), uri)
            )
        }
    }
}
