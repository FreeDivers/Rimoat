package org.qinyan.rimoat

import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.result.ResultEventBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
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
            stack, application.repository, ResultEventBus(), leave, CardFlightController(application)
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
}
