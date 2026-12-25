package org.qinyan.rimoat.learning

import org.qinyan.rimoat.hardware.learning.LearningErrorReason
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.toUiText
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.testing.PackagedStringResources
import android.content.Context
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.HardwareEnvironment
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.MockIrLearner
import org.qinyan.rimoat.hardware.learning.NoHardwareLearner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class IrLearnerManagerTest {
    @get:org.junit.Rule val strings = AppStringsResourceRule()


    @Test
    fun defaultScopeKeepsLearningStateUpdatesAfterChildFailure() = runBlocking<Unit> {
        val manager = IrLearnerManager()
        val scope = IrLearnerManager::class.java.getDeclaredField("scope").run {
            isAccessible = true
            get(manager) as CoroutineScope
        }
        try {
            withTimeout(5_000) {
                manager.mockLearner.setSimulatedDelayMs(0)
                assertTrue(manager.startLearning(timeoutSeconds = 5).isSuccess)
                manager.state.first { it is LearningState.Captured }

                val failure = IllegalStateException("Background task failed")
                val reportedFailure = CompletableDeferred<Throwable>()
                scope.launch(CoroutineExceptionHandler { _, error -> reportedFailure.complete(error) }) {
                    throw failure
                }.join()

                assertSame(failure, reportedFailure.await())
                assertTrue(scope.isActive)

                manager.cancel()
                manager.state.first { it == LearningState.Idle }

                val result = manager.startLearning(timeoutSeconds = 5)
                assertTrue(result.isSuccess)
                val captured = manager.state.first { it is LearningState.Captured } as LearningState.Captured
                assertFalse(manager.forceMockMode.value)
                assertTrue(captured.signal.isDemo)
                assertEquals(result.getOrThrow(), captured.signal)

                manager.cancel()
                manager.state.first { it == LearningState.Idle }
            }
        } finally {
            manager.cancel()
            manager.unregisterReceiver()
            scope.cancel()
        }
    }

    @Test
    fun testDefaultActiveLearnerIsMock() = runTest {
        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)

        val manager = IrLearnerManager(context = null, scope = testScope)
        assertEquals(LearnerType.MOCK, manager.learnerType.value)
        assertTrue(manager.isAvailable.value)
        assertEquals(LearningState.Idle, manager.state.value)

        manager.setForceMockMode(true)
        assertTrue(manager.forceMockMode.value)
        assertEquals(LearnerType.MOCK, manager.activeLearner.value.type)

        manager.mockLearner.setSimulationMode(MockIrLearner.SimulationMode.SUCCESS_NEC)
        manager.mockLearner.setSimulatedDelayMs(50)

        val result = manager.startLearning(timeoutSeconds = 5)
        assertTrue(result.isSuccess)
        assertEquals(38000, result.getOrThrow().frequencyHz)
        assertTrue(manager.state.value is LearningState.Captured)

        manager.cancel()
        assertEquals(LearningState.Idle, manager.state.value)
    }

    @Test
    fun testNoHardwareLearnerDirectBehavior() = runTest {
        val noHw = NoHardwareLearner()
        assertEquals(LearnerType.NONE, noHw.type)
        assertFalse(noHw.isAvailable.value)
        assertTrue(noHw.state.value is LearningState.Error)
        val err = noHw.state.value as LearningState.Error
        assertEquals(LearningErrorReason.HARDWARE_MISSING, err.reason)
        assertEquals(AppStrings.get(R.string.msg_learning_hardware_missing), AppStrings.resolve(err.toUiText()))

        // Switching resource language resolves the same resident StateFlow value without mutating learner state.
        val prev = AppStrings.setResourceResolverForTests(PackagedStringResources("en"))
        try {
            assertTrue(AppStrings.resolve((noHw.state.value as LearningState.Error).toUiText()).contains("No IR receiver detected"))
        } finally {
            AppStrings.setResourceResolverForTests(prev)
        }
        assertTrue(AppStrings.resolve((noHw.state.value as LearningState.Error).toUiText()).contains("没检测到红外接收器"))

        val result = noHw.startLearning()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(AppStrings.get(R.string.msg_learning_hardware_missing), result.exceptionOrNull()?.message)
    }

    @Test
    fun activeLearnerReactsWhenUsbLearnerAvailabilityChanges() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = IrLearnerManager(context = null, scope = scope)
        try {
            val usbAvailable = MutableStateFlow(true)
            val usbLearner = object : IrLearner {
                override val type = LearnerType.USB_TIQIAA
                override val isAvailable: StateFlow<Boolean> = usbAvailable.asStateFlow()
                override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
                override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> =
                    Result.failure(UnsupportedOperationException("unused"))
                override fun cancel() {}
            }

            @Suppress("UNCHECKED_CAST")
            val usbLearnerField = IrLearnerManager::class.java.getDeclaredField("_usbLearner").apply {
                isAccessible = true
            }
            val usbFlow = usbLearnerField.get(manager) as MutableStateFlow<IrLearner?>

            withTimeout(5_000) {
                usbFlow.value = usbLearner
                assertSame(usbLearner, manager.activeLearner.first { it === usbLearner })
                assertEquals(LearnerType.USB_TIQIAA, manager.learnerType.first { it == LearnerType.USB_TIQIAA })

                // Flip availability to false without replacing _usbLearner; activeLearner must fall back.
                usbAvailable.value = false
                assertSame(manager.mockLearner, manager.activeLearner.first { it === manager.mockLearner })
                assertEquals(LearnerType.MOCK, manager.learnerType.first { it == LearnerType.MOCK })

                // Flip availability back to true; activeLearner must switch back to the USB learner.
                usbAvailable.value = true
                assertSame(usbLearner, manager.activeLearner.first { it === usbLearner })
                assertEquals(LearnerType.USB_TIQIAA, manager.learnerType.first { it == LearnerType.USB_TIQIAA })
            }
        } finally {
            manager.cancel()
            manager.unregisterReceiver()
            scope.cancel()
        }
    }

    @Test
    fun usbSerialLearnerUpdatesHardwareStateAndConfirmsHardwareCapture() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = IrLearnerManager(context = null, scope = scope)
        try {
            val serialAvailable = MutableStateFlow(true)
            val serialState = MutableStateFlow<LearningState>(LearningState.Idle)
            val capturedRaw = IrSignal.Raw(38_000, intArrayOf(9000, 4500, 560, 560, 560, 1690), CaptureSource.HARDWARE)
            val serialLearner = object : IrLearner {
                override val type = LearnerType.USB_SERIAL
                override val isAvailable: StateFlow<Boolean> = serialAvailable.asStateFlow()
                override val state: StateFlow<LearningState> = serialState.asStateFlow()
                override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
                    serialState.value = LearningState.Captured(capturedRaw)
                    return Result.success(capturedRaw)
                }
                override fun cancel() {
                    serialState.value = LearningState.Idle
                }
            }

            @Suppress("UNCHECKED_CAST")
            val usbLearnerField = IrLearnerManager::class.java.getDeclaredField("_usbLearner").apply {
                isAccessible = true
            }
            val usbFlow = usbLearnerField.get(manager) as MutableStateFlow<IrLearner?>

            withTimeout(5_000) {
                assertEquals(LearnerHardwareState.Simulated, manager.hardwareState.first { it == LearnerHardwareState.Simulated })

                usbFlow.value = serialLearner
                assertEquals(LearnerType.USB_SERIAL, manager.learnerType.first { it == LearnerType.USB_SERIAL })
                assertEquals(
                    LearnerHardwareState.Ready(LearnerType.USB_SERIAL, null),
                    manager.hardwareState.first { it is LearnerHardwareState.Ready }
                )

                val result = manager.startLearning(timeoutSeconds = 5)
                assertTrue(result.isSuccess)
                assertEquals(CaptureSource.HARDWARE, result.getOrThrow().captureSource)
                assertTrue(manager.receiveConfirmed.value)

                manager.setForceMockMode(true)
                assertEquals(LearnerHardwareState.Simulated, manager.hardwareState.first { it == LearnerHardwareState.Simulated })
                manager.setForceMockMode(false)
                assertEquals(
                    LearnerHardwareState.Ready(LearnerType.USB_SERIAL, null),
                    manager.hardwareState.first { it is LearnerHardwareState.Ready }
                )

                serialAvailable.value = false
                assertEquals(LearnerHardwareState.Simulated, manager.hardwareState.first { it == LearnerHardwareState.Simulated })
            }
        } finally {
            manager.cancel()
            manager.unregisterReceiver()
            scope.cancel()
        }
    }

    @Test
    fun testHardwareEnvironmentDetectionSafe() {
        val isEmu = HardwareEnvironment.isEmulator()
        // Must complete without throwing exceptions
        println("[Empirical] HardwareEnvironment.isEmulator() in test: $isEmu")
    }

    @Test
    fun unregisterReceiverCancelsSelfOwnedScopeAndClosesUsbLearnerOffCallerThread() = runBlocking {
        val manager = IrLearnerManager()
        val scope = IrLearnerManager::class.java.getDeclaredField("scope").run {
            isAccessible = true
            get(manager) as CoroutineScope
        }
        val closedLatch = java.util.concurrent.CountDownLatch(1)
        val closeThread = java.util.concurrent.atomic.AtomicReference<Thread?>()
        val closeableLearner = object : IrLearner, AutoCloseable {
            override val type = LearnerType.USB_TIQIAA
            override val isAvailable: StateFlow<Boolean> = MutableStateFlow(true)
            override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
            override suspend fun startLearning(timeoutSeconds: Int) =
                Result.failure<IrSignal.Raw>(UnsupportedOperationException("unused"))
            override fun cancel() {}
            override fun close() {
                closeThread.set(Thread.currentThread())
                closedLatch.countDown()
            }
        }
        @Suppress("UNCHECKED_CAST")
        val usbFlow = IrLearnerManager::class.java.getDeclaredField("_usbLearner").run {
            isAccessible = true
            get(manager) as MutableStateFlow<IrLearner?>
        }
        usbFlow.value = closeableLearner

        val callerThread = Thread.currentThread()
        manager.unregisterReceiver()

        assertFalse("Self-owned scope must be cancelled on unregisterReceiver", scope.isActive)
        assertEquals(null, usbFlow.value)
        assertTrue("USB learner must be closed asynchronously", closedLatch.await(3, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("USB learner close must run off caller thread", closeThread.get() !== callerThread)
    }

    @Test
    fun unregisterReceiverLeavesExternalScopeActive() = runBlocking {
        val externalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val manager = IrLearnerManager(context = null, scope = externalScope)
        try {
            manager.unregisterReceiver()
            assertTrue("External scope must not be cancelled by unregisterReceiver", externalScope.isActive)
        } finally {
            externalScope.cancel()
        }
    }
}
