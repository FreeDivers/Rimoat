package org.qinyan.rimoat.hardware.learning

import java.util.concurrent.TimeoutException
import kotlinx.coroutines.flow.StateFlow
import org.qinyan.rimoat.hardware.IrSignal

/** Typed exception thrown when an IR learning session times out without capturing a signal. */
class LearningTimeoutException(message: String = "IR learning timed out") : TimeoutException(message)

/**
 * Types of supported IR hardware learning backends.
 */
enum class LearnerType {
    USB_TIQIAA,
    USB_ELKSMART,
    USB_SERIAL,
    HUAWEI_OEM,
    MOCK,
    NONE;

    val isPhysical: Boolean
        get() = this == USB_TIQIAA || this == USB_ELKSMART || this == USB_SERIAL || this == HUAWEI_OEM
}

/**
 * Stable locale-independent failure categories for [LearningState.Error].
 */
enum class LearningErrorReason {
    HARDWARE_MISSING,
    USB_DISCONNECTED,
    USB_BUSY,
    USB_RECEIVER_OPEN_FAILED,
    USB_LEARNING_FAILED,
    ELKSMART_CLOSED,
    ELKSMART_HANDSHAKE_FAILED,
    ELKSMART_LEARN_START_FAILED,
    TIQIAA_CLOSED,
    TVIEW_STALE_DATA,
    TIQIAA_LEARN_START_FAILED,
    HUAWEI_UNAVAILABLE,
    HUAWEI_LEARN_START_FAILED,
    HUAWEI_READ_FAILED,
    MOCK_FAILURE,
    UNKNOWN
}

/**
 * Lifecycle states of an IR learning session.
 */
sealed interface LearningState {
    /** Hardware is idle and ready for a new learning session */
    object Idle : LearningState

    /** Actively listening for physical remote control signal */
    data class Listening(
        val remainingSeconds: Int,
        val totalSeconds: Int = 30
    ) : LearningState

    /** Signal captured and validated, awaiting verification or persistence */
    data class Captured(
        val signal: IrSignal.Raw,
        val pulseCount: Int = signal.patternMicros.size,
        val durationMicros: Long = signal.patternMicros.fold(0L) { acc, v -> acc + kotlin.math.abs(v.toLong()) }
    ) : LearningState

    /** Learning timed out without detecting a valid signal */
    object Timeout : LearningState

    /** Hardware error, missing permissions, or communication failure */
    data class Error(
        val reason: LearningErrorReason = LearningErrorReason.UNKNOWN,
        val cause: Throwable? = null,
        val customMessage: String? = null
    ) : LearningState {
        constructor(message: String, cause: Throwable? = null) : this(
            reason = LearningErrorReason.UNKNOWN,
            cause = cause,
            customMessage = message.takeIf { it.isNotEmpty() }
        )
    }
}

/**
 * Common abstraction for IR receivers and learners.
 */
interface IrLearner {
    val type: LearnerType
    val isAvailable: StateFlow<Boolean>
    val state: StateFlow<LearningState>

    /**
     * Starts listening for an incoming IR signal.
     *
     * @param timeoutSeconds Maximum duration to listen before timing out.
     * @return Result containing the captured and sanitized raw IR signal, or failure.
     */
    suspend fun startLearning(timeoutSeconds: Int = 30): Result<IrSignal.Raw>

    /**
     * Cancels an ongoing learning session and resets state to Idle.
     */
    fun cancel()
}
