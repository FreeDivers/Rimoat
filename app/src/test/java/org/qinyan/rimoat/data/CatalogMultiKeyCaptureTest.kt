package org.qinyan.rimoat.data

import android.app.Application
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.learning.*
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.CaptureMatchState
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CatalogMultiKeyCaptureTest {
    private fun RemoteButton.capture(alternate: Boolean = false, jitter: Boolean = false): IrSignal.Raw {
        val raw = if (alternate) alternateRawPattern else rawPattern
        return IrSignal.Raw(
            if (alternate) alternateFrequencyHz else frequencyHz,
            IntArray(raw.size) { raw[it] + if (!jitter) 0 else if (it % 2 == 0) 12 else -12 },
            CaptureSource.HARDWARE
        )
    }

    private class Receiver : IrLearner {
        override val type = LearnerType.USB_TIQIAA
        override val isAvailable = MutableStateFlow(true)
        override val state = MutableStateFlow<LearningState>(LearningState.Idle)
        lateinit var signal: IrSignal.Raw
        override suspend fun startLearning(timeoutSeconds: Int) = Result.success(signal)
        override fun cancel() = Unit
    }

    private class Session(private val scope: TestScope) {
        private val app = RuntimeEnvironment.getApplication().also { AppStrings.initialize(it) }
        val catalog = IrDatabaseRepository(app)
        private val receiver = Receiver()
        private val learner = IrLearnerManager(null, scope.backgroundScope) { receiver }
        private val manager = IrTransmitterManager(app, scope.backgroundScope)
        val repo = RemoteRepository(app, scope.backgroundScope)
        val sent = mutableListOf<Pair<String, IrSignal>>()
        private val store = ViewModelStore()
        lateinit var vm: AddRemoteViewModel

        suspend fun await(done: (AddRemoteUiState) -> Boolean) {
            val deadline = System.nanoTime() + 120_000_000_000L
            while (true) {
                scope.runCurrent()
                val state = vm.uiState.value
                check(state.error == null && state.captureMatchState !is CaptureMatchState.Error) {
                    "${state.error} ${state.captureMatchState}"
                }
                if (done(state) && !state.isLoading) return
                check(System.nanoTime() < deadline) { "${state.step} ${state.captureMatchState} ${state.remotes.size}" }
                withContext(Dispatchers.Default) { delay(5) }
            }
        }

        suspend fun start(signal: IrSignal.Raw, brandId: Int?) {
            val brand = brandId?.let { id -> catalog.getBrandsForCategory(1).single { it.brandIdx == id } }
            vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand, learnerManager = learner,
                initialCategoryId = brand?.let { 1 }) { frames, _ ->
                sent += requireNotNull(vm.uiState.value.currentRemote).remoteId to frames.single()
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("session", it) }
            await {
                learner.isAvailable.value && learner.learnerType.value == receiver.type &&
                    (brand == null || it.step == AddRemoteStep.WIZARD)
            }
            receiver.signal = signal
            vm.startCaptureMatch()
            await { it.captureSession != null }
            assertEquals(brand?.let { 1 }, vm.uiState.value.captureSession!!.query.categoryId)
            assertEquals(brandId, vm.uiState.value.captureSession!!.query.brandIdx)
        }

        suspend fun next(type: Int, signal: IrSignal.Raw) {
            receiver.signal = signal
            val before = requireNotNull(vm.uiState.value.captureSession)
            assertTrue(before.suggestedKeyTypes.toString(), type in before.suggestedKeyTypes)
            vm.captureAdditionalKey(type)
            await { it.captureSession !== before || it.captureMatchState == CaptureMatchState.NoMatch }
            assertEquals(CaptureMatchState.Idle, vm.uiState.value.captureMatchState)
            assertEquals(type, vm.uiState.value.captureSession!!.query.additionalKeys.last().keyType)
        }

        fun close() {
            store.clear()
            manager.release()
            repo.close()
        }
    }

    private fun replay(block: suspend TestScope.(Session) -> Unit) = runTest(timeout = 5.minutes) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val session = Session(this)
        try {
            block(session)
        } finally {
            session.close()
            Dispatchers.resetMain()
        }
    }

    @Test fun powerAndVolumeIdentifyOffscreenTargetsAndRemainInOriginalScope() = replay { session ->
        for ((brand, id) in listOf(58 to "R_tv_58_80_66", 12 to "R_tv_12_72_324")) {
            val model = session.catalog.getRemotesForBrand(1, brand).single { it.remoteId == id }
            val buttons = session.catalog.buildRemoteProfile(model).buttons
            val power = buttons.single { it.sourceKeyType == 800 }
            val volume = buttons.single { it.sourceKeyType == 809 }
            for (scope in listOf(brand, null)) {
                session.start(power.capture(), scope)
                val initial = session.vm.uiState.value.remotes
                assertTrue(initial.indexOf(model) >= 20)
                val suggestions = checkNotNull(session.vm.uiState.value.captureSession).suggestionsFor(model.remoteId)
                assertTrue(800 !in suggestions && 809 in suggestions)
                session.next(809, volume.capture())
                val state = session.vm.uiState.value
                assertTrue(model in state.remotes)
                assertTrue(state.remotes.all { it in initial })
                if (scope != null) {
                    assertEquals(listOf(model), state.remotes)
                    session.vm.undoCaptureKey()
                    session.await { it.remotes == initial }
                    session.next(809, volume.capture(jitter = true))
                    assertTrue(model in session.vm.uiState.value.remotes)
                }
                assertEquals(0, state.verifiedCount)
                assertTrue(state.observations.isEmpty())
            }
        }
        assertTrue(session.sent.isEmpty())
    }

    @Test fun alternateVolumeFrameWorksAndReverseOrderCanSuggestPower() = replay { session ->
        val alternating = session.catalog.getRemotesForBrand(1, 12).single { it.remoteId == "R_tv_12_116_326" }
        val keys = session.catalog.buildRemoteProfile(alternating).buttons
        val power = keys.single { it.sourceKeyType == 800 }
        val volume = keys.single { it.sourceKeyType == 809 }
        val hits = session.catalog.matchCapturedSignal(power.capture(), 1, 12)
        val matches = session.catalog.matchCaptureKey(volume.capture(alternate = true), 809, hits, 1, 12)
        assertEquals(809, matches.single { it.model == alternating }.matchedKeyType)
        val model = session.catalog.getRemotesForBrand(1, 58).single { it.remoteId == "R_tv_58_80_66" }
        val buttons = session.catalog.buildRemoteProfile(model).buttons
        session.start(buttons.single { it.sourceKeyType == 804 }.capture(), 58)
        session.next(800, buttons.single { it.sourceKeyType == 800 }.capture())
        assertTrue(model in session.vm.uiState.value.remotes)
        assertTrue(session.vm.uiState.value.remotes.size > 1)
        assertTrue(session.sent.isEmpty())
    }

    @Test fun captureSwitchPauseReturnConfirmAndReadSavedProfile() = replay { session ->
        val catalog = session.catalog
        val target = catalog.getRemotesForBrand(1, 58).single { it.remoteId == "R_tv_58_80_66" }
        val keys = catalog.buildRemoteProfile(target).buttons
        session.start(keys.single { it.sourceKeyType == 804 }.capture(), 58)
        val vm = session.vm
        val models = vm.uiState.value.remotes
        val powers = models.associateWith { requireNotNull(catalog.getTestKeysForRemote(it.remoteId).first).toIrSignal() }
        val selected = models.drop(1).first { model ->
            models.drop(models.indexOf(model) + 1).any { powers[it] != powers[model] }
        }
        val expectedNext = models.drop(models.indexOf(selected) + 1).first { powers[it] != powers[selected] }
        vm.selectModel(selected.remoteId)
        session.await { it.currentRemote == selected }
        vm.skipCaptureSuggestion()
        val nextKey = requireNotNull(catalog.getTestKeysForRemote(expectedNext.remoteId).first)
        vm.startAutoSweep()
        val first = vm.uiState.first { it.nextSweepKey?.id == nextKey.id && session.sent.size == 1 }
        assertEquals(selected, first.currentRemote)
        assertTrue(first.canConfirmTest)
        advanceTimeBy(1_500)
        val second = vm.uiState.first { it.canReturnToPreviousGroup && !it.isSendingTest }
        vm.stopAutoSweep()
        assertEquals(expectedNext, second.currentRemote)
        assertEquals(2, session.sent.size)
        assertNotEquals(session.sent.first().second, session.sent.last().second)
        vm.previousSweepGroup()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(selected, vm.uiState.value.currentRemote)
        assertEquals(2, session.sent.size)
        assertEquals(0, vm.uiState.value.verifiedCount)
        assertTrue(vm.uiState.value.canConfirmTest)
        val tested = checkNotNull(vm.uiState.value.testedButton)
        vm.confirmTest(true)
        assertTrue(vm.uiState.value.observations[tested.id]?.isDirectConfirmation == true)
        assertTrue(vm.uiState.value.canUndoFeedback)
        vm.proceedToConfirm()
        assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
        val name = requireNotNull(vm.uiState.value.defaultRemoteName).resolve(RuntimeEnvironment.getApplication())
        var saved: RemoteProfile? = null
        vm.saveRemote(name) { saved = it }
        session.await { saved != null }
        val read = session.repo.loadAllRemotes().single { it.id == saved!!.id }
        assertEquals(selected.remoteId, read.sourceRemoteId)
        assertEquals(name, read.name)
        assertEquals(selected.brandIdx, read.brandIdx)
        assertEquals(ApplianceType.TV, read.applianceType)
        assertEquals(1, read.verifiedFunctions.size)
        assertEquals(2, session.sent.size)
    }
}
