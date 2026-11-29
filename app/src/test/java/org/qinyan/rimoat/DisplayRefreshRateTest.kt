package org.qinyan.rimoat

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.PowerManager
import android.view.View
import org.qinyan.rimoat.ui.DisplayRefreshRateController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35], application = Application::class)
class DisplayRefreshRateTest {
    private lateinit var host: ActivityController<Activity>
    private lateinit var controller: DisplayRefreshRateController
    private lateinit var view: View
    private val activity get() = host.get()

    @Before fun setUp() {
        host = Robolectric.buildActivity(Activity::class.java).setup()
        controller = DisplayRefreshRateController(activity)
        view = View(activity)
        controller.bind(view)
    }

    @After fun tearDown() {
        controller.stop()
        controller.bind(null)
        host.pause().stop().destroy()
    }

    private fun assertNoWindowPreference() {
        assertEquals(0f, activity.window.attributes.preferredRefreshRate, 0f)
        assertEquals(0, activity.window.attributes.preferredDisplayModeId)
    }

    private fun assertDefaultViewVote(target: View = view) {
        if (Build.VERSION.SDK_INT >= 35) {
            assertEquals(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT, target.requestedFrameRate, 0f)
        }
    }

    @Test fun foregroundIdleReleasesFixedModeAndRateRequests() {
        activity.window.attributes = activity.window.attributes.apply {
            preferredRefreshRate = 120f
            preferredDisplayModeId = 2
        }
        controller.start()
        controller.update()
        assertNoWindowPreference()
        assertDefaultViewVote()
    }

    @Test fun focusUpdatesLeaveFrameScopedComposeVotesAlone() {
        controller.start()
        if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        controller.update()
        controller.bind(view)
        assertNoWindowPreference()
        if (Build.VERSION.SDK_INT >= 35) {
            assertEquals(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH, view.requestedFrameRate, 0f)
            view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
        }
        controller.update()
        assertDefaultViewVote()
    }

    @Test fun pausingAndResumingNeverRestoreAHighRateLock() {
        controller.start()
        if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        controller.stop()
        assertNoWindowPreference()
        assertDefaultViewVote()
        controller.start()
        controller.start()
        assertNoWindowPreference()
        assertDefaultViewVote()
    }

    @Test fun powerSavingChangesKeepDisplayPolicyWithTheSystem() {
        controller.start()
        val power = Shadows.shadowOf(activity.getSystemService(PowerManager::class.java))
        for (enabled in listOf(true, false)) {
            power.setIsPowerSaveMode(enabled)
            controller.update()
            assertNoWindowPreference()
            assertDefaultViewVote()
        }
    }

    @Test fun replacingAndUnbindingTheHostReleasesItsVote() {
        controller.start()
        if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        val replacement = View(activity)
        controller.bind(replacement)
        assertDefaultViewVote(view)
        assertDefaultViewVote(replacement)
        if (Build.VERSION.SDK_INT >= 35) replacement.requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        controller.bind(null)
        assertDefaultViewVote(replacement)
        assertNoWindowPreference()
    }
}
