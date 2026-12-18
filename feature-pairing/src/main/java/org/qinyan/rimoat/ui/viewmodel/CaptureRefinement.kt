package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate

// Only functions with an unambiguous label can be requested from the original remote.
internal val captureFunctions = linkedMapOf(
    809 to ButtonKey.VOLUME_UP, 810 to ButtonKey.VOLUME_DOWN,
    807 to ButtonKey.CHANNEL_UP, 808 to ButtonKey.CHANNEL_DOWN,
    804 to ButtonKey.MUTE, 800 to ButtonKey.POWER, 801 to ButtonKey.SOURCE,
    817 to ButtonKey.OK, 822 to ButtonKey.MENU, 806 to ButtonKey.BACK,
    818 to ButtonKey.UP, 819 to ButtonKey.DOWN, 820 to ButtonKey.LEFT, 821 to ButtonKey.RIGHT
)

private fun IrSignalMatchCandidate.isStatic() = acProtocolId == null && model.categoryId != 2

/** Count distinguishable pairs. Missing keys and any shared press phase provide no separation. */
internal suspend fun IrCatalog.suggestKeys(session: CaptureSession): CaptureSession {
    val candidates = session.matches.filter { it.isStatic() }
    if (candidates.size < 2) return session
    val signals = captureKeySignals(candidates.mapTo(hashSetOf()) { it.model.remoteId })
    if (signals.isEmpty()) return session
    val used = session.query.additionalKeys.mapTo(hashSetOf()) { it.keyType }
    val initial = generateSequence(session) { it.previous }.last().matches
    // The first press is unlabelled. Suppress its most frequent best-scoring function.
    val best = initial.maxOf { it.score }
    initial.filter { it.score == best }.groupingBy { it.matchedKeyType }.eachCount()
        .maxByOrNull { it.value }?.key?.let(used::add)
    val suggestions = withContext(Dispatchers.Default) {
        captureFunctions.keys.filterNot { it in used }.mapNotNull { type ->
            currentCoroutineContext().ensureActive()
            val counts = mutableMapOf<String, Int>()
            val pairedCounts = mutableMapOf<Set<String>, Int>()
            var known = 0
            var separated = 0L
            for (candidate in candidates) {
                val phases = signals[candidate.model.remoteId]?.get(type)?.takeIf { it.isNotEmpty() } ?: continue
                // Two shared phases identify one ambiguous pair. Skip duplicate function slots.
                if (phases.size > 2) continue
                val sharedBoth = pairedCounts[phases] ?: 0
                val ambiguous = phases.sumOf { counts[it] ?: 0 } - sharedBoth
                separated += known - ambiguous
                if (phases.size == 2) pairedCounts[phases] = sharedBoth + 1
                for (phase in phases) counts[phase] = (counts[phase] ?: 0) + 1
                known++
            }
            if (separated > 0) type to separated else null
        }.sortedByDescending { it.second }.map { it.first }
    }
    return session.copy(suggestedKeyTypes = suggestions)
}

/** Keep recognition separate from feedback about the actual appliance. */
internal suspend fun IrCatalog.refine(session: CaptureSession, key: CapturedKey): CaptureSession? {
    val query = session.query
    if (key.keyType !in session.suggestedKeyTypes || key.signal.isDemo || key.signal == query.signal ||
        query.additionalKeys.any { it.keyType == key.keyType || it.signal == key.signal }
    ) return null
    val candidates = session.matches.filter { it.isStatic() && it.matchedKeyType != key.keyType }
    val hits = matchCaptureKey(key.signal, key.keyType, candidates, query.categoryId, query.brandIdx)
        .filter { it.matchedKeyType == key.keyType && it.score > 0f && it.isStatic() }
        .associateBy { it.model.remoteId }
    currentCoroutineContext().ensureActive()
    val joined = candidates.mapNotNull { before ->
        val hit = hits[before.model.remoteId] ?: return@mapNotNull null
        hit.copy(model = before.model, score = minOf(before.score, hit.score))
    }
    if (joined.isEmpty()) return null
    // A completely exact joint match outranks neighbouring codes admitted by the jitter tolerance.
    // With noisy input retain the entire plausible intersection, in stable confidence order.
    val narrowed = joined.filter { it.score == 1f }.ifEmpty { joined.sortedByDescending { it.score } }
    return suggestKeys(CaptureSession(
        query = query.copy(additionalKeys = query.additionalKeys + key, skipped = false),
        matches = narrowed,
        brandsById = session.brandsById,
        previous = session
    ))
}
