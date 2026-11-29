package org.qinyan.rimoat.ui

import android.app.Activity
import android.os.Build
import android.view.View

/** Leave per-frame votes to Compose and idle/power policy to the system. */
internal class DisplayRefreshRateController(private val activity: Activity) {
    private var active = false
    private var composeView: View? = null
    fun bind(view: View?) {
        if (composeView === view) return
        resetViewVote()
        composeView = view
        resetViewVote()
        update()
    }

    fun start() {
        if (active) return
        active = true
        update()
    }

    fun stop() {
        if (!active) return
        active = false
        clearWindowPreference()
        resetViewVote()
    }

    fun update() {
        if (active) clearWindowPreference()
    }

    private fun clearWindowPreference() {
        val attributes = activity.window.attributes
        if (attributes.preferredRefreshRate != 0f || attributes.preferredDisplayModeId != 0) {
            attributes.preferredRefreshRate = 0f
            attributes.preferredDisplayModeId = 0
            activity.window.attributes = attributes
        }
    }

    private fun resetViewVote() {
        if (Build.VERSION.SDK_INT >= 35) {
            composeView?.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
    }
}
