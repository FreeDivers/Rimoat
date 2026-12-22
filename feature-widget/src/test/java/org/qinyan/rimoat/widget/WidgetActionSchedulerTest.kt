package org.qinyan.rimoat.widget

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.hardware.TransmitterType

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetActionSchedulerTest {
    private fun action(button: String, time: Long) = WidgetAction(
        1, WidgetShortcut("tv", button), null, null, TransmitterType.MOCK, null, false, time
    )

    @Test fun deadlineFollowsOldestWaitingPressWithoutInterruptingTheSender() = runTest {
        val sent = mutableListOf<String>()
        val interrupted = mutableListOf<String>()
        val releases = List(2) { CompletableDeferred<Unit>() }
        val scheduler = WidgetActionScheduler(
            backgroundScope, { testScheduler.currentTime },
            execute = { press, queued ->
                assertEquals(sent.isNotEmpty(), queued)
                sent += press.shortcut.buttonId
                releases[sent.lastIndex].await()
                true
            },
            feedback = { press, event ->
                if (event == WidgetActionScheduler.Event.INTERRUPTED) interrupted += press.shortcut.buttonId
                false
            },
            refresh = { _, _, _ -> }
        )
        val owner = launch { scheduler.perform(action("a", testScheduler.currentTime)) }
        runCurrent()
        scheduler.perform(action("b", testScheduler.currentTime))
        advanceTimeBy(100)
        scheduler.perform(action("c", testScheduler.currentTime))
        advanceTimeBy(1_399)
        releases.first().complete(Unit)
        runCurrent()
        assertEquals(listOf("a", "b"), sent)
        advanceTimeBy(100)
        runCurrent()
        assertTrue(interrupted.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("c"), interrupted)
        assertTrue(owner.isActive)
        releases.last().complete(Unit)
        owner.join()
        assertEquals(listOf("a", "b"), sent)
    }

    @Test fun cancellationAndFailureReleaseOwnershipAndDiscardQueuedSteps() = runTest {
        val sent = mutableListOf<String>()
        val refreshes = mutableListOf<Boolean>()
        val scheduler = WidgetActionScheduler(
            backgroundScope, { testScheduler.currentTime },
            execute = { press, queued ->
                assertFalse(queued)
                val button = press.shortcut.buttonId
                sent += button
                if (button == "cancel") CompletableDeferred<Unit>().await()
                if (button == "fail") kotlinx.coroutines.yield()
                button != "fail"
            },
            feedback = { _, _ -> false },
            refresh = { _, _, failed -> refreshes += failed }
        )
        val owner = launch { scheduler.perform(action("cancel", 0)) }
        runCurrent()
        scheduler.perform(action("dropped", 0))
        owner.cancelAndJoin()
        launch { scheduler.perform(action("fail", 0)) }
        launch { scheduler.perform(action("discard", 0)) }
        runCurrent()
        scheduler.perform(action("fresh", 0))
        assertEquals(listOf("cancel", "fail", "fresh"), sent)
        assertEquals(listOf(true, true, false), refreshes)
    }
}
