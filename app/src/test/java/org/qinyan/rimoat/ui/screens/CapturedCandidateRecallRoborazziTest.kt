package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.activePairingStageButton
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ConcurrentLinkedQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class CapturedCandidateRecallRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun awaitState(check: () -> Boolean) {
        compose.waitUntil(120_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            check()
        }
        compose.waitForIdle()
    }

    @Test fun fullCatalogAllowsSelectingTestingAndSavingAnOffscreenModel() =
        selectAndTest("R_tv_58_80_66", dark = false)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun narrowPickerKeepsOffscreenModelReachableAtDoubleFontScale() =
        selectAndTest("R_tv_12_72_324", dark = true)

    private fun selectAndTest(targetId: String, dark: Boolean) {
        val fontScale = if (dark) 2f else 1f
        RuntimeEnvironment.setFontScale(fontScale)
        assertEquals(fontScale, app.resources.configuration.fontScale, 0f)
        AppStrings.initialize(app)
        val suffix = if (dark) "narrow_dark" else "light"
        fun capture(name: String) {
            val node = if (name == "picker") compose.onNode(isDialog()) else compose.onRoot()
            node.captureRoboImage(
                "src/test/screenshots/capture_recall_${name}_$suffix.webp", roborazziOptions = options
            )
        }
        val catalog = IrDatabaseRepository(app)
        val power = runBlocking { requireNotNull(catalog.getTestKeysForRemote(targetId).first) }
        val signal = IrSignal.Raw(power.frequencyHz, power.rawPattern.toIntArray(), CaptureSource.HARDWARE)
        val receiver = object : IrLearner {
            override val type = LearnerType.USB_TIQIAA
            override val isAvailable = MutableStateFlow(true)
            override val state = MutableStateFlow<LearningState>(LearningState.Idle)
            override suspend fun startLearning(timeoutSeconds: Int) = Result.success(signal)
            override fun cancel() = Unit
        }
        val prepared = ConcurrentLinkedQueue<String>()
        val observed = object : IrCatalog by catalog {
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                prepared.add(model.remoteId)
                return catalog.buildRemoteProfile(model, customName)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        val learner = IrLearnerManager(null, scope, builtInLearnerProvider = { receiver })
        val manager = IrTransmitterManager(app, scope)
        val repo = RemoteRepository(app, scope)
        val sent = mutableListOf<IrSignal>()
        val release = CompletableDeferred<Unit>()
        var saved: RemoteProfile? = null
        val vm = AddRemoteViewModel(observed, repo, manager, learnerManager = learner) { signals, _ ->
            sent.addAll(signals)
            release.await()
            Result.success(TransmissionReceipt(simulated = false))
        }.also { store.put("capture", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = { saved = it })
                }
            }
            awaitState { !vm.uiState.value.isLoading && learner.isAvailable.value && learner.learnerType.value == receiver.type }
            compose.onNodeWithTag("pairing_capture_match_entry").assertIsEnabled().performClick()
            awaitState { vm.uiState.value.isCaptureMatchedSession && !vm.uiState.value.isLoading }
            val state = vm.uiState.value
            val index = state.remotes.indexOfFirst { it.remoteId == targetId }
            assertTrue("missing offscreen model $targetId", index >= 20)
            assertEquals(state.remotes.size, state.activeCandidateIds.size)
            assertEquals(listOf(state.currentRemote!!.remoteId), prepared.toList())
            val position = app.getString(R.string.screen_code_position, index + 1, state.remotes.size)
            compose.onNodeWithTag("pairing_select_scheme_button").assertIsEnabled().performClick()
            val list = compose.onNodeWithTag("pairing_scheme_list").assertIsDisplayed()
            assertEquals(fontScale, list.fetchSemanticsNode().layoutInfo.density.fontScale, 0f)
            compose.onNodeWithText(position).assertDoesNotExist()
            list.performScrollToIndex(index)
            compose.waitForIdle()
            val row = compose.onNodeWithText(position).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_cancel)).assertIsDisplayed()
            capture("picker")
            row.performClick()
            awaitState { vm.uiState.value.currentRemote?.remoteId == targetId && !vm.uiState.value.isLoading }
            compose.onNodeWithText(position).assertIsDisplayed()
            assertEquals(listOf(state.currentRemote!!.remoteId, targetId), prepared.toList())
            capture("selected")
            val button = requireNotNull(activePairingStageButton(vm.uiState.value))
            assertTrue(button.id.startsWith(targetId))
            compose.onNodeWithContentDescription(localizedButtonLabel(button, app)).performScrollTo().performClick()
            awaitState { vm.uiState.value.isSendingTest && sent.isNotEmpty() }
            compose.onNodeWithTag("pairing_select_scheme_button").assertIsNotEnabled()
            assertEquals(listOf(button.toIrSignal()), sent)
            release.complete(Unit)
            awaitState { vm.uiState.value.canConfirmTest && !vm.uiState.value.isSendingTest }
            compose.onNodeWithText(app.getString(R.string.screen_responded)).performClick()
            compose.waitForIdle()
            assertTrue(vm.uiState.value.verifiedFunctions.contains(button.id))
            compose.onNodeWithText(app.getString(R.string.screen_use_code)).performClick()
            awaitState { vm.uiState.value.step == AddRemoteStep.CONFIRM }
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            awaitState { saved != null }
            assertEquals(targetId, saved!!.sourceRemoteId)
            assertTrue(saved!!.buttons.any { it.id == button.id && it.matchConclusion != null })
            assertEquals(1, sent.size)
        } finally {
            release.cancel()
            compose.runOnIdle { store.clear() }
            manager.release()
            scope.cancel()
            repo.close()
            RuntimeEnvironment.setFontScale(1f)
        }
    }
}
