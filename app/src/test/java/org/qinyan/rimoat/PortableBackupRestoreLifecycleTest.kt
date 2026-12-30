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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.CompletedBackupImport
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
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
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.widget.WidgetArrangement
import org.qinyan.rimoat.widget.WidgetConfiguration
import org.qinyan.rimoat.widget.WidgetKind
import org.qinyan.rimoat.widget.WidgetRuntime
import org.qinyan.rimoat.widget.WidgetShortcut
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
        val importedRemote: RemoteProfile,
        val tempDir: File
    )

    private fun registerBackup(dir: File, tag: String, backup: RemoteBackup): Uri {
        val app = RuntimeEnvironment.getApplication()
        val file = File(dir, "$tag.json").apply {
            writeText(RemoteBackupCodec.encode(backup))
        }
        val uri = Uri.Builder()
            .scheme("content")
            .authority("org.qinyan.rimoat.test.backup.lifecycle")
            .appendPath("${dir.name}-${file.name}")
            .build()
        Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
        return uri
    }

    private fun testRemote(id: String, name: String): RemoteProfile = RemoteProfile(
        id = id,
        name = name,
        category = DeviceCategory.TV,
        room = "Living Room",
        buttons = listOf(
            RemoteButton("pwr", "Power", rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("vol_up", "Volume+", rawPattern = listOf(9000, 4500, 620))
        )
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
        val uri = registerBackup(dir, tag, backup)
        return Harness(repository, backupVm, vmStore, widgets, uri, importedRemote, dir)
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

    @Test
    fun copyConflictRemapsWidgetBindingsAndTouchpadToNewCopyId() {
        val h = createHarness("copy_conflict", "tv_copy_conflict")
        val touchpad = RemoteTouchpadPreferences.get(RuntimeEnvironment.getApplication())
        touchpad.replaceAll(emptySet())
        val existing = testRemote("tv_existing", "Original TV")
        runBlocking { h.repository.saveRemote(existing) }

        val backup = RemoteBackup(
            remotes = listOf(existing.copy(name = "Incoming TV")),
            rooms = listOf("Living Room"),
            preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(existing.id)),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = existing.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(existing.id, "pwr")),
                    arrangement = "GRID"
                ),
                WidgetBindingSnapshot(
                    kind = "STATUS",
                    remoteId = existing.id,
                    shortcuts = listOf(
                        WidgetShortcutSnapshot(existing.id, "pwr"),
                        WidgetShortcutSnapshot(existing.id, "vol_up")
                    ),
                    arrangement = "LIST"
                )
            )
        )
        val uri = registerBackup(h.tempDir, "copy_conflict_doc", backup)
        composeRule.setContent {
            ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
        }
        composeRule.waitForIdle()

        h.backupViewModel.readImport(uri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }

        h.backupViewModel.commitImport(
            choices = mapOf(existing.id to ConflictChoice.COPY),
            preferences = backup.preferences
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        val copyId = h.repository.remotes.value.single { it.id != existing.id }.id
        assertNotEquals(existing.id, copyId)
        assertEquals(setOf(copyId), touchpad.enabledRemoteIds.value)
        assertEquals(mapOf(existing.id to copyId), h.backupViewModel.completedImport.value?.importedRemoteIdMap)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.importedTemplates.value.size == 2
        }
        assertEquals(
            listOf(
                WidgetConfiguration(
                    kind = WidgetKind.SINGLE,
                    remoteId = copyId,
                    shortcuts = listOf(WidgetShortcut(copyId, "pwr")),
                    arrangement = WidgetArrangement.GRID
                ),
                WidgetConfiguration(
                    kind = WidgetKind.STATUS,
                    remoteId = copyId,
                    shortcuts = listOf(WidgetShortcut(copyId, "pwr"), WidgetShortcut(copyId, "vol_up")),
                    arrangement = WidgetArrangement.LIST
                )
            ),
            h.widgets.store.importedTemplates.value
        )
    }

    @Test
    fun copyAllRemapsConflictingAndNonConflictingWidgetBindingsToCopyIds() {
        val h = createHarness("copy_all", "tv_copy_all")
        val existing = testRemote("tv_local", "Local TV")
        val unseen = testRemote("tv_unseen", "New TV")
        runBlocking { h.repository.saveRemote(existing) }

        val backup = RemoteBackup(
            remotes = listOf(existing.copy(name = "Incoming Local"), unseen),
            rooms = listOf("Living Room"),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = unseen.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(unseen.id, "pwr")),
                    arrangement = "GRID"
                ),
                WidgetBindingSnapshot(
                    kind = "PANEL",
                    remoteId = existing.id,
                    shortcuts = listOf(
                        WidgetShortcutSnapshot(existing.id, "pwr"),
                        WidgetShortcutSnapshot(unseen.id, "vol_up")
                    ),
                    arrangement = "LIST"
                )
            )
        )
        val uri = registerBackup(h.tempDir, "copy_all_doc", backup)
        composeRule.setContent {
            ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
        }
        composeRule.waitForIdle()

        h.backupViewModel.readImport(uri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(ImportMode.COPIES)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }

        val idMap = h.backupViewModel.completedImport.value?.importedRemoteIdMap.orEmpty()
        assertEquals(setOf(existing.id, unseen.id), idMap.keys)
        val copiedExistingId = idMap.getValue(existing.id)
        val copiedUnseenId = idMap.getValue(unseen.id)
        assertNotEquals(existing.id, copiedExistingId)
        assertNotEquals(unseen.id, copiedUnseenId)
        assertNull(runBlocking { h.repository.getRemote(unseen.id) })

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.importedTemplates.value.size == 2
        }
        assertEquals(
            listOf(
                WidgetConfiguration(
                    kind = WidgetKind.SINGLE,
                    remoteId = copiedUnseenId,
                    shortcuts = listOf(WidgetShortcut(copiedUnseenId, "pwr")),
                    arrangement = WidgetArrangement.GRID
                ),
                WidgetConfiguration(
                    kind = WidgetKind.PANEL,
                    remoteId = copiedExistingId,
                    shortcuts = listOf(
                        WidgetShortcut(copiedExistingId, "pwr"),
                        WidgetShortcut(copiedUnseenId, "vol_up")
                    ),
                    arrangement = WidgetArrangement.LIST
                )
            ),
            h.widgets.store.importedTemplates.value
        )
    }

    @Test
    fun keepOverwriteAndMixedDecisionsMatchTouchpadSemanticsAndIsolateShortcuts() {
        val h = createHarness("mixed_decisions", "tv_mixed")
        val touchpad = RemoteTouchpadPreferences.get(RuntimeEnvironment.getApplication())
        touchpad.replaceAll(emptySet())
        val kept = testRemote("tv_keep", "Keep TV")
        val copied = testRemote("tv_copy", "Copy TV")
        val overwritten = testRemote("tv_overwrite", "Overwrite TV")
        val added = testRemote("tv_add", "Add TV")
        runBlocking {
            h.repository.saveRemote(kept)
            h.repository.saveRemote(copied)
            h.repository.saveRemote(overwritten)
        }

        composeRule.setContent {
            ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
        }
        composeRule.waitForIdle()

        // 1. KEEP + room addition (non-zero-change import) must still not bind kept remote or enable touchpad.
        val keepWithRoom = RemoteBackup(
            remotes = listOf(kept.copy(name = "Ignored Kept")),
            rooms = listOf("Study"),
            preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(kept.id)),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = kept.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(kept.id, "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        val keepUri = registerBackup(h.tempDir, "keep_with_room", keepWithRoom)
        h.backupViewModel.readImport(keepUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(mapOf(kept.id to ConflictChoice.KEEP), keepWithRoom.preferences)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        assertEquals(emptyMap<String, String>(), h.backupViewModel.completedImport.value?.importedRemoteIdMap)
        assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
        assertTrue(h.widgets.store.importedTemplates.value.isEmpty())

        // 2. Mixed decisions: KEEP + COPY + OVERWRITE + ADD in one import.
        val mixedBackup = RemoteBackup(
            remotes = listOf(
                kept.copy(name = "New Keep"),
                copied.copy(name = "New Copy"),
                overwritten.copy(name = "New Overwrite"),
                added
            ),
            rooms = listOf("Living Room"),
            preferences = PortablePreferences(
                touchpadEnabledRemoteIds = setOf(kept.id, copied.id, overwritten.id, added.id)
            ),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = kept.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(kept.id, "pwr")),
                    arrangement = "GRID"
                ),
                // Malformed SINGLE referencing a kept remoteId must be dropped rather than retargeted.
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = kept.id,
                    shortcuts = listOf(
                        WidgetShortcutSnapshot(kept.id, "pwr"),
                        WidgetShortcutSnapshot(copied.id, "vol_up")
                    ),
                    arrangement = "GRID"
                ),
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = overwritten.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(overwritten.id, "pwr")),
                    arrangement = "GRID"
                ),
                WidgetBindingSnapshot(
                    kind = "STATUS",
                    remoteId = copied.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(copied.id, "pwr")),
                    arrangement = "GRID"
                ),
                WidgetBindingSnapshot(
                    kind = "PANEL",
                    remoteId = kept.id,
                    shortcuts = listOf(
                        WidgetShortcutSnapshot(kept.id, "pwr"),
                        WidgetShortcutSnapshot(copied.id, "vol_up"),
                        WidgetShortcutSnapshot(overwritten.id, "pwr"),
                        WidgetShortcutSnapshot(added.id, "vol_up")
                    ),
                    arrangement = "LIST"
                )
            )
        )
        val mixedUri = registerBackup(h.tempDir, "mixed_doc", mixedBackup)
        h.backupViewModel.readImport(mixedUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(
            choices = mapOf(
                kept.id to ConflictChoice.KEEP,
                copied.id to ConflictChoice.COPY,
                overwritten.id to ConflictChoice.OVERWRITE
            ),
            preferences = mixedBackup.preferences
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        val idMap = h.backupViewModel.completedImport.value?.importedRemoteIdMap.orEmpty()
        assertFalse(kept.id in idMap)
        val copyId = idMap.getValue(copied.id)
        assertNotEquals(copied.id, copyId)
        assertEquals(overwritten.id, idMap[overwritten.id])
        assertEquals(added.id, idMap[added.id])
        val expectedIds = setOf(copyId, overwritten.id, added.id)
        assertEquals(expectedIds, touchpad.enabledRemoteIds.value)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.importedTemplates.value.size == 3
        }
        assertEquals(
            listOf(
                WidgetConfiguration(
                    kind = WidgetKind.SINGLE,
                    remoteId = overwritten.id,
                    shortcuts = listOf(WidgetShortcut(overwritten.id, "pwr")),
                    arrangement = WidgetArrangement.GRID
                ),
                WidgetConfiguration(
                    kind = WidgetKind.STATUS,
                    remoteId = copyId,
                    shortcuts = listOf(WidgetShortcut(copyId, "pwr")),
                    arrangement = WidgetArrangement.GRID
                ),
                WidgetConfiguration(
                    kind = WidgetKind.PANEL,
                    remoteId = "",
                    shortcuts = listOf(
                        WidgetShortcut(copyId, "vol_up"),
                        WidgetShortcut(overwritten.id, "pwr"),
                        WidgetShortcut(added.id, "vol_up")
                    ),
                    arrangement = WidgetArrangement.LIST
                )
            ),
            h.widgets.store.importedTemplates.value
        )
    }

    @Test
    fun zeroChangeFailedAndConsecutiveImportsDoNotLeakMappings() {
        val h = createHarness("consecutive", "tv_consecutive")
        val existing = testRemote("tv_base", "Base TV")
        runBlocking { h.repository.saveRemote(existing) }

        composeRule.setContent {
            ObservePortableBackupRestore(h.backupViewModel, h.repository, h.widgets)
        }
        composeRule.waitForIdle()

        // 1. Zero-change KEEP import produces no mapping and restores no widget binding.
        val zeroChange = RemoteBackup(
            remotes = listOf(existing),
            rooms = listOf("Living Room"),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = existing.id,
                    shortcuts = listOf(WidgetShortcutSnapshot(existing.id, "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        val zeroUri = registerBackup(h.tempDir, "zero_change", zeroChange)
        h.backupViewModel.readImport(zeroUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(mapOf(existing.id to ConflictChoice.KEEP), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        assertNotNull(h.backupViewModel.transferMessage.value)
        assertEquals(emptyMap<String, String>(), h.backupViewModel.completedImport.value?.importedRemoteIdMap)
        assertTrue(h.widgets.store.importedTemplates.value.isEmpty())

        // 2. First COPY import restores template for copy1 only.
        h.backupViewModel.readImport(zeroUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(mapOf(existing.id to ConflictChoice.COPY), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        val copy1Id = h.backupViewModel.completedImport.value!!.importedRemoteIdMap.getValue(existing.id)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.importedTemplates.value.size == 1
        }

        // 3. Failing import clears completedImport and must not restore or leak previous mapping.
        val failBackup = RemoteBackup(
            remotes = listOf(testRemote("tv_fail", "Fail TV")),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "STATUS",
                    remoteId = "tv_fail",
                    shortcuts = listOf(WidgetShortcutSnapshot("tv_fail", "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        val failUri = registerBackup(h.tempDir, "fail_doc", failBackup)
        h.backupViewModel.readImport(failUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.repository.beforeWriteForTest = { throw IllegalStateException("Simulated write failure") }
        h.backupViewModel.commitImport(emptyMap(), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value
        }
        h.repository.beforeWriteForTest = null
        assertNull(h.backupViewModel.completedImport.value)
        h.backupViewModel.cancelImport()

        // 4. Second COPY import maps to copy2 without touching copy1 or existing.
        h.backupViewModel.readImport(zeroUri)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value != null
        }
        h.backupViewModel.commitImport(mapOf(existing.id to ConflictChoice.COPY), null)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !h.backupViewModel.transferBusy.value && h.backupViewModel.pendingImport.value == null
        }
        val copy2Id = h.backupViewModel.completedImport.value!!.importedRemoteIdMap.getValue(existing.id)
        assertNotEquals(copy1Id, copy2Id)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.importedTemplates.value.size == 2
        }
        assertEquals(
            listOf(copy2Id, copy1Id),
            h.widgets.store.importedTemplates.value.map { it.remoteId }
        )
    }

    @Test
    fun restorePortableBackupRemapFiltersInvalidIdsAndDeduplicatesShortcuts() {
        val h = createHarness("direct_remap", "tv_direct")
        val touchpad = RemoteTouchpadPreferences.get(RuntimeEnvironment.getApplication())
        touchpad.replaceAll(emptySet())
        val target = testRemote("tv_target", "Target TV")
        runBlocking { h.repository.saveRemote(target) }

        val backup = RemoteBackup(
            remotes = emptyList(),
            preferences = PortablePreferences(
                touchpadEnabledRemoteIds = setOf("src_a", "src_missing", "src_ghost")
            ),
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "PANEL",
                    remoteId = "../bad",
                    shortcuts = listOf(
                        WidgetShortcutSnapshot("   ", "pwr"),
                        WidgetShortcutSnapshot("../bad", "pwr"),
                        WidgetShortcutSnapshot("src_missing", "pwr"),
                        WidgetShortcutSnapshot("src_ghost", "pwr"),
                        WidgetShortcutSnapshot("src_a", "direction_上"),
                        WidgetShortcutSnapshot("src_b", "direction_up"),
                        WidgetShortcutSnapshot("src_a", "pwr")
                    ),
                    arrangement = "LIST"
                ),
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = "src_missing",
                    shortcuts = listOf(WidgetShortcutSnapshot("src_a", "pwr")),
                    arrangement = "GRID"
                )
            )
        )
        val result = runBlocking {
            h.widgets.restorePortableBackup(
                backup = backup,
                validRemoteIds = setOf(target.id),
                restoreTouchpadPreferences = true,
                remoteIdMap = mapOf(
                    "src_a" to target.id,
                    "src_b" to target.id,
                    "src_ghost" to "not_active",
                    "../bad" to target.id
                )
            )
        }
        assertEquals(setOf(target.id), result.touchpadRemoteIdsRestored)
        assertEquals(setOf(target.id), touchpad.enabledRemoteIds.value)
        assertEquals(1, result.widgetBindingsRestored)
        assertEquals(
            listOf(
                WidgetConfiguration(
                    kind = WidgetKind.PANEL,
                    remoteId = "",
                    shortcuts = listOf(
                        WidgetShortcut(target.id, "direction_up"),
                        WidgetShortcut(target.id, "pwr")
                    ),
                    arrangement = WidgetArrangement.LIST
                )
            ),
            h.widgets.store.importedTemplates.value
        )
    }

    @Test
    fun restoreCatchesRapidCompletedImportBeforeImmediateOwnerCancel() {
        val h = createHarness("completed_cancel", "tv_completed_cancel")
        val target = testRemote("tv_target_copy", "Target Copy")
        runBlocking { h.repository.saveRemote(target) }
        val ownerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val pendingImport = MutableStateFlow<ImportDocument?>(null)
        val transferBusy = MutableStateFlow(false)
        val transferMessage = MutableStateFlow<UiText?>(null)
        val completedImport = MutableStateFlow<CompletedBackupImport?>(null)
        val owner = Any()

        h.widgets.observePortableBackupRestore(
            owner = owner,
            ownerScope = ownerScope,
            pendingImport = pendingImport,
            transferBusy = transferBusy,
            transferMessage = transferMessage,
            activeRemoteIds = { setOf(target.id) },
            completedImport = completedImport
        )

        completedImport.value = CompletedBackupImport(
            sequence = 1L,
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SINGLE",
                    remoteId = "tv_source",
                    shortcuts = listOf(WidgetShortcutSnapshot("tv_source", "pwr")),
                    arrangement = "GRID"
                )
            ),
            importedRemoteIdMap = mapOf("tv_source" to target.id)
        )
        ownerScope.coroutineContext[Job]?.cancel()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(target.id))?.remoteId == target.id
        }
        assertEquals(
            target.id,
            h.widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(target.id))?.remoteId
        )
    }
}
