package org.qinyan.rimoat.hardware.serial

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** A driver must either write ALL bytes or throw; usb-serial-for-android supplies that contract. */
@androidx.annotation.VisibleForTesting
interface SerialPortIo {
    fun write(data: ByteArray, timeoutMs: Int)
    fun read(buffer: ByteArray, timeoutMs: Int): Int
}

@androidx.annotation.VisibleForTesting
class SerialIrSession internal constructor(
    private val port: SerialPortIo,
    private val resetSettleMs: Long,
    private val ysPostAckDelayMs: Long
) {
    constructor(port: SerialPortIo) : this(
        port = port,
        resetSettleMs = 50L,
        ysPostAckDelayMs = 120L
    )

    private companion object {
        const val CLEANUP_WRITE_TIMEOUT_MS = 200
        const val CLEANUP_SETTLE_DELAY_MS = 50L
    }

    // FTDI includes a two-byte USB status header; tiny reads fail there and may also
    // truncate coalesced CDC replies. Read whole packets, retain unused protocol bytes.
    private val pendingInput = ArrayDeque<Byte>()
    private val readBuffer = ByteArray(4096)
    private var irToyInitialized = false

    private suspend fun write(data: ByteArray) {
        currentCoroutineContext().ensureActive()
        port.write(data, 1000)
    }

    private suspend fun readExact(size: Int, timeoutMs: Int = 1500): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (offset < size && System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            while (pendingInput.isNotEmpty() && offset < size) result[offset++] = pendingInput.removeFirst()
            if (offset == size) break
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            val count = port.read(readBuffer, minOf(remainingMs, 100))
            if (count < 0 || count > readBuffer.size) throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
            if (count == 0) { delay(1); continue }
            for (i in 0 until count) pendingInput.addLast(readBuffer[i])
        }
        if (offset != size) throw IOException(AppStrings.get(R.string.msg_serial_response_timeout))
        return result
    }

    private suspend fun drain() {
        pendingInput.clear()
        repeat(4) {
            currentCoroutineContext().ensureActive()
            if (port.read(readBuffer, 10) <= 0) return
        }
        throw IOException(AppStrings.get(R.string.msg_serial_unknown_data))
    }

    private suspend fun readYsIrtmAck(timeoutMs: Int = 1500, maxUnexpectedBytes: Int = 12) {
        var unexpected = 0
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (pendingInput.isNotEmpty() || System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            while (pendingInput.isNotEmpty()) {
                if (pendingInput.removeFirst() == 0xF1.toByte()) return
                unexpected++
                if (unexpected > maxUnexpectedBytes) {
                    throw IOException(AppStrings.get(R.string.msg_ysirtm_no_ack))
                }
            }
            if (System.nanoTime() >= deadline) break
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000).coerceAtLeast(1).toInt()
            val count = port.read(readBuffer, minOf(remainingMs, 100))
            if (count < 0 || count > readBuffer.size) {
                throw IOException(AppStrings.get(R.string.msg_serial_read_failed))
            }
            if (count == 0) {
                delay(1)
                continue
            }
            for (i in 0 until count) pendingInput.addLast(readBuffer[i])
        }
        throw IOException(
            if (unexpected > 0) AppStrings.get(R.string.msg_ysirtm_no_ack)
            else AppStrings.get(R.string.msg_serial_response_timeout)
        )
    }

    suspend fun transmit(settings: SerialIrSettings, signal: IrSignal) {
        transmit(settings, signal, keepAlive = false)
    }

    internal suspend fun transmit(settings: SerialIrSettings, signal: IrSignal, keepAlive: Boolean) {
        settings.validate()
        when (settings.module) {
            SerialIrModule.YS_IRTM -> {
                val frame = UsbUartProtocol.buildYsIrtmPacket(signal, settings.moduleAddress)
                drain()
                write(frame)
                readYsIrtmAck()
                // ACK confirms command acceptance, allow the NEC waveform to finish before closing or next frame.
                if (ysPostAckDelayMs > 0L) delay(ysPostAckDelayMs)
            }
            SerialIrModule.IR_TOY -> transmitIrToy(when (signal) {
                is IrSignal.Raw -> signal
                is IrSignal.Nec -> {
                    require(signal.address in 0..65535 && signal.command in 0..255) { AppStrings.get(R.string.msg_nec_parameters_invalid) }
                    IrProtocolEncoder.encodeNec(signal)
                }
            }, keepAlive = keepAlive)
            SerialIrModule.UNCONFIGURED -> error(AppStrings.get(R.string.msg_configure_serial_first))
        }
    }

    private suspend fun resetToy() {
        write(IrToyProtocol.RESET_COMMAND)
        if (resetSettleMs > 0L) delay(resetSettleMs)
        drain()
    }

    private suspend fun samplingMode() {
        resetToy()
        write(IrToyProtocol.SAMPLING_MODE_COMMAND)
        val protocol = readExact(3).toString(Charsets.US_ASCII)
        if (protocol != "S01") {
            try { android.util.Log.w("SerialIrSession", "Unsupported IR Toy sampling protocol: $protocol") } catch (_: Throwable) {}
            throw IOException(AppStrings.get(R.string.msg_irtoy_protocol_unsupported))
        }
    }

    private suspend fun transmitIrToy(signal: IrSignal.Raw, keepAlive: Boolean) {
        val payload = IrToyProtocol.encode(signal)
        if (!irToyInitialized) {
            resetToy()
            write(byteArrayOf('v'.code.toByte()))
            val version = readExact(4).toString(Charsets.US_ASCII)
            if (!version.matches(Regex("V2[0-9]{2}")) || version.substring(2).toInt() < 22) {
                try { android.util.Log.w("SerialIrSession", "Unsupported IR Toy firmware: $version") } catch (_: Throwable) {}
                throw IOException(AppStrings.get(R.string.msg_irtoy_firmware_required))
            }
            samplingMode()
            irToyInitialized = true
        } else {
            drain()
        }
        var streaming = false
        try {
            write(IrToyProtocol.carrierCommand(signal.frequencyHz))
            streaming = true
            write(byteArrayOf(0x26, 0x25, 0x24, 0x03))
            var capacity = readExact(1)[0].toInt() and 255
            var offset = 0
            while (offset < payload.size) {
                if (capacity !in 2..62) throw IOException(AppStrings.get(R.string.msg_irtoy_buffer_invalid))
                val length = minOf(32, capacity and 0xFE, payload.size - offset)
                write(payload.copyOfRange(offset, offset + length))
                offset += length
                capacity = readExact(1, 2500)[0].toInt() and 255
            }
            val report = readExact(4, 2500)
            streaming = false
            val count = ((report[1].toInt() and 255) shl 8) or (report[2].toInt() and 255)
            if (report[0] != 't'.code.toByte() || count != payload.size || report[3] !in byteArrayOf(0x43, 0x63)) {
                try { android.util.Log.w("SerialIrSession", "Incomplete IR Toy transmit report: $count/${payload.size}, tag=${report[0]}, status=${report[3]}") } catch (_: Throwable) {}
                throw IOException(AppStrings.get(R.string.msg_irtoy_send_incomplete))
            }
            if (!keepAlive) {
                samplingMode()
            }
        } catch (failure: Exception) {
            irToyInitialized = false
            // Never replay a partially sent command. Best-effort terminator and reset only
            // under a bounded short budget (<= 450ms), including cancellation; the caller closes the driver.
            withContext(NonCancellable) {
                try {
                    var sentTerminator = true
                    if (streaming) {
                        try {
                            port.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), CLEANUP_WRITE_TIMEOUT_MS)
                            delay(CLEANUP_SETTLE_DELAY_MS)
                        } catch (cleanup: Exception) {
                            sentTerminator = false
                            failure.addSuppressed(cleanup)
                        }
                    }
                    if (sentTerminator) {
                        port.write(IrToyProtocol.RESET_COMMAND, CLEANUP_WRITE_TIMEOUT_MS)
                    }
                } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            }
            throw failure
        }
    }
}
