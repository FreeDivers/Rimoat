package org.qinyan.rimoat.data

import android.os.Build
import android.util.Log
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.hardware.IrSignal

/** The native implementation serializes access to the original encoder's global buffer. */
@androidx.annotation.VisibleForTesting
object NativeAcEncoder {
    private const val TAG = "NativeAcEncoder"
    private const val LIBRARY_NAME = "rimoat_encoder"

    @Volatile
    @androidx.annotation.VisibleForTesting
    var lastLoadDiagnostic: String? = null
        private set

    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary(LIBRARY_NAME)
            val supported = supportedAbi()
            if (!supported) {
                recordWarning(
                    "Loaded lib$LIBRARY_NAME.so on unsupported ABI (${abiSummary()}); falling back to offline AC state table"
                )
            }
            supported
        } catch (e: UnsatisfiedLinkError) {
            recordWarning(
                "Failed to load lib$LIBRARY_NAME.so (${abiSummary()}): ${e.message ?: e::class.java.simpleName}; falling back to offline AC state table",
                e
            )
            false
        } catch (e: SecurityException) {
            recordWarning(
                "Blocked loading lib$LIBRARY_NAME.so (${abiSummary()}): ${e.message ?: e::class.java.simpleName}; falling back to offline AC state table",
                e
            )
            false
        }
    }
    val available: Boolean get() = loaded
    private external fun supportedAbi(): Boolean

    private external fun encodeFrame(protocol: Int, key: Int, counter: Int, timer: Int, state: ByteArray): IntArray?

    private fun abiSummary(): String {
        val abis = runCatching { Build.SUPPORTED_ABIS?.joinToString(",") }.getOrNull().orEmpty()
        return if (abis.isNotBlank()) "abis=$abis" else "arch=${System.getProperty("os.arch").orEmpty()}"
    }

    private fun recordWarning(message: String, cause: Throwable? = null) {
        lastLoadDiagnostic = message
        try {
            if (cause != null) {
                Log.w(TAG, message, cause)
            } else {
                Log.w(TAG, message)
            }
        } catch (_: Throwable) {
            // Pure JVM unit tests without Robolectric do not mock android.util.Log.
        }
    }

    fun encode(protocol: Int, settings: AcSettings, action: AcAction, counter: Int = settings.counter): IrSignal.Raw? {
        check(available) { AppStrings.get(R.string.msg_ac_encoder_unavailable) }
        val original = encodeFrame(protocol, action.keyType, counter, settings.timerMinutes, settings.nativeState()) ?: return null
        val frame = if (protocol == 670 && action == AcAction.TIMER)
            SkyworthTimer670.restoreHours(original, settings.timerMinutes) else original
        return IrSignal.Raw(frame[0], frame.copyOfRange(1, frame.size))
    }
}
