package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import org.robolectric.shadows.ShadowDialog
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.SkippedIrSignal
import androidx.compose.ui.test.junit4.createComposeRule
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ObservePortableBackupRestore
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.BackupImportUndoConflictKind
import org.qinyan.rimoat.data.BackupImportUndoPreview
import org.qinyan.rimoat.data.BackupImportUndoStatus
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FlipperIrImporter
import org.qinyan.rimoat.data.HomeCardSubtitleMode
import org.qinyan.rimoat.data.ImportDocument
import org.qinyan.rimoat.data.ImportMode
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.UndoPreferenceField
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.widget.WidgetKind
import org.qinyan.rimoat.widget.WidgetRuntime
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class SettingsBackupRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule
    val composeRule = createComposeRule()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Test
    fun backupAndInfraredImportsSucceedAfterImportingALargeRawLibrary() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val jsonFile = File(app.cacheDir, "small-backup.json")
        val irFile = File(app.cacheDir, "风扇遥控.ir")
        try {
            val repository = RemoteRepository(app, scope)
            val libraryText = buildString {
                appendLine("Filetype: IR signals file")
                appendLine("Version: 1")
                val pulses = List(1024) { "560" }.joinToString(" ")
                repeat(384) { index ->
                    appendLine("name: Key $index")
                    appendLine("type: raw")
                    appendLine("frequency: 38000")
                    appendLine("duty_cycle: 0.33")
                    appendLine("data: $pulses")
                }
            }
            val library = FlipperIrImporter.decode(libraryText, "Raw library.ir").backup
            assertTrue(libraryText.toByteArray().size < RemoteBackupCodec.MAX_BYTES)
            assertTrue(RemoteBackupCodec.encode(library).toByteArray().size > RemoteBackupCodec.MAX_BYTES)
            runBlocking {
                repository.awaitLoaded()
                assertEquals(library.remotes.size, repository.importBackup(library, emptyMap()))
            }
            val incoming = RemoteProfile(id = "small_backup", name = "客厅电视", category = DeviceCategory.TV)
            jsonFile.writeText(RemoteBackupCodec.encode(listOf(incoming)))
            irFile.writeText("""
                Filetype: IR signals file
                Version: 1
                name: Power
                type: raw
                frequency: 38000
                duty_cycle: 0.33
                data: 9000 4500 560
            """.trimIndent())
            val viewModel = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(viewModel, picker)

            for ((kind, file) in listOf("backup" to jsonFile, "infrared" to irFile)) {
                val before = repository.remotes.value
                val inputUri = Uri.Builder().scheme("content").authority("org.qinyan.rimoat.test.backups")
                    .appendPath(file.name).build()
                Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { file.inputStream() }
                val action = app.getString(if (file == irFile) R.string.migration_ir_import else R.string.settings_import_backup)
                expandBackupSection(app)
                composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(action))
                composeRule.onNodeWithText(action).performScrollTo().assertIsDisplayed().performClick()
                if (file == irFile) {
                    composeRule.onNodeWithText(app.getString(R.string.migration_choose_file)).performClick()
                }
                assertTrue(picker.launchedContract is ActivityResultContracts.OpenDocument)
                composeRule.runOnIdle { picker.select(inputUri) }
                composeRule.waitUntil(timeoutMillis = 30_000) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    !viewModel.backup.transferBusy.value && viewModel.backup.pendingImport.value != null
                }
                assertEquals(if (file == irFile) "风扇遥控" else incoming.name,
                    viewModel.backup.pendingImport.value!!.backup.remotes.single().name)
                composeRule.onNodeWithText(app.getString(R.string.migration_import_title)).assertIsDisplayed()
                screenshotDifferences.collectScreenshotDifference {
                    composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                        "src/test/screenshots/large_library_${kind}_before.webp", roborazziOptions = screenshotOptions
                    )
                }
                composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
                val success = app.resources.getQuantityString(R.plurals.msg_import_finished, 1, 1)
                composeRule.waitUntil(timeoutMillis = 30_000) {
                    repeat(10) { Shadows.shadowOf(Looper.getMainLooper()).runOneTask() }
                    !viewModel.backup.transferBusy.value &&
                        (viewModel.backup.pendingImport.value == null || viewModel.backup.errorMessage.value != null)
                }
                composeRule.mainClock.advanceTimeBy(1_000)
                composeRule.waitForIdle()
                composeRule.onNodeWithText(success).assertIsDisplayed()
                assertNull(viewModel.backup.errorMessage.value)
                assertNull(viewModel.backup.pendingImport.value)
                assertEquals(before.size + 1, repository.remotes.value.size)
                assertTrue(repository.remotes.value.containsAll(before))
                assertEquals(before, runBlocking { repository.readRecoverySnapshot() }.remotes)
                composeRule.onNodeWithText(success).assertIsDisplayed()
                screenshotDifferences.collectScreenshotDifference {
                    composeRule.onRoot().captureRoboImage(
                        "src/test/screenshots/large_library_${kind}_after.webp", roborazziOptions = screenshotOptions
                    )
                }
                composeRule.mainClock.advanceTimeUntil(timeoutMillis = 15_000) {
                    composeRule.onAllNodesWithText(success).fetchSemanticsNodes().isEmpty()
                }
            }
        } finally {
            jsonFile.delete()
            irFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun backupAllRemotesLaunchesDocumentPickerDirectlyWithoutConfirmationDialog() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val sampleRemote = RemoteProfile(
            id = "backup_test_remote",
            name = "客厅电视",
            category = DeviceCategory.TV,
            buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560)))
        )
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(sampleRemote)
        }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        val picker = TestDocumentPicker()
        val outputFile = File(app.cacheDir, "settings-backup-test.json").apply { delete() }
        try {
            showSettings(viewModel, picker)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(backupAllLabel).assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_backup_before.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.onNodeWithText(backupAllLabel).performClick()
            composeRule.waitForIdle()

            assertTrue(picker.launchedContract is ActivityResultContracts.CreateDocument)
            assertEquals("Rimoat-backup.json", picker.launchedInput)
            composeRule.onNode(isDialog()).assertDoesNotExist()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_backup_after.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.runOnIdle { picker.select(Uri.fromFile(outputFile)) }
            composeRule.waitUntil(timeoutMillis = 10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !viewModel.backup.transferBusy.value && (outputFile.length() > 0 || viewModel.backup.errorMessage.value != null)
            }
            assertNull("Unexpected export error: ${viewModel.backup.errorMessage.value}", viewModel.backup.errorMessage.value)
            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertIsDisplayed()

            val decoded = RemoteBackupCodec.decodeBackup(outputFile.readText(Charsets.UTF_8))
            assertEquals(listOf(sampleRemote.id), decoded.remotes.map { it.id })
            assertEquals(
                PortablePreferences(
                    dynamicColors = false,
                    pureBlack = false,
                    volumeKeyMapping = false,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_AND_BRAND
                ),
                decoded.preferences
            )
        } finally {
            outputFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun interruptedOverwriteWarnsThatTheSelectedBackupMayBeDamaged() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val outputFile = File.createTempFile("settings-backup-overwrite", ".json", app.cacheDir)
        try {
            val repository = RemoteRepository(app, scope)
            val previousBackup = RemoteBackupCodec.encode(RemoteBackup(remotes = emptyList()))
            outputFile.writeText(previousBackup)
            val bytesBeforeFailure = runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(
                    RemoteProfile(id = "new_remote", name = "客厅电视", category = DeviceCategory.TV)
                )
                repository.exportRemotes().toByteArray().size / 2
            }
            val outputUri = Uri.parse("content://org.qinyan.rimoat.test.backups/overwrite.json")
            Shadows.shadowOf(app.contentResolver).registerOutputStreamSupplier(outputUri) {
                val stream = outputFile.outputStream()
                object : OutputStream() {
                    private var remaining = bytesBeforeFailure

                    override fun write(value: Int) {
                        if (remaining == 0) throw IOException("Write interrupted")
                        stream.write(value)
                        remaining--
                    }

                    override fun close() = stream.close()
                }
            }
            val viewModel = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(viewModel, picker)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            val warningId = R.string.backup_export_write_failed
            val warning = app.getString(warningId)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(warning).assertDoesNotExist()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_backup_overwrite_before.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.onNodeWithText(backupAllLabel).performClick()
            composeRule.runOnIdle { picker.select(outputUri) }
            composeRule.waitUntil(timeoutMillis = 10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty()
            }

            assertEquals(UiText.resource(warningId), viewModel.backup.errorMessage.value)
            assertEquals(bytesBeforeFailure.toLong(), outputFile.length())
            assertTrue(outputFile.readText().startsWith("{"))
            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertDoesNotExist()
            composeRule.onNodeWithText(warning).assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_backup_overwrite_failed.webp",
                    roborazziOptions = screenshotOptions
                )
            }
            Shadows.shadowOf(app.contentResolver).registerOutputStreamSupplier(outputUri) { outputFile.outputStream() }
            composeRule.onNodeWithText(app.getString(R.string.screen_retry)).assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(app.getString(R.string.screen_backup_saved)).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(outputFile.length() > bytesBeforeFailure)
            assertNull(viewModel.backup.errorMessage.value)
            assertEquals(
                PortablePreferences(
                    dynamicColors = false,
                    pureBlack = false,
                    volumeKeyMapping = false,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_AND_BRAND
                ),
                RemoteBackupCodec.decodeBackup(outputFile.readText(Charsets.UTF_8)).preferences
            )
        } finally {
            outputFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(sdk = [30])
    fun importDialogHidesDynamicColorsWhenUnsupportedAndKeepsDefaultTheme() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backupFile = File(app.cacheDir, "dynamic-prefs-backup.json")
        try {
            val repository = RemoteRepository(app, scope)
            runBlocking { repository.awaitLoaded() }
            val incoming = RemoteProfile(id = "pref_test_remote", name = "卧室空调", category = DeviceCategory.AC)
            val backup = RemoteBackup(
                remotes = listOf(incoming),
                preferences = PortablePreferences(dynamicColors = true, pureBlack = true)
            )
            backupFile.writeText(RemoteBackupCodec.encode(backup))

            val themePreferences = ThemePreferences(app)
            assertFalse(themePreferences.isDynamicColorSupported)
            assertFalse(themePreferences.useDynamicColor.value)

            val viewModel = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = themePreferences,
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(viewModel, picker)

            val inputUri = Uri.Builder().scheme("content").authority("org.qinyan.rimoat.test.backups")
                .appendPath(backupFile.name).build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { backupFile.inputStream() }

            val importAction = app.getString(R.string.settings_import_backup)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(importAction))
            composeRule.onNodeWithText(importAction).performClick()
            composeRule.runOnIdle { picker.select(inputUri) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !viewModel.backup.transferBusy.value && viewModel.backup.pendingImport.value != null
            }

            composeRule.onNodeWithText(app.getString(R.string.migration_import_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.migration_dynamic_colors, app.getString(R.string.theme_dynamic))).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.migration_pure_black, app.getString(R.string.control_on))).assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                    filePath = "src/test/screenshots/import_dialog_no_dynamic_color.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.onNodeWithText(app.getString(R.string.migration_pure_black, app.getString(R.string.control_on))).performClick()
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
            val success = app.getString(
                R.string.backup_import_lines,
                app.resources.getQuantityString(R.plurals.msg_import_finished, 1, 1),
                app.getString(R.string.backup_import_preferences)
            )
            composeRule.waitUntil(timeoutMillis = 15_000) {
                repeat(10) { Shadows.shadowOf(Looper.getMainLooper()).runOneTask() }
                !viewModel.backup.transferBusy.value &&
                    (viewModel.backup.pendingImport.value == null || viewModel.backup.errorMessage.value != null)
            }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.waitForIdle()
            composeRule.onNodeWithText(success).assertIsDisplayed()

            assertFalse(themePreferences.useDynamicColor.value)
            assertTrue(themePreferences.pureBlackBackground.value)
            assertEquals(listOf(incoming.id), repository.remotes.value.map { it.id })
        } finally {
            backupFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(sdk = [30])
    fun importDialogHidesPreferencesSectionWhenOnlyUnsupportedDynamicColorsPresent() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val document = ImportDocument(
            RemoteBackup(
                remotes = emptyList(),
                preferences = PortablePreferences(dynamicColors = true, pureBlack = null)
            )
        )
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MigrationImportDialog(
                    document = document,
                    existingIds = emptySet(),
                    busy = false,
                    onDismiss = {},
                    onImport = { _, _, _ -> }
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.migration_preferences_title)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.migration_dynamic_colors, app.getString(R.string.theme_dynamic))).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsNotEnabled()
    }

    @Test
    fun importDialogShowsDynamicColorsWhenSupportedOnAndroid12Plus() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        var importedPreferences: PortablePreferences? = null
        val document = ImportDocument(
            RemoteBackup(
                remotes = emptyList(),
                preferences = PortablePreferences(dynamicColors = true, pureBlack = false)
            )
        )
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MigrationImportDialog(
                    document = document,
                    existingIds = emptySet(),
                    busy = false,
                    onDismiss = {},
                    onImport = { _, prefs, _ -> importedPreferences = prefs }
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.migration_preferences_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.migration_dynamic_colors, app.getString(R.string.theme_dynamic))).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
        composeRule.runOnIdle {
            assertEquals(PortablePreferences(dynamicColors = true, pureBlack = null), importedPreferences)
        }
    }

    @Test fun importProgressAndValuesInLightTheme() = importProgressAndValues("light")

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun importProgressAndValuesInDarkTheme() = importProgressAndValues("dark", dark = true, importedDynamic = false)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun importProgressAndValuesInAmoledAtLargeFont() =
        importProgressAndValues("amoled_large", dark = true, black = true, fontScale = 2f)

    @Test
    @Config(qualifiers = "ja-w320dp-h640dp-mdpi")
    fun importProgressAndValuesInDynamicLightTheme() = importProgressAndValues("dynamic_light", dynamic = true)

    @Test
    @Config(qualifiers = "b+zh+Hant-w411dp-h891dp-mdpi")
    fun importProgressAndValuesInDynamicDarkTheme() =
        importProgressAndValues("dynamic_dark", dark = true, dynamic = true, importedDynamic = false)

    private fun importProgressAndValues(name: String, dark: Boolean = false, black: Boolean = false,
        dynamic: Boolean = false, fontScale: Float = 1f, importedDynamic: Boolean = true) {
        RuntimeEnvironment.setFontScale(fontScale)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val busy = mutableStateOf(false)
        val showing = mutableStateOf(true)
        val preferences = PortablePreferences(dynamicColors = importedDynamic, pureBlack = !importedDynamic)
        val document = ImportDocument(RemoteBackup(
            remotes = listOf(RemoteProfile(id = "test_remote", name = "TV", category = DeviceCategory.TV)),
            preferences = preferences
        ))
        var calls = 0
        var imported: PortablePreferences? = null
        var dismisses = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                if (showing.value) MigrationImportDialog(document, emptySet(), busy.value,
                    onDismiss = { dismisses++ }, onImport = { choices, prefs, _ ->
                        assertTrue(choices.isEmpty())
                        calls++
                        imported = prefs
                        busy.value = true
                    })
            }
        }
        composeRule.waitForIdle()
        assertEquals(fontScale, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        val dynamicLabel = app.getString(R.string.migration_dynamic_colors,
            app.getString(if (importedDynamic) R.string.theme_dynamic else R.string.theme_default_green))
        val blackLabel = app.getString(R.string.migration_pure_black,
            app.getString(if (preferences.pureBlack == true) R.string.control_on else R.string.control_off))
        composeRule.onNodeWithText(dynamicLabel).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(blackLabel).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(blackLabel).assertIsOn()
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsDisplayed()
        captureImport("${name}_before")
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(app.getString(R.string.migration_import_busy)).assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText(app.getString(R.string.cancel)).assertIsNotEnabled()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        // Capture a deterministic phase of the continuously running progress indicator.
        composeRule.mainClock.advanceTimeBy(500)
        captureImport("${name}_busy")
        composeRule.onNodeWithText(dynamicLabel).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText(blackLabel).performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle {
            assertEquals(1, calls)
            assertEquals(0, dismisses)
            assertEquals(preferences, imported)
            busy.value = false
        }
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
        composeRule.runOnIdle { showing.value = false }
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun nonzeroStatisticsWrapAndFollowConflictSelectionAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val document = ImportDocument(RemoteBackup(remotes = listOf(
            RemoteProfile(id = "existing", name = "TV", category = DeviceCategory.TV),
            RemoteProfile(id = "new", name = "AC", category = DeviceCategory.AC)
        )), skippedSignals = listOf(SkippedIrSignal("Fan", "unknown")))
        var choices: Map<String, ConflictChoice>? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MigrationImportDialog(document, setOf("existing"), false, {}, { selected, _, _ -> choices = selected })
            }
        }
        fun count(resource: Int, value: Int) = app.resources.getQuantityString(resource, value, value)
        composeRule.onNodeWithText(count(R.plurals.migration_added_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_conflict_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_skipped_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_overwritten_count, 0)).assertDoesNotExist()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        captureImport("statistics_before")
        composeRule.onNodeWithContentDescription(
            app.getString(R.string.migration_conflict_action, "TV", app.getString(R.string.migration_keep))
        ).performScrollTo().performClick()
        composeRule.onNodeWithText(app.getString(R.string.migration_overwrite)).performClick()
        composeRule.onNodeWithText(count(R.plurals.migration_added_count, 1)).performScrollTo()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertDoesNotExist()
        composeRule.onNodeWithText(count(R.plurals.migration_skipped_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_overwritten_count, 1)).assertIsDisplayed()
        captureImport("statistics_overwrite")
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsDisplayed().performClick()
        assertEquals(mapOf("existing" to ConflictChoice.OVERWRITE), choices)
    }

    @Test
    fun conflictSelectionAndSkippedSignalsInNormalSize() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val document = ImportDocument(
            backup = RemoteBackup(
                remotes = listOf(
                    RemoteProfile(id = "existing", name = "客厅电视", category = DeviceCategory.TV, room = "客厅"),
                    RemoteProfile(id = "new", name = "卧室空调", category = DeviceCategory.AC, room = "卧室")
                ),
                rooms = listOf("客厅", "卧室")
            ),
            skippedSignals = listOf(SkippedIrSignal("风扇电源", "unknown"))
        )
        var choices: Map<String, ConflictChoice>? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MigrationImportDialog(
                    document = document,
                    existingIds = setOf("existing"),
                    busy = false,
                    onDismiss = {},
                    onImport = { selected, _, _ -> choices = selected }
                )
            }
        }
        fun count(resource: Int, value: Int) = app.resources.getQuantityString(resource, value, value)
        composeRule.onNodeWithText(count(R.plurals.migration_added_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_conflict_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(count(R.plurals.migration_skipped_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.migration_rooms, 2)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.migration_skipped_signal, "风扇电源", "unknown")).assertIsDisplayed()
        captureImport("conflict_normal_before")

        composeRule.onNodeWithContentDescription(
            app.getString(R.string.migration_conflict_action, "客厅电视", app.getString(R.string.migration_keep))
        ).performClick()
        composeRule.onNodeWithText(app.getString(R.string.migration_overwrite)).performClick()
        composeRule.onNodeWithText(count(R.plurals.migration_overwritten_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertDoesNotExist()
        composeRule.onNodeWithText(count(R.plurals.migration_skipped_count, 1)).assertIsDisplayed()
        captureImport("conflict_normal_overwrite")

        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsDisplayed().performClick()
        assertEquals(mapOf("existing" to ConflictChoice.OVERWRITE), choices)
    }

    @Test
    fun fullBackupExportsPortablePreferencesAndImportRestoresAllThree() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val outputFile = File(app.cacheDir, "settings-full-prefs-backup.json").apply { delete() }
        val singleFile = File(app.cacheDir, "single-remote-export.json").apply { delete() }
        try {
            val repository = RemoteRepository(app, scope)
            val sampleRemote = RemoteProfile(
                id = "full_prefs_remote",
                name = "客厅电视",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(sampleRemote)
            }
            val themePreferences = ThemePreferences(app)
            themePreferences.setUseDynamicColor(true)
            themePreferences.setPureBlackBackground(true)
            themePreferences.setVolumeKeyMapping(true)
            themePreferences.setHomeCardSubtitleMode(HomeCardSubtitleMode.ROOM_ONLY)
            val viewModel = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = themePreferences,
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(viewModel, picker)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(backupAllLabel).performScrollTo().assertIsDisplayed().performClick()
            assertTrue(picker.launchedContract is ActivityResultContracts.CreateDocument)
            composeRule.runOnIdle { picker.select(Uri.fromFile(outputFile)) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !viewModel.backup.transferBusy.value && outputFile.length() > 0
            }
            assertNull(viewModel.backup.errorMessage.value)
            val decoded = RemoteBackupCodec.decodeBackup(outputFile.readText(Charsets.UTF_8))
            assertEquals(listOf(sampleRemote.id), decoded.remotes.map { it.id })
            assertEquals(
                PortablePreferences(
                    dynamicColors = true,
                    pureBlack = true,
                    volumeKeyMapping = true,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_ONLY
                ),
                decoded.preferences
            )

            // Single-remote export must keep preferences null so app-wide settings are not leaked.
            var singleSaved = false
            composeRule.runOnIdle {
                viewModel.backup.export(Uri.fromFile(singleFile), sampleRemote.id) { singleSaved = true }
            }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                singleSaved && !viewModel.backup.transferBusy.value
            }
            assertNull(RemoteBackupCodec.decodeBackup(singleFile.readText(Charsets.UTF_8)).preferences)

            composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            themePreferences.setUseDynamicColor(false)
            themePreferences.setPureBlackBackground(false)
            themePreferences.setVolumeKeyMapping(false)
            themePreferences.setHomeCardSubtitleMode(HomeCardSubtitleMode.ROOM_AND_BRAND)
            runBlocking { repository.deleteRemote(sampleRemote.id) }
            assertFalse(themePreferences.useDynamicColor.value)
            assertFalse(themePreferences.pureBlackBackground.value)
            assertFalse(themePreferences.volumeKeyMapping.value)
            assertEquals(HomeCardSubtitleMode.ROOM_AND_BRAND, themePreferences.homeCardSubtitleMode.value)

            val inputUri = Uri.Builder().scheme("content").authority("org.qinyan.rimoat.test.backups")
                .appendPath(outputFile.name).build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { outputFile.inputStream() }

            val importAction = app.getString(R.string.settings_import_backup)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(importAction))
            composeRule.onNodeWithText(importAction).performScrollTo().assertIsDisplayed().performClick()
            composeRule.runOnIdle { picker.select(inputUri) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !viewModel.backup.transferBusy.value && viewModel.backup.pendingImport.value != null
            }

            val dynamicLabel = app.getString(R.string.migration_dynamic_colors, app.getString(R.string.theme_dynamic))
            val blackLabel = app.getString(R.string.migration_pure_black, app.getString(R.string.control_on))
            val volumeLabel = app.getString(R.string.migration_volume_key_mapping, app.getString(R.string.control_on))
            val subtitleLabel = app.getString(
                R.string.migration_home_card_subtitle,
                app.getString(R.string.home_card_subtitle_room_only)
            )
            composeRule.onNodeWithText(dynamicLabel).performScrollTo().assertIsDisplayed().assertIsOff()
            composeRule.onNodeWithText(blackLabel).performScrollTo().assertIsDisplayed().assertIsOff()
            composeRule.onNodeWithText(volumeLabel).performScrollTo().assertIsDisplayed().assertIsOff()
            composeRule.onNodeWithText(subtitleLabel).performScrollTo().assertIsDisplayed().assertIsOff()

            composeRule.onNodeWithText(dynamicLabel).performScrollTo().performClick()
            composeRule.onNodeWithText(blackLabel).performScrollTo().performClick()
            composeRule.onNodeWithText(volumeLabel).performScrollTo().performClick()
            composeRule.onNodeWithText(subtitleLabel).performScrollTo().performClick()
            composeRule.onNodeWithText(dynamicLabel).assertIsOn()
            composeRule.onNodeWithText(blackLabel).assertIsOn()
            composeRule.onNodeWithText(volumeLabel).assertIsOn()
            composeRule.onNodeWithText(subtitleLabel).assertIsOn()

            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled().performClick()
            composeRule.waitUntil(timeoutMillis = 15_000) {
                repeat(10) { Shadows.shadowOf(Looper.getMainLooper()).runOneTask() }
                !viewModel.backup.transferBusy.value &&
                    (viewModel.backup.pendingImport.value == null || viewModel.backup.errorMessage.value != null)
            }
            // Let ExpandSection collapse and unmount LinearWavyProgressIndicator before teardown waitForIdleSync().
            composeRule.mainClock.advanceTimeBy(5_000)
            composeRule.waitForIdle()
            assertNull("Unexpected import error: ${viewModel.backup.errorMessage.value}", viewModel.backup.errorMessage.value)
            assertNull(viewModel.backup.pendingImport.value)

            assertNull(viewModel.backup.errorMessage.value)
            assertTrue(themePreferences.useDynamicColor.value)
            assertTrue(themePreferences.pureBlackBackground.value)
            assertTrue(themePreferences.volumeKeyMapping.value)
            assertEquals(HomeCardSubtitleMode.ROOM_ONLY, themePreferences.homeCardSubtitleMode.value)
            assertEquals(
                PortablePreferences(
                    dynamicColors = true,
                    pureBlack = true,
                    volumeKeyMapping = true,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_ONLY
                ),
                repository.portablePreferences()
            )
            assertEquals(listOf(sampleRemote.id), repository.remotes.value.map { it.id })
        } finally {
            outputFile.delete()
            singleFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(sdk = [30])
    fun importDialogAppliesVolumeKeyMappingOnlyBackupWhenDynamicColorUnsupported() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backupFile = File(app.cacheDir, "volume-only-prefs-backup.json")
        try {
            val repository = RemoteRepository(app, scope)
            runBlocking { repository.awaitLoaded() }
            val backup = RemoteBackup(
                remotes = emptyList(),
                preferences = PortablePreferences(dynamicColors = true, pureBlack = null, volumeKeyMapping = true)
            )
            backupFile.writeText(RemoteBackupCodec.encode(backup))

            val themePreferences = ThemePreferences(app)
            assertFalse(themePreferences.isDynamicColorSupported)
            assertFalse(themePreferences.volumeKeyMapping.value)

            val viewModel = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = themePreferences,
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(viewModel, picker)

            val inputUri = Uri.Builder().scheme("content").authority("org.qinyan.rimoat.test.backups")
                .appendPath(backupFile.name).build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { backupFile.inputStream() }

            val importAction = app.getString(R.string.settings_import_backup)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(importAction))
            composeRule.onNodeWithText(importAction).performScrollTo().performClick()
            composeRule.runOnIdle { picker.select(inputUri) }
            composeRule.waitUntil(timeoutMillis = 15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !viewModel.backup.transferBusy.value && viewModel.backup.pendingImport.value != null
            }

            val volumeLabel = app.getString(R.string.migration_volume_key_mapping, app.getString(R.string.control_on))
            composeRule.onNodeWithText(app.getString(R.string.migration_preferences_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.migration_dynamic_colors, app.getString(R.string.theme_dynamic))).assertDoesNotExist()
            composeRule.onNodeWithText(volumeLabel).assertIsDisplayed().assertIsOff()
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsNotEnabled()

            composeRule.onNodeWithText(volumeLabel).performClick()
            composeRule.onNodeWithText(volumeLabel).assertIsOn()
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled().performClick()

            val success = app.getString(R.string.backup_import_preferences)
            composeRule.waitUntil(timeoutMillis = 15_000) {
                repeat(10) { Shadows.shadowOf(Looper.getMainLooper()).runOneTask() }
                !viewModel.backup.transferBusy.value &&
                    (viewModel.backup.pendingImport.value == null || viewModel.backup.errorMessage.value != null)
            }
            composeRule.mainClock.advanceTimeBy(1_000)
            composeRule.waitForIdle()
            composeRule.onNodeWithText(success).assertIsDisplayed()

            assertNull(viewModel.backup.errorMessage.value)
            assertFalse(themePreferences.useDynamicColor.value)
            assertFalse(themePreferences.pureBlackBackground.value)
            assertTrue(themePreferences.volumeKeyMapping.value)
            captureResult("preferences")
            assertEquals(
                PortablePreferences(
                    dynamicColors = false,
                    pureBlack = false,
                    volumeKeyMapping = true,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_AND_BRAND
                ),
                repository.portablePreferences()
            )
        } finally {
            backupFile.delete()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    private fun withImportScreen(
        block: (Application, RemoteRepository, PageViewModelFixture, TestDocumentPicker) -> Unit
    ) {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        try {
            runBlocking { repository.awaitLoaded() }
            val fixture = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(fixture, picker)
            block(app, repository, fixture, picker)
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            repository.close()
        }
    }

    private fun openImport(
        fixture: PageViewModelFixture,
        picker: TestDocumentPicker,
        text: String,
        infrared: Boolean = false
    ) {
        val app = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://org.qinyan.rimoat.test.backups/" + if (infrared) "Remote.ir" else "Review.json")
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { text.byteInputStream() }
        val action = app.getString(if (infrared) R.string.migration_ir_import else R.string.settings_import_backup)
        expandBackupSection(app)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(action))
        composeRule.onNodeWithText(action).performScrollTo().assertIsDisplayed().performClick()
        if (infrared) composeRule.onNodeWithText(app.getString(R.string.migration_choose_file)).performClick()
        composeRule.runOnIdle { picker.select(uri) }
        awaitTransfer(fixture)
        assertNull(fixture.backup.errorMessage.value)
        composeRule.onNodeWithText(app.getString(R.string.migration_import_title)).assertIsDisplayed()
    }

    private fun awaitTransfer(fixture: PageViewModelFixture) {
        composeRule.waitUntil(timeoutMillis = 15_000) {
            repeat(10) { Shadows.shadowOf(Looper.getMainLooper()).runOneTask() }
            !fixture.backup.transferBusy.value
        }
        // Run the exit frames before Robolectric drains the indeterminate progress indicator's queue.
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
    }

    private fun selectConflict(name: String, choice: Int) {
        val app = RuntimeEnvironment.getApplication()
        val label = app.getString(R.string.migration_conflict_action, name, app.getString(R.string.migration_keep))
        composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasContentDescription(label))
        composeRule.onNodeWithContentDescription(label).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(app.getString(choice)).assertIsDisplayed().performClick()
    }

    @Test
    fun mixedImportCommitsOnceAndReportsEachChoice() = withImportScreen { app, repo, fixture, picker ->
        val keep = RemoteProfile("keep", "原电视", category = DeviceCategory.TV)
        val copy = keep.copy(id = "copy", name = "原卧室电视")
        val replace = keep.copy(id = "replace", name = "原客厅电视")
        runBlocking { listOf(keep, copy, replace).forEach { repo.saveRemote(it) } }
        val before = repo.remotes.value.associateBy { it.id }
        val incoming = listOf(
            keep.copy(id = "new", name = "新电视"),
            keep.copy(name = "书房电视"),
            copy.copy(name = "卧室电视"),
            replace.copy(name = "客厅电视", buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560))))
        )
        openImport(fixture, picker, RemoteBackupCodec.encode(incoming))
        captureImport("mixed_before")
        selectConflict("卧室电视", R.string.migration_copy)
        selectConflict("客厅电视", R.string.migration_overwrite)
        val added = app.resources.getQuantityString(R.plurals.migration_added_count, 1, 1)
        composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(added))
        composeRule.onNodeWithText(added).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_copy_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.resources.getQuantityString(R.plurals.migration_overwritten_count, 1, 1)).assertIsDisplayed()
        captureImport("mixed_selected")
        val writes = AtomicInteger()
        repo.beforeWriteForTest = { writes.incrementAndGet() }
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled().performClick()
        composeRule.runOnUiThread { fixture.backup.commitImport(ImportMode.COPIES) }
        awaitTransfer(fixture)
        assertNull(fixture.backup.errorMessage.value)
        assertNull(fixture.backup.pendingImport.value)
        assertEquals(1, writes.get())
        val result = app.getString(R.string.backup_import_counts, 1, 1, 1, 1)
        composeRule.onNodeWithText(result).assertIsDisplayed()
        captureResult("mixed")
        val saved = repo.remotes.value.associateBy { it.id }
        assertEquals(before.size + 2, saved.size)
        assertEquals(before[keep.id], saved[keep.id])
        assertEquals(before[copy.id], saved[copy.id])
        assertEquals("新电视", saved["new"]?.name)
        assertEquals("客厅电视", saved[replace.id]?.name)
        assertEquals(incoming.last().buttons.single().rawPattern, saved[replace.id]?.buttons?.single()?.rawPattern)
        val copied = saved.values.single { it.id !in setOf("keep", "copy", "replace", "new") }
        assertTrue(copied.name.startsWith("卧室电视"))
        assertEquals(saved, runBlocking { repo.loadAllRemotes() }.associateBy { it.id })
    }

    @Test
    fun failedImportRollsBackAndKeepsTheChoiceForRetry() = withImportScreen { app, repo, fixture, picker ->
        val local = RemoteProfile("replace", "原电视", category = DeviceCategory.TV)
        runBlocking { repo.saveRemote(local) }
        val before = repo.remotes.value
        val backup = listOf(local.copy(name = "客厅电视"), local.copy(id = "fail", name = "新电视"))
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        db.execSQL(
            """CREATE TRIGGER reject_import BEFORE INSERT ON remotes WHEN NEW.id = 'fail'
               BEGIN SELECT RAISE(ABORT, 'Import interrupted'); END"""
        )
        openImport(fixture, picker, RemoteBackupCodec.encode(backup))
        selectConflict("客厅电视", R.string.migration_overwrite)
        val submit = app.getString(R.string.migration_import_confirm)
        val result = app.getString(R.string.backup_import_counts, 1, 0, 1, 0)
        captureImport("rollback_before")
        composeRule.onNodeWithText(submit).assertIsEnabled().performClick()
        awaitTransfer(fixture)
        assertNull(fixture.backup.transferMessage.value)
        assertEquals(before, repo.remotes.value)
        assertEquals(before, runBlocking { repo.loadAllRemotes() })
        val error = app.getString(R.string.backup_import_failed)
        assertEquals(error, fixture.backup.errorMessage.value?.resolve(app))
        composeRule.onNodeWithText(error).assertIsDisplayed()
        composeRule.onNodeWithText(result).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(
            app.getString(R.string.migration_conflict_action, "客厅电视", app.getString(R.string.migration_overwrite))
        ).assertIsDisplayed()
        captureImport("rollback_failed")
        db.execSQL("DROP TRIGGER reject_import")
        composeRule.onNodeWithText(submit).assertIsEnabled().performClick()
        awaitTransfer(fixture)
        assertNull(fixture.backup.errorMessage.value)
        composeRule.onNodeWithText(error).assertDoesNotExist()
        composeRule.onNodeWithText(result).assertIsDisplayed()
        assertEquals(backup.map { it.name }.toSet(), runBlocking { repo.loadAllRemotes() }.map { it.name }.toSet())
        captureResult("retry")
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun cancelledImportThenAllKeptAndCopiedUseCurrentLanguage() = withImportScreen { app, repo, fixture, picker ->
        val local = RemoteProfile("remote", "TV", category = DeviceCategory.TV)
        runBlocking { repo.saveRemote(local) }
        val before = repo.remotes.value
        val encoded = RemoteBackupCodec.encode(listOf(local.copy(name = "Office TV")))
        openImport(fixture, picker, encoded)
        selectConflict("Office TV", R.string.migration_overwrite)
        composeRule.onNodeWithText(app.getString(R.string.cancel)).assertIsEnabled().performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertNull(fixture.backup.pendingImport.value)
        assertNull(fixture.backup.transferMessage.value)
        assertEquals(before, runBlocking { repo.loadAllRemotes() })

        openImport(fixture, picker, encoded)
        composeRule.onNodeWithContentDescription(
            app.getString(R.string.migration_conflict_action, "Office TV", app.getString(R.string.migration_keep))
        ).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled().performClick()
        awaitTransfer(fixture)
        val kept = app.resources.getQuantityString(R.plurals.backup_import_kept, 1, 1)
        composeRule.onNodeWithText(kept).assertIsDisplayed()
        assertEquals(before, repo.remotes.value)
        captureResult("kept")

        openImport(fixture, picker, encoded)
        composeRule.onNodeWithText(kept).assertDoesNotExist()
        composeRule.runOnIdle {
            fixture.backup.commitImport(ImportMode.COPIES)
            fixture.backup.commitImport(ImportMode.COPIES)
        }
        awaitTransfer(fixture)
        composeRule.onNodeWithText(app.getString(R.string.backup_import_counts, 0, 1, 0, 0)).assertIsDisplayed()
        assertEquals(2, runBlocking { repo.loadAllRemotes() }.size)
        assertTrue(repo.remotes.value.containsAll(before))
        captureResult("copies")
    }

    @Test
    fun unsupportedSignalsAreNotCountedAsKeptRemotes() = withImportScreen { app, repo, fixture, picker ->
        val text = """
            Filetype: IR signals file
            Version: 1
            name: Power
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560
            #
            name: Unknown
            type: parsed
            protocol: Unknown
            address: 00 00 00 00
            command: 00 00 00 00
        """.trimIndent()
        openImport(fixture, picker, text, infrared = true)
        composeRule.onNodeWithText(app.resources.getQuantityString(R.plurals.migration_skipped_count, 1, 1)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.backup_import_keep_count, 1)).assertDoesNotExist()
        captureImport("external_signals")
        composeRule.runOnIdle { fixture.backup.commitImport(ImportMode.MERGE) }
        awaitTransfer(fixture)
        val result = app.getString(
            R.string.backup_import_lines,
            app.resources.getQuantityString(R.plurals.msg_import_finished, 1, 1),
            app.resources.getQuantityString(R.plurals.backup_import_signals, 1, 1)
        )
        composeRule.onNodeWithText(result).assertIsDisplayed()
        assertEquals(1, runBlocking { repo.loadAllRemotes() }.single().buttons.size)
        captureResult("external_signals")
    }

    @Test
    fun fullExportBlockedByRoomLimitPreservesTargetFileAndExportsUsedRoomsOnly() =
        withIsolatedExportScreen { app, repo, fixture, picker, workDir ->
            val tv = RemoteProfile(
                id = "room_limit_tv",
                name = "客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val ac = RemoteProfile(
                id = "room_limit_ac",
                name = "卧室空调",
                category = DeviceCategory.AC,
                room = "卧室",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val rooms500 = listOf("客厅", "卧室") + List(498) { idx -> "空房间_$idx" }
            runBlocking {
                repo.importBackup(RemoteBackup(remotes = listOf(tv, ac), rooms = rooms500), emptyMap())
                repo.editRoom(null, "空房间_498")
                assertEquals(501, repo.rooms.value.size)
            }

            val sentinelContent = "DO-NOT-TRUNCATE-501-ROOMS"
            val sentinelFile = File(workDir, "sentinel-rooms.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedExportUri(app, sentinelFile, sentinelFile.name)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(backupAllLabel).performScrollTo().assertIsDisplayed().performClick()
            assertTrue(picker.launchedContract is ActivityResultContracts.CreateDocument)
            composeRule.runOnIdle { picker.select(sentinelUri) }
            awaitTransfer(fixture)

            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
            composeRule.onNodeWithText(app.getString(R.string.backup_export_blocked_title)).assertIsDisplayed()
            val omitLabel = app.getString(R.string.backup_export_option_omit_empty_rooms_title)
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(omitLabel))
            composeRule.onNodeWithText(omitLabel).assertIsDisplayed()
            captureExportResolution("room_limit_before")

            composeRule.onNodeWithText(omitLabel).performClick()
            composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertTrue(picker.launchedContract is ActivityResultContracts.CreateDocument)
            assertEquals("Rimoat-backup-used-rooms.json", picker.launchedInput)

            val usedRoomsFile = File(workDir, "used-rooms-export.json")
            val (usedRoomsUri, usedRoomsOpens) = registerTrackedExportUri(app, usedRoomsFile, usedRoomsFile.name)
            composeRule.runOnIdle { picker.select(usedRoomsUri) }
            awaitTransfer(fixture)

            assertEquals(1, usedRoomsOpens.get())
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertIsDisplayed()
            val decoded = runBlocking { BackupFileStore(app).readDocument(usedRoomsUri).backup }
            assertEquals(setOf(tv.id, ac.id), decoded.remotes.map { it.id }.toSet())
            assertEquals(setOf("客厅", "卧室"), decoded.rooms.toSet())
        }

    @Test
    fun fullExportBlockedByCorruptedRowShowsMissingRecordAndExportsReadableSubset() =
        withIsolatedExportScreen { app, repo, fixture, picker, workDir ->
            val tv = RemoteProfile(
                id = "healthy_tv",
                name = "客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val ac = RemoteProfile(
                id = "healthy_ac",
                name = "卧室空调",
                category = DeviceCategory.AC,
                room = "卧室",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val broken = RemoteProfile(
                id = "corrupt_fan",
                name = "损坏风扇",
                category = DeviceCategory.FAN,
                room = "阳台",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            runBlocking {
                repo.saveRemote(tv)
                repo.saveRemote(ac)
                repo.saveRemote(broken)
                val db = repo.openDatabaseForTest().openHelper.writableDatabase
                db.execSQL("UPDATE remotes SET panelLayoutJson = '{invalid-json' WHERE id = ?", arrayOf(broken.id))
                repo.loadAllRemotes()
            }

            val sentinelContent = "DO-NOT-TRUNCATE-CORRUPT"
            val sentinelFile = File(workDir, "sentinel-corrupt.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedExportUri(app, sentinelFile, sentinelFile.name)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(backupAllLabel).performScrollTo().assertIsDisplayed().performClick()
            composeRule.runOnIdle { picker.select(sentinelUri) }
            awaitTransfer(fixture)

            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
            composeRule.onNodeWithText(app.getString(R.string.backup_export_unreadable_title)).assertIsDisplayed()
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("损坏风扇"))
            composeRule.onNodeWithText("损坏风扇").assertIsDisplayed()
            composeRule.onNodeWithText("corrupt_fan", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.error_action_reload)).assertIsDisplayed()
            val readableLabel = app.getString(R.string.backup_export_option_readable_subset_title)
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(readableLabel))
            composeRule.onNodeWithText(readableLabel).assertIsDisplayed()
            captureExportResolution("corrupted_before")

            composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals("Rimoat-backup-partial.json", picker.launchedInput)

            val partialFile = File(workDir, "readable-subset.json")
            val (partialUri, partialOpens) = registerTrackedExportUri(app, partialFile, partialFile.name)
            composeRule.runOnIdle { picker.select(partialUri) }
            awaitTransfer(fixture)

            assertEquals(1, partialOpens.get())
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertIsDisplayed()
            val decoded = runBlocking { BackupFileStore(app).readDocument(partialUri).backup }
            assertEquals(setOf(tv.id, ac.id), decoded.remotes.map { it.id }.toSet())
        }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun fullExportBlockedByRemoteLimitSupportsMultiPartBatchExportAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        withIsolatedExportScreen { app, repo, fixture, picker, workDir ->
            val first500 = List(500) { idx ->
                RemoteProfile(
                    id = "ui_batch_$idx",
                    name = "遥控器_$idx",
                    category = DeviceCategory.TV,
                    room = if (idx < 250) "客厅" else "卧室",
                    buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                )
            }
            val extra501 = RemoteProfile(
                id = "ui_batch_500",
                name = "遥控器_500",
                category = DeviceCategory.AC,
                room = "卧室",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            runBlocking {
                repo.importRemotes(first500, ImportMode.MERGE)
                repo.saveRemote(extra501)
                assertEquals(501, repo.remotes.value.size)
            }

            val sentinelContent = "DO-NOT-TRUNCATE-501-BATCH"
            val sentinelFile = File(workDir, "sentinel-batch.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedExportUri(app, sentinelFile, sentinelFile.name)

            val backupAllLabel = app.getString(R.string.settings_backup_all)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupAllLabel))
            composeRule.onNodeWithText(backupAllLabel).performScrollTo().assertIsDisplayed().performClick()
            composeRule.runOnIdle { picker.select(sentinelUri) }
            awaitTransfer(fixture)

            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
            assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
            val part1Label = app.getString(R.string.backup_export_option_batch_title, 1, 2)
            val part2Label = app.getString(R.string.backup_export_option_batch_title, 2, 2)
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(part1Label))
            composeRule.onNodeWithText(part1Label).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).assertIsDisplayed().assertIsEnabled()
            captureExportResolution("batch_large_font")

            // Export Part 1 of 2; dialog stays open, marks Part 1 exported, and advances selection to Part 2.
            composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).performClick()
            composeRule.waitForIdle()
            assertEquals("Rimoat-backup-part1of2.json", picker.launchedInput)
            val part1File = File(workDir, "ui-part1.json")
            val (part1Uri, _) = registerTrackedExportUri(app, part1File, part1File.name)
            composeRule.runOnIdle { picker.select(part1Uri) }
            awaitTransfer(fixture)

            val savedPart1Notice = app.getString(R.string.backup_export_saved_part_notice, part1Label)
            composeRule.onNodeWithText(savedPart1Notice).assertIsDisplayed()
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText(part2Label))
            composeRule.onNodeWithText(part2Label).assertIsDisplayed()
            captureExportResolution("batch_part1_done")

            // Export Part 2 of 2; completing all batches closes the resolution dialog and shows BackupSavedDialog.
            composeRule.onNodeWithText(app.getString(R.string.migration_export_confirm)).assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals("Rimoat-backup-part2of2.json", picker.launchedInput)
            val part2File = File(workDir, "ui-part2.json")
            val (part2Uri, _) = registerTrackedExportUri(app, part2File, part2File.name)
            composeRule.runOnIdle { picker.select(part2Uri) }
            awaitTransfer(fixture)

            composeRule.onNodeWithText(app.getString(R.string.screen_backup_saved)).assertIsDisplayed()
            val decoded1 = runBlocking { BackupFileStore(app).readDocument(part1Uri).backup }
            val decoded2 = runBlocking { BackupFileStore(app).readDocument(part2Uri).backup }
            assertEquals(501, (decoded1.remotes + decoded2.remotes).map { it.id }.distinct().size)
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())
        }
    }

    private fun withIsolatedExportScreen(
        block: (Application, RemoteRepository, PageViewModelFixture, TestDocumentPicker, File) -> Unit
    ) {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val rootDir = Files.createTempDirectory("rimoat-settings-export-").toFile()
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val workDir = File(rootDir, "work").apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(app) {
            override fun getFilesDir() = filesDir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(isolatedContext, scope)
        try {
            runBlocking { repository.awaitLoaded() }
            val fixture = PageViewModelFixture(
                repository = repository,
                transmitterManager = IrTransmitterManager(app, scope),
                themePreferences = ThemePreferences(app),
                backupFiles = BackupFileStore(app)
            )
            val picker = TestDocumentPicker()
            showSettings(fixture, picker)
            block(app, repository, fixture, picker, workDir)
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            repository.close()
            rootDir.deleteRecursively()
        }
    }

    private fun registerTrackedExportUri(
        app: Application,
        file: File,
        name: String
    ): Pair<Uri, AtomicInteger> {
        val uri = Uri.Builder()
            .scheme("content")
            .authority("org.qinyan.rimoat.test.export.resolution")
            .appendPath(name)
            .build()
        val opens = AtomicInteger(0)
        val resolver = Shadows.shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(uri) { file.inputStream() }
        resolver.registerOutputStreamSupplier(uri) {
            opens.incrementAndGet()
            file.outputStream()
        }
        return uri to opens
    }

    @Test
    fun undoLastImportShowsPreviewWithConflictsProtectsManualEditsAndZeroTransmissions() =
        withFixedUndoTimeZone {
        withIsolatedExportScreen { app, repo, fixture, _, _ ->
            repo.clockForTest = { FIXED_UNDO_TIMESTAMP_MS }
            val origTv = RemoteProfile(
                id = "undo_orig_tv",
                name = "原客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            fixture.settings.setPureBlackBackground(false)
            fixture.settings.setVolumeKeyMapping(false)
            runBlocking {
                repo.saveRemote(origTv)
                repo.importBackupWithResult(
                    backup = RemoteBackup(
                        remotes = listOf(
                            origTv.copy(name = "导入覆盖电视"),
                            RemoteProfile(
                                id = "undo_added_ac",
                                name = "导入客房空调",
                                category = DeviceCategory.AC,
                                room = "导入客房",
                                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                            ),
                            RemoteProfile(
                                id = "undo_edited_fan",
                                name = "导入卧室风扇",
                                category = DeviceCategory.FAN,
                                room = "客厅",
                                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                            )
                        ),
                        rooms = listOf("导入客房")
                    ),
                    choices = mapOf(origTv.id to ConflictChoice.OVERWRITE),
                    preferences = PortablePreferences(pureBlack = true, volumeKeyMapping = true)
                )
                repo.updateName("undo_edited_fan", "手工修改风扇")
                repo.saveRemote(
                    RemoteProfile(
                        id = "undo_post_new",
                        name = "新建投影仪",
                        category = DeviceCategory.PROJECTOR,
                        room = "客厅",
                        buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                    )
                )
            }
            fixture.settings.setVolumeKeyMapping(false)
            composeRule.waitForIdle()

            val undoAction = app.getString(R.string.backup_undo_action_title)
            val backupHeader = app.getString(R.string.settings_group_data)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(backupHeader))
            composeRule.onNodeWithText(undoAction).assertDoesNotExist()
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(undoAction))
            composeRule.onNodeWithText(undoAction).performScrollTo().assertIsDisplayed()
            captureUndoScreen("settings_row")

            composeRule.onNodeWithText(undoAction).performClick()
            awaitTransfer(fixture)

            composeRule.onNode(
                hasText(app.getString(R.string.backup_undo_dialog_title)) and hasAnyAncestor(isDialog())
            ).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_recoverable_header)).assertIsDisplayed()
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
                .performScrollToNode(hasText(app.getString(R.string.backup_undo_conflict_added_edited, "手工修改风扇")))
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_conflicts_header)).assertIsDisplayed()
            composeRule.onNodeWithText(
                app.getString(R.string.backup_undo_conflict_added_edited, "手工修改风扇")
            ).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertIsDisplayed().assertIsEnabled()
            captureUndoDialog("preview_conflicts")

            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).performClick()
            awaitTransfer(fixture)

            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText(undoAction).assertDoesNotExist()
            assertEquals("原客厅电视", runBlocking { repo.getRemote(origTv.id) }?.name)
            assertNull(runBlocking { repo.getRemote("undo_added_ac") })
            assertEquals("手工修改风扇", runBlocking { repo.getRemote("undo_edited_fan") }?.name)
            assertEquals("新建投影仪", runBlocking { repo.getRemote("undo_post_new") }?.name)
            assertFalse("导入客房" in repo.rooms.value)
            assertFalse(fixture.settings.pureBlackBackground.value)
            assertFalse(fixture.settings.volumeKeyMapping.value)
            assertEquals(0, fixture.settings.transmitterManager.mockTransmitter.transmitCount.value)
            captureUndoScreen("after")
        }
        }

    @Test
    fun undoLastImportSurvivesFailedSecondImportProcessRecreationAndUndoRetry() = withFixedUndoTimeZone {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val rootDir = Files.createTempDirectory("rimoat-settings-undo-restart-").toFile()
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(app) {
            override fun getFilesDir() = filesDir
        }
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo1 = RemoteRepository(isolatedContext, scope1)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repo2: RemoteRepository? = null
        val picker = TestDocumentPicker()
        val themePrefs = ThemePreferences(app)
        themePrefs.setPureBlackBackground(false)

        try {
            repo1.clockForTest = { FIXED_UNDO_TIMESTAMP_MS }
            runBlocking {
                repo1.awaitLoaded()
                repo1.saveRemote(
                    RemoteProfile(
                        id = "keep_base_tv",
                        name = "旧客厅电视",
                        category = DeviceCategory.TV,
                        room = "客厅",
                        buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                    )
                )
                repo1.importBackupWithResult(
                    backup = RemoteBackup(
                        remotes = listOf(
                            RemoteProfile(
                                id = "first_batch_ac",
                                name = "第一批空调",
                                category = DeviceCategory.AC,
                                room = "一楼",
                                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                            )
                        ),
                        rooms = listOf("一楼")
                    ),
                    choices = emptyMap(),
                    preferences = PortablePreferences(pureBlack = true)
                )
            }

            val fixture1 = PageViewModelFixture(
                repository = repo1,
                transmitterManager = IrTransmitterManager(app, scope1),
                themePreferences = themePrefs,
                backupFiles = BackupFileStore(app)
            )
            val activeFixture = mutableStateOf(fixture1)
            val generation = mutableStateOf(0)
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        key(generation.value) {
                            SettingsScreen(
                                viewModel = activeFixture.value.settings,
                                onBack = {},
                                backupViewModel = activeFixture.value.backup
                            )
                        }
                    }
                }
            }

            // Second import fails via SQLite trigger and must preserve first import's undo record.
            val db1 = repo1.openDatabaseForTest().openHelper.writableDatabase
            db1.execSQL(
                """CREATE TRIGGER reject_second_ui_import BEFORE INSERT ON remotes WHEN NEW.id = 'second_fail'
                   BEGIN SELECT RAISE(ABORT, 'Import aborted'); END"""
            )
            val failingBackup = RemoteBackupCodec.encode(
                listOf(
                    RemoteProfile(
                        id = "second_fail",
                        name = "失败导入电视",
                        category = DeviceCategory.TV,
                        buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                    )
                )
            )
            openImport(fixture1, picker, failingBackup)
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
            awaitTransfer(fixture1)
            composeRule.onNodeWithText(app.getString(R.string.backup_import_failed)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.cancel)).performClick()
            composeRule.waitForIdle()
            db1.execSQL("DROP TRIGGER reject_second_ui_import")

            // Simulate process recreation with a brand-new repository and ViewModel fixture on the same filesDir.
            runBlocking { scope1.coroutineContext[Job]!!.cancelAndJoin() }
            repo1.close()

            val recreatedRepo = RemoteRepository(isolatedContext, scope2).also { repo2 = it }
            runBlocking { recreatedRepo.awaitLoaded() }
            val fixture2 = PageViewModelFixture(
                repository = recreatedRepo,
                transmitterManager = IrTransmitterManager(app, scope2),
                themePreferences = themePrefs,
                backupFiles = BackupFileStore(app)
            )
            composeRule.runOnIdle {
                activeFixture.value = fixture2
                generation.value = 1
            }
            composeRule.waitForIdle()

            val undoAction = app.getString(R.string.backup_undo_action_title)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(undoAction))
            composeRule.onNodeWithText(undoAction).performScrollTo().assertIsDisplayed().performClick()
            awaitTransfer(fixture2)
            composeRule.onNode(
                hasText(app.getString(R.string.backup_undo_dialog_title)) and hasAnyAncestor(isDialog())
            ).assertIsDisplayed()

            // First undo commit fails via SQLite trigger; dialog stays open with inline error and snapshot remains intact.
            val db2 = recreatedRepo.openDatabaseForTest().openHelper.writableDatabase
            db2.execSQL(
                """CREATE TRIGGER reject_undo_delete BEFORE DELETE ON remotes WHEN OLD.id = 'first_batch_ac'
                   BEGIN SELECT RAISE(ABORT, 'Undo interrupted'); END"""
            )
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertIsEnabled().performClick()
            awaitTransfer(fixture2)
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_failed)).assertIsDisplayed()
            assertEquals("第一批空调", runBlocking { recreatedRepo.getRemote("first_batch_ac") }?.name)
            assertTrue(themePrefs.pureBlackBackground.value)
            captureUndoDialog("failed_retry")

            // Drop trigger and retry undo from the same dialog -> succeeds cleanly.
            db2.execSQL("DROP TRIGGER reject_undo_delete")
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertIsEnabled().performClick()
            awaitTransfer(fixture2)

            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText(undoAction).assertDoesNotExist()
            assertNull(runBlocking { recreatedRepo.getRemote("first_batch_ac") })
            assertEquals("旧客厅电视", runBlocking { recreatedRepo.getRemote("keep_base_tv") }?.name)
            assertFalse("一楼" in recreatedRepo.rooms.value)
            assertFalse(themePrefs.pureBlackBackground.value)
            assertEquals(0, fixture2.settings.transmitterManager.mockTransmitter.transmitCount.value)
        } finally {
            runBlocking { scope1.coroutineContext[Job]!!.cancelAndJoin() }
            repo1.close()
            runBlocking { scope2.coroutineContext[Job]!!.cancelAndJoin() }
            repo2?.close()
            rootDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun legacyUnscopedAndCorruptedSnapshotsAreBlockedAtLargeFont() = withFixedUndoTimeZone {
        RuntimeEnvironment.setFontScale(2f)
        withIsolatedExportScreen { app, repo, fixture, _, _ ->
            val currentRemote = RemoteProfile(
                id = "protected_current_tv",
                name = "当前客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            runBlocking { repo.saveRemote(currentRemote) }

            // 1. Legacy unscoped snapshot without committed scope metadata.
            val snapshotFile = File(repo.appFilesDir, "migration/before-import.json").apply {
                parentFile!!.mkdirs()
                writeText(
                    RemoteBackupCodec.encodeRecoverySnapshot(
                        RemoteBackup(
                            exportedAt = FIXED_UNDO_TIMESTAMP_MS,
                            remotes = listOf(currentRemote.copy(id = "old_snapshot_only", name = "旧快照遥控器")),
                            rooms = listOf("旧房间")
                        )
                    )
                )
            }
            runBlocking { repo.refreshUndoImportStatus() }
            composeRule.waitForIdle()

            val undoAction = app.getString(R.string.backup_undo_action_title)
            composeRule.onNodeWithText(undoAction).assertDoesNotExist()
            composeRule.runOnIdle { fixture.backup.requestUndoLastImport() }
            awaitTransfer(fixture)

            assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_legacy_unscoped_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed().assertIsEnabled()
            captureUndoDialog("legacy_large_font")

            composeRule.onNodeWithText(app.getString(R.string.screen_done)).performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(currentRemote.id), repo.remotes.value.map { it.id })

            // 2. Corrupted snapshot is also hidden in Settings and blocked in dialog while protecting current data.
            snapshotFile.writeText("{corrupted-snapshot")
            runBlocking { repo.refreshUndoImportStatus() }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(undoAction).assertDoesNotExist()
            composeRule.runOnIdle { fixture.backup.requestUndoLastImport() }
            awaitTransfer(fixture)

            composeRule.onNodeWithText(app.getString(R.string.backup_undo_corrupted_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.screen_done)).assertIsDisplayed().assertIsEnabled()
            captureUndoDialog("corrupted_large_font")

            composeRule.onNodeWithText(app.getString(R.string.screen_done)).performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(currentRemote.id), repo.remotes.value.map { it.id })
            assertEquals(0, fixture.settings.transmitterManager.mockTransmitter.transmitCount.value)
        }
    }

    @Test
    fun uiImportWithTouchpadAndWidgetBindingsEntersUndoSnapshotAndAvoidsDuplicateWrites() = withFixedUndoTimeZone {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val rootDir = Files.createTempDirectory("rimoat-ui-touchpad-undo-").toFile()
        val filesDir = File(rootDir, "files").apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(app) {
            override fun getFilesDir() = filesDir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = RemoteRepository(isolatedContext, scope)
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePrefs = ThemePreferences(app)
        val acSignals = AcSignalStore(isolatedContext)
        val commands = RemoteCommandExecutor.create(
            repository = repo,
            encoder = acSignals,
            transmitterManager = transmitterManager,
            invalidationScope = scope
        )
        val widgets = WidgetRuntime(
            app = isolatedContext,
            applicationScope = scope,
            repository = repo,
            commands = commands,
            themePreferences = themePrefs,
            transmitterManager = transmitterManager,
            acSignals = acSignals
        )
        widgets.updateDebounceMs = 0L
        widgets.updateAllWidgets = {}
        val touchpad = RemoteTouchpadPreferences.get(app)
        touchpad.replaceAll(emptySet())
        val picker = TestDocumentPicker()
        try {
            repo.clockForTest = { FIXED_UNDO_TIMESTAMP_MS }
            runBlocking { repo.awaitLoaded() }
            val existingTv = RemoteProfile(
                id = "ui_keep_tv",
                name = "原客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            runBlocking { repo.saveRemote(existingTv) }
            val fixture = PageViewModelFixture(
                repository = repo,
                transmitterManager = transmitterManager,
                themePreferences = themePrefs,
                backupFiles = BackupFileStore(app)
            )
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        ObservePortableBackupRestore(fixture.backup, repo, widgets)
                        SettingsScreen(
                            viewModel = fixture.settings,
                            onBack = {},
                            backupViewModel = fixture.backup
                        )
                    }
                }
            }

            // 1. KEEP conflict on existingTv with touchpad enabled -> must NOT pollute existingTv outside transaction.
            val keepBackup = RemoteBackup(
                remotes = listOf(existingTv.copy(name = "导入覆盖电视")),
                preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(existingTv.id))
            )
            openImport(fixture, picker, RemoteBackupCodec.encode(keepBackup))
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
            awaitTransfer(fixture)
            composeRule.waitForIdle()
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(BackupImportUndoStatus.None, repo.undoImportStatus.value)

            // 1b. COPY conflict on existingTv -> binds touchpad to the new copy UUID, never original existingTv.
            openImport(fixture, picker, RemoteBackupCodec.encode(keepBackup))
            selectConflict("导入覆盖电视", R.string.migration_copy)
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
            awaitTransfer(fixture)
            composeRule.waitForIdle()
            val copiedUiId = repo.remotes.value.single { it.id != existingTv.id }.id
            assertEquals(setOf(copiedUiId), touchpad.enabledRemoteIds.value)
            assertFalse(existingTv.id in touchpad.enabledRemoteIds.value)
            runBlocking { repo.undoLastImport() }
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(listOf(existingTv.id), repo.remotes.value.map { it.id })

            // 2. Import new remote + touchpad + widgetBindings through real UI & ObservePortableBackupRestore.
            val importedTv = RemoteProfile(
                id = "ui_tp_tv",
                name = "卧室电视",
                category = DeviceCategory.TV,
                room = "卧室",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val fullBackup = RemoteBackup(
                remotes = listOf(importedTv),
                rooms = listOf("卧室"),
                preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(importedTv.id)),
                widgetBindings = listOf(
                    WidgetBindingSnapshot(
                        kind = "SINGLE",
                        remoteId = importedTv.id,
                        shortcuts = listOf(WidgetShortcutSnapshot(importedTv.id, "pwr")),
                        arrangement = "GRID"
                    )
                )
            )
            openImport(fixture, picker, RemoteBackupCodec.encode(fullBackup))
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
            awaitTransfer(fixture)
            composeRule.waitForIdle()

            // Both touchpad state and widget binding are restored; touchpad entered the undo snapshot.
            assertEquals(setOf(importedTv.id), touchpad.enabledRemoteIds.value)
            val undoPreview = runBlocking { repo.prepareUndoLastImport() } as BackupImportUndoPreview.Ready
            assertTrue(undoPreview.canCommit)
            assertEquals(listOf(UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS), undoPreview.restoredPreferenceFields)
            assertEquals(PortablePreferences(touchpadEnabledRemoteIds = emptySet()), undoPreview.preferencesToRestore)
            composeRule.waitUntil(timeoutMillis = 10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                runBlocking {
                    widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(existingTv.id, importedTv.id))
                }?.remoteId == importedTv.id
            }

            val undoAction = app.getString(R.string.backup_undo_action_title)
            expandBackupSection(app)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(undoAction))
            composeRule.onNodeWithText(undoAction).performScrollTo().performClick()
            awaitTransfer(fixture)
            val expectedPrefLine = app.getString(
                R.string.backup_undo_restore_preferences_detail,
                app.getString(R.string.backup_undo_pref_touchpad_enabled)
            )
            composeRule.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
                .performScrollToNode(hasText(expectedPrefLine))
            composeRule.onNodeWithText(expectedPrefLine).assertIsDisplayed()
            captureUndoDialog("touchpad_preview")

            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).performClick()
            awaitTransfer(fixture)
            composeRule.onNode(isDialog()).assertDoesNotExist()
            assertNull(runBlocking { repo.getRemote(importedTv.id) })
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(emptySet<String>(), repo.portablePreferences().touchpadEnabledRemoteIds)
            assertEquals(BackupImportUndoStatus.None, repo.undoImportStatus.value)

            // 3. Touchpad-only backup enables Import button, enters undo snapshot, and handles manual conflict visually.
            val touchpadOnlyBackup = RemoteBackup(
                remotes = emptyList(),
                preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(existingTv.id))
            )
            openImport(fixture, picker, RemoteBackupCodec.encode(touchpadOnlyBackup))
            composeRule.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsEnabled().performClick()
            awaitTransfer(fixture)
            composeRule.waitForIdle()
            assertEquals(setOf(existingTv.id), touchpad.enabledRemoteIds.value)
            assertTrue(repo.undoImportStatus.value is BackupImportUndoStatus.Available)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(undoAction))
            composeRule.onNodeWithText(undoAction).performScrollTo().performClick()
            awaitTransfer(fixture)
            composeRule.onNodeWithText(expectedPrefLine).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertIsEnabled()
            captureUndoDialog("touchpad_only")

            // Dismiss, manually disable touchpad, re-open undo dialog -> conflict reported and confirm disabled.
            composeRule.onNodeWithText(app.getString(R.string.cancel)).performClick()
            composeRule.waitForIdle()
            touchpad.replaceAll(emptySet())
            composeRule.onNodeWithText(undoAction).performScrollTo().performClick()
            awaitTransfer(fixture)
            val conflictText = app.getString(
                R.string.backup_undo_conflict_preference_changed,
                app.getString(R.string.backup_undo_pref_touchpad_enabled)
            )
            composeRule.onNodeWithText(conflictText).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.backup_undo_confirm)).assertDoesNotExist()
            captureUndoDialog("touchpad_conflict")
        } finally {
            touchpad.replaceAll(emptySet())
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            repo.close()
            rootDir.deleteRecursively()
        }
    }

    private fun withFixedUndoTimeZone(block: () -> Unit) {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
        try {
            block()
        } finally {
            TimeZone.setDefault(original)
        }
    }

    private fun captureUndoDialog(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/undo_import_$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    private fun captureUndoScreen(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage(
                "src/test/screenshots/undo_import_$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    private fun captureExportResolution(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
                "src/test/screenshots/export_resolution_$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    private fun captureResult(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage("src/test/screenshots/import_result_$name.webp", roborazziOptions = screenshotOptions)
        }
    }

    private fun captureImport(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage("src/test/screenshots/import_dialog_$name.webp",
                roborazziOptions = screenshotOptions)
        }
    }

    private fun expandBackupSection(app: Application) {
        val header = app.getString(R.string.settings_group_data)
        val firstAction = app.getString(R.string.settings_backup_all)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(header))
        if (composeRule.onAllNodesWithText(firstAction).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithText(header).performClick()
            composeRule.waitForIdle()
        }
    }

    private fun showSettings(viewModel: PageViewModelFixture, picker: TestDocumentPicker) {
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    SettingsScreen(viewModel = viewModel.settings, onBack = {}, backupViewModel = viewModel.backup)
                }
            }
        }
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

    private companion object {
        const val FIXED_UNDO_TIMESTAMP_MS = 1_767_268_800_000L
    }
}
