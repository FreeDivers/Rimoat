package org.qinyan.rimoat.hardware.serial

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.qinyan.rimoat.hardware.UsbSessionAccess
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

internal interface CloseableSerialPort {
    val io: SerialPortIo
    fun closeQuietly()
}

internal class DriverSerialPort(
    private val port: UsbSerialPort,
    private val connection: UsbDeviceConnection
) : CloseableSerialPort {
    private val closed = AtomicBoolean(false)

    override val io: SerialPortIo = object : SerialPortIo {
        override fun write(data: ByteArray, timeoutMs: Int) = port.write(data, timeoutMs)
        override fun read(buffer: ByteArray, timeoutMs: Int) = port.read(buffer, timeoutMs)
    }

    override fun closeQuietly() {
        if (!closed.compareAndSet(false, true)) return
        try {
            port.close()
        } catch (_: Throwable) {
        } finally {
            try {
                connection.close()
            } catch (_: Throwable) {
            }
        }
    }
}

internal fun interface SerialPortOpener {
    fun open(usb: UsbManager, device: UsbDevice, settings: SerialIrSettings): CloseableSerialPort

    companion object {
        val default = SerialPortOpener { usb, device, settings ->
            val driver = UsbUartProtocol.probe(device)
                ?: error(AppStrings.get(R.string.msg_usb_serial_chip_unsupported))
            val port = driver.ports.getOrNull(settings.portIndex)
                ?: error(AppStrings.get(R.string.msg_usb_serial_missing))
            val connection = usb.openDevice(device)
                ?: error(AppStrings.get(R.string.msg_usb_serial_open_failed))
            var opened = false
            try {
                port.open(connection)
                opened = true
                port.setParameters(
                    settings.baudRate,
                    8,
                    UsbSerialPort.STOPBITS_1,
                    UsbSerialPort.PARITY_NONE
                )
                port.flowControl = UsbSerialPort.FlowControl.NONE
                DriverSerialPort(port, connection)
            } catch (t: Throwable) {
                if (opened) {
                    try {
                        port.close()
                    } catch (_: Throwable) {
                    }
                }
                try {
                    connection.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }
    }
}

/** Typed error thrown when another USB serial IR learning session already holds the port lock. */
internal class UsbBusyException(
    message: String = AppStrings.get(R.string.msg_usb_busy)
) : IllegalStateException(message)

/**
 * Coordinates port-level mutual exclusion and settings change notifications between
 * [UsbSerialTransmitter] and USB serial IR learning sessions.
 */
internal object SerialPortCoordinator {
    private val ioMutex = Mutex()
    private val learningActive = AtomicBoolean(false)
    private val settingsListeners = CopyOnWriteArraySet<() -> Unit>()
    @Volatile
    private var lastSelectedPath: String? = null

    fun isLearningActive(): Boolean = learningActive.get() || UsbSessionAccess.isLearningActive()

    fun selectedPath(): String? = lastSelectedPath

    fun notifySettingsChanged(selectedPath: String?) {
        lastSelectedPath = selectedPath
        for (listener in settingsListeners) {
            try {
                listener()
            } catch (_: Throwable) {
            }
        }
    }

    fun addSettingsListener(listener: () -> Unit) {
        settingsListeners.add(listener)
    }

    fun removeSettingsListener(listener: () -> Unit) {
        settingsListeners.remove(listener)
    }

    /**
     * Evicts any idle serial transmit keep-alive session and waits for an in-flight transmit
     * transfer to finish and close its port before learning opens the same USB serial device.
     */
    suspend fun awaitTransmitIdle(deviceName: String? = null) {
        UsbSessionAccess.releaseTransmitSessions(deviceName)
        ioMutex.withLock {
            UsbSessionAccess.releaseTransmitSessions(deviceName)
        }
    }

    suspend fun <T> withTransmitLock(block: suspend () -> T): T {
        UsbSessionAccess.awaitCancelledLearning()
        if (isLearningActive()) {
            throw IllegalStateException(AppStrings.get(R.string.msg_usb_learning_active))
        }
        if (!ioMutex.tryLock()) {
            if (isLearningActive()) {
                throw IllegalStateException(AppStrings.get(R.string.msg_usb_learning_active))
            }
            ioMutex.lock()
        }
        try {
            if (isLearningActive()) {
                throw IllegalStateException(AppStrings.get(R.string.msg_usb_learning_active))
            }
            return block()
        } finally {
            ioMutex.unlock()
        }
    }

    suspend fun <T> withLearningLock(deviceName: String? = null, block: suspend () -> T): T {
        if (!learningActive.compareAndSet(false, true)) {
            throw UsbBusyException()
        }
        UsbSessionAccess.releaseTransmitSessions(deviceName)
        var locked = false
        try {
            ioMutex.lock()
            locked = true
            UsbSessionAccess.releaseTransmitSessions(deviceName)
            return block()
        } finally {
            if (locked) {
                ioMutex.unlock()
            }
            learningActive.set(false)
        }
    }
}
