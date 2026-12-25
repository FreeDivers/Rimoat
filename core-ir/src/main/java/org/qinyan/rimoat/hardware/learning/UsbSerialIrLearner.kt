package org.qinyan.rimoat.hardware.learning

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.serial.CloseableSerialPort
import org.qinyan.rimoat.hardware.serial.IrToyProtocol
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.hardware.serial.SerialPortCoordinator
import org.qinyan.rimoat.hardware.serial.SerialPortOpener
import org.qinyan.rimoat.hardware.serial.UsbBusyException
import org.qinyan.rimoat.hardware.serial.UsbUartProtocol
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Infrared receiver and learner backend for configured USB serial IR modules:
 * - USB IR Toy v2 (`S01` sampling mode, big-endian 16-bit ticks at 64/3 µs per tick, `0xFFFF` terminator)
 * - YS-IRTM (3-byte NEC decoded frames `[addr_lo, addr_hi, cmd]` at configured baud rate)
 */
class UsbSerialIrLearner internal constructor(
    private val settings: SerialIrSettings,
    private val port: CloseableSerialPort,
    private val deviceName: String? = null,
    private val clockMs: () -> Long = ::monotonicMillis,
    private val resetSettleMs: Long = DEFAULT_RESET_SETTLE_MS,
    private val irToyIdleGapMs: Long = DEFAULT_IR_TOY_IDLE_GAP_MS,
    private val ysFrameGapMs: Long = DEFAULT_YS_FRAME_GAP_MS,
    private val pollDelayMs: Long = DEFAULT_POLL_DELAY_MS
) : IrLearner, AutoCloseable {

    companion object {
        private const val TAG = "UsbSerialIrLearner"
        private const val WRITE_TIMEOUT_MS = 1_000
        private const val RESET_WRITE_TIMEOUT_MS = 200
        private const val HANDSHAKE_TIMEOUT_MS = 1_500L
        private const val READ_SLICE_TIMEOUT_MS = 100L
        private const val DEFAULT_RESET_SETTLE_MS = 50L
        private const val DEFAULT_IR_TOY_IDLE_GAP_MS = 200L
        private const val DEFAULT_YS_FRAME_GAP_MS = 200L
        private const val DEFAULT_POLL_DELAY_MS = 10L
        private const val MAX_IR_TOY_PULSES = 2_048
        private val MONOTONIC_ORIGIN_NANOS = System.nanoTime()

        private fun monotonicMillis(): Long = (System.nanoTime() - MONOTONIC_ORIGIN_NANOS) / 1_000_000L

        private fun logW(tag: String, message: String) {
            try {
                Log.w(tag, message)
            } catch (_: Throwable) {
            }
        }

        /** Called on Dispatchers.IO while the learning session owns USB access. */
        suspend fun open(
            usb: UsbManager,
            device: UsbDevice,
            settings: SerialIrSettings
        ): UsbSerialIrLearner? = open(usb, device, settings, SerialPortOpener.default)

        internal suspend fun open(
            usb: UsbManager,
            device: UsbDevice,
            settings: SerialIrSettings,
            portOpener: SerialPortOpener
        ): UsbSerialIrLearner? {
            if (!settings.module.supportsLearning) return null
            runCatching { settings.validate() }.getOrElse { return null }
            if (!usb.hasPermission(device)) return null
            SerialPortCoordinator.awaitTransmitIdle(device.deviceName)
            val port = try {
                portOpener.open(usb, device, settings)
            } catch (t: Throwable) {
                logW(TAG, "Failed to open USB serial learner: ${t.message}")
                return null
            }
            return UsbSerialIrLearner(
                settings = settings,
                port = port,
                deviceName = device.deviceName
            )
        }
    }

    override val type: LearnerType = LearnerType.USB_SERIAL

    private val _isAvailable = MutableStateFlow(true)
    override val isAvailable: StateFlow<Boolean> = _isAvailable.asStateFlow()

    private val _state = MutableStateFlow<LearningState>(LearningState.Idle)
    override val state: StateFlow<LearningState> = _state.asStateFlow()

    private val stateLock = Any()
    private val cancelled = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val readBuffer = ByteArray(4096)
    private val pendingInput = ArrayDeque<Byte>()

    private fun updateListeningState(remainingSeconds: Int, totalSeconds: Int) {
        synchronized(stateLock) {
            if (!cancelled.get() && !closed.get()) {
                _state.value = LearningState.Listening(
                    remainingSeconds = remainingSeconds,
                    totalSeconds = totalSeconds
                )
            }
        }
    }

    private fun finishCaptured(signal: IrSignal.Raw): Result<IrSignal.Raw> = synchronized(stateLock) {
        when {
            closed.get() || !_isAvailable.value -> {
                _state.value = LearningState.Error(reason = LearningErrorReason.USB_DISCONNECTED)
                Result.failure(IOException(AppStrings.get(R.string.msg_usb_disconnected)))
            }
            cancelled.get() -> {
                _state.value = LearningState.Idle
                Result.failure(Exception("IR learning cancelled by user"))
            }
            else -> {
                _state.value = LearningState.Captured(signal)
                Result.success(signal)
            }
        }
    }

    override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> = withContext(Dispatchers.IO) {
        val totalSec = timeoutSeconds.coerceAtLeast(1)
        synchronized(stateLock) {
            if (closed.get() || !_isAvailable.value) {
                _state.value = LearningState.Error(reason = LearningErrorReason.USB_DISCONNECTED)
                return@withContext Result.failure(IOException(AppStrings.get(R.string.msg_usb_disconnected)))
            }
            if (!settings.module.supportsLearning) {
                _state.value = LearningState.Error(reason = LearningErrorReason.USB_LEARNING_FAILED)
                return@withContext Result.failure(IllegalStateException(AppStrings.get(R.string.msg_configure_serial_first)))
            }

            cancelled.set(false)
            pendingInput.clear()
            _state.value = LearningState.Listening(remainingSeconds = totalSec, totalSeconds = totalSec)
        }

        try {
            SerialPortCoordinator.withLearningLock(deviceName) {
                when (settings.module) {
                    SerialIrModule.IR_TOY -> learnIrToy(totalSec)
                    SerialIrModule.YS_IRTM -> learnYsIrtm(totalSec)
                    SerialIrModule.UNCONFIGURED -> synchronized(stateLock) {
                        _state.value = LearningState.Error(reason = LearningErrorReason.USB_LEARNING_FAILED)
                        Result.failure(IllegalStateException(AppStrings.get(R.string.msg_configure_serial_first)))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(stateLock) {
                when {
                    closed.get() || !_isAvailable.value -> {
                        _state.value = LearningState.Error(reason = LearningErrorReason.USB_DISCONNECTED, cause = e)
                        Result.failure(IOException(AppStrings.get(R.string.msg_usb_disconnected), e))
                    }
                    cancelled.get() -> {
                        _state.value = LearningState.Idle
                        Result.failure(Exception("IR learning cancelled by user", e))
                    }
                    e is UsbBusyException -> {
                        _state.value = LearningState.Error(reason = LearningErrorReason.USB_BUSY, cause = e)
                        Result.failure(e)
                    }
                    else -> {
                        _state.value = LearningState.Error(reason = LearningErrorReason.USB_LEARNING_FAILED, cause = e)
                        Result.failure(e)
                    }
                }
            }
        }
    }

    private suspend fun learnIrToy(totalSec: Int): Result<IrSignal.Raw> {
        var resetOnExit = false
        try {
            enterIrToySamplingMode { resetOnExit = true }

            val pulses = ArrayList<Int>(128)
            var lastPulseByteAtMs: Long? = null
            val deadline = clockMs() + totalSec * 1000L
            var lastRemaining = totalSec

            while (!cancelled.get() && !closed.get()) {
                val nowMs = clockMs()
                val remainingMs = deadline - nowMs
                if (remainingMs <= 0L) break
                currentCoroutineContext().ensureActive()
                val currentRemaining = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
                if (currentRemaining != lastRemaining) {
                    lastRemaining = currentRemaining
                    updateListeningState(remainingSeconds = currentRemaining, totalSeconds = totalSec)
                }

                val decoded = consumeIrToyPendingPairs(pulses) { lastPulseByteAtMs = it }
                if (decoded != null) {
                    return finishCaptured(decoded)
                }

                val droppedOddBeforeRead = discardStrayOddByteOnIdle(lastPulseByteAtMs)
                if (shouldFinalizeIrToyOnIdle(pulses, lastPulseByteAtMs)) {
                    val captured = finalizeIrToyPulses(pulses)
                    if (captured != null) {
                        return finishCaptured(captured)
                    }
                    pulses.clear()
                    lastPulseByteAtMs = null
                } else if (droppedOddBeforeRead && pulses.isEmpty()) {
                    lastPulseByteAtMs = null
                }

                val readRemainingMs = (deadline - clockMs()).coerceAtLeast(1L)
                val count = port.io.read(readBuffer, minOf(readRemainingMs, READ_SLICE_TIMEOUT_MS).toInt())
                if (count < 0 || count > readBuffer.size) {
                    throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
                }
                if (count > 0) {
                    for (i in 0 until count) {
                        pendingInput.addLast(readBuffer[i])
                    }
                    lastPulseByteAtMs = clockMs()
                } else {
                    val droppedOddAfterIdle = discardStrayOddByteOnIdle(lastPulseByteAtMs)
                    if (shouldFinalizeIrToyOnIdle(pulses, lastPulseByteAtMs)) {
                        val captured = finalizeIrToyPulses(pulses)
                        if (captured != null) {
                            return finishCaptured(captured)
                        }
                        pulses.clear()
                        lastPulseByteAtMs = null
                    } else if (droppedOddAfterIdle && pulses.isEmpty()) {
                        lastPulseByteAtMs = null
                    }
                    if (pollDelayMs > 0L) delay(pollDelayMs)
                }
                yield()
            }

            return finishWithoutCapture(totalSec)
        } finally {
            withContext(NonCancellable) {
                if (resetOnExit && !closed.get()) {
                    try {
                        port.io.write(IrToyProtocol.RESET_COMMAND, RESET_WRITE_TIMEOUT_MS)
                    } catch (t: Throwable) {
                        logW(TAG, "Error sending IR Toy reset after learning: ${t.message}")
                    }
                }
            }
        }
    }

    private suspend fun enterIrToySamplingMode(onSamplingRequested: () -> Unit) {
        currentCoroutineContext().ensureActive()
        port.io.write(IrToyProtocol.RESET_COMMAND, WRITE_TIMEOUT_MS)
        if (resetSettleMs > 0L) delay(resetSettleMs)
        drainInput()
        currentCoroutineContext().ensureActive()
        onSamplingRequested()
        port.io.write(IrToyProtocol.SAMPLING_MODE_COMMAND, WRITE_TIMEOUT_MS)
        val response = readExact(3, HANDSHAKE_TIMEOUT_MS).toString(Charsets.US_ASCII)
        if (response != "S01") {
            logW(TAG, "Unexpected IR Toy sampling handshake response: $response")
            throw IOException(AppStrings.get(R.string.msg_irtoy_protocol_unsupported))
        }
    }

    private fun consumeIrToyPendingPairs(
        pulses: MutableList<Int>,
        updateLastPulseByteAtMs: (Long?) -> Unit
    ): IrSignal.Raw? {
        while (pendingInput.size >= 2) {
            val hi = pendingInput.removeFirst().toInt() and 0xFF
            val lo = pendingInput.removeFirst().toInt() and 0xFF
            val ticks = (hi shl 8) or lo
            if (ticks == IrToyProtocol.TERMINATOR_TICKS) {
                val captured = finalizeIrToyPulses(pulses)
                if (captured != null) return captured
                pulses.clear()
                updateLastPulseByteAtMs(null)
                continue
            }
            // Skip zero-tick words consistently with IrToyProtocol.decodeSamplingBytes().
            if (ticks == 0) continue
            if (pulses.size >= MAX_IR_TOY_PULSES) {
                val captured = finalizeIrToyPulses(pulses)
                if (captured != null) return captured
                pulses.clear()
                updateLastPulseByteAtMs(null)
            }
            pulses.add(IrToyProtocol.ticksToMicros(ticks))
            updateLastPulseByteAtMs(clockMs())
        }
        return null
    }

    private fun discardStrayOddByteOnIdle(lastPulseByteAtMs: Long?): Boolean {
        if (pendingInput.size == 1 &&
            lastPulseByteAtMs != null &&
            (clockMs() - lastPulseByteAtMs) >= irToyIdleGapMs
        ) {
            logW(TAG, "Discarding stray odd IR Toy byte after idle gap")
            pendingInput.clear()
            return true
        }
        return false
    }

    private fun shouldFinalizeIrToyOnIdle(pulses: List<Int>, lastPulseByteAtMs: Long?): Boolean =
        pendingInput.isEmpty() &&
            pulses.size >= IrSignalSanitizer.MIN_PULSE_COUNT &&
            lastPulseByteAtMs != null &&
            (clockMs() - lastPulseByteAtMs) >= irToyIdleGapMs

    private fun finalizeIrToyPulses(pulses: List<Int>): IrSignal.Raw? {
        if (pulses.isEmpty()) return null
        return IrSignalSanitizer.sanitize(
            frequencyHz = IrSignalSanitizer.DEFAULT_FREQUENCY_HZ,
            patternMicros = pulses.toIntArray(),
            captureSource = CaptureSource.HARDWARE
        ).getOrNull()
    }

    private suspend fun learnYsIrtm(totalSec: Int): Result<IrSignal.Raw> {
        drainInput()

        var lastByteAtMs: Long? = null
        val deadline = clockMs() + totalSec * 1000L
        var lastRemaining = totalSec

        while (!cancelled.get() && !closed.get()) {
            val nowMs = clockMs()
            val remainingMs = deadline - nowMs
            if (remainingMs <= 0L) break
            currentCoroutineContext().ensureActive()
            val currentRemaining = ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(0)
            if (currentRemaining != lastRemaining) {
                lastRemaining = currentRemaining
                updateListeningState(remainingSeconds = currentRemaining, totalSeconds = totalSec)
            }

            val readRemainingMs = (deadline - clockMs()).coerceAtLeast(1L)
            val count = port.io.read(readBuffer, minOf(readRemainingMs, READ_SLICE_TIMEOUT_MS).toInt())
            if (count < 0 || count > readBuffer.size) {
                throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
            }
            if (count > 0) {
                val readAtMs = clockMs()
                val previousByteAtMs = lastByteAtMs
                if (pendingInput.isNotEmpty() && previousByteAtMs != null && (readAtMs - previousByteAtMs) >= ysFrameGapMs) {
                    pendingInput.clear()
                }
                lastByteAtMs = readAtMs
                for (i in 0 until count) {
                    pendingInput.addLast(readBuffer[i])
                }
                while (pendingInput.size >= 3) {
                    val addrLo = pendingInput.removeFirst().toInt() and 0xFF
                    val addrHi = pendingInput.removeFirst().toInt() and 0xFF
                    val cmd = pendingInput.removeFirst().toInt() and 0xFF
                    val signal = UsbUartProtocol.decodeYsIrtmFrameToRaw(
                        addrLo = addrLo,
                        addrHi = addrHi,
                        command = cmd,
                        captureSource = CaptureSource.HARDWARE
                    ).getOrNull()
                    if (signal != null) {
                        return finishCaptured(signal)
                    }
                }
            } else {
                val previousByteAtMs = lastByteAtMs
                if (pendingInput.isNotEmpty() && previousByteAtMs != null && (clockMs() - previousByteAtMs) >= ysFrameGapMs) {
                    pendingInput.clear()
                }
                if (pollDelayMs > 0L) delay(pollDelayMs)
            }
            yield()
        }

        return finishWithoutCapture(totalSec)
    }

    private fun finishWithoutCapture(totalSec: Int): Result<IrSignal.Raw> = synchronized(stateLock) {
        if (closed.get() || !_isAvailable.value) {
            _state.value = LearningState.Error(reason = LearningErrorReason.USB_DISCONNECTED)
            return@synchronized Result.failure(IOException(AppStrings.get(R.string.msg_usb_disconnected)))
        }
        if (cancelled.get()) {
            _state.value = LearningState.Idle
            return@synchronized Result.failure(Exception("IR learning cancelled by user"))
        }
        _state.value = LearningState.Timeout
        Result.failure(LearningTimeoutException("IR learning timed out after $totalSec seconds"))
    }

    private suspend fun drainInput() {
        pendingInput.clear()
        repeat(8) {
            currentCoroutineContext().ensureActive()
            val count = port.io.read(readBuffer, 10)
            if (count < 0 || count > readBuffer.size) {
                throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
            }
            if (count == 0) return
        }
        throw IOException(AppStrings.get(R.string.msg_serial_unknown_data))
    }

    private suspend fun readExact(size: Int, timeoutMs: Long): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        val deadline = clockMs() + timeoutMs
        while (offset < size && !cancelled.get() && !closed.get()) {
            val remainingMs = deadline - clockMs()
            if (remainingMs <= 0L) break
            currentCoroutineContext().ensureActive()
            while (pendingInput.isNotEmpty() && offset < size) {
                result[offset++] = pendingInput.removeFirst()
            }
            if (offset == size) break
            val count = port.io.read(readBuffer, minOf(remainingMs.coerceAtLeast(1L), READ_SLICE_TIMEOUT_MS).toInt())
            if (count < 0 || count > readBuffer.size) {
                throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
            }
            if (count == 0) {
                if (pollDelayMs > 0L) delay(1)
                continue
            }
            for (i in 0 until count) {
                pendingInput.addLast(readBuffer[i])
            }
        }
        if (offset != size) {
            throw IOException(AppStrings.get(R.string.msg_serial_response_timeout))
        }
        return result
    }

    override fun cancel() {
        synchronized(stateLock) {
            cancelled.set(true)
            if (!closed.get()) _state.value = LearningState.Idle
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        _isAvailable.value = false
        synchronized(stateLock) {
            // Serialize state transitions against finishCaptured/cancel without holding lock during I/O.
        }
        port.closeQuietly()
    }
}
