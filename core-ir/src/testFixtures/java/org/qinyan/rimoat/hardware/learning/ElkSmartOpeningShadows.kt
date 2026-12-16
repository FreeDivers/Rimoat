package org.qinyan.rimoat.hardware.learning

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Looper
import java.io.IOException
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

class ElkSmartOpeningAttempt(
    val claimSucceeds: Boolean = true,
    val replies: List<ByteArray> = listOf(ElkSmartProtocol.AUTHORIZE + byteArrayOf(0x70, 1)),
    val shortWrite: Boolean = false,
    val releaseFailure: IOException? = null,
    val learnPacket: ByteArray? = null,
    val authorizationReplies: List<List<ByteArray?>> = listOf(replies),
    val learnPackets: List<ByteArray> = listOfNotNull(learnPacket)
) {
    val claims = mutableListOf<Int>()
    val releases = mutableListOf<Int>()
    val writes = mutableListOf<Pair<UsbEndpoint, ByteArray>>()
    val pendingReads = ArrayDeque<ByteArray?>()
    var authorizationRequests = 0
    var onReply: () -> Unit = {}
    var closes = 0
    var transferredOnMain = false
}

@Implements(UsbManager::class)
class ElkSmartOpeningManagerShadow {
    val attempts = mutableListOf<ElkSmartOpeningAttempt>()
    val devices = hashMapOf<String, UsbDevice>()
    var openCalls = 0

    @Implementation fun getDeviceList(): HashMap<String, UsbDevice> = HashMap(devices)

    @Implementation fun hasPermission(device: UsbDevice): Boolean = devices.containsKey(device.deviceName)

    @Implementation fun openDevice(device: UsbDevice): UsbDeviceConnection? {
        val attempt = attempts.getOrNull(openCalls++) ?: return null
        return ReflectionHelpers.callConstructor(
            UsbDeviceConnection::class.java, ClassParameter.from(UsbDevice::class.java, device)
        ).also {
            Shadow.extract<ElkSmartOpeningConnectionShadow>(it).attempt = attempt
        }
    }
}

@Implements(UsbDeviceConnection::class)
class ElkSmartOpeningConnectionShadow {
    lateinit var attempt: ElkSmartOpeningAttempt

    @Implementation fun claimInterface(intf: UsbInterface, force: Boolean): Boolean {
        attempt.claims.add(intf.id)
        return attempt.claimSucceeds
    }

    @Implementation fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, length: Int, timeout: Int): Int {
        attempt.transferredOnMain = attempt.transferredOnMain || Looper.myLooper() == Looper.getMainLooper()
        if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
            val command = buffer.copyOf(length)
            attempt.writes.add(endpoint to command)
            if (attempt.shortWrite) return length - 1
            when {
                command.contentEquals(ElkSmartProtocol.AUTHORIZE) -> {
                    val request = attempt.authorizationRequests++
                    attempt.pendingReads.addAll(
                        if (request == 0) attempt.replies
                        else attempt.authorizationReplies.getOrElse(request - 1) { emptyList() }
                    )
                }
                command.contentEquals(ElkSmartProtocol.START_LEARN) -> attempt.pendingReads.addAll(attempt.learnPackets)
            }
            return length
        }
        val reply = attempt.pendingReads.removeFirstOrNull() ?: return -1
        attempt.onReply()
        reply.copyInto(buffer)
        return reply.size
    }

    @Implementation fun releaseInterface(intf: UsbInterface): Boolean {
        attempt.releases.add(intf.id)
        attempt.releaseFailure?.let { throw it }
        return true
    }

    @Implementation fun close() {
        attempt.closes++
    }
}
