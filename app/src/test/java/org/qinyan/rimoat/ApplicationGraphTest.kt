package org.qinyan.rimoat

import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.result.ResultEventBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.widget.WidgetRuntime
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = IrRemoteApplication::class)
class ApplicationGraphTest {
    @Test fun foregroundAndBackgroundResolveOneApplicationGraph() {
        val application = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val graph = application.graph
        val widget = application.widgetEntryPoint
        val main = graph.get<MainEntryPoint>()
        assertSame(widget.themePreferences, main.themePreferences)
        assertSame(widget.widgets, graph.get<WidgetRuntime>())
        assertSame(main.repository, graph.get<RemoteRepository>())
        assertSame(main.transmitterManager, graph.get<IrTransmitterManager>())
        val commands = graph.get<RemoteCommandExecutor>()
        assertSame(commands, graph.get<RemoteCommandExecutor>())
        assertSame(commands.journal, graph.get<RemoteCommandJournal>())
    }

    @Test fun searchHandoffIsConsumedOnceAndPoppedDestinationIsCleanedUp() {
        val application = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val stack = mutableListOf<NavKey>(AppScreen.RemoteList)
        val leave = NavigationLeaveCoordinator()
        val navigator = AppNavigator(
            stack, application.repository, ResultEventBus(), leave
        )
        val target = AppScreen.CustomRemoteWizard()
        var cleanups = 0
        leave.registerPopCleanup(target) { cleanups++ }
        navigator.armSearchNavigation()
        navigator.pushScreen(target)
        assertEquals(target, navigator.searchHandoffTarget)
        navigator.popTopScreen()
        assertNull(navigator.searchHandoffTarget)
        navigator.pushScreen(AppScreen.Settings)
        assertNull(navigator.searchHandoffTarget)
        navigator.popTopScreen()
        navigator.popTopScreen()
        assertEquals(listOf(AppScreen.RemoteList), stack)
        assertEquals(1, cleanups)
    }

    @Test fun completeRemoteCreationOpensRemoteControlDirectlyAndRunsPopCleanup() {
        val application = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val stack = mutableListOf<NavKey>(AppScreen.RemoteList)
        val leave = NavigationLeaveCoordinator()
        val navigator = AppNavigator(stack, application.repository, ResultEventBus(), leave)

        val addFlow = AppScreen.AddRemote(sessionId = "add-direct")
        var addCleanups = 0
        leave.registerPopCleanup(addFlow) { addCleanups++ }
        navigator.pushScreen(addFlow)
        val savedPaired = RemoteProfile(id = "tv_paired_1", name = "Living Room TV", category = DeviceCategory.TV)
        navigator.completeRemoteCreation(savedPaired)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.RemoteControl("tv_paired_1")), stack)
        assertEquals(1, addCleanups)

        navigator.popTopScreen()
        assertEquals(listOf(AppScreen.RemoteList), stack)

        val wizardFlow = AppScreen.CustomRemoteWizard(sessionId = "wizard-direct")
        var wizardCleanups = 0
        leave.registerPopCleanup(wizardFlow) { wizardCleanups++ }
        navigator.pushScreen(wizardFlow)
        val savedLearned = RemoteProfile(id = "fan_learned_1", name = "Study Fan", category = DeviceCategory.FAN)
        navigator.completeRemoteCreation(savedLearned)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.RemoteControl("fan_learned_1")), stack)
        assertEquals(1, wizardCleanups)

        navigator.popTopScreen()
        assertEquals(listOf(AppScreen.RemoteList), stack)
    }
}
