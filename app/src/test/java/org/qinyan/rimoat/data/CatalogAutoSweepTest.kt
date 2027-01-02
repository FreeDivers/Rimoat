package org.qinyan.rimoat.data

import android.app.Application
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CatalogAutoSweepTest {
    @Test fun firstSweepEmitsOneRepresentativePerCompletePowerSignal() = runTest {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val catalog = IrDatabaseRepository(app)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = RemoteRepository(app, backgroundScope)
        val manager = IrTransmitterManager(app, backgroundScope)
        val store = ViewModelStore()
        try {
            for ((brandId, count, mainCount) in listOf(Triple(58, 141, 73), Triple(12, 105, 60), Triple(60, 124, 75))) {
                val brand = catalog.getBrandsForCategory(1, "").single { it.brandIdx == brandId }
                val models = catalog.getRemotesForBrand(1, brandId)
                assertEquals(count, models.size)
                // Build the oracle independently from both possible press phases and their exact carriers.
                val keys = models.associate { model ->
                    val button = checkNotNull(catalog.getTestKeysForRemote(model.remoteId).first)
                    model.remoteId to (button.toIrSignal(0) to button.toIrSignal(1))
                }
                assertEquals(mainCount, keys.values.map { it.first }.distinct().size)
                val emitted = mutableListOf<Pair<String, IrSignal>>()
                lateinit var vm: AddRemoteViewModel
                vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand, initialCategoryId = 1) { signals, _ ->
                    emitted += checkNotNull(vm.uiState.value.currentRemote).remoteId to signals.single()
                    Result.success(TransmissionReceipt(simulated = false))
                }.also { store.put("brand", it) }
                suspend fun pumpUntil(done: () -> Boolean) {
                    val deadline = System.nanoTime() + 30_000_000_000L
                    while (!done()) {
                        runCurrent()
                        check(System.nanoTime() < deadline) { "Sweep stalled at " + vm.uiState.value.currentRemoteIndex }
                        check(vm.uiState.value.error == null) { vm.uiState.value.error.toString() }
                        if (!done()) {
                            withContext(Dispatchers.Default) { delay(5) }
                            advanceTimeBy(1_500)
                        }
                    }
                }
                pumpUntil { vm.uiState.value.step == AddRemoteStep.WIZARD && !vm.uiState.value.isLoading }
                val order = vm.uiState.value.remotes.map { it.remoteId }
                assertEquals(keys.keys, order.toSet())
                val representatives = order.distinctBy { keys.getValue(it) }
                // TCL has two different alternates behind an identical first frame.
                assertEquals(if (brandId == 60) 76 else mainCount, representatives.size)
                val expected = representatives.map { it to keys.getValue(it).first }
                vm.startAutoSweep()
                pumpUntil { !vm.uiState.value.isAutoSweeping }
                assertEquals(expected, emitted)
                assertTrue(vm.uiState.value.autoSweepComplete)
                assertFalse(vm.uiState.value.canUndoFeedback)
                assertEquals(count, vm.uiState.value.activeCandidateIndices().size)
                assertEquals(representatives.last(), vm.uiState.value.currentRemote?.remoteId)
                advanceTimeBy(3_000)
                runCurrent()
                assertEquals(expected, emitted)
                println("brand=$brandId models=$count primary=$mainCount complete=" + expected.size)
            }
        } finally {
            store.clear()
            manager.release()
            repo.close()
            Dispatchers.resetMain()
        }
    }
}
