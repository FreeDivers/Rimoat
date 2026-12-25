package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.hasValidStaticSignal
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal

/** One press can contain multiple frames. The next press may use a different carrier and pattern. */
internal data class SweepSignal(
    val frames: AcInitialTrialSignalKey,
    val alternate: AcInitialTrialSignalKey? = null
)

internal fun sweepFrames(signals: List<IrSignal>): SweepSignal? {
    val frames = signals.map { if (it is IrSignal.Nec) IrProtocolEncoder.encodeNec(it) else it }
    return AcInitialTrialSignalKey.fromSignals(frames)?.let { SweepSignal(it) }
}

internal fun sweepSignal(button: RemoteButton, pressIndex: Int): SweepSignal? {
    if (button.acAction != null || !button.hasValidStaticSignal()) return null
    val first = sweepFrames(listOf(button.toIrSignal(pressIndex))) ?: return null
    if (button.alternateRawPattern.isEmpty()) return first
    val next = sweepFrames(listOf(button.toIrSignal(pressIndex + 1))) ?: return null
    return first.copy(alternate = next.frames.takeUnless { it == first.frames })
}

/** History follows actual successful sends, independently of the currently displayed group. */
internal class PairingSweepPlan(initial: AddRemoteUiState) {
    data class Target(val remoteId: String, val key: RemoteButton)

    class Group(val remoteId: String, val button: RemoteButton, val simulated: Boolean) {
        val members = linkedMapOf(remoteId to button.id)
    }

    private val candidates = initial.remotes.drop(initial.currentRemoteIndex.coerceAtLeast(0))
    private val groups = mutableListOf<Group>()
    private val bySignal = mutableMapOf<SweepSignal, Group>()
    private val visited = mutableSetOf<String>()
    private var cursor = -1
    val hasSent get() = groups.isNotEmpty()
    val canReturn get() = cursor > 0

    private fun remaining(state: AddRemoteUiState): Sequence<IrRemoteModel> = candidates.asSequence().filter {
        it.remoteId !in visited && (state.activeCandidateIds.isEmpty() || it.remoteId in state.activeCandidateIds)
    }

    fun complete(state: AddRemoteUiState): Boolean = remaining(state).none()

    suspend fun next(
        state: AddRemoteUiState,
        testKey: suspend (String) -> RemoteButton?,
        preview: suspend (IrRemoteModel, RemoteButton) -> SweepSignal?
    ): Target? {
        for (model in remaining(state)) {
            currentCoroutineContext().ensureActive()
            val key = if (model.remoteId == state.currentRemoteId) {
                preferredAutoSweepKey(state)
            } else {
                testKey(model.remoteId)
            } ?: continue
            currentCoroutineContext().ensureActive()
            val signal = preview(model, key)
            currentCoroutineContext().ensureActive()
            if (!alreadySent(model.remoteId, key, signal)) return Target(model.remoteId, key)
        }
        currentCoroutineContext().ensureActive()
        return null
    }

    suspend fun awaitTurn(target: Target, intervalMs: Long, state: () -> AddRemoteUiState): Boolean {
        if (intervalMs > 0) delay(intervalMs)
        currentCoroutineContext().ensureActive()
        val current = state()
        return target.remoteId !in visited && current.remotes.any { it.remoteId == target.remoteId } &&
            (current.activeCandidateIds.isEmpty() || target.remoteId in current.activeCandidateIds)
    }

    fun alreadySent(remoteId: String, button: RemoteButton, signal: SweepSignal?): Boolean {
        if (remoteId in visited) return true
        val group = signal?.let { bySignal[it] } ?: return false
        group.members[remoteId] = button.id
        visited += remoteId
        return true
    }

    fun record(remoteId: String, button: RemoteButton, signal: SweepSignal?, simulated: Boolean) {
        val group = Group(remoteId, button, simulated)
        groups += group
        if (signal != null) bySignal[signal] = group
        visited += remoteId
        cursor = groups.lastIndex
    }

    fun peekPrevious(): Group? = if (canReturn) groups[cursor - 1] else null

    fun previous(): Group? = if (canReturn) groups[--cursor] else null
}
