package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.viewmodel.FavoriteChannelSaveResult
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class FavoriteChannelConcurrencyTest {

    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    private fun isolatedContext(dir: File): Context = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
        override fun getFilesDir(): File = dir
        override fun getDatabasePath(name: String): File =
            File(dir, "db/$name").apply { parentFile?.mkdirs() }
    }

    private fun digitButtons(): List<RemoteButton> =
        (0..9).map { d ->
            RemoteButton(
                id = "num_$d",
                label = "$d",
                key = ButtonKey.valueOf("DIGIT_$d"),
                rawPattern = listOf(9000, 4500, 560, 1000 + d * 10)
            )
        }

    private fun tvProfile(
        id: String = "tv_main",
        channels: List<FavoriteChannelMacro> = emptyList(),
        order: List<String> = emptyList()
    ) = RemoteProfile(
        id = id,
        name = "客厅电视",
        category = DeviceCategory.TV,
        applianceType = ApplianceType.TV,
        buttons = digitButtons(),
        panelLayout = RemotePanelLayout(order = order, favoriteChannels = channels)
    )

    private inline fun withRepository(
        prefix: String,
        block: (repo: RemoteRepository, store: ViewModelStore) -> Unit
    ) {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory(prefix).toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        try {
            repo = RemoteRepository(isolatedContext(dir), scope)
            runBlocking { repo.awaitLoaded() }
            block(repo, store)
        } finally {
            repo?.beforeWriteForTest = null
            store.clear()
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun consecutiveDeletesWhileFirstWriteIsBlockedPersistAllDeletions() {
        withRepository("fav-consec-del-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val chC = FavoriteChannelMacro("ch_c", "CH-C", "103")
            val tv = tvProfile(channels = listOf(chA, chB, chC))
            runBlocking { repo.saveRemote(tv) }

            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val write2Entered = CountDownLatch(1)
            val releaseWrite2 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                when (writeCount.incrementAndGet()) {
                    1 -> {
                        write1Entered.countDown()
                        assertTrue("Write 1 gate timed out", releaseWrite1.await(5, TimeUnit.SECONDS))
                    }
                    2 -> {
                        write2Entered.countDown()
                        assertTrue("Write 2 gate timed out", releaseWrite2.await(5, TimeUnit.SECONDS))
                    }
                }
            }
            try {
                vm.deleteFavoriteChannel("ch_a")
                awaitLatchPumpingMain(write1Entered)

                vm.deleteFavoriteChannel("ch_b")
                vm.deleteFavoriteChannel("ch_c")

                releaseWrite1.countDown()
                awaitLatchPumpingMain(write2Entered)
                // Read lock-free flow because Write 2 currently holds the repository mutex.
                assertEquals(
                    listOf("ch_b", "ch_c"),
                    repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id }
                )

                releaseWrite2.countDown()
                waitUntil { repo.remotes.value.first { it.id == tv.id }.favoriteChannels.isEmpty() }
                assertEquals(2, writeCount.get())
                assertTrue(runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.isEmpty() })
                assertNull(vm.panelSaveError.value)
            } finally {
                releaseWrite1.countDown()
                releaseWrite2.countDown()
            }
        }
    }

    @Test
    fun addEditAndSecondAddWhileFirstWriteIsBlockedPreserveLatestChannelState() {
        withRepository("fav-add-edit-") { repo, store ->
            val tv = tvProfile()
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue("Write 1 gate timed out", releaseWrite1.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                assertEquals(
                    FavoriteChannelSaveResult.Saved,
                    vm.saveFavoriteChannel(FavoriteChannelMacro("ch_a", "News", "101", stepDelayMs = 220))
                )
                awaitLatchPumpingMain(write1Entered)

                assertEquals(
                    FavoriteChannelSaveResult.Saved,
                    vm.saveFavoriteChannel(FavoriteChannelMacro("ch_a", "News HD", "205", stepDelayMs = 380))
                )
                assertEquals(
                    FavoriteChannelSaveResult.Saved,
                    vm.saveFavoriteChannel(FavoriteChannelMacro("ch_b", "Sports", "508", stepDelayMs = 220))
                )

                releaseWrite1.countDown()
                waitUntil {
                    repo.remotes.value.first { it.id == tv.id }.favoriteChannels.size == 2
                }
                val saved = runBlocking { repo.getRemote(tv.id)!!.favoriteChannels }
                assertEquals(
                    listOf(
                        FavoriteChannelMacro("ch_a", "News HD", "205", stepDelayMs = 380),
                        FavoriteChannelMacro("ch_b", "Sports", "508", stepDelayMs = 220)
                    ),
                    saved
                )
                assertEquals(2, writeCount.get())
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun deleteThenAddWhileFirstWriteIsBlockedPreservesDeletionAndEnforcesInFlightLimit() {
        withRepository("fav-del-add-limit-") { repo, store ->
            val singleTv = tvProfile(
                id = "tv_single",
                channels = listOf(FavoriteChannelMacro("ch_a", "CH-A", "101"))
            )
            val maxChannels = (1..FavoriteChannelMacro.MAX_MACROS_PER_REMOTE).map { i ->
                FavoriteChannelMacro("ch_$i", "CH-$i", i.toString())
            }
            val fullTv = tvProfile(id = "tv_full", channels = maxChannels)
            val nearFullTv = tvProfile(id = "tv_near_full", channels = maxChannels.dropLast(1))
            runBlocking {
                repo.saveRemote(singleTv)
                repo.saveRemote(fullTv)
                repo.saveRemote(nearFullTv)
            }

            // 1. Delete A (blocked) + Add B -> only B remains.
            run {
                val vm = RemoteControlViewModel(singleTv.id, repository = repo, initialProfile = singleTv)
                    .also { store.put("single", it) }
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val count = AtomicInteger(0)
                repo.beforeWriteForTest = {
                    if (count.incrementAndGet() == 1) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                    }
                }
                try {
                    vm.deleteFavoriteChannel("ch_a")
                    awaitLatchPumpingMain(entered)
                    assertEquals(
                        FavoriteChannelSaveResult.Saved,
                        vm.saveFavoriteChannel(FavoriteChannelMacro("ch_b", "CH-B", "202"))
                    )
                    release.countDown()
                    waitUntil {
                        repo.remotes.value.first { it.id == singleTv.id }.favoriteChannels.map { it.id } == listOf("ch_b")
                    }
                } finally {
                    release.countDown()
                }
            }

            // 2. At limit (32): deleting #1 (in-flight) frees a slot so adding #33 succeeds.
            run {
                val vm = RemoteControlViewModel(fullTv.id, repository = repo, initialProfile = fullTv)
                    .also { store.put("full", it) }
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val count = AtomicInteger(0)
                repo.beforeWriteForTest = {
                    if (count.incrementAndGet() == 1) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                    }
                }
                try {
                    vm.deleteFavoriteChannel("ch_1")
                    awaitLatchPumpingMain(entered)
                    assertEquals(
                        FavoriteChannelSaveResult.Saved,
                        vm.saveFavoriteChannel(FavoriteChannelMacro("ch_33", "CH-33", "33"))
                    )
                    release.countDown()
                    waitUntil {
                        repo.remotes.value.first { it.id == fullTv.id }.favoriteChannels.any { it.id == "ch_33" }
                    }
                    val savedIds = runBlocking { repo.getRemote(fullTv.id)!!.favoriteChannels.map { it.id } }
                    assertEquals(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE, savedIds.size)
                    assertTrue("ch_1" !in savedIds)
                    assertTrue("ch_33" in savedIds)
                } finally {
                    release.countDown()
                }
            }

            // 3. One below limit (31): adding #32 (in-flight) consumes the last slot so #33 is rejected.
            run {
                val vm = RemoteControlViewModel(nearFullTv.id, repository = repo, initialProfile = nearFullTv)
                    .also { store.put("near_full", it) }
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val count = AtomicInteger(0)
                repo.beforeWriteForTest = {
                    if (count.incrementAndGet() == 1) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                    }
                }
                try {
                    assertEquals(
                        FavoriteChannelSaveResult.Saved,
                        vm.saveFavoriteChannel(FavoriteChannelMacro("ch_32", "CH-32", "32"))
                    )
                    awaitLatchPumpingMain(entered)
                    assertEquals(
                        FavoriteChannelSaveResult.Failure.LimitReached(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE),
                        vm.saveFavoriteChannel(FavoriteChannelMacro("ch_33", "CH-33", "33"))
                    )
                    release.countDown()
                    waitUntil {
                        repo.remotes.value.first { it.id == nearFullTv.id }.favoriteChannels.any { it.id == "ch_32" }
                    }
                    val savedIds = runBlocking { repo.getRemote(nearFullTv.id)!!.favoriteChannels.map { it.id } }
                    assertEquals(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE, savedIds.size)
                    assertTrue("ch_32" in savedIds)
                    assertTrue("ch_33" !in savedIds)
                } finally {
                    release.countDown()
                }
            }
        }
    }

    @Test
    fun fullLayoutSaveBlockedInFlightFollowedByChannelDeletePreservesBoth() {
        withRepository("fav-full-then-delta-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvProfile(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val count = AtomicInteger(0)
            repo.beforeWriteForTest = {
                if (count.incrementAndGet() == 1) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                val expectedOrder = listOf("key:num_1", "key:num_2")
                vm.savePanelLayout(RemotePanelLayout(order = expectedOrder, favoriteChannels = listOf(chA, chB)))
                awaitLatchPumpingMain(entered)

                vm.deleteFavoriteChannel("ch_a")

                release.countDown()
                waitUntil {
                    repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b")
                }
                val saved = runBlocking { repo.getRemote(tv.id)!!.panelLayout }
                assertEquals(expectedOrder, saved.order)
                assertEquals(listOf("ch_b"), saved.favoriteChannels.map { it.id })
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun firstWriteFailureWithQueuedSecondWriteSucceedsAndClearsRetryTarget() {
        withRepository("fav-fail1-ok2-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvProfile(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                    throw IOException("Simulated first write failure")
                }
            }
            try {
                vm.deleteFavoriteChannel("ch_a")
                awaitLatchPumpingMain(write1Entered)
                vm.deleteFavoriteChannel("ch_b")

                releaseWrite1.countDown()
                waitUntil {
                    writeCount.get() == 2 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.isEmpty()
                }
                assertNull(vm.panelSaveError.value)
                assertNull(vm.panelSaveAppError.value)

                // Calling retry after the latest layout already persisted must be a no-op.
                vm.retrySavePanelLayout()
                Thread.sleep(50)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(2, writeCount.get())
                assertTrue(runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.isEmpty() })
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun consecutiveFailuresRetryLatestUnpersistedLayout() {
        withRepository("fav-fail-both-retry-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvProfile(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                when (writeCount.incrementAndGet()) {
                    1 -> {
                        write1Entered.countDown()
                        assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                        throw IOException("Simulated first failure")
                    }
                    2 -> throw IOException("Simulated second failure")
                }
            }
            try {
                vm.deleteFavoriteChannel("ch_a")
                awaitLatchPumpingMain(write1Entered)
                vm.deleteFavoriteChannel("ch_b")

                releaseWrite1.countDown()
                waitUntil { writeCount.get() == 2 && vm.panelSaveError.value != null }
                val error = vm.panelSaveError.value
                assertTrue(error is UiText.Resource && error.id == R.string.msg_remote_save_failed)
                assertEquals(
                    listOf("ch_a", "ch_b"),
                    runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.map { it.id } }
                )

                vm.retrySavePanelLayout()
                waitUntil {
                    writeCount.get() == 3 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.isEmpty() &&
                        vm.panelSaveError.value == null
                }
                assertTrue(runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.isEmpty() })
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun failureAfterConfirmedWritePreservesConfirmedStateOnRetryAndSubsequentEdit() {
        withRepository("fav-fail-after-ok-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val chX = FavoriteChannelMacro("ch_x", "CH-X", "201")
            val chY = FavoriteChannelMacro("ch_y", "CH-Y", "202")
            val tv = tvProfile(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val failNext = AtomicBoolean(false)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                writeCount.incrementAndGet()
                if (failNext.get()) throw IOException("Simulated failure")
            }

            // 1. Confirmed add X persists.
            assertEquals(FavoriteChannelSaveResult.Saved, vm.saveFavoriteChannel(chX))
            waitUntil { repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_a", "ch_b", "ch_x") }

            // 2. Delete A fails -> retry persists [B, X] without reverting confirmed X.
            failNext.set(true)
            vm.deleteFavoriteChannel("ch_a")
            waitUntil { vm.panelSaveError.value != null }
            assertEquals(
                listOf("ch_a", "ch_b", "ch_x"),
                runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.map { it.id } }
            )
            failNext.set(false)
            vm.retrySavePanelLayout()
            waitUntil {
                repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b", "ch_x") &&
                    vm.panelSaveError.value == null
            }

            // 3. Delete B fails -> subsequent add Y builds from confirmed [B, X], not failed [X].
            failNext.set(true)
            vm.deleteFavoriteChannel("ch_b")
            waitUntil { vm.panelSaveError.value != null }
            failNext.set(false)
            assertEquals(FavoriteChannelSaveResult.Saved, vm.saveFavoriteChannel(chY))
            waitUntil {
                repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b", "ch_x", "ch_y") &&
                    vm.panelSaveError.value == null
            }

            // Stale failed delete B must not be retried after add Y succeeded.
            val countAfterSuccess = writeCount.get()
            vm.retrySavePanelLayout()
            Thread.sleep(50)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(countAfterSuccess, writeCount.get())
            assertEquals(
                listOf("ch_b", "ch_x", "ch_y"),
                runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.map { it.id } }
            )
        }
    }

    @Test
    fun separateRemotesDoNotShareInFlightOrErrorState() {
        withRepository("fav-remote-isolation-") { repo, store ->
            val tvA = tvProfile(
                id = "tv_a",
                channels = listOf(
                    FavoriteChannelMacro("a1", "A1", "11"),
                    FavoriteChannelMacro("a2", "A2", "12")
                )
            )
            val tvB = tvProfile(
                id = "tv_b",
                channels = listOf(
                    FavoriteChannelMacro("b1", "B1", "21"),
                    FavoriteChannelMacro("b2", "B2", "22")
                )
            )
            runBlocking {
                repo.saveRemote(tvA)
                repo.saveRemote(tvB)
            }
            val vmA = RemoteControlViewModel(tvA.id, repository = repo, initialProfile = tvA)
                .also { store.put("vmA", it) }
            val vmB = RemoteControlViewModel(tvB.id, repository = repo, initialProfile = tvB)
                .also { store.put("vmB", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                    throw IOException("Simulated remote A failure")
                }
            }
            try {
                vmA.deleteFavoriteChannel("a1")
                awaitLatchPumpingMain(write1Entered)
                vmB.deleteFavoriteChannel("b1")

                releaseWrite1.countDown()
                waitUntil {
                    vmA.panelSaveError.value != null &&
                        repo.remotes.value.first { it.id == tvB.id }.favoriteChannels.map { it.id } == listOf("b2")
                }
                assertNull(vmB.panelSaveError.value)
                assertEquals(
                    listOf("a1", "a2"),
                    runBlocking { repo.getRemote(tvA.id)!!.favoriteChannels.map { it.id } }
                )

                vmA.retrySavePanelLayout()
                waitUntil {
                    vmA.panelSaveError.value == null &&
                        repo.remotes.value.first { it.id == tvA.id }.favoriteChannels.map { it.id } == listOf("a2")
                }
                assertEquals(
                    listOf("b2"),
                    runBlocking { repo.getRemote(tvB.id)!!.favoriteChannels.map { it.id } }
                )
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun queuedEditsDrainAfterViewModelClearedAndRejectNewEdits() {
        withRepository("fav-drain-on-clear-") { repo, store ->
            val tv = tvProfile(
                id = "tv_clear",
                channels = listOf(
                    FavoriteChannelMacro("a1", "A1", "11"),
                    FavoriteChannelMacro("a2", "A2", "12")
                )
            )
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                vm.deleteFavoriteChannel("a1")
                awaitLatchPumpingMain(write1Entered)
                vm.deleteFavoriteChannel("a2")

                store.clear()
                assertEquals(
                    FavoriteChannelSaveResult.Failure.RemoteUnavailable,
                    vm.saveFavoriteChannel(FavoriteChannelMacro("a3", "A3", "13"))
                )

                releaseWrite1.countDown()
                waitUntil {
                    writeCount.get() == 2 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.isEmpty()
                }
                assertNotNull(runBlocking { repo.getRemote(tv.id) })
                assertTrue(runBlocking { repo.getRemote(tv.id)!!.favoriteChannels.isEmpty() })
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    private fun tvWithExtraButtons(
        id: String = "tv_btn_layout",
        channels: List<FavoriteChannelMacro>
    ) = RemoteProfile(
        id = id,
        name = "客厅电视",
        category = DeviceCategory.TV,
        applianceType = ApplianceType.TV,
        buttons = digitButtons() + listOf(
            RemoteButton("k1", "自定义1", rawPattern = listOf(9000, 4500, 560, 2001)),
            RemoteButton("k2", "自定义2", rawPattern = listOf(9000, 4500, 560, 2002))
        ),
        panelLayout = RemotePanelLayout(
            order = listOf("key:k1", "key:k2"),
            hidden = setOf("key:k1", "key:k2"),
            favoriteChannels = channels
        )
    )

    @Test
    fun deleteFavoriteChannelBlockedThenDeleteButtonPreservesBoth() {
        withRepository("fav-del-then-btn-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val deleted = AtomicBoolean(false)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                vm.deleteFavoriteChannel("ch_a")
                awaitLatchPumpingMain(write1Entered)
                vm.deleteButton("k1") { deleted.set(true) }

                releaseWrite1.countDown()
                waitUntil { deleted.get() && writeCount.get() == 2 }
                val persisted = runBlocking { repo.getRemote(tv.id)!! }
                assertEquals(listOf("ch_b"), persisted.favoriteChannels.map { it.id })
                assertTrue(persisted.buttons.none { it.id == "k1" })
                assertTrue(persisted.buttons.any { it.id == "k2" })
                assertEquals(setOf("key:k2"), persisted.panelLayout.hidden)
                assertEquals(listOf("key:k2"), persisted.panelLayout.order)
                assertNull(vm.panelSaveError.value)
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun deleteButtonBlockedThenDeleteFavoriteChannelPreservesBoth() {
        withRepository("btn-del-then-fav-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val deleted = AtomicBoolean(false)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                vm.deleteButton("k1") { deleted.set(true) }
                awaitLatchPumpingMain(write1Entered)
                vm.deleteFavoriteChannel("ch_a")

                releaseWrite1.countDown()
                waitUntil {
                    deleted.get() &&
                        writeCount.get() == 2 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b")
                }
                val persisted = runBlocking { repo.getRemote(tv.id)!! }
                assertEquals(listOf("ch_b"), persisted.favoriteChannels.map { it.id })
                assertTrue(persisted.buttons.none { it.id == "k1" })
                assertEquals(setOf("key:k2"), persisted.panelLayout.hidden)
                assertEquals(listOf("key:k2"), persisted.panelLayout.order)
                assertNull(vm.panelSaveError.value)
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun failedChannelDeleteThenDeleteButtonKeepsErrorAndRetryWithoutRestoringDeletedKey() {
        withRepository("fav-fail-then-btn-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val deleted = AtomicBoolean(false)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                    throw IOException("Simulated channel delete failure")
                }
            }
            try {
                vm.deleteFavoriteChannel("ch_a")
                awaitLatchPumpingMain(write1Entered)
                vm.deleteButton("k1") { deleted.set(true) }

                releaseWrite1.countDown()
                waitUntil { deleted.get() && writeCount.get() == 2 && vm.panelSaveError.value != null }
                val error = vm.panelSaveError.value
                assertTrue(error is UiText.Resource && error.id == R.string.msg_remote_save_failed)
                assertTrue(vm.panelSaveAppError.value?.action is ErrorAction.Retry)

                val afterDelete = runBlocking { repo.getRemote(tv.id)!! }
                assertEquals(listOf("ch_a", "ch_b"), afterDelete.favoriteChannels.map { it.id })
                assertTrue(afterDelete.buttons.none { it.id == "k1" })
                assertEquals(setOf("key:k2"), afterDelete.panelLayout.hidden)
                assertEquals(listOf("key:k2"), afterDelete.panelLayout.order)

                vm.retrySavePanelLayout()
                waitUntil {
                    writeCount.get() == 3 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b") &&
                        vm.panelSaveError.value == null
                }
                val afterRetry = runBlocking { repo.getRemote(tv.id)!! }
                assertEquals(listOf("ch_b"), afterRetry.favoriteChannels.map { it.id })
                assertTrue(afterRetry.buttons.none { it.id == "k1" })
                assertEquals(setOf("key:k2"), afterRetry.panelLayout.hidden)
                assertEquals(listOf("key:k2"), afterRetry.panelLayout.order)
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun failedDeleteButtonThenDeleteFavoriteChannelPreservesButtonLayoutSettings() {
        withRepository("btn-fail-then-fav-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val deleted = AtomicBoolean(false)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                    throw IOException("Simulated button delete failure")
                }
            }
            try {
                vm.deleteButton("k1") { deleted.set(true) }
                awaitLatchPumpingMain(write1Entered)
                vm.deleteFavoriteChannel("ch_a")

                releaseWrite1.countDown()
                waitUntil {
                    writeCount.get() == 2 &&
                        repo.remotes.value.first { it.id == tv.id }.favoriteChannels.map { it.id } == listOf("ch_b")
                }
                assertTrue(!deleted.get())
                val persisted = runBlocking { repo.getRemote(tv.id)!! }
                assertEquals(listOf("ch_b"), persisted.favoriteChannels.map { it.id })
                assertTrue(persisted.buttons.any { it.id == "k1" })
                assertEquals(setOf("key:k1", "key:k2"), persisted.panelLayout.hidden)
                assertEquals(listOf("key:k1", "key:k2"), persisted.panelLayout.order)
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun consecutiveButtonDeletesWhileFirstIsBlockedCleanBothLayoutKeys() {
        withRepository("btn-consec-del-") { repo, store ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking { repo.saveRemote(tv) }
            val vm = RemoteControlViewModel(tv.id, repository = repo, initialProfile = tv)
                .also { store.put("vm", it) }

            val write1Entered = CountDownLatch(1)
            val releaseWrite1 = CountDownLatch(1)
            val writeCount = AtomicInteger(0)
            val deleted1 = AtomicBoolean(false)
            val deleted2 = AtomicBoolean(false)
            repo.beforeWriteForTest = {
                if (writeCount.incrementAndGet() == 1) {
                    write1Entered.countDown()
                    assertTrue(releaseWrite1.await(5, TimeUnit.SECONDS))
                }
            }
            try {
                vm.deleteButton("k1") { deleted1.set(true) }
                awaitLatchPumpingMain(write1Entered)
                vm.deleteButton("k2") { deleted2.set(true) }

                releaseWrite1.countDown()
                waitUntil { deleted1.get() && deleted2.get() && writeCount.get() == 2 }
                val persisted = runBlocking { repo.getRemote(tv.id)!! }
                assertTrue(persisted.buttons.none { it.id == "k1" || it.id == "k2" })
                assertTrue(persisted.panelLayout.hidden.isEmpty())
                assertTrue(persisted.panelLayout.order.isEmpty())
                assertEquals(listOf("ch_a", "ch_b"), persisted.favoriteChannels.map { it.id })
                assertNull(vm.panelSaveError.value)
            } finally {
                releaseWrite1.countDown()
            }
        }
    }

    @Test
    fun repositoryDeleteButtonCleansPanelKeyAgainstLatestLayout() {
        withRepository("repo-del-btn-clean-") { repo, _ ->
            val chA = FavoriteChannelMacro("ch_a", "CH-A", "101")
            val chB = FavoriteChannelMacro("ch_b", "CH-B", "102")
            val tv = tvWithExtraButtons(channels = listOf(chA, chB))
            runBlocking {
                repo.saveRemote(tv)
                repo.updatePanelLayout(tv.id, tv.panelLayout.copy(favoriteChannels = listOf(chB)))
                repo.deleteButton(tv.id, "k1")
            }
            val persisted = runBlocking { repo.getRemote(tv.id)!! }
            assertEquals(listOf("ch_b"), persisted.favoriteChannels.map { it.id })
            assertTrue(persisted.buttons.none { it.id == "k1" })
            assertEquals(setOf("key:k2"), persisted.panelLayout.hidden)
            assertEquals(listOf("key:k2"), persisted.panelLayout.order)
        }
    }

    private fun awaitLatchPumpingMain(latch: CountDownLatch, timeoutMs: Long = 5_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (latch.await(15, TimeUnit.MILLISECONDS)) return
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Latch timed out after ${timeoutMs}ms", latch.count == 0L)
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
