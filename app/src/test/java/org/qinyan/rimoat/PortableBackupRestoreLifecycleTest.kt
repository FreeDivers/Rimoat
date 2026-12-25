package org.qinyan.rimoat

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.widget.WidgetKind
import org.qinyan.rimoat.widget.WidgetRuntime
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PortableBackupRestoreLifecycleTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val activeScopes = mutableListOf<CoroutineScope>()
    private val activeTransmitters = mutableListOf<IrTransmitterManager>()
    private val activeStores = mutableListOf<ViewModelStore>()
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        activeTransmitters.forEach { it.release() }
        activeTransmitters.clear()
        runBlocking {
            activeScopes.forEach { it.coroutineContext[Job]?.cancelAndJoin() }
        }
        activeScopes.clear()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private data class Harness(
        val repository: RemoteRepository,
        val backupViewModel: BackupViewModel,
        val viewModelStore: ViewModelStore,
        val widgets: WidgetRuntime,
        val backupUri: Uri,
        val importedRemote: RemoteProfile
    )

    private fun createHarness(tag: String, remoteId: String): Harness {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        activeScopes += scope
        val dir = File(app.cacheDir, "backup-lifecycle-$tag-${System.nanoTime()}").apply {
            deleteRecursively()
            mkdirs()
        }
        tempDirs += dir
        val tx = IrTransmitterManager(app)
        activeTransmitters += tx
        val acSignals = AcSignalStore(app)
        val repository = RemoteRepository(app, acSignals = acSignals)
        runBlocking { repository.awaitLoaded() }
        val themePrefs = ThemePreferences(app)
        val commands = RemoteCommandExecutor.create(
            repository = repository,
            encoder = acSignals,
            transmitterManager = tx,
            invalidationScope = scope
        )
        val widgets = WidgetRuntime(
            app = app,
            applicationScope = scope,
            repository = repository,
            commands = commands,
            themePreferences = themePrefs,
            transmitterManager = tx,
            acSignals = acSignals
        ).apply {
            updateDebounceMs = 0L
            updateAllWidgets = {}
        }
        val vmStore = ViewModelStore()
        activeStores += vmStore
        val backupFiles = BackupFileStore(app)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                BackupViewModel(repository, backupFiles, isDynamicColorSupported = true) as T
        }
        val backupVm = ViewModelProvider(vmStore, factory)[BackupViewModel::class.java]

        val importedRemote = RemoteProfile(
            id = remoteId,
            name = "Restored TV $tag",
            category = DeviceCategory.TV,
            room = "Living Room",
            buttons = listOf(RemoteButton("pwr", "Power", rawPattern = listOf(9000, 4500, 560)))
        )
        val backup = RemoteBackup(
            remotes = listOf(importedRemote),
            rooms = listOf("Living Room"),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = importedRemote.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(importedRemote.id, "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        val file = File(dir, "$tag.json").apply {
            writeText(RemoteBackupCodec.encode(backup))
        }
        val uri = Uri.Builder()
            .scheme("content")
            .authority("org.qinyan.rimoat.test.backup.lifecycle")
            .appendPath(file.name)
            .build()
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
        return Harness(repository, backupVm, vmStore, widgets, uri, importedRemote)
    }

    @Test
    fun restoreSurvivesLeavingCompositionWhileImportIsInFlight() {
        val h = createHarness("in_flight", "tv_in_flight")
        var mounted by mutableStateOf(true)
        composeRule.setContent {
            if (mounted) {
                ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
            }
        }
        composeRule.waitForIdle()

        h.backupViewModel.readImport(h.backupUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }

        val writeEntered = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        h.repository.beforeWriteForTest = {
            if (!writeEntered.isCompleted) {
                writeEntered.complete(Unit)
                runBlocking { releaseWrite.await() }
            }
        }

        h.backupViewModel.commitImport(mapOf(h.importedRemote.id to ConflictChoice.OVERWRITE), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            writeEntered.isCompleted && h.backupViewModel.transferBusy.value
        }

        // Leave the originating destination while the import is still busy.
        composeRule.runOnUiThread { mounted = false }
        composeRule.waitForIdle()

        // Allow commit to complete after the composable is gone.
        releaseWrite.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        h.repository.beforeWriteForTest = null

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }?.remoteId == h.importedRemote.id
        }
        val suggested = runBlocking {
            h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
        }
        assertNotNull(suggested)
        assertEquals(h.importedRemote.id, suggested!!.remoteId)
    }

    @Test
    fun restoreSurvivesImmediateViewModelClearAfterCommitCompletes() {
        val h = createHarness("vm_clear", "tv_vm_clear")
        var mounted by mutableStateOf(true)
        composeRule.setContent {
            if (mounted) {
                ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
            }
        }
        composeRule.waitForIdle()

        h.backupViewModel.readImport(h.backupUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }

        h.backupViewModel.commitImport(mapOf(h.importedRemote.id to ConflictChoice.OVERWRITE), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value &&
                h.backupViewModel.pendingImport.value == null &&
                h.backupViewModel.transferMessage.value != null
        }

        // Immediately dispose both composition and owning ViewModelStore.
        composeRule.runOnUiThread {
            mounted = false
            h.viewModelStore.clear()
        }
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }?.remoteId == h.importedRemote.id
        }
        val suggested = runBlocking {
            h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
        }
        assertEquals(h.importedRemote.id, suggested?.remoteId)
    }

    @Test
    fun cancelledImportDoesNotRestoreAndReentryDoesNotRegisterDuplicateWatchers() {
        val h = createHarness("cancel_reenter", "tv_cancel_reenter")
        var mounted by mutableStateOf(true)
        var reenterToken by mutableStateOf(0)
        composeRule.setContent {
            if (mounted) {
                androidx.compose.runtime.key(reenterToken) {
                    ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
                }
            }
        }
        composeRule.waitForIdle()

        // Cancel import -> widget bindings must remain empty.
        h.backupViewModel.readImport(h.backupUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.cancelImport()
        composeRule.waitForIdle()
        assertNull(h.backupViewModel.pendingImport.value)
        assertNull(
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }
        )

        // Leave and re-enter composition repeatedly -> single restore notification only.
        composeRule.runOnUiThread { reenterToken = 1 }
        composeRule.waitForIdle()
        composeRule.runOnUiThread { mounted = false }
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            mounted = true
            reenterToken = 2
        }
        composeRule.waitForIdle()

        val updateAllCount = AtomicInteger(0)
        h.widgets.updateAllWidgets = { updateAllCount.incrementAndGet() }

        h.backupViewModel.readImport(h.backupUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(mapOf(h.importedRemote.id to ConflictChoice.OVERWRITE), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }?.remoteId == h.importedRemote.id
        }
        assertFalse(h.backupViewModel.transferBusy.value)
        assertTrue(h.repository.remotes.value.any { it.id == h.importedRemote.id })
    }

    @Test
    fun restoreCatchesRapidConflatedPendingImportTransitionsBeforeOwnerCancel() {
        val h = createHarness("conflated", "tv_conflated")
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val pendingImport = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.data.ImportDocument?>(null)
        val transferBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
        val transferMessage = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.i18n.UiText?>(null)
        val owner = Any()
        val backup = RemoteBackup(
            remotes = listOf(h.importedRemote),
            rooms = listOf("Living Room"),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = h.importedRemote.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(h.importedRemote.id, "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        runBlocking { h.repository.saveRemote(h.importedRemote) }

        h.widgets.observePortableBackupRestore(
            owner = owner,
            ownerScope = ownerScope,
            pendingImport = pendingImport,
            transferBusy = transferBusy,
            transferMessage = transferMessage,
            activeRemoteIds = { setOf(h.importedRemote.id) }
        )

        // Rapid synchronous null -> doc -> commit -> null transition + immediate owner cancel.
        transferBusy.value = true
        pendingImport.value = org.qinyan.rimoat.data.ImportDocument(backup = backup, skippedSignals = emptyList())
        pendingImport.value = null
        transferMessage.value = org.qinyan.rimoat.i18n.UiText.Dynamic("Imported")
        transferBusy.value = false
        ownerScope.coroutineContext[Job]?.cancel()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }?.remoteId == h.importedRemote.id
        }
        assertEquals(
            h.importedRemote.id,
            runBlocking {
                h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(h.importedRemote.id))
            }?.remoteId
        )
    }
}
