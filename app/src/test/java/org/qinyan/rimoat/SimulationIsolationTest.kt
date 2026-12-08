package org.qinyan.rimoat

import android.app.Application
import org.qinyan.rimoat.testing.AppStringsResourceRule
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.*
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SimulationIsolationTest {
    @get:org.junit.Rule val strings = AppStringsResourceRule()

    private fun readPersistedAcState(repo: RemoteRepository, id: String): Pair<String, Long> =
        repo.openDatabaseForTest().openHelper.readableDatabase.query(
            "SELECT acSettingsJson, lastSentAt FROM remotes WHERE id = ?",
            arrayOf<Any>(id)
        ).use { cursor ->
            assertTrue("Expected remote row $id in Room", cursor.moveToFirst())
            cursor.getString(0) to cursor.getLong(1)
        }

    @Test fun simulatedAcChangesStayTemporaryAndFeedbackBelongsToItsRemote() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val dir = Files.createTempDirectory("rimoat-demo-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
            override fun getSystemService(name: String): Any? = null
        }
        val manager = IrTransmitterManager(context, scope)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        try {
            manager.mockTransmitter.simulateDelayMs = 0
            val repository = RemoteRepository(context, scope).also { repo = it }
            repository.loadAllRemotes()
            val profile = RemoteProfile("demo-ac", "美的", category = DeviceCategory.AC, acProtocolId = 27)
            repository.saveRemote(profile)
            val original = readPersistedAcState(repository, profile.id)
            val originalProfile = repository.getRemote(profile.id)!!
            val encoder = object : AcSignalEncoder {
                override suspend fun protocolFor(sourceRemoteId: String) = 27
                override suspend fun supportedModes(protocol: Int) = AcMode.entries.toList()
                override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                    listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
            }
            val vm = RemoteControlViewModel(profile.id, repository, manager, initialProfile = profile, acSignalEncoder = encoder)
            val other = RemoteControlViewModel("another", transmitterManager = manager)
            store.put("first", vm); store.put("other", other)
            vm.increaseTemp()
            withTimeout(3000) { vm.acState.first { it.temperature == 27 } }
            assertEquals(26, repository.getRemote(profile.id)!!.acSettings.temperature)
            assertEquals(original, readPersistedAcState(repository, profile.id))
            assertNotNull(vm.lastTransmitLog.value); assertNull(other.lastTransmitLog.value)
            vm.clearFeedback(); assertNull(vm.lastTransmitLog.value)
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            withTimeout(3000) { vm.acState.first { it.temperature == 26 } }
            assertEquals(original, readPersistedAcState(repository, profile.id))

            val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var coldRepo: RemoteRepository? = null
            try {
                coldRepo = RemoteRepository(context, coldScope)
                coldRepo.loadAllRemotes()
                assertEquals(originalProfile, coldRepo.getRemote(profile.id))
            } finally {
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo?.close()
            }
        } finally {
            store.clear()
            manager.release()
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo?.close()
            dir.deleteRecursively()
            Dispatchers.resetMain()
        }
    }

    @Test fun routeChangeFailsBeforeSendingAndReceiptReportsSimulation() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
        }
        val manager = IrTransmitterManager(context, scope)
        try {
            manager.mockTransmitter.simulateDelayMs = 0
            val signals = listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
            assertTrue(manager.transmitWithReceipt(signals, "first", TransmitterType.BUILT_IN).isFailure)
            assertEquals(0, manager.mockTransmitter.transmitCount.value)
            assertTrue(manager.transmitWithReceipt(signals, "first").getOrThrow().simulated)
            assertEquals("first", manager.lastTransmitLog.value!!.ownerId)
        } finally {
            manager.release()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}
