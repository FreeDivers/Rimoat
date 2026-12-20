package org.qinyan.rimoat.data

import android.app.Application
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import java.lang.ref.SoftReference
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS", application = Application::class)
class CatalogSignalIndexTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val indexField = IrDatabaseRepository::class.java.getDeclaredField("signalIndexRef")
        .apply { isAccessible = true }

    private fun IrDatabaseRepository.index() = indexField.get(this) as SoftReference<*>

    // Include IO and Default dispatcher workers. The JDK counter measures allocation, not retained heap.
    private val bean = Class.forName("java.lang.management.ManagementFactory")
        .getMethod("getThreadMXBean").invoke(null)
    private val allocated = Class.forName("com.sun.management.ThreadMXBean").getMethod("getTotalThreadAllocatedBytes")
    private fun allocatedBytes() = allocated.invoke(bean) as Long

    private class Samples(val label: String) {
        val nanos = mutableListOf<Long>()
        val bytes = mutableListOf<Long>()

        fun report() {
            println("catalog $label n=${nanos.size} ns=$nanos medianNs=${nanos.sorted()[nanos.size / 2]} " +
                "allocated=$bytes medianBytes=${bytes.sorted()[bytes.size / 2]}")
        }
    }

    private suspend fun Samples.measure(query: suspend () -> List<IrSignalMatchCandidate>): List<IrSignalMatchCandidate> {
        val before = allocatedBytes()
        val start = System.nanoTime()
        val result = query()
        val elapsed = System.nanoTime() - start
        val delta = allocatedBytes() - before
        nanos.add(elapsed)
        bytes.add(delta)
        return result
    }

    // Full ordered results of the bundled catalog, including the precise Float score and both key fields.
    private val expected = mapOf(
        "power" to "364b4d3b628d7c1249ea5162f48fa439dc22bfa8a253bebb3aa2b8da3edfa1ec",
        "brand" to "d39dad1f7ac62ccf13d6ac5e00aba41d31530c4f3d51b3dd19f3b2903a96e610",
        "next" to "66e5f5ae86b88dbcbb011361be54945d1babd10dfae91775b4cdd20721ac537c",
        "scopedNext" to "66e5f5ae86b88dbcbb011361be54945d1babd10dfae91775b4cdd20721ac537c",
        "tv" to "b9579d34e3a00c05cc7563d39645713aae2f75679efcd1cf3e9ab8defcef8a73",
        "alternate" to "06d919aaa19f63205f35f762ff3627f4dd56a825cc1e7cef938ec72c7db4be6c",
        "ac" to "f48bb84aba3e5833b1e3e092f57d5b16ae8067b57e34984960f6b9c62e75d817"
    )

    private fun fingerprint(label: String, rows: List<IrSignalMatchCandidate>) {
        val ordered = rows.joinToString("\n") {
            "${it.model.remoteId}|${it.score.toBits()}|${it.matchedKeyType}|${it.matchedKeyName}|${it.acProtocolId}"
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(ordered.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("$label count=${rows.size}", expected.getValue(label), hash)
    }

    private fun RemoteButton.capture() = IrSignal.Raw(frequencyHz, rawPattern.toIntArray())

    @Test
    fun firstLookupHotLookupNextKeyAndRebuildKeepEveryHit() = runBlocking {
        AppStrings.initialize(app)
        val id = "R_tv_58_80_66"
        val ac = AcSignalStore(app)
        val fixture = IrDatabaseRepository(app, ac)
        val model = fixture.getRemotesForBrand(1, 58).single { it.remoteId == id }
        val buttons = fixture.buildRemoteProfile(model).buttons
        val power = buttons.single { it.sourceKeyType == 800 }.capture()
        val volume = buttons.single { it.sourceKeyType == 809 }.capture()
        val cold = Samples("first")
        val hot = Samples("hot")
        val next = Samples("volume")
        val rebuild = Samples("rebuild")
        val brand = Samples("brand")
        var reference: List<IrSignalMatchCandidate>? = null
        repeat(3) { sample ->
            val catalog = IrDatabaseRepository(app, ac)
            catalog.getCategories() // Open the installed database before timing a fresh repository index.
            val scoped = brand.measure { catalog.matchCapturedSignal(power, 1, 58) }
            assertEquals(44, scoped.count { it.score == 1f })
            val all = cold.measure { catalog.matchCapturedSignal(power) }
            if (reference == null) reference = all else assertEquals(reference, all)
            val pinned = checkNotNull(catalog.index().get())
            assertEquals(scoped, catalog.matchCapturedSignal(power, 1, 58))
            val narrowed = catalog.matchCaptureKey(volume, 809, scoped, 1, 58)
            assertEquals(listOf(model), narrowed.map { it.model })
            val second = catalog.matchCaptureKey(volume, 809, all, null, null)
            assertTrue(second.any { it.model == model && it.score == 1f })
            repeat(3) {
                assertEquals(all, hot.measure { catalog.matchCapturedSignal(power) })
                assertEquals(second, next.measure { catalog.matchCaptureKey(volume, 809, all, null, null) })
            }
            assertTrue(pinned === catalog.index().get())
            if (sample == 0) {
                fingerprint("power", all)
                fingerprint("brand", scoped)
                fingerprint("next", second)
                fingerprint("scopedNext", narrowed)
                fingerprint("tv", catalog.matchCapturedSignal(power, categoryId = 1))
                val alternateModel = catalog.getRemotesForBrand(1, 12).single { it.remoteId == "R_tv_12_116_326" }
                val key = catalog.buildRemoteProfile(alternateModel).buttons.single { it.sourceKeyType == 809 }
                val alternate = IrSignal.Raw(key.alternateFrequencyHz, key.alternateRawPattern.toIntArray())
                val alternating = catalog.matchCapturedSignal(alternate)
                assertEquals(809, alternating.single { it.model == alternateModel }.matchedKeyType)
                fingerprint("alternate", alternating)
                val frame = ac.encode(27, AcSettings(powerOn = true, temperature = 16, mode = AcMode.COOL,
                    fanSpeed = AcFanSpeed.HIGH), AcAction.POWER_ON).first()
                val acHits = catalog.matchCapturedSignal(frame)
                assertTrue(acHits.any { it.acProtocolId == 27 && it.score >= 0.9f })
                fingerprint("ac", acHits)
                val noise = IrSignal.Raw(38_000, intArrayOf(137, 2911, 777, 13, 8191, 211, 4441, 199))
                assertTrue(catalog.matchCapturedSignal(noise).isEmpty())
            }
            catalog.index().clear()
            assertEquals(all, rebuild.measure { catalog.matchCapturedSignal(power) })
            catalog.index().clear()
        }
        listOf(cold, hot, next, rebuild, brand).forEach { it.report() }
    }

    private class CatalogReads : SQLiteDatabase.CursorFactory {
        val keys = AtomicInteger()
        val signals = AtomicInteger()
        @Volatile var onFirstSignal: (() -> Unit)? = null

        override fun newCursor(
            db: SQLiteDatabase,
            driver: android.database.sqlite.SQLiteCursorDriver,
            editTable: String?,
            query: android.database.sqlite.SQLiteQuery
        ): SQLiteCursor = object : SQLiteCursor(driver, editTable, query) {
            override fun getBlob(column: Int): ByteArray {
                when (getColumnName(column)) {
                    "data" -> keys.incrementAndGet()
                    "pulses" -> if (signals.incrementAndGet() == 1) onFirstSignal?.invoke()
                }
                return super.getBlob(column)
            }
        }
    }

    @Test
    fun cancelledBuildIsDiscardedConcurrentLookupsShareOneScanAndHotKeysReadNoBlobs() = runBlocking {
        AppStrings.initialize(app)
        val fixture = IrDatabaseRepository(app)
        val target = "R_tv_12_116_326"
        val model = fixture.getRemotesForBrand(1, 12).single { it.remoteId == target }
        val buttons = fixture.buildRemoteProfile(model).buttons
        val power = buttons.single { it.sourceKeyType == 800 }.capture()
        val key = buttons.single { it.sourceKeyType == 809 }
        val alternate = IrSignal.Raw(key.alternateFrequencyHz, key.alternateRawPattern.toIntArray())
        val reads = CatalogReads()
        val path = app.getDatabasePath("catalog_v1.db").path
        SQLiteDatabase.openDatabase(path, reads, SQLiteDatabase.OPEN_READONLY).use { db ->
            val catalog = IrDatabaseRepository(app)
            IrDatabaseRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.set(catalog, db)
            val cancelled = async(start = CoroutineStart.LAZY) { catalog.matchCapturedSignal(power) }
            reads.onFirstSignal = { cancelled.cancel() }
            cancelled.start()
            cancelled.join()
            assertTrue(cancelled.isCancelled)
            assertNull(indexField.get(catalog))
            assertEquals(1, reads.signals.getAndSet(0))
            reads.onFirstSignal = null
            val results = List(3) { async { catalog.matchCapturedSignal(power) } }.awaitAll()
            val all = results.first()
            assertTrue(results.all { it == all })
            val pinned = checkNotNull(catalog.index().get())
            val keyCount = DatabaseUtils.queryNumEntries(db, "key_sets", "legacy = 0")
            val signalCount = DatabaseUtils.queryNumEntries(db, "signals")
            assertTrue(keyCount > 0 && signalCount > 0)
            assertEquals(keyCount, reads.keys.get().toLong())
            assertEquals(signalCount, reads.signals.get().toLong())
            assertEquals(all, catalog.matchCapturedSignal(power))
            val ids = all.mapTo(hashSetOf()) { it.model.remoteId }
            assertTrue(target in ids)
            assertEquals(fixture.captureKeySignals(ids), catalog.captureKeySignals(ids))
            val second = catalog.matchCaptureKey(alternate, 809, all, 1, 12)
            assertEquals(fixture.matchCaptureKey(alternate, 809, all, 1, 12), second)
            assertTrue(second.any { it.model == model && it.score == 1f })
            assertTrue(catalog.matchCaptureKey(alternate, 809, all, 1, 58).none { it.model == model })
            assertEquals(keyCount, reads.keys.get().toLong())
            assertEquals(signalCount, reads.signals.get().toLong())
            assertTrue(pinned === catalog.index().get())
        }
    }
}
