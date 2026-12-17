package org.qinyan.rimoat.hardware

import android.app.Activity
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.hardware.learning.UsbDeviceReceiver

/**
 * Transparent activity that declares USB_DEVICE_ATTACHED so Android offers the
 * persistent "Always allow" USB permission option, then refreshes hardware state
 * and finishes immediately without interrupting the current screen.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleAttachIntent(intent)
        finishWithoutAnimation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAttachIntent(intent)
        finishWithoutAnimation()
    }

    private fun handleAttachIntent(intent: Intent?) {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        Log.i(TAG, "USB device attached")
        UsbDeviceReceiver.notifyDeviceEvent()
        val app = application as? IrRemoteApplication ?: return
        try {
            val scope = app.graph.get<CoroutineScope>()
            val transmitterManager = app.graph.get<IrTransmitterManager>()
            scope.launch {
                transmitterManager.refreshHardware()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to refresh transmitter hardware on USB attach", t)
        }
    }

    private fun finishWithoutAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private companion object {
        const val TAG = "UsbAttachActivity"
    }
}
