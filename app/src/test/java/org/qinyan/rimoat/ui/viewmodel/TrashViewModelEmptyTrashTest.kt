package org.qinyan.rimoat.ui.viewmodel

import android.app.Application
import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.clearViewModelsAndAwait
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.TrashRemoteChunkedRow
import org.qinyan.rimoat.data.db.TrashRemoteDao
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.wrapped
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrashViewModelEmptyTrashTest {
    @Before
    fun initializeStrings() {
        AppStrings.initialize(RuntimeEnvironment.getApplication())
    }

    private fun pump(dispatcher: TestDispatcher, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            dispatcher.scheduler.advanceUntilIdle()
            Thread.sleep(5)
        }
        assertTrue("Condition did not settle within timeout", condition())
    }

    private fun withHarness(
        block: suspend (
            repository: RemoteRepository,
            viewModel: TrashViewModel,
            injector: TrashReadFaultInjector,
            dispatcher: TestDispatcher
        ) -> Unit
    ) = runBlocking {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        val app = RuntimeEnvironment.getApplication()
        val dir = Files.createTempDirectory("trash-empty-vm-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = dir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        var injector: TrashReadFaultInjector? = null
        try {
            val activeRepo = RemoteRepository(context, scope).also { repo = it }
            activeRepo.awaitLoaded()
            val activeInjector = TrashReadFaultInjector(activeRepo).also { injector = it }
            val vm = TrashViewModel(activeRepo).also { store.put("trash", it) }
            block(activeRepo, vm, activeInjector, dispatcher)
        } finally {
            injector?.close()
            clearViewModelsAndAwait(store, dispatcher)
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo?.close()
            Dispatchers.resetMain()
            dir.deleteRecursively()
        }
    }

    private fun launchAndTrackChild(
        viewModel: TrashViewModel,
        action: () -> Unit
    ): Job {
        val parentJob = viewModel.viewModelScope.coroutineContext[Job]!!
        val before = parentJob.children.toSet()
        action()
        return parentJob.children.first { it !in before }
    }

    private suspend fun seedTrashedRemotes(repository: RemoteRepository, vararg ids: String) {
        ids.forEachIndexed { index, id ->
            repository.saveRemote(RemoteProfile(id, "遥控器 $id"))
            repository.deleteRemote(id)
        }
        val entries = repository.deletedEntries()
        assertEquals(ids.size, entries.size)
        entries.forEachIndexed { index, entry ->
            repository.setTrashDeletedAtForTest(entry.entryId, 1_600_000_000_000L + index * 60_000L)
        }
    }

    private fun loadTrashAndWait(viewModel: TrashViewModel, dispatcher: TestDispatcher) {
        viewModel.loadTrash()
        pump(dispatcher) { viewModel.trash.value != null }
    }

    @Test
    fun emptyTrashSucceedsRefreshesListInvokesCallbackOnceAndGatesDuplicates() = withHarness { repo, vm, _, dispatcher ->
        seedTrashedRemotes(repo, "first", "second")
        loadTrashAndWait(vm, dispatcher)
        assertEquals(2, vm.trash.value?.size)

        val storageLock = RemoteRepository::class.java.getDeclaredField("mutex")
            .apply { isAccessible = true }
            .get(repo) as Mutex
        var callbacks = 0
        storageLock.lock()
        val childJob = try {
            val job = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
            assertTrue(vm.trashBusy.value)
            // Second click while busy must be ignored.
            vm.emptyTrash { callbacks++ }
            assertEquals(0, callbacks)
            job
        } finally {
            storageLock.unlock()
        }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        assertFalse(childJob.isCancelled)
        assertEquals(1, callbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
        assertNull(vm.errorAppMessage.value)
        assertNull(vm.errorMessage.value)
        assertFalse(vm.trashBusy.value)
        assertTrue(repo.deletedEntries().isEmpty())

        // Subsequent operation can start normally after busy resets to false.
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
    }

    @Test
    fun emptyTrashFailsAndSecondaryRefreshSucceedsUpdatesListAndShowsOriginalError() = withHarness { repo, vm, _, dispatcher ->
        seedTrashedRemotes(repo, "first", "second")
        loadTrashAndWait(vm, dispatcher)
        val entries = repo.deletedEntries()
        assertEquals(2, vm.trash.value?.size)

        // Modify storage out-of-band so secondary refresh differs from the stale snapshot.
        repo.permanentlyDelete(entries.first().entryId)
        val expectedRemaining = repo.deletedEntries()
        assertEquals(1, expectedRemaining.size)

        val primaryError = SecurityException("empty denied")
        repo.beforeWriteForTest = { throw primaryError }
        var callbacks = 0
        val childJob = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        val expectedError = AppError.PermissionDenied().wrapped(R.string.msg_permanent_delete_failed)
        assertFalse(childJob.isCancelled)
        assertEquals(0, callbacks)
        assertEquals(expectedRemaining.map { it.entryId }, vm.trash.value?.map { it.entryId })
        assertEquals(expectedError, vm.errorAppMessage.value)
        assertEquals(
            UiText.resource(R.string.msg_permanent_delete_failed, UiText.Resource(R.string.error_permission_denied)),
            vm.errorMessage.value
        )
        assertFalse(vm.trashBusy.value)

        // Clear fault and verify follow-up operation succeeds.
        repo.beforeWriteForTest = null
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
        assertFalse(vm.trashBusy.value)
    }

    @Test
    fun emptyTrashFailsAndSecondaryRefreshFailsKeepsOriginalListAndUsesOriginalError() = withHarness { repo, vm, injector, dispatcher ->
        seedTrashedRemotes(repo, "keep_me")
        loadTrashAndWait(vm, dispatcher)
        val originalList = vm.trash.value!!
        assertEquals(1, originalList.size)

        val primaryError = IOException("ENOSPC: No space left on device")
        val secondaryError = SecurityException("refresh denied")
        repo.beforeWriteForTest = { throw primaryError }
        injector.enqueueFailure(secondaryError)
        ShadowLog.clear()
        var callbacks = 0
        val childJob = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        val expectedError = AppError.StorageFull().wrapped(R.string.msg_permanent_delete_failed)
        val loggedThrowable = ShadowLog.getLogsForTag("AppError").last().throwable
        assertFalse(childJob.isCancelled)
        assertEquals(0, callbacks)
        assertEquals(originalList, vm.trash.value)
        assertEquals(expectedError, vm.errorAppMessage.value)
        assertTrue(loggedThrowable === primaryError || loggedThrowable.cause === primaryError)
        assertEquals(1, loggedThrowable.suppressed.size)
        val suppressed = loggedThrowable.suppressed.single()
        assertTrue(suppressed === secondaryError || suppressed.cause === secondaryError)
        assertFalse(vm.trashBusy.value)

        // Follow-up operation after storage recovers completes cleanly.
        repo.beforeWriteForTest = null
        injector.clearPendingReads()
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
        assertFalse(vm.trashBusy.value)
    }

    @Test
    fun emptyTrashSameExceptionInstanceDoesNotSelfSuppress() = withHarness { repo, vm, injector, dispatcher ->
        seedTrashedRemotes(repo, "same_exc")
        loadTrashAndWait(vm, dispatcher)
        val originalList = vm.trash.value!!

        val sharedError = IOException("ENOSPC: No space left on device")
        repo.beforeWriteForTest = { throw sharedError }
        injector.enqueueFailure(sharedError)
        var callbacks = 0
        val childJob = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        val expectedError = AppError.StorageFull().wrapped(R.string.msg_permanent_delete_failed)
        assertFalse(childJob.isCancelled)
        assertEquals(0, callbacks)
        assertEquals(originalList, vm.trash.value)
        assertEquals(expectedError, vm.errorAppMessage.value)
        assertTrue(sharedError.suppressed.isEmpty())
        assertFalse(vm.trashBusy.value)

        repo.beforeWriteForTest = null
        injector.clearPendingReads()
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
    }

    @Test
    fun emptyTrashSucceedsThenFirstAndSecondRefreshFailKeepsListAndUsesFirstRefreshError() = withHarness { repo, vm, injector, dispatcher ->
        seedTrashedRemotes(repo, "cleared_in_db")
        loadTrashAndWait(vm, dispatcher)
        val originalList = vm.trash.value!!
        assertEquals(1, originalList.size)

        val firstRefreshError = SecurityException("first read failed")
        val secondRefreshError = IOException("ENOSPC: No space left on device")
        injector.readAttempts.set(0)
        injector.enqueueFailure(firstRefreshError)
        injector.enqueueFailure(secondRefreshError)
        ShadowLog.clear()
        var callbacks = 0
        val childJob = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        val expectedError = AppError.PermissionDenied().wrapped(R.string.msg_permanent_delete_failed)
        val loggedThrowable = ShadowLog.getLogsForTag("AppError").last().throwable
        assertFalse(childJob.isCancelled)
        assertEquals(2, injector.readAttempts.get())
        assertEquals(0, callbacks)
        assertEquals(originalList, vm.trash.value)
        assertEquals(expectedError, vm.errorAppMessage.value)
        assertTrue(loggedThrowable === firstRefreshError || loggedThrowable.cause === firstRefreshError)
        assertEquals(1, loggedThrowable.suppressed.size)
        val suppressed = loggedThrowable.suppressed.single()
        assertTrue(suppressed === secondRefreshError || suppressed.cause === secondRefreshError)
        assertFalse(vm.trashBusy.value)
        assertTrue(repo.deletedEntries().isEmpty())

        // Follow-up operation refreshes to the empty state cleanly.
        injector.clearPendingReads()
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
        assertFalse(vm.trashBusy.value)
    }

    @Test
    fun emptyTrashSecondaryRefreshCancellationPropagatesWithoutBusinessError() = withHarness { repo, vm, injector, dispatcher ->
        seedTrashedRemotes(repo, "cancel_case")
        loadTrashAndWait(vm, dispatcher)
        val originalList = vm.trash.value!!

        val primaryError = IOException("empty failed")
        val cancelError = CancellationException("secondary refresh cancelled")
        repo.beforeWriteForTest = { throw primaryError }
        injector.enqueueFailure(cancelError)
        ShadowLog.clear()
        var callbacks = 0
        val childJob = launchAndTrackChild(vm) { vm.emptyTrash { callbacks++ } }
        pump(dispatcher) { childJob.isCompleted && !vm.trashBusy.value }

        assertTrue(childJob.isCancelled)
        assertEquals(0, callbacks)
        assertEquals(originalList, vm.trash.value)
        assertNull(vm.errorAppMessage.value)
        assertNull(vm.errorMessage.value)
        assertTrue(ShadowLog.getLogsForTag("AppError").isEmpty())
        assertTrue(primaryError.suppressed.isEmpty())
        assertFalse(vm.trashBusy.value)

        // SupervisorJob keeps viewModelScope active so subsequent calls still succeed.
        repo.beforeWriteForTest = null
        injector.clearPendingReads()
        var followUpCallbacks = 0
        val followUpJob = launchAndTrackChild(vm) { vm.emptyTrash { followUpCallbacks++ } }
        pump(dispatcher) { followUpJob.isCompleted && !vm.trashBusy.value }
        assertFalse(followUpJob.isCancelled)
        assertEquals(1, followUpCallbacks)
        assertEquals(emptyList<Any>(), vm.trash.value)
        assertFalse(vm.trashBusy.value)
    }
}

internal class TrashReadFaultInjector(private val repository: RemoteRepository) : AutoCloseable {
    private val db = repository.openDatabaseForTest()
    private val field = db.javaClass.getDeclaredField("_trashRemoteDao").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private val originalLazy = field.get(db) as Lazy<TrashRemoteDao>
    private val originalDao = originalLazy.value
    private val scriptedReads = ArrayDeque<suspend (TrashRemoteDao) -> List<TrashRemoteChunkedRow>>()
    val readAttempts = AtomicInteger(0)

    init {
        val wrapped = object : TrashRemoteDao by originalDao {
            override suspend fun getAllChunkedRows(): List<TrashRemoteChunkedRow> {
                readAttempts.incrementAndGet()
                val next = synchronized(scriptedReads) { scriptedReads.removeFirstOrNull() }
                return if (next != null) next(originalDao) else originalDao.getAllChunkedRows()
            }
        }
        field.set(db, lazyOf(wrapped))
    }

    fun enqueueFailure(error: Exception) {
        synchronized(scriptedReads) { scriptedReads.addLast { throw error } }
    }

    fun clearPendingReads() {
        synchronized(scriptedReads) { scriptedReads.clear() }
    }

    override fun close() {
        clearPendingReads()
        repository.beforeWriteForTest = null
        field.set(db, originalLazy)
    }
}
