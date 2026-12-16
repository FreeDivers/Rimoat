package org.qinyan.rimoat.ui.components

import android.view.KeyEvent
import android.view.Surface
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType

@OptIn(ExperimentalCoroutinesApi::class)
class HardwareVolumeKeyDispatcherTest {

    private fun signalButton(
        id: String,
        key: ButtonKey? = null,
        acAction: AcAction? = null,
        withSignal: Boolean = true
    ): RemoteButton = RemoteButton(
        id = id,
        label = id,
        key = key,
        acAction = acAction,
        rawPattern = if (withSignal) listOf(9000, 4500, 560, 560) else emptyList()
    )

    private fun tvProfile(): RemoteProfile = RemoteProfile(
        id = "tv_1",
        name = "TV",
        category = DeviceCategory.TV,
        buttons = listOf(
            signalButton(id = "vol_up", key = ButtonKey.VOLUME_UP),
            signalButton(id = "vol_down", key = ButtonKey.VOLUME_DOWN)
        )
    )

    private fun protocolAcProfile(): RemoteProfile = RemoteProfile(
        id = "ac_1",
        name = "AC",
        category = DeviceCategory.AC,
        acProtocolId = 101,
        useStaticAcButtons = false
    )

    private fun staticAcProfile(): RemoteProfile = RemoteProfile(
        id = "ac_static",
        name = "Static AC",
        category = DeviceCategory.AC,
        useStaticAcButtons = true,
        buttons = listOf(
            signalButton(id = "t_up", acAction = AcAction.TEMP_UP),
            signalButton(id = "t_down", acAction = AcAction.TEMP_DOWN)
        )
    )

