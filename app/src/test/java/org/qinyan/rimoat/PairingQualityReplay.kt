package org.qinyan.rimoat

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.PairingProgressStore
import org.qinyan.rimoat.ui.viewmodel.isAvailableForPairing

/** The first automated round has no feedback. Its prefixes are identical for every target in a brand. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PairingQualityReplay(private val app: Application, private val scope: TestScope) {
    private val acStore = AcSignalStore(app)
    private val catalog = IrDatabaseRepository(app, acStore)
    private val tvKeys = listOf(
        ButtonKey.POWER, ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN
    )
    private val acActions = listOf(
        AcAction.POWER_ON, AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.FAN, AcAction.POWER_OFF
    )

    private data class Wave(val frames: List<IrSignal>, val alternate: IrSignal? = null)
    private data class Sample(val id: String, val preferred: Wave?, val common: List<Wave?>)
    private data class Trial(val id: String, val wave: Wave)
    private data class Outcome(val stop: Int, val hits: Int, val reasons: List<String>)

    private fun RemoteButton.staticWave(): Wave {
        val first = toIrSignal(0)
        return Wave(listOf(first), toIrSignal(1).takeUnless { it == first })
    }

    private suspend fun sample(model: IrRemoteModel): Sample {
        val profile = catalog.buildRemoteProfile(model)
        val keys = catalog.getTestKeysForRemote(model.remoteId)
        val preferred = listOfNotNull(keys.first, keys.second).firstOrNull { it.isAvailableForPairing() }
        if (model.categoryId == 1) {
            val common = tvKeys.map { key ->
                if (key == ButtonKey.POWER) {
                    keys.first?.takeIf { it.sourceKeyType == 800 && it.isAvailableForPairing() }?.staticWave()
                } else {
                    profile.buttons.firstOrNull { it.key == key && it.isAvailableForPairing() }?.staticWave()
                }
            }
            return Sample(model.remoteId, preferred?.staticWave(), common)
        }
        // Each action starts at the last committed state, including the actual frame counter.
        var state = checkNotNull(catalog.initialAcTrialSettings(model))
        val common = acActions.map { action ->
            val button = profile.buttons.firstOrNull { it.acAction == action } ?: return@map null
            val step = try {
                catalog.prepareAcTrialStep(model, button, state)
            } catch (_: UiTextException) {
                return@map null
            }
            when (step) {
                is AcTrialStepResult.Blocked -> null
                is AcTrialStepResult.Ready -> {
                    state = step.committedSettings
                    Wave(step.signals)
                }
            }
        }
        return Sample(model.remoteId, preferred?.let { Wave(catalog.testSignalsFor(model, it)) }, common)
    }

    private suspend fun receive(samples: List<Sample>, category: Int, brand: Int, expectedGroup: Int?) {
        val byPower = samples.groupBy { it.common.first()?.frames?.firstOrNull() as? IrSignal.Raw }
        val shared = byPower.filterKeys { it != null }.maxByOrNull { it.value.size }?.key
        if (expectedGroup != null) checkNotNull(shared)
        var previous = 0
        var retained = 0
        var ambiguous = 0
        var residual = 0
        var empty = 0
        val excluded = mutableListOf<String>()
        for ((frame, members) in byPower) {
            if (frame == null) continue
            val matches = catalog.matchCapturedSignal(frame, categoryId = category, brandIdx = brand)
            val ids = matches.map { it.model.remoteId }
            assertEquals(ids.size, ids.distinct().size)
            assertTrue(matches.all { it.model.categoryId == category && it.model.brandIdx == brand })
            val targets = members.map { it.id }
            val oldHits = targets.count { it in ids.take(20) }
            previous += oldHits
            retained += targets.count { it in ids }
            excluded += targets - ids.toSet()
            if (ids.isEmpty()) empty += members.size
            if (ids.size > 1) ambiguous += members.size
            residual += members.size * ids.size
            if (frame == shared && expectedGroup != null) {
                val exact = matches.filter { it.score == 1f }.map { it.model.remoteId }
                println("RX_SHARED brand=$brand previous20=$oldHits retained=${targets.count { it in exact }}/${targets.size} candidates=${ids.size}")
                assertEquals("shared power $brand", expectedGroup, members.size)
                assertEquals("missing shared IDs $brand", emptyList<String>(), targets - exact.toSet())
            }
        }
        val n = samples.size
        val missing = byPower[null].orEmpty().size
        println("RX category=$category brand=$brand n=$n queries=${byPower.keys.count { it != null }} " +
            "previous20=$previous/$n retained=$retained/$n multi=$ambiguous/$n candidates=$residual " +
            "missingPower=$missing noMatch=$empty excluded=$excluded")
        assertEquals(n, missing + retained + excluded.size)
        assertTrue("capture recall $brand", retained >= previous)
    }

    private fun outcome(target: Sample, plan: List<Trial>, samples: Map<String, Sample>): Outcome {
        val index = plan.indexOfFirst { it.wave == target.preferred }
        val chosen = plan.getOrNull(index)?.let { samples.getValue(it.id) }
        val reasons = target.common.mapIndexedNotNull { key, wave ->
            when {
                wave == null -> "targetUnavailable"
                chosen == null -> "noHit"
                chosen.common[key] == null -> "candidateUnavailable"
                chosen.common[key] != wave -> "different"
                else -> null
            }
        }
        return Outcome(if (index < 0) plan.size else index + 1, target.common.size - reasons.size, reasons)
    }

    private fun report(label: String, samples: List<Sample>, plan: List<Trial>): List<Int> {
        val byId = samples.associateBy { it.id }
        val totalKeys = samples.sumOf { it.common.size }
        val stops = samples.map { outcome(it, plan, byId).stop }
        val visited = plan.map { it.wave }.toSet()
        val retained = samples.count { it.preferred != null && it.preferred in visited }
        val multi = samples.groupBy { it.preferred }.entries.sumOf { (wave, members) ->
            if (wave != null && wave in visited && members.size > 1) members.size else 0
        }
        val sorted = stops.sorted()
        val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2.0
        val p90 = sorted[(9 * sorted.size - 1) / 10]
        println("TX $label n=${samples.size} retained=$retained multi=$multi " +
            "unavailable=${samples.count { it.preferred == null }} duplicates=${plan.size - visited.size}/${plan.size} " +
            "median=$median p90=$p90 stops=${sorted.groupingBy { it }.eachCount()}")
        for (budget in listOf(3, 5)) {
            val prefix = plan.take(budget)
            val runs = samples.map { outcome(it, prefix, byId) }
            val reasons = runs.flatMap { it.reasons }.groupingBy { it }.eachCount()
            val hits = runs.sumOf { it.hits }
            assertEquals(totalKeys, hits + reasons.values.sum())
            println("TX_KEYS $label presses=$budget coverage=$hits/$totalKeys misses=$reasons")
        }
        return stops
    }

    private suspend fun awaitState(vm: AddRemoteViewModel, done: (AddRemoteUiState) -> Boolean) {
        val start = System.nanoTime()
        while (true) {
            scope.runCurrent()
            val state = vm.uiState.value
            check(state.error == null) { "${state.currentRemote?.remoteId} ${state.error}" }
            if (done(state)) return
            check(System.nanoTime() - start < 30_000_000_000L) { "stalled at ${state.currentRemote?.remoteId}" }
            withContext(Dispatchers.Default) { delay(5) }
            scope.advanceTimeBy(1_500)
        }
    }

    /** Confirm a known response, contradict it deliberately, then compare the whole prior decision. */
    private suspend fun checkUndo(vm: AddRemoteViewModel, handle: SavedStateHandle) {
        val button = checkNotNull(vm.uiState.value.testedButton)
        assertTrue(vm.uiState.value.canConfirmTest)
        vm.confirmTest(true)
        vm.testSignal(button)
        awaitState(vm) { !it.isSendingTest && it.canConfirmTest }
        val before = vm.uiState.value
        val id = checkNotNull(before.currentRemote).remoteId
        fun history() = PairingProgressStore(handle).progress.brands.values.single().feedbackHistory
        val prior = history()
        assertEquals(1, prior.size)
        vm.confirmTest(false)
        if (id !in vm.uiState.value.activeCandidateIds) {
            awaitState(vm) { !it.isLoading && it.currentRemote?.remoteId != id }
        }
        assertEquals(2, history().size)
        assertTrue(vm.undoLastFeedback())
        awaitState(vm) { !it.isLoading && it.currentRemote?.remoteId == id }
        val after = vm.uiState.value
        assertEquals(prior, history())
        assertEquals(before.activeCandidateIds, after.activeCandidateIds)
        assertEquals(before.candidateMatchCounts, after.candidateMatchCounts)
        assertEquals(before.candidateMismatchCounts, after.candidateMismatchCounts)
        assertEquals(before.verifiedFunctions, after.verifiedFunctions)
        assertEquals(before.observations, after.observations)
    }

    suspend fun evaluate(category: Int) {
        val groups = mapOf(12 to 33, 27 to 24, 37 to 23, 54 to 25, 58 to 43, 60 to 22)
        val counts = if (category == 1) mapOf(12 to 105, 27 to 104, 37 to 92, 54 to 140, 58 to 141, 60 to 124)
            else mapOf(26 to 7, 40 to 8)
        val brands = catalog.getBrandsForCategory(category).associateBy { it.brandIdx }
        val store = ViewModelStore()
        val repo = RemoteRepository(app, scope.backgroundScope)
        val manager = IrTransmitterManager(app, scope.backgroundScope)
        Dispatchers.setMain(StandardTestDispatcher(scope.testScheduler))
        try {
            for ((brand, count) in counts) {
                val models = catalog.getRemotesForBrand(category, brand)
                assertEquals(count, models.size)
                val samples = models.map { sample(it) }
                receive(samples, category, brand, groups[brand])
                val emitted = mutableListOf<Trial>()
                val handle = SavedStateHandle()
                lateinit var vm: AddRemoteViewModel
                vm = AddRemoteViewModel(catalog, repo, manager, handle, initialBrand = brands.getValue(brand),
                    initialCategoryId = category) { frames, _ ->
                    val state = vm.uiState.value
                    val button = checkNotNull(state.testedButton)
                    val alternate = if (button.acAction == null) button.staticWave().alternate else null
                    emitted += Trial(checkNotNull(state.currentRemote).remoteId, Wave(frames, alternate))
                    Result.success(TransmissionReceipt(simulated = false))
                }.also { store.put("replay", it) }
                awaitState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
                assertEquals(models, vm.uiState.value.remotes)
                vm.startAutoSweep()
                awaitState(vm) { !it.isAutoSweeping }
                assertTrue(vm.uiState.value.autoSweepComplete)
                assertEquals(models.map { it.remoteId }.toSet(), vm.uiState.value.activeCandidateIds)
                val sequential = samples.mapNotNull { sample -> sample.preferred?.let { Trial(sample.id, it) } }
                val label = "category=$category brand=$brand"
                val byId = samples.associateBy { it.id }
                for (budget in listOf(3, 5)) {
                    for (target in samples) {
                        val baseline = outcome(target, sequential.take(budget), byId)
                        val automatic = outcome(target, emitted.take(budget), byId)
                        assertTrue("coverage $budget ${target.id} $baseline vs $automatic", automatic.hits >= baseline.hits)
                    }
                }
                val original = report("$label sequential", samples, sequential)
                val actual = report("$label automatic", samples, emitted)
                assertEquals(label, sequential.distinctBy { it.wave }, emitted)
                for ((index, target) in samples.withIndex()) {
                    assertTrue("longer search ${target.id}", actual[index] <= original[index])
                }
                checkUndo(vm, handle)
                println("TX_UNDO $label restored=1/1")
            }
        } finally {
            store.clear()
            manager.release()
            repo.close()
            Dispatchers.resetMain()
            acStore.closeDatabaseForTest()
        }
    }
}
