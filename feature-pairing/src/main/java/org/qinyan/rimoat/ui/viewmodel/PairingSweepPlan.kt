package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.RemoteButton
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
internal class PairingSweepPlan(val startIndex: Int) {
    class Group(val remoteId: String, val button: RemoteButton, val simulated: Boolean) {
        val members = linkedMapOf(remoteId to button.id)
    }

    private val groups = mutableListOf<Group>()
    private val bySignal = mutableMapOf<SweepSignal, Group>()
    private val visited = mutableSetOf<String>()
    private var cursor = -1
    val hasSent get() = groups.isNotEmpty()
    val canReturn get() = cursor > 0

    fun remaining(state: AddRemoteUiState): List<Int> = state.activeCandidateIndices().filter {
        it >= startIndex && state.remotes[it].remoteId !in visited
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

    fun previous(): Group? = if (canReturn) groups[--cursor] else null
}