    @Test
    fun pairedDownAndUpConsumesClaimedKeyAndSwallowsSystemRepeats() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        var pressHaptics = 0
        var repeatHaptics = 0
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched },
            onPressHaptic = { pressHaptics++ },
            onRepeatHaptic = { repeatHaptics++ }
        )
        dispatcher.register(controller)

        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(listOf("vol_up"), sent)
        assertEquals(1, pressHaptics)

        // System repeat events must be swallowed without duplicating transmission.
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 2))
        assertEquals(listOf("vol_up"), sent)
        assertEquals(1, pressHaptics)
        assertEquals(0, repeatHaptics)

        // Paired ACTION_UP is consumed; a stray second ACTION_UP passes through.
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))

        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf("vol_up"), sent)
    }

    @Test
    fun unclaimedKeyPassesThroughOnDownRepeatAndUp() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val emptyTv = RemoteProfile(id = "tv_empty", name = "Empty TV", category = DeviceCategory.TV)
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { emptyTv },
            onSendButton = {},
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 1))
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
    }

    @Test
    fun volumeRepeatFollows450msInitialAnd180msCadenceAndSkipsWhenBusy() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        var busy = false
        var pressHaptics = 0
        var repeatHaptics = 0
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            isTransmitting = { busy },
            onSendButton = { sent += "press:${it.id}" },
            onRepeatButton = { sent += "repeat:${it.id}" },
            onExecuteAcTemp = { AcTempStepResult.Dispatched },
            onPressHaptic = { pressHaptics++ },
            onRepeatHaptic = { repeatHaptics++ }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(1, sent.size)
        assertEquals(1, pressHaptics)

        advanceTimeBy(449)
        runCurrent()
        assertEquals(1, sent.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, sent.size)
        assertEquals("repeat:vol_up", sent.last())
        assertEquals(1, repeatHaptics)

        // Busy beat at +180ms (630ms total) is skipped.
        busy = true
        advanceTimeBy(180)
        runCurrent()
        assertEquals(2, sent.size)
        assertEquals(1, repeatHaptics)

        // Next beat at +180ms (810ms total) resumes once idle.
        busy = false
        advanceTimeBy(180)
        runCurrent()
        assertEquals(3, sent.size)
        assertEquals(2, repeatHaptics)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(3, sent.size)
    }

    @Test
    fun acTempRepeatFollows450msInitialAnd360msCadenceAndStopsOnceAtBoundary() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        var currentTemp = 28
        val steps = mutableListOf<AcAction>()
        val rejects = mutableListOf<Pair<AcAction, AcUnavailableReason>>()
        var pressHaptics = 0
        var repeatHaptics = 0

        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { protocolAcProfile() },
            onSendButton = {},
            onExecuteAcTemp = { action ->
                if (action == AcAction.TEMP_UP && currentTemp >= 30) {
                    AcTempStepResult.Rejected(AcUnavailableReason.TEMPERATURE_MAXIMUM)
                } else {
                    currentTemp++
                    steps += action
                    AcTempStepResult.Dispatched
                }
            },
            onPressHaptic = { pressHaptics++ },
            onRepeatHaptic = { repeatHaptics++ },
            onBoundaryReject = { action, reason -> rejects += action to reason }
        )
        dispatcher.register(controller)

        // t=0: 28 -> 29
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(29, currentTemp)
        assertEquals(1, pressHaptics)
        assertEquals(0, repeatHaptics)
        assertTrue(rejects.isEmpty())

        // t=449: not yet repeated
        advanceTimeBy(449)
        runCurrent()
        assertEquals(1, steps.size)

        // t=450: 29 -> 30
        advanceTimeBy(1)
        runCurrent()
        assertEquals(30, currentTemp)
        assertEquals(2, steps.size)
        assertEquals(1, repeatHaptics)

        // t=809: still waiting for 360ms interval
        advanceTimeBy(359)
        runCurrent()
        assertTrue(rejects.isEmpty())

        // t=810: hits 30C max boundary -> reject ONCE and stop loop immediately
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(AcAction.TEMP_UP to AcUnavailableReason.TEMPERATURE_MAXIMUM), rejects)
        assertEquals(1, repeatHaptics)

        // Holding much longer must not emit additional rejects or repeats
        advanceTimeBy(2000)
        runCurrent()
        assertEquals(1, rejects.size)
        assertEquals(2, steps.size)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
    }

    @Test
    fun acTempImmediateUnavailableConsumesKeyTriggersRejectOnceWithoutClickOrRepeat() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        var pressHaptics = 0
        var repeatHaptics = 0
        val rejects = mutableListOf<Pair<AcAction, AcUnavailableReason>>()
        var attempts = 0

        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { protocolAcProfile() },
            onSendButton = {},
            onExecuteAcTemp = {
                attempts++
                AcTempStepResult.Rejected(AcUnavailableReason.STATE_RESTRICTED)
            },
            onPressHaptic = { pressHaptics++ },
            onRepeatHaptic = { repeatHaptics++ },
            onBoundaryReject = { action, reason -> rejects += action to reason }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        assertEquals(1, attempts)
        assertEquals(0, pressHaptics)
        assertEquals(0, repeatHaptics)
        assertEquals(listOf(AcAction.TEMP_DOWN to AcUnavailableReason.STATE_RESTRICTED), rejects)

        // Repeat events swallowed, no repeat loop started.
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 1))
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(1, rejects.size)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0))
    }

    @Test
    fun staticAcButtonUses360msTemperatureRepeatCadence() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { staticAcProfile() },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(listOf("t_up"), sent)

        advanceTimeBy(450)
        runCurrent()
        assertEquals(2, sent.size)

        advanceTimeBy(180)
        runCurrent()
        assertEquals(2, sent.size)

        advanceTimeBy(180)
        runCurrent()
        assertEquals(3, sent.size)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
    }

    @Test
    fun guardBlocksAudioTransmitterEditingLearningOverlayAndInactiveStates() = runTest {
        assertTrue(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = true,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = false,
                screenActive = true,
                isResumed = true,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = true,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.AUDIO
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = true,
                isEditing = true,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = true,
                isEditing = false,
                isLearningMode = true,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = true,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = true,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = false,
                isResumed = true,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )
        assertFalse(
            canInterceptHardwareVolumeKeys(
                enabled = true,
                screenActive = true,
                isResumed = false,
                isEditing = false,
                isLearningMode = false,
                hasActiveOverlay = false,
                transmitterType = TransmitterType.BUILT_IN
            )
        )

        var transmitter = TransmitterType.AUDIO
        var isEditing = false
        var isLearning = false
        var hasOverlay = false
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = {
                canInterceptHardwareVolumeKeys(
                    enabled = true,
                    screenActive = true,
                    isResumed = true,
                    isEditing = isEditing,
                    isLearningMode = isLearning,
                    hasActiveOverlay = hasOverlay,
                    transmitterType = transmitter
                )
            },
            profileProvider = { tvProfile() },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        // Audio IR passes through to system volume.
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(sent.isEmpty())

        // Switch to built-in IR -> intercepts.
        transmitter = TransmitterType.BUILT_IN
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(listOf("vol_up"), sent)

        // Editing / learning / overlay all pass through.
        isEditing = true
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        isEditing = false
        isLearning = true
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        isLearning = false
        hasOverlay = true
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(listOf("vol_up"), sent)
    }

    @Test
    fun focusLossCancelsActiveRepeatAndClearsClaimedKeys() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertEquals(1, sent.size)

        dispatcher.onFocusLost()

        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, sent.size)
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
    }

    @Test
    fun oppositeVolumeKeyReplacesActiveRepeatWithoutEarlyCancelOnFirstRelease() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        assertEquals(listOf("vol_up", "vol_down"), sent)

        // Releasing UP is still paired-consumed, and does NOT cancel DOWN's repeat loop.
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
        advanceTimeBy(450)
        runCurrent()
        assertEquals(listOf("vol_up", "vol_down", "vol_down"), sent)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0))
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(3, sent.size)
    }

    @Test
    fun staleRegistrationCleanupDoesNotRemoveNewerHandler() = runTest {
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sentA = mutableListOf<String>()
        val sentB = mutableListOf<String>()
        val handlerA = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            onSendButton = { sentA += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        val handlerB = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            onSendButton = { sentB += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )

        val regA = dispatcher.register(handlerA)
        val regB = dispatcher.register(handlerB)
        regA.unregister()

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(sentA.isEmpty())
        assertEquals(listOf("vol_up"), sentB)

        regB.unregister()
        assertFalse(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
    }

    @Test
    fun dynamic180RotationInvertsDirectionOnNextPress() = runTest {
        var rotation = Surface.ROTATION_0
        val dispatcher = HardwareVolumeKeyDispatcher()
        val sent = mutableListOf<String>()
        val controller = HardwareVolumeKeyController(
            scope = this,
            isAllowed = { true },
            profileProvider = { tvProfile() },
            rotationProvider = { rotation },
            onSendButton = { sent += it.id },
            onExecuteAcTemp = { AcTempStepResult.Dispatched }
        )
        dispatcher.register(controller)

        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))

        rotation = Surface.ROTATION_180
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertTrue(dispatcher.dispatchKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, 0))

        assertEquals(listOf("vol_up", "vol_down"), sent)
    }
}
