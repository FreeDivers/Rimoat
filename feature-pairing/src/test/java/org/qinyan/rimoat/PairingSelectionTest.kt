package org.qinyan.rimoat

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.viewmodel.*

@OptIn(ExperimentalCoroutinesApi::class)
class PairingSelectionTest {
    private val tv = IrCategory(1, "电视", "TV", "tv")
    private val box = IrCategory(5, "机顶盒", "STB", "stb")
    private val target = IrRemoteModel("box", 5, "机顶盒", 9, "乙", "Beta", 42, "BX-42", 1)
    private val models = (1..30).map { IrRemoteModel("tv$it", 1, "电视", 3, "甲", "Alpha", it, "", 1) } + target
    private val session = CaptureSession(
        CaptureQuery(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560)), null, null, AddRemoteStep.CATEGORY),
        models.map { IrSignalMatchCandidate(it, 1f, "Power", 800) }
    )

    private inner class Catalog : IrCatalog {
        val loaded = mutableListOf<String>()
        override suspend fun getCategories() = listOf(tv, box)
        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = emptyList<IrBrand>()
        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(target)
        override suspend fun getTestKeysForRemote(remoteId: String) =
            RemoteButton(remoteId, "Power", rawPattern = listOf(9000, 4500, 560)) to null
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
            loaded += model.remoteId
            return RemoteProfile("saved", customName.orEmpty(), sourceRemoteId = model.remoteId, brandIdx = model.brandIdx)
        }
    }

    @Test fun offscreenSelectionUsesOneIdentityAcrossReorderingPresentationAndSave() = runTest {
        val catalog = Catalog()
        val state = MutableStateFlow(AddRemoteUiState(categories = listOf(tv, box)))
        val selection = PairingModelSelection(this, state, catalog, PairingProgressStore(SavedStateHandle()),
            onRetry = { error("Unexpected retry") }, checkpoint = {}, clearFeedback = {})
        selection.selectCapturedCandidates(session, preferredRemoteId = target.remoteId) {}
        runCurrent()
        val selected = state.value
        assertSame(session.models, selected.remotes)
        assertEquals(listOf(target.remoteId), catalog.loaded)
        assertEquals(models.lastIndex, selected.currentRemoteIndex)
        assertEquals(target.remoteId, selected.currentRemoteId)
        assertEquals(target, selected.currentRemote)
        assertEquals(box, selected.selectedCategory)
        assertEquals(target.toCatalogBrand(), selected.selectedBrand)
        assertEquals(UiText.resource(R.string.screen_default_remote_name, target.toCatalogBrand().displayText,
            UiText.Dynamic("BX-42")), selected.defaultRemoteName)
        val reversed = session.copy(matches = session.matches.reversed())
        val reordered = selected.copy(remotes = reversed.models, captureSession = reversed)
        assertEquals(0, reordered.currentRemoteIndex)
        assertEquals(target, reordered.currentRemote)
        assertEquals(models, selected.remotes)
        val removed = reordered.copy(remotes = reordered.remotes.drop(1))
        assertNull(removed.currentRemote)
        assertNull(removed.defaultRemoteName)
        val profile = reordered.buildPairedProfile(catalog, "Beta BX-42")
        assertEquals(target.remoteId, profile.sourceRemoteId)
        assertEquals(target.brandIdx, profile.brandIdx)
        assertEquals("Beta BX-42", profile.name)
        val custom = reordered.copy(customRemoteName = "Room  TV")
        assertNull(custom.defaultRemoteName)
        assertEquals("Room  TV", custom.buildPairedProfile(catalog, "Beta BX-42").name)
    }

    @Test fun supersededTrialPreparationCannotPublishOrRetryAnOldSelection() = runTest {
        val catalog = Catalog()
        val state = MutableStateFlow(AddRemoteUiState(categories = listOf(tv, box)))
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val selection = PairingModelSelection(this, state, catalog, PairingProgressStore(SavedStateHandle()),
            onRetry = { error("Stale failure") }, checkpoint = {}, clearFeedback = {},
            prepareAcTrial = { model, _ ->
                if (model == models.first()) withContext(NonCancellable) {
                    entered.complete(Unit)
                    release.await()
                }
            })
        selection.selectCapturedCandidates(session) {}
        entered.await()
        selection.selectBrand(box, target.toCatalogBrand(), AddRemoteStep.WIZARD) {}
        runCurrent()
        val latest = state.value
        release.complete(Unit)
        runCurrent()
        assertSame(latest, state.value)
        assertEquals(box, latest.selectedCategory)
        assertEquals(target, latest.currentRemote)
        assertNull(latest.captureSession)
        assertFalse(selection.busy)
    }

    @Test fun sweepWaitTargetsStableIdAndDropsCancelledOrRemovedCandidates() = runTest {
        val initial = AddRemoteUiState(remotes = models)
        val plan = PairingSweepPlan(initial)
        val button = RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560))
        val first = models.first()
        plan.record(first.remoteId, button, sweepSignal(button, 0), false)
        val state = initial.copy(activeCandidateIds = setOf(first.remoteId, target.remoteId))
        val next = requireNotNull(plan.next(state, { button }, { _, _ -> null }))
        assertEquals(target.remoteId, next.remoteId)
        var live = state
        val sent = mutableListOf<String>()
        suspend fun send() {
            if (plan.awaitTurn(next, 1_500) { live }) sent += next.remoteId
        }
        val cancelled = launch { send() }
        advanceTimeBy(1_499)
        assertEquals(emptyList<String>(), sent)
        cancelled.cancel()
        launch { send() }
        advanceTimeBy(1_499)
        live = state.copy(remotes = models.dropLast(1))
        advanceTimeBy(1)
        runCurrent()
        assertEquals(emptyList<String>(), sent)
        live = state.copy(remotes = models.reversed())
        launch { send() }
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(listOf(target.remoteId), sent)
    }
}
