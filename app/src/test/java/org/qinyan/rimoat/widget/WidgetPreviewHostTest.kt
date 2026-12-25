package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.database.DataSetObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.ErrorCollector
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowViewGroup
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], qualifiers = "en-mdpi", application = Application::class,
    shadows = [WidgetPreviewHostTest.FrameworkWidgetHostShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetPreviewHostTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()

    // Exercise framework asynchronous inflation instead of the simplified host shadow.
    @Implements(AppWidgetHostView::class)
    class FrameworkWidgetHostShadow : ShadowViewGroup()

    @Test fun boundProviderRendersAsyncConfigurationPreview() = runBlocking {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(org.qinyan.rimoat.R.style.Theme_IrRemote)
        controller.setup()
        try {
            val activity = controller.get()
            val provider = ComponentName(activity, RemotePanelWidgetReceiver::class.java)
            val info = AppWidgetProviderInfo().apply { this.provider = provider }
            ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
                packageName = activity.packageName
                name = provider.className
                applicationInfo = activity.applicationInfo
            })
            val pending = ArrayDeque<Runnable>()
            val sanitizedRoots = mutableListOf<View>()
            val host = createConfigurationPreviewHost(activity, 7, info, pending::addLast, sanitizedRoots::add)
            assertEquals(7, host.appWidgetId)
            assertSame(info, host.appWidgetInfo)
            assertNotNull(LayoutInflater.from(activity).factory2)
            assertNull(LayoutInflater.from(host.context).factory2)
            activity.setContentView(host)
            val profile = RemoteProfile("remote", "Preview TV", buttons = listOf(
                RemoteButton("power", "Power", iconName = "power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))))
            val configuration = WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(WidgetShortcut(profile.id, "power")))
            val snapshot = WidgetSnapshot(loaded = true, localeTags = "en", profiles = listOf(profile),
                commands = mapOf(profile.id to WidgetCommands.choices(profile)))
            val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity),
                configuration, snapshot, DpSize(250.dp, 160.dp))
            host.updateAppWidget(views)
            assertFalse(pending.isEmpty())
            while (pending.isNotEmpty()) pending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 250, 160)
            fun texts(view: View): List<String> = when (view) {
                is TextView -> listOf(view.text.toString())
                is android.view.ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
                else -> emptyList()
            }
            assertTrue(texts(host).contains(profile.name))
            assertEquals("Initial async inflation sanitizes the applied subtree once", 1, sanitizedRoots.size)
            assertPreviewActionsAreInert(host, activity)
            if (android.os.Build.VERSION.SDK_INT == 31) {
                host.captureRoboImage("src/test/screenshots/widget_preview_host_api31.webp",
                    roborazziOptions = RoborazziOptions(recordOptions =
                        RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())))
            }

            // Repeated pre-draw, scroll, draw, touch, and identical layout passes on a stable
            // preview must not re-scan the subtree.
            val scansBeforeStableFrames = sanitizedRoots.size
            triggerStableFrames(host, 250, 160)
            assertEquals("Stable frames do not re-scan the preview", scansBeforeStableFrames, sanitizedRoots.size)

            // Updating with the same layout triggers RemoteViews in-place reapply, which skips
            // prepareView() and onViewAdded() and must still sanitize once on completion.
            val updatedProfile = profile.copy(name = "Updated TV", updatedAt = 2L)
            val updatedSnapshot = snapshot.copy(
                profiles = listOf(updatedProfile),
                commands = mapOf(updatedProfile.id to WidgetCommands.choices(updatedProfile))
            )
            val updatedViews = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity),
                configuration, updatedSnapshot, DpSize(250.dp, 160.dp))
            host.updateAppWidget(updatedViews)
            assertFalse("Content update also applies asynchronously", pending.isEmpty())
            while (pending.isNotEmpty()) pending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 250, 160)
            assertTrue("Updated Glance content is rendered", texts(host).contains(updatedProfile.name))
            assertEquals("In-place reapply sanitizes the host once", scansBeforeStableFrames + 1, sanitizedRoots.size)
            assertPreviewActionsAreInert(host, activity)

            val scansAfterUpdate = sanitizedRoots.size
            triggerStableFrames(host, 250, 160)
            assertEquals("Stable frames after update do not re-scan", scansAfterUpdate, sanitizedRoots.size)
        } finally { controller.pause().stop().destroy() }
    }

    // API 31 uses Glance's service-backed collection path; this exercises its in-memory adapter.
    @Test
    @Config(sdk = [35])
    fun overflowingPreviewScrollsWithoutLaunchingActivitiesOrSendingCommands() = runBlocking {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(org.qinyan.rimoat.R.style.Theme_IrRemote)
        controller.setup()
        try {
            val activity = controller.get()
            val provider = ComponentName(activity, RemotePanelWidgetReceiver::class.java)
            val info = AppWidgetProviderInfo().apply { this.provider = provider }
            ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
                packageName = activity.packageName
                name = provider.className
                applicationInfo = activity.applicationInfo
            })
            val pending = ArrayDeque<Runnable>()
            var scanCount = 0
            val host = createConfigurationPreviewHost(activity, 8, info, pending::addLast) { scanCount++ }
            activity.setContentView(host)
            val profiles = (1..6).map { index ->
                RemoteProfile("remote_$index", "Remote $index", buttons = listOf(
                    RemoteButton("power", "Power", iconName = "power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))))
            }
            val configuration = WidgetConfiguration(WidgetKind.PANEL,
                shortcuts = profiles.map { WidgetShortcut(it.id, "power") }, arrangement = WidgetArrangement.LIST)
            val snapshot = WidgetSnapshot(loaded = true, localeTags = "en", profiles = profiles,
                commands = profiles.associate { it.id to WidgetCommands.choices(it) })
            val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity),
                configuration, snapshot, DpSize(280.dp, 240.dp))
            host.updateAppWidget(views)
            assertFalse("The real host inflates the preview asynchronously", pending.isEmpty())
            while (pending.isNotEmpty()) pending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 280, 240)
            val list = descendants(host).filterIsInstance<ListView>().single()
            val adapterBeforeUpdate = list.adapter
            assertEquals("All configured rows remain in the preview adapter", profiles.size, list.count)
            assertTrue("The preview retains native list scrolling", list.canScrollVertically(1))
            assertEquals(0, list.firstVisiblePosition)
            assertFalse("The last row starts outside the viewport", visibleTexts(host).contains(profiles.last().name))
            assertPreviewActionsAreInert(host, activity)
            val scansBeforeStableFrames = scanCount
            triggerStableFrames(host, 280, 240)
            assertEquals("Stable list frames do not re-scan the preview", scansBeforeStableFrames, scanCount)
            val imageOptions = RoborazziOptions(recordOptions =
                RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
            host.captureRoboImage("src/test/screenshots/widget_preview_scroll_before_api${android.os.Build.VERSION.SDK_INT}.webp",
                roborazziOptions = imageOptions)

            list.scrollListBy(list.height * 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("The list moved away from the first row", list.firstVisiblePosition > 0)
            assertEquals("The final configured row can be reached", profiles.lastIndex, list.lastVisiblePosition)
            assertTrue("The final row name is visible", visibleTexts(host).contains(profiles.last().name))
            assertFalse("The preview reached the end of the list", list.canScrollVertically(1))
            assertTrue("Scrolling in new rows triggers targeted cleanup", scanCount > scansBeforeStableFrames)
            val lastName = descendants(host).filterIsInstance<TextView>().single { it.text.toString() == profiles.last().name }
            val visible = Rect()
            assertTrue(lastName.getGlobalVisibleRect(visible))
            assertEquals("The final row text is fully visible", lastName.height, visible.height())
            val application = shadowOf(activity.application)
            val broadcastsBefore = application.broadcastIntents.size
            val hostLocation = IntArray(2).also(host::getLocationOnScreen)
            val labelLocation = IntArray(2).also(lastName::getLocationOnScreen)
            val x = labelLocation[0] - hostLocation[0] + lastName.width / 2f
            val y = labelLocation[1] - hostLocation[1] + lastName.height / 2f
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
            val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0)
            try {
                host.dispatchTouchEvent(down)
                host.dispatchTouchEvent(up)
            } finally {
                down.recycle()
                up.recycle()
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Preview touch never launches an activity", application.nextStartedActivity)
            assertEquals("Preview touch never broadcasts a command", broadcastsBefore, application.broadcastIntents.size)

            // Exercise newly rebound rows again without relying on touch to clear their actions.
            val scansBeforeRebind = scanCount
            list.scrollListBy(-list.height * 2)
            list.scrollListBy(list.height * 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Scrolling back re-sanitizes rebound rows", scanCount > scansBeforeRebind)
            assertTrue("The last row remains reachable after rebinding", visibleTexts(host).contains(profiles.last().name))
            val scansBeforePreDraw = scanCount
            triggerStableFrames(host, 280, 240)
            assertEquals("Stable frames after scrolling do not re-scan", scansBeforePreDraw, scanCount)
            host.captureRoboImage("src/test/screenshots/widget_preview_scroll_after_api${android.os.Build.VERSION.SDK_INT}.webp",
                roborazziOptions = imageOptions)
            assertPreviewActionsAreInert(host, activity)

            // Updating the collection through in-place reapply triggers RemoteCollectionItemsAdapter
            // setData()/notifyDataSetChanged() and rebinds visible rows on the next layout pass.
            val updatedProfiles = profiles.mapIndexed { index, profile ->
                profile.copy(name = "Updated ${index + 1}", updatedAt = 2L)
            }
            val updatedSnapshot = snapshot.copy(
                profiles = updatedProfiles,
                commands = updatedProfiles.associate { it.id to WidgetCommands.choices(it) }
            )
            val updatedViews = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity),
                configuration, updatedSnapshot, DpSize(280.dp, 240.dp))
            val scansBeforeUpdate = scanCount
            host.updateAppWidget(updatedViews)
            assertFalse("List update applies asynchronously", pending.isEmpty())
            while (pending.isNotEmpty()) pending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            host.measure(View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 280, 240)
            shadowOf(Looper.getMainLooper()).idle()
            val updatedList = descendants(host).filterIsInstance<ListView>().single()
            assertSame("In-place reapply preserves the ListView instance", list, updatedList)
            assertSame("In-place reapply updates the existing RemoteCollectionItemsAdapter", adapterBeforeUpdate, updatedList.adapter)
            assertTrue("Updated list triggers cleanup after reapply and row rebind", scanCount > scansBeforeUpdate)
            assertTrue("Updated content is visible after row rebind", visibleTexts(host).contains(updatedProfiles.first().name))
            assertPreviewActionsAreInert(host, activity)
            updatedList.scrollListBy(updatedList.height * 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("The updated final row can be reached", updatedProfiles.lastIndex, updatedList.lastVisiblePosition)
            assertTrue("The updated final row name is visible", visibleTexts(host).contains(updatedProfiles.last().name))
            assertPreviewActionsAreInert(host, activity)
            val scansAfterUpdate = scanCount
            triggerStableFrames(host, 280, 240)
            assertEquals("Stable frames after list update do not re-scan", scansAfterUpdate, scanCount)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(sdk = [35])
    fun replacingPreviewHostStopsCallbacksAndScansOnOldHost() = runBlocking {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(org.qinyan.rimoat.R.style.Theme_IrRemote)
        controller.setup()
        try {
            val activity = controller.get()
            val container = FrameLayout(activity)
            activity.setContentView(container)
            val provider = ComponentName(activity, RemotePanelWidgetReceiver::class.java)
            val info = AppWidgetProviderInfo().apply { this.provider = provider }
            ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
                packageName = activity.packageName
                name = provider.className
                applicationInfo = activity.applicationInfo
            })
            val profile = RemoteProfile("remote", "Preview TV", buttons = listOf(
                RemoteButton("power", "Power", iconName = "power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))))
            val configuration = WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(WidgetShortcut(profile.id, "power")))
            val snapshot = WidgetSnapshot(loaded = true, localeTags = "en", profiles = listOf(profile),
                commands = mapOf(profile.id to WidgetCommands.choices(profile)))
            val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity),
                configuration, snapshot, DpSize(250.dp, 160.dp))

            val oldPending = ArrayDeque<Runnable>()
            var oldScans = 0
            val oldHost = createConfigurationPreviewHost(activity, 9, info, oldPending::addLast) { oldScans++ }
            container.addView(oldHost, ViewGroup.LayoutParams(250, 160))
            oldHost.updateAppWidget(views)
            while (oldPending.isNotEmpty()) oldPending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            oldHost.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            oldHost.layout(0, 0, 250, 160)
            assertTrue(oldScans > 0)
            assertPreviewActionsAreInert(oldHost, activity)

            // Re-arm a probe inside the detached host; any leaked window listener would clear it.
            val probe = View(activity).apply {
                setOnClickListener { }
                isClickable = true
                isLongClickable = true
                isSoundEffectsEnabled = true
            }
            oldHost.addView(probe)
            val oldScansBeforeReplace = oldScans
            container.removeView(oldHost)
            probe.setOnClickListener { }
            probe.isClickable = true
            probe.isLongClickable = true
            probe.isSoundEffectsEnabled = true

            val newPending = ArrayDeque<Runnable>()
            var newScans = 0
            val newHost = createConfigurationPreviewHost(activity, 9, info, newPending::addLast) { newScans++ }
            container.addView(newHost, ViewGroup.LayoutParams(250, 160))
            newHost.updateAppWidget(views)
            while (newPending.isNotEmpty()) newPending.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
            newHost.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            newHost.layout(0, 0, 250, 160)
            val newScansAfterLayout = newScans

            var windowPreDraws = 0
            var windowScrolls = 0
            val controlPreDraw = android.view.ViewTreeObserver.OnPreDrawListener {
                windowPreDraws++
                true
            }
            val controlScroll = android.view.ViewTreeObserver.OnScrollChangedListener {
                windowScrolls++
            }
            container.viewTreeObserver.addOnPreDrawListener(controlPreDraw)
            container.viewTreeObserver.addOnScrollChangedListener(controlScroll)
            try {
                repeat(5) {
                    container.viewTreeObserver.dispatchOnPreDraw()
                    dispatchScrollChanged(container.viewTreeObserver)
                }
            } finally {
                container.viewTreeObserver.removeOnPreDrawListener(controlPreDraw)
                container.viewTreeObserver.removeOnScrollChangedListener(controlScroll)
            }
            assertEquals("Control pre-draw listener ran", 5, windowPreDraws)
            assertEquals("Control scroll listener ran", 5, windowScrolls)
            triggerStableFrames(newHost, 250, 160)

            assertEquals("Detached old host is never scanned again", oldScansBeforeReplace, oldScans)
            assertTrue("No leaked window callback clears click listener on old host", probe.hasOnClickListeners())
            assertTrue("No leaked window callback clears clickable on old host", probe.isClickable)
            assertTrue("No leaked window callback clears long-clickable on old host", probe.isLongClickable)
            assertTrue("No leaked window callback clears sound effects on old host", probe.isSoundEffectsEnabled)
            assertEquals("Current host does not re-scan on stable window callbacks", newScansAfterLayout, newScans)
            assertPreviewActionsAreInert(newHost, activity)

            // Re-attaching the same host must not duplicate window callbacks or trigger frame scans.
            container.removeView(newHost)
            container.addView(newHost, ViewGroup.LayoutParams(250, 160))
            newHost.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            newHost.layout(0, 0, 250, 160)
            val scansAfterReattach = newScans
            repeat(5) {
                container.viewTreeObserver.dispatchOnPreDraw()
                dispatchScrollChanged(container.viewTreeObserver)
            }
            triggerStableFrames(newHost, 250, 160)
            assertEquals("Re-attached host does not scan on stable frames", scansAfterReattach, newScans)
            assertPreviewActionsAreInert(newHost, activity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    @Config(sdk = [35])
    fun reusedListRowRebindClearsRestoredActionsAndKeepsSingleObserverOnReattach() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(org.qinyan.rimoat.R.style.Theme_IrRemote)
        controller.setup()
        try {
            val activity = controller.get()
            val container = FrameLayout(activity)
            activity.setContentView(container)
            val provider = ComponentName(activity, RemotePanelWidgetReceiver::class.java)
            val info = AppWidgetProviderInfo().apply { this.provider = provider }
            ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
                packageName = activity.packageName
                name = provider.className
                applicationInfo = activity.applicationInfo
            })
            var scans = 0
            val host = createConfigurationPreviewHost(activity, 10, info) { scans++ }
            container.addView(host, ViewGroup.LayoutParams(240, 200))

            var activeObservers = 0
            var totalUnregistrations = 0
            var previewRegistrations = 0
            val previewObservers = mutableSetOf<DataSetObserver>()
            var labelPrefix = "Row"
            var clickInvocations = 0
            var longClickInvocations = 0
            var reusedConvertViews = 0
            val adapter = object : BaseAdapter() {
                override fun getCount(): Int = 12
                override fun getItem(position: Int): String = "$labelPrefix $position"
                override fun getItemId(position: Int): Long = position.toLong()
                override fun registerDataSetObserver(observer: DataSetObserver) {
                    super.registerDataSetObserver(observer)
                    activeObservers++
                    if (!observer.javaClass.name.startsWith("android.widget.")) {
                        previewObservers.add(observer)
                        previewRegistrations++
                    }
                }
                override fun unregisterDataSetObserver(observer: DataSetObserver) {
                    super.unregisterDataSetObserver(observer)
                    activeObservers--
                    totalUnregistrations++
                    previewObservers.remove(observer)
                }
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    if (convertView != null) reusedConvertViews++
                    val row = (convertView as? TextView) ?: TextView(parent.context).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 60)
                    }
                    row.text = getItem(position)
                    // Simulate RemoteViews re-installing listeners and sound effects on every rebind.
                    row.setOnClickListener { clickInvocations++ }
                    row.setOnLongClickListener {
                        longClickInvocations++
                        true
                    }
                    row.isClickable = true
                    row.isLongClickable = true
                    row.isSoundEffectsEnabled = true
                    return row
                }
            }
            val list = ListView(activity).apply {
                onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> clickInvocations++ }
                onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, _, _ ->
                    longClickInvocations++
                    true
                }
                this.adapter = adapter
            }
            val observersBeforeHost = activeObservers
            host.addView(list, ViewGroup.LayoutParams(240, 200))
            assertEquals("Host adds exactly one observer alongside ListView", observersBeforeHost + 1, activeObservers)
            assertEquals("Exactly one preview observer registration initially", 1, previewRegistrations)
            assertEquals("Exactly one preview observer is registered", 1, previewObservers.size)

            host.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 240, 200)
            assertPreviewActionsAreInert(host, activity)
            val scansAfterLayout = scans
            triggerStableFrames(host, 240, 200)
            assertEquals("Stable list frames do not re-scan", scansAfterLayout, scans)

            // Scroll far enough to recycle rows and re-install actions on reused convertViews.
            list.scrollListBy(400)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("List scrolled to later rows", list.firstVisiblePosition > 0)
            assertTrue("Scrolling reused convertView rows", reusedConvertViews > 0)
            assertTrue("Scrolling triggered targeted cleanup", scans > scansAfterLayout)
            assertPreviewActionsAreInert(host, activity)

            // Trigger an in-place notifyDataSetChanged() rebind without changing scroll position.
            labelPrefix = "Rebound"
            adapter.notifyDataSetChanged()
            host.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 240, 200)
            assertTrue("Visible row reflects updated data", visibleTexts(host).any { it.startsWith("Rebound ") })
            assertPreviewActionsAreInert(host, activity)

            // Detaching and re-attaching the same host must cleanly unregister and re-register once.
            val unregistrationsBeforeDetach = totalUnregistrations
            val previewRegistrationsBeforeReattach = previewRegistrations
            container.removeView(host)
            assertEquals("Preview observer is unregistered when detached", 0, previewObservers.size)
            assertTrue("Detach unregistered the observer", totalUnregistrations > unregistrationsBeforeDetach)
            container.addView(host, ViewGroup.LayoutParams(240, 200))
            assertEquals("Exactly one preview observer is active after re-attach", 1, previewObservers.size)
            assertEquals("Re-attach registers exactly one preview observer", previewRegistrationsBeforeReattach + 1, previewRegistrations)

            labelPrefix = "AfterReattach"
            adapter.notifyDataSetChanged()
            host.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 240, 200)
            assertTrue(visibleTexts(host).any { it.startsWith("AfterReattach ") })
            assertPreviewActionsAreInert(host, activity)
            assertEquals("No click action ever fired", 0, clickInvocations)
            assertEquals("No long-click action ever fired", 0, longClickInvocations)
        } finally { controller.pause().stop().destroy() }
    }

    private fun dispatchScrollChanged(observer: android.view.ViewTreeObserver) {
        ReflectionHelpers.callInstanceMethod<Unit>(observer, "dispatchOnScrollChanged")
    }

    private fun triggerStableFrames(host: ViewGroup, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            repeat(5) {
                host.viewTreeObserver.dispatchOnPreDraw()
                dispatchScrollChanged(host.viewTreeObserver)
                host.draw(canvas)
                val now = SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, width / 2f, height / 2f, 0)
                val move = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, width / 2f, height / 2f, 0)
                val up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, width / 2f, height / 2f, 0)
                try {
                    host.dispatchTouchEvent(down)
                    host.dispatchTouchEvent(move)
                    host.dispatchTouchEvent(up)
                } finally {
                    down.recycle()
                    move.recycle()
                    up.recycle()
                }
                host.layout(0, 0, width, height)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertPreviewActionsAreInert(host: ViewGroup, activity: AppCompatActivity) {
        val application = shadowOf(activity.application)
        val broadcastsBefore = application.broadcastIntents.size
        assertNull(application.nextStartedActivity)
        for (view in descendants(host).filter { it.getGlobalVisibleRect(Rect()) }) {
            assertFalse("Preview views do not play click sounds", view.isSoundEffectsEnabled)
            assertFalse("Preview views do not handle clicks", view.performClick())
            if (view is AdapterView<*>) {
                assertNull("Preview rows have no click action", view.onItemClickListener)
                assertNull("Preview rows have no long-click action", view.onItemLongClickListener)
                if (view.childCount > 0) {
                    val position = view.firstVisiblePosition
                    assertFalse(view.performItemClick(view.getChildAt(0), position, view.getItemIdAtPosition(position)))
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("Preview interactions never launch an activity", application.nextStartedActivity)
        assertEquals("Preview interactions never broadcast a command", broadcastsBefore, application.broadcastIntents.size)
    }

    private fun visibleTexts(root: View): List<String> = descendants(root).filterIsInstance<TextView>()
        .filter { it.getGlobalVisibleRect(Rect()) }.map { it.text.toString() }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test
    @Config(sdk = [35])
    fun stalledPreviewComposeTimesOutReleasesLockAndClearsInFlight() = runBlocking {
        val stalled = CompletableDeferred<android.widget.RemoteViews>()
        val first = WidgetPreviewComposer.request("stalled_key_test", timeoutMs = 40L) {
            stalled.await()
        }
        val failure = runCatching { withTimeout(2_000L) { first.await() } }.exceptionOrNull()
        assertTrue("Stalled compose must time out rather than hanging forever", failure is TimeoutCancellationException)

        val recovered = WidgetPreviewComposer.request("recovered_key_test", timeoutMs = 1_000L) {
            android.widget.RemoteViews(RuntimeEnvironment.getApplication().packageName, org.qinyan.rimoat.widgets.R.layout.widget_error)
        }
        assertNotNull(withTimeout(2_000L) { recovered.await() })

        val retriedSameKey = WidgetPreviewComposer.request("stalled_key_test", timeoutMs = 1_000L) {
            android.widget.RemoteViews(RuntimeEnvironment.getApplication().packageName, org.qinyan.rimoat.widgets.R.layout.widget_error)
        }
        assertNotNull(withTimeout(2_000L) { retriedSameKey.await() })
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h560dp-port-mdpi")
    @OptIn(ExperimentalRoborazziApi::class)
    fun failedConfigurationPreviewDisplaysRetryInLight() = checkFailedPreview(false)

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h560dp-port-night-mdpi")
    fun failedConfigurationPreviewDisplaysRetryInDarkLargeText() = checkFailedPreview(true)

    private fun checkFailedPreview(dark: Boolean) {
        RuntimeEnvironment.setFontScale(if (dark) 2f else 1f)
        assertEquals(if (dark) 2f else 1f, RuntimeEnvironment.getApplication().resources.configuration.fontScale, 0f)
        val imageOptions = RoborazziOptions(recordOptions =
            RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
        val context = RuntimeEnvironment.getApplication()
        val unavailable = context.getString(R.string.widget_preview_unavailable)
        val retryLabel = context.getString(R.string.screen_retry)
        var retried = 0
        val previewState = WidgetPreview(DpSize(128.dp, 64.dp), views = null, failed = true, onRetry = { retried++ })

        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = false, pureBlackBackground = dark) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.width(288.dp)) {
                        ConfigurationPreview(-1, previewState)
                    }
                }
            }
        }
        composeRule.onNodeWithText(unavailable).assertIsDisplayed()
        composeRule.onNodeWithText(retryLabel).assertIsDisplayed()
        screenshotDifferences.collectScreenshotDifference {
            val filename = if (dark) "widget_preview_failed_dark_large_text" else "widget_preview_failed_light"
            composeRule.onRoot().captureRoboImage("src/test/screenshots/$filename.webp", roborazziOptions = imageOptions)
        }
        composeRule.onNodeWithText(retryLabel).performClick()
        assertEquals(1, retried)

    }

    @Test
    @Config(sdk = [35])
    fun previewCacheKeyTracksVersionsReceiptsAndCollidingConfigurationHashes() {
        val device = android.content.res.Configuration(RuntimeEnvironment.getApplication().resources.configuration)
        val size = DpSize(128.dp, 64.dp)
        val profile = RemoteProfile("remote", "TV", updatedAt = 1L)
        val configuration = WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(WidgetShortcut(profile.id, "Aa")))
        val snapshot = WidgetSnapshot(loaded = true, profiles = listOf(profile))
        fun key(config: WidgetConfiguration = configuration, state: WidgetSnapshot = snapshot) =
            configurationPreviewKey(config, state, size, device)
        val colliding = configuration.copy(shortcuts = listOf(WidgetShortcut(profile.id, "BB")))
        assertEquals(configuration.hashCode(), colliding.hashCode())
        assertNotEquals(key(), key(colliding))
        assertEquals(key(), key(state = snapshot.copy(configurations = mapOf(123 to colliding))))
        assertNotEquals(key(), key(state = snapshot.copy(profiles = listOf(profile.copy(updatedAt = 2L)))))
        val receipt = org.qinyan.rimoat.data.RemoteCommandRecord(sentAt = 10L, buttonId = "Aa")
        assertNotEquals(key(state = snapshot.copy(records = mapOf(profile.id to receipt))),
            key(state = snapshot.copy(records = mapOf(profile.id to receipt.copy(buttonId = "BB")))))
        val before = key()
        device.fontScale = 2f
        assertNotEquals(before, key())
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-w320dp-h560dp-port-mdpi")
    fun eachFallbackPreviewCanRetryAfterProviderMetadataAppears() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val manager = android.appwidget.AppWidgetManager.getInstance(app)
        val managerShadow = shadowOf(manager)
        val profile = RemoteProfile("remote", "Preview television", updatedAt = 1L, buttons = listOf(
            RemoteButton("power", "Power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))))
        val snapshot = WidgetSnapshot(loaded = true, localeTags = "en", profiles = listOf(profile),
            commands = mapOf(profile.id to WidgetCommands.choices(profile)))
        val imageOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
        var currentId by androidx.compose.runtime.mutableIntStateOf(101)
        var currentKind by mutableStateOf(WidgetKind.SINGLE)
        var preview by mutableStateOf(WidgetPreview(DpSize(152.dp, 168.dp), null))
        var rootView: View? = null
        composeRule.setContent {
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect { rootView = view.rootView }
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface { Box(Modifier.width(288.dp)) { ConfigurationPreview(currentId, preview, currentKind) } }
            }
        }
        for ((index, kind) in WidgetKind.entries.withIndex()) {
            val id = 101 + index
            val entry = WidgetPickerPreviews.primaryEntries.first { it.kind == kind }
            val provider = ComponentName(app, entry.receiver)
            val info = AppWidgetProviderInfo().apply { this.provider = provider }
            ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
                packageName = app.packageName; name = provider.className; applicationInfo = app.applicationInfo
            })
            managerShadow.addInstalledProvider(info)
            val config = WidgetConfiguration(kind, profile.id, listOf(WidgetShortcut(profile.id, "power")))
            val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(app), config, snapshot, DpSize(152.dp, 168.dp))
            var retries = 0
            composeRule.runOnIdle {
            currentId = id
            currentKind = kind
            preview = WidgetPreview(DpSize(152.dp, 168.dp), views, onRetry = {
                retries++
                managerShadow.bindAppWidgetId(id, provider)
                preview = preview.copy(views = views)
            })
            }
            composeRule.onNodeWithText(app.getString(R.string.screen_retry)).assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage("src/test/screenshots/widget_preview_${kind.name.lowercase()}_fallback.webp", roborazziOptions = imageOptions)
            }
            composeRule.onNodeWithText(app.getString(R.string.screen_retry)).performClick()
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodes(androidx.compose.ui.test.hasText(app.getString(R.string.screen_retry))).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(1, retries)
            composeRule.onNodeWithText(app.getString(R.string.widget_preview_unavailable)).assertDoesNotExist()
            // Host inflation runs asynchronously; wait for the actual Glance title to appear.
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                rootView?.let { root -> descendants(root).filterIsInstance<TextView>().any { it.text.toString() == profile.name } } == true
            }
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage("src/test/screenshots/widget_preview_${kind.name.lowercase()}_recovered.webp", roborazziOptions = imageOptions)
            }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "en-rUS-mdpi")
    fun singleRowPreviewRendersTheResponsiveBucketBeforeAndAfterResize() = runBlocking {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val profile = RemoteProfile("remote", "Living room television", updatedAt = 1L, buttons = listOf(
                RemoteButton("input", "Input", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 560))))
            val config = WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(WidgetShortcut(profile.id, "input")))
            val snapshot = WidgetSnapshot(loaded = true, localeTags = "en", profiles = listOf(profile),
                commands = mapOf(profile.id to WidgetCommands.choices(profile)))
            for ((name, width) in listOf("narrow" to 250, "wide" to 300)) {
                val size = previewCanvasSize(DpSize(width.dp, 90.dp))
                assertEquals(if (width < 280) 128f else 280f, size.width.value)
                assertEquals(64f, size.height.value)
                val parent = android.widget.FrameLayout(activity)
                activity.setContentView(parent, ViewGroup.LayoutParams(size.width.value.toInt(), 64))
                val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(activity), config, snapshot, size)
                parent.addView(views.apply(activity, parent))
                parent.measure(View.MeasureSpec.makeMeasureSpec(size.width.value.toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY))
                parent.layout(0, 0, size.width.value.toInt(), 64)
                assertTrue(descendants(parent).filterIsInstance<TextView>().any { it.text.toString() == profile.name })
                screenshotDifferences.collectScreenshotDifference {
                    parent.captureRoboImage("src/test/screenshots/widget_configuration_single_row_$name.webp",
                        roborazziOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())))
                }
                assertEquals(size.width.value.toInt(), parent.width)
                assertEquals(64, parent.height)
            }
        } finally { controller.pause().stop().destroy() }
    }
}
