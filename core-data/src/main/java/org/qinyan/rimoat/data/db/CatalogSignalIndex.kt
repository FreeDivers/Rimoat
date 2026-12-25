package org.qinyan.rimoat.data.db

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.qinyan.rimoat.data.IrSignalEnvelopeMatcher
import org.qinyan.rimoat.data.NormalizedPulseEnvelope

/** Reuse one zlib stream and output buffer per scan, including for the small signal records. */
internal class CatalogInflater : Closeable {
    private val inflater = Inflater()
    private var buffer = ByteArray(2048)

    fun decode(packed: ByteArray): String? {
        inflater.reset()
        inflater.setInput(packed)
        var size = 0
        try {
            while (!inflater.finished()) {
                if (size >= buffer.size) {
                    if (buffer.size >= MAX_DECOMPRESSED_BYTES) return null
                    buffer = buffer.copyOf((buffer.size * 2).coerceAtMost(MAX_DECOMPRESSED_BYTES))
                }
                val count = inflater.inflate(buffer, size, buffer.size - size)
                if (count == 0 && !inflater.finished()) return null
                size += count
            }
        } catch (_: DataFormatException) {
            return null
        }
        return String(buffer, 0, size, Charsets.UTF_8)
    }

    override fun close() = inflater.end()

    private companion object {
        const val MAX_DECOMPRESSED_BYTES = 4 * 1024 * 1024
    }
}

/** Immutable after construction. References use remote ordinals, never numeric assumptions about catalog IDs. */
internal class CatalogSignalIndex private constructor() {
    private class Signal(val id: String, val envelope: NormalizedPulseEnvelope) {
        private var remotes = IntArray(1)
        private var count = 0

        fun link(remote: Int) {
            if (count > 0 && remotes[count - 1] == remote) return
            if (count == remotes.size) remotes = remotes.copyOf(count * 2)
            remotes[count++] = remote
        }

        fun collect(into: MutableSet<Int>) {
            for (i in 0 until count) into.add(remotes[i])
        }
    }

    // Keep catalog row order for ties. Share signal objects and repeated key names across remotes.
    private class Keys(val id: String, size: Int) {
        val types = IntArray(size)
        val names = arrayOfNulls<String>(size)
        val phases = arrayOfNulls<Signal>(size * 2)
    }

    class Hit(val score: Float, val name: String, val type: Int)

    private val signalsByLength = HashMap<Int, MutableList<Signal>>()
    private val keysById = HashMap<String, Keys>()
    private val remotes = ArrayList<Keys>()

    companion object {
        suspend fun build(db: SQLiteDatabase): CatalogSignalIndex {
            val result = CatalogSignalIndex()
            CatalogInflater().use { decoder ->
                val byId = HashMap<String, Signal>()
                db.rawQuery("SELECT signal_id, frequency, pulses FROM signals", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val id = cursor.getString(0) ?: continue
                        val csv = decoder.decode(cursor.getBlob(2)) ?: continue
                        val envelope = IrSignalEnvelopeMatcher.parseCatalogCsv(csv, cursor.getInt(1)) ?: continue
                        val signal = Signal(id, envelope)
                        byId[id] = signal
                        result.signalsByLength.getOrPut(envelope.size) { mutableListOf() }.add(signal)
                    }
                }
                val names = HashMap<String, String>()
                db.rawQuery("SELECT remote_id, data FROM key_sets WHERE legacy = 0", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val text = decoder.decode(cursor.getBlob(1)) ?: continue
                        val rows = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrNull() ?: continue
                        val keys = Keys(cursor.getString(0), rows.size)
                        val ordinal = result.remotes.size
                        for (i in rows.indices) {
                            val row = rows[i] as? JsonArray ?: continue
                            if (row.size < 3) continue
                            keys.types[i] = row[0].jsonPrimitive.intOrNull ?: 0
                            val name = row[1].jsonPrimitive.contentOrNull.orEmpty()
                            keys.names[i] = names.getOrPut(name) { name }
                            for (phase in 0..1) {
                                val id = row.getOrNull(2 + phase * 2)?.jsonPrimitive?.contentOrNull ?: continue
                                val signal = byId[id] ?: continue
                                keys.phases[i * 2 + phase] = signal
                                signal.link(ordinal)
                            }
                        }
                        result.remotes.add(keys)
                        result.keysById[keys.id] = keys
                    }
                }
            }
            return result
        }
    }

    suspend fun match(queries: List<NormalizedPulseEnvelope>): Map<String, Hit> {
        val lengths = queries.flatMapTo(hashSetOf()) { listOf(it.size - 1, it.size, it.size + 1) }
        val scores = HashMap<Signal, Float>()
        val candidates = hashSetOf<Int>()
        val context = currentCoroutineContext()
        for (length in lengths) {
            for (signal in signalsByLength[length].orEmpty()) {
                context.ensureActive()
                val score = IrSignalEnvelopeMatcher.bestScore(queries, signal.envelope)
                if (score > 0f) {
                    scores[signal] = score
                    signal.collect(candidates)
                }
            }
        }
        val hits = HashMap<String, Hit>()
        for (ordinal in candidates) {
            context.ensureActive()
            val keys = remotes[ordinal]
            var best = 0f
            var row = 0
            for (i in keys.phases.indices) {
                val phase = keys.phases[i] ?: continue
                val score = scores[phase] ?: continue
                if (score > best) {
                    best = score
                    row = i / 2
                }
            }
            hits[keys.id] = Hit(best, keys.names[row].orEmpty(), keys.types[row])
        }
        return hits
    }

    suspend fun captureKeySignals(ids: Set<String>): Map<String, Map<Int, Set<String>>> {
        val result = mutableMapOf<String, Map<Int, Set<String>>>()
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            val keys = keysById[id] ?: continue
            val signals = mutableMapOf<Int, MutableSet<String>>()
            for (i in keys.phases.indices) {
                val phase = keys.phases[i] ?: continue
                val type = keys.types[i / 2]
                if (type >= 0) signals.getOrPut(type) { mutableSetOf() }.add(phase.id)
            }
            result[id] = signals
        }
        return result
    }

    suspend fun matchKey(
        queries: List<NormalizedPulseEnvelope>,
        type: Int,
        candidates: List<IrSignalMatchCandidate>
    ): List<IrSignalMatchCandidate> {
        val scores = HashMap<Signal, Float>()
        return candidates.mapNotNull { candidate ->
            currentCoroutineContext().ensureActive()
            val keys = keysById[candidate.model.remoteId] ?: return@mapNotNull null
            var best = 0f
            for (i in keys.phases.indices) {
                if (keys.types[i / 2] != type) continue
                val phase = keys.phases[i] ?: continue
                val score = scores.getOrPut(phase) { IrSignalEnvelopeMatcher.bestScore(queries, phase.envelope) }
                best = maxOf(best, score)
            }
            if (best > 0f) IrSignalMatchCandidate(candidate.model, best, "", type) else null
        }
    }
}
