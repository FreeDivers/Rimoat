package org.qinyan.rimoat.hardware.learning

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Manifest-registered broadcast receiver for USB device attachment and permission broadcasts.
 */
class UsbDeviceReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "UsbDeviceReceiver"
        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        @Volatile
        private var legacyListener: (() -> Unit)? = null

        /**
         * Single-slot legacy callback kept for source compatibility; prefer [addListener] and
         * [removeListener] so multiple USB observers do not overwrite one another.
         */
        var onDeviceEvent: (() -> Unit)?
            get() = legacyListener
            set(value) {
                legacyListener = value
            }

        fun addListener(listener: () -> Unit) {
            listeners.add(listener)
        }

        fun removeListener(listener: () -> Unit) {
            listeners.remove(listener)
        }

        fun notifyDeviceEvent() {
            val legacy = legacyListener
            if (legacy != null && legacy !in listeners) {
                invokeSafely(legacy)
            }
            for (listener in listeners) {
                invokeSafely(listener)
            }
        }

        private fun invokeSafely(listener: () -> Unit) {
            try {
                listener()
            } catch (t: Throwable) {
                Log.w(TAG, "USB device event listener failed", t)
            }
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "USB broadcast received: $action")
        notifyDeviceEvent()
    }
}
