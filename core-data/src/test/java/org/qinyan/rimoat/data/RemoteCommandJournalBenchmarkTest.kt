package org.qinyan.rimoat.data

import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.testing.AppStringsResourceRule

class RemoteCommandJournalBenchmarkTest {
    @get:Rule val strings = AppStringsResourceRule()
    @get:Rule val temporary = TemporaryFolder()

    private val snapshotJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val volUpButton = RemoteButton(
        id = "vol_up",
        label = "Volume+",
        rawPattern = listOf(9000, 4500, 560, 560, 560, 1690)
    )
    private val alternatingButton = RemoteButton(
        id = "alt_key",
        label = "Mute",
        rawPattern = listOf(9000, 4500, 560, 1690),
        alternateRawPattern = listOf(8000, 4000, 560, 1120)
    )
    private val widgetButton = RemoteButton(
        id = "widget_key",
        label = "Power",
        rawPattern = listOf(9000, 4500, 560, 800)
    )

    private fun targetTvProfile(): RemoteProfile = RemoteProfile(
        id = TARGET_REMOTE_ID,
        name = "Living Room TV",
        category = DeviceCategory.TV,
        buttons = listOf(volUpButton, alternatingButton, widgetButton)
    )

    private fun targetAcProfile(settings: AcSettings = AcSettings(temperature = 26, mode = AcMode.COOL)): RemoteProfile =
        RemoteProfile(
            id = AC_REMOTE_ID,
            name = "Bedroom AC",
            category = DeviceCategory.AC,
            acProtocolId = 27,
            acSettings = settings
        )

    private fun buildSeedRecords(remoteCount: Int): Map<String, RemoteCommandRecord> {
        val map = LinkedHashMap<String, RemoteCommandRecord>(remoteCount)
        map[TARGET_REMOTE_ID] = RemoteCommandRecord(
            label = volUpButton.label,
            sentAt = 1_700_000_000_000L,
            simulated = false,
            buttonId = volUpButton.id,
            toggles = mapOf("false:${volUpButton.id}" to 0, "false:${alternatingButton.id}" to 0)
        )
        for (index in 1 until remoteCount) {
            val id = "remote_${index.toString().padStart(3, '0')}"
            map[id] = if (index % 5 == 0) {
                val baseSettings = AcSettings(
                    temperature = 18 + (index % 10),
                    mode = AcMode.entries[index % AcMode.entries.size],
                    counter = index and 1
                )
                RemoteCommandRecord(
                    label = AcAction.TEMP_UP.label,
                    sentAt = 1_700_000_000_000L + index,
                    simulated = true,
                    demoSettings = baseSettings.copy(temperature = (baseSettings.temperature + 1).coerceAtMost(30)),
                    demoBase = baseSettings,
                    demoBaseStamp = RemoteAcBaseStamp(
                        id = id,
                        category = DeviceCategory.AC,
                        acProtocolId = 27,
                        acSettings = baseSettings,
                        lastSentAt = 1_700_000_000_000L + index
                    )
                )
            } else {
                RemoteCommandRecord(
                    label = "Key $index",
                    sentAt = 1_700_000_000_000L + index,
                    simulated = false,
                    buttonId = "btn_${index % 12}",
                    toggles = mapOf(
                        "false:power" to (index and 1),
                        "false:vol_up" to ((index + 1) and 1),
                        "false:mute" to (index and 1)
                    )
                )
            }
        }
        return map
    }

    private class OpSample(val submitNanos: Long) {
        val lockRecorded = AtomicBoolean(false)
        @Volatile var queueNanos: Long = 0L
        @Volatile var transmitNanos: Long = 0L
        @Volatile var serializeNanos: Long = 0L
        @Volatile var flushNanos: Long = 0L
        @Volatile var totalNanos: Long = 0L
        @Volatile var payloadBytes: Int = 0
    }

    private class OpTrace(val sample: OpSample) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<OpTrace>
    }

    private data class StageStats(
        val medianMs: Double,
        val p95Ms: Double
    )

    private data class WorkloadMetrics(
        val scale: Int,
        val workload: String,
        val mode: CommandJournalPersistenceMode,
        val succeeded: Int,
        val appSucceeded: Int,
        val widgetSucceeded: Int,
        val explicitlyRejected: Int,
        val avgPayloadBytes: Int,
        val queue: StageStats,
        val transmit: StageStats,
        val serialize: StageStats,
        val flush: StageStats,
        val total: StageStats,
        val emittedHeadMicros: List<Int>,
        val finalRecord: RemoteCommandRecord
    )

    private class SlowJournalFileIo(
        private val delegate: CommandJournalFileIo = CommandJournalFileIo.Default,
        private val syncBaseDelayMs: Double = SYNC_BASE_DELAY_MS,
        private val atomicReplaceOverheadMs: Double = ATOMIC_REPLACE_OVERHEAD_MS,
        private val perKiBWriteDelayMs: Double = PER_KIB_WRITE_DELAY_MS
    ) : CommandJournalFileIo {
        override fun writeSnapshot(target: File, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8).size
            val delayMs = atomicReplaceOverheadMs + syncBaseDelayMs + (bytes / 1024.0) * perKiBWriteDelayMs
            preciseDelayNanos((delayMs * 1_000_000.0).toLong())
            delegate.writeSnapshot(target, text)
        }

        override fun appendDelta(logFile: File, lineWithNewline: String) {
            val bytes = lineWithNewline.toByteArray(Charsets.UTF_8).size
            val delayMs = (bytes / 1024.0) * perKiBWriteDelayMs
            preciseDelayNanos((delayMs * 1_000_000.0).toLong())
            delegate.appendDelta(logFile, lineWithNewline)
        }

        override fun syncDeltaLog(logFile: File) {
            preciseDelayNanos((syncBaseDelayMs * 1_000_000.0).toLong())
            delegate.syncDeltaLog(logFile)
        }

        override fun deleteDeltaLog(logFile: File): Boolean = delegate.deleteDeltaLog(logFile)
    }

    private fun summarize(nanos: List<Long>): StageStats {
        if (nanos.isEmpty()) return StageStats(0.0, 0.0)
        val sorted = nanos.sorted()
        val n = sorted.size
        val medianNanos = if (n % 2 == 0) {
            (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
        } else {
            sorted[n / 2].toDouble()
        }
        val p95Index = (ceil(0.95 * n).toInt() - 1).coerceIn(0, n - 1)
        return StageStats(
            medianMs = medianNanos / 1_000_000.0,
            p95Ms = sorted[p95Index] / 1_000_000.0
        )
    }

    private fun runSequentialWorkload(
        scale: Int,
        workloadName: String,
        buttonId: String,
        seedSnapshotText: String,
        mode: CommandJournalPersistenceMode
    ): WorkloadMetrics = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json").apply { writeText(seedSnapshotText) }
        val profile = targetTvProfile()
        val activeOp = AtomicReference<OpSample?>(null)
        val slowIo = SlowJournalFileIo()
        val journal = RemoteCommandJournal.create(
            file = journalFile,
            persistenceMode = mode,
            fileIo = slowIo,
            onWriteSample = { sample ->
                activeOp.get()?.let {
                    it.serializeNanos += sample.serializeNanos
                    it.flushNanos += sample.flushNanos
                    it.payloadBytes += sample.payloadBytes
                }
            }
        )
        journal.load()

        val formalEmitted = CopyOnWriteArrayList<Int>()
        val recordingFormal = AtomicBoolean(false)
        val executor = RemoteCommandExecutor(
            readProfile = { id ->
                currentCoroutineContext()[OpTrace]?.sample?.let { op ->
                    if (op.lockRecorded.compareAndSet(false, true)) {
                        op.queueNanos = System.nanoTime() - op.submitNanos
                    }
                    activeOp.set(op)
                }
                if (id == profile.id) profile else null
            },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { signals, _, _, before ->
                before()
                val txStart = System.nanoTime()
                preciseDelayNanos((TRANSMIT_DELAY_MS * 1_000_000.0).toLong())
                val txEnd = System.nanoTime()
                activeOp.get()?.let { it.transmitNanos += txEnd - txStart }
                if (recordingFormal.get()) {
                    signals.forEach { signal ->
                        formalEmitted += (signal as IrSignal.Raw).patternMicros.first()
                    }
                }
                TransmissionReceipt(simulated = false)
            },
            journal = journal
        )

        repeat(WARMUP_OPS) {
            activeOp.set(null)
            val result = executor.executeButton(profile.id, buttonId, owner = "warmup", rejectIfBusy = false)
            assertNotNull(result)
            assertNull(result!!.warning)
        }

        recordingFormal.set(true)
        val samples = ArrayList<OpSample>(MEASURED_OPS)
        var succeeded = 0
        var rejected = 0
        repeat(MEASURED_OPS) { index ->
            val op = OpSample(System.nanoTime())
            try {
                val result = withContext(OpTrace(op)) {
                    executor.executeButton(profile.id, buttonId, owner = "formal_$index", rejectIfBusy = false)
                }
                op.totalNanos = System.nanoTime() - op.submitNanos
                assertNotNull(result)
                assertNull(result!!.warning)
                samples += op
                succeeded++
            } catch (e: UiTextException) {
                if (e.uiText == UiText.Resource(R.string.msg_sending_busy)) {
                    rejected++
                } else {
                    throw e
                }
            } finally {
                activeOp.set(null)
            }
        }

        val reloaded = RemoteCommandJournal(journalFile)
        reloaded.load()
        assertEquals(journal.records.value, reloaded.records.value)
        assertEquals(scale, reloaded.records.value.size)

        WorkloadMetrics(
            scale = scale,
            workload = workloadName,
            mode = mode,
            succeeded = succeeded,
            appSucceeded = succeeded,
            widgetSucceeded = 0,
            explicitlyRejected = rejected,
            avgPayloadBytes = samples.map { it.payloadBytes }.average().toInt(),
            queue = summarize(samples.map { it.queueNanos }),
            transmit = summarize(samples.map { it.transmitNanos }),
            serialize = summarize(samples.map { it.serializeNanos }),
            flush = summarize(samples.map { it.flushNanos }),
            total = summarize(samples.map { it.totalNanos }),
            emittedHeadMicros = formalEmitted.toList(),
            finalRecord = reloaded.records.value.getValue(profile.id)
        )
    }

    private fun runConcurrentAppWidgetWorkload(
        scale: Int,
        seedSnapshotText: String,
        mode: CommandJournalPersistenceMode
    ): WorkloadMetrics = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json").apply { writeText(seedSnapshotText) }
        val profile = targetTvProfile()
        val activeOp = AtomicReference<OpSample?>(null)
        val slowIo = SlowJournalFileIo()
        val journal = RemoteCommandJournal.create(
            file = journalFile,
            persistenceMode = mode,
            fileIo = slowIo,
            onWriteSample = { sample ->
                activeOp.get()?.let {
                    it.serializeNanos += sample.serializeNanos
                    it.flushNanos += sample.flushNanos
                    it.payloadBytes += sample.payloadBytes
                }
            }
        )
        journal.load()

        val formalEmitted = CopyOnWriteArrayList<Int>()
        val recordingFormal = AtomicBoolean(false)
        val executor = RemoteCommandExecutor(
            readProfile = { id ->
                currentCoroutineContext()[OpTrace]?.sample?.let { op ->
                    if (op.lockRecorded.compareAndSet(false, true)) {
                        op.queueNanos = System.nanoTime() - op.submitNanos
                    }
                    activeOp.set(op)
                }
                if (id == profile.id) profile else null
            },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { signals, _, _, before ->
                before()
                val txStart = System.nanoTime()
                preciseDelayNanos((TRANSMIT_DELAY_MS * 1_000_000.0).toLong())
                val txEnd = System.nanoTime()
                activeOp.get()?.let { it.transmitNanos += txEnd - txStart }
                if (recordingFormal.get()) {
                    signals.forEach { signal ->
                        formalEmitted += (signal as IrSignal.Raw).patternMicros.first()
                    }
                }
                TransmissionReceipt(simulated = false)
            },
            journal = journal
        )

        repeat(WARMUP_OPS) {
            activeOp.set(null)
            executor.executeButton(profile.id, volUpButton.id, owner = "warmup_app", rejectIfBusy = false)
            executor.executeButton(profile.id, widgetButton.id, owner = "warmup_widget", rejectIfBusy = true)
        }
        activeOp.set(null)

        recordingFormal.set(true)
        val succeededSamples = CopyOnWriteArrayList<OpSample>()
        val appSucceeded = AtomicInteger(0)
        val widgetSucceeded = AtomicInteger(0)
        val explicitRejects = AtomicInteger(0)
        val unexpectedErrors = CopyOnWriteArrayList<Throwable>()

        coroutineScope {
            val jobs = ArrayList<kotlinx.coroutines.Job>(MEASURED_OPS * 2)
            val startNanos = System.nanoTime()
            val cadenceNanos = (CONCURRENT_ROUND_CADENCE_MS * 1_000_000.0).toLong()
            val widgetOffsetNanos = (CONCURRENT_WIDGET_OFFSET_MS * 1_000_000.0).toLong()
            for (round in 0 until MEASURED_OPS) {
                val appDue = startNanos + round * cadenceNanos
                preciseDelayNanos(appDue - System.nanoTime())
                jobs += launch(Dispatchers.Default) {
                    val op = OpSample(System.nanoTime())
                    try {
                        val result = withContext(OpTrace(op)) {
                            executor.executeButton(profile.id, volUpButton.id, owner = "app_$round", rejectIfBusy = false)
                        }
                        op.totalNanos = System.nanoTime() - op.submitNanos
                        checkNotNull(result)
                        check(result.warning == null)
                        succeededSamples += op
                        appSucceeded.incrementAndGet()
                    } catch (t: Throwable) {
                        unexpectedErrors += t
                    }
                }

                val widgetDue = appDue + widgetOffsetNanos
                preciseDelayNanos(widgetDue - System.nanoTime())
                jobs += launch(Dispatchers.Default) {
                    val op = OpSample(System.nanoTime())
                    try {
                        val result = withContext(OpTrace(op)) {
                            executor.executeButton(profile.id, widgetButton.id, owner = "widget_$round", rejectIfBusy = true)
                        }
                        op.totalNanos = System.nanoTime() - op.submitNanos
                        checkNotNull(result)
                        check(result.warning == null)
                        succeededSamples += op
                        widgetSucceeded.incrementAndGet()
                    } catch (e: UiTextException) {
                        if (e.uiText == UiText.Resource(R.string.msg_sending_busy)) {
                            explicitRejects.incrementAndGet()
                        } else {
                            unexpectedErrors += e
                        }
                    } catch (t: Throwable) {
                        unexpectedErrors += t
                    }
                }
            }
            jobs.forEach { it.join() }
        }

        assertTrue("Unexpected concurrent errors: $unexpectedErrors", unexpectedErrors.isEmpty())
        assertEquals(MEASURED_OPS, appSucceeded.get())
        assertEquals(MEASURED_OPS, widgetSucceeded.get() + explicitRejects.get())
        assertEquals(appSucceeded.get() + widgetSucceeded.get(), formalEmitted.size)

        val reloaded = RemoteCommandJournal(journalFile)
        reloaded.load()
        assertEquals(journal.records.value, reloaded.records.value)
        assertEquals(scale, reloaded.records.value.size)

        val samples = succeededSamples.toList()
        WorkloadMetrics(
            scale = scale,
            workload = "app_widget_concurrent_30",
            mode = mode,
            succeeded = appSucceeded.get() + widgetSucceeded.get(),
            appSucceeded = appSucceeded.get(),
            widgetSucceeded = widgetSucceeded.get(),
            explicitlyRejected = explicitRejects.get(),
            avgPayloadBytes = samples.map { it.payloadBytes }.average().toInt(),
            queue = summarize(samples.map { it.queueNanos }),
            transmit = summarize(samples.map { it.transmitNanos }),
            serialize = summarize(samples.map { it.serializeNanos }),
            flush = summarize(samples.map { it.flushNanos }),
            total = summarize(samples.map { it.totalNanos }),
            emittedHeadMicros = formalEmitted.toList(),
            finalRecord = reloaded.records.value.getValue(profile.id)
        )
    }

    @Test
    fun benchmarkFullRewriteVsAppendDeltaAcrossScalesAndWorkloads() {
        val report = StringBuilder()
        report.appendLine("=== Command Journal Benchmark (JVM Local) ===")
        report.appendLine(
            "env: os=${System.getProperty("os.name")} arch=${System.getProperty("os.arch")} " +
                "java=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()}"
        )
        report.appendLine(
            "samples: warmup=$WARMUP_OPS measured=$MEASURED_OPS " +
                "transmitDelayMs=$TRANSMIT_DELAY_MS syncBaseDelayMs=$SYNC_BASE_DELAY_MS " +
                "atomicReplaceOverheadMs=$ATOMIC_REPLACE_OVERHEAD_MS perKiBWriteDelayMs=$PER_KIB_WRITE_DELAY_MS " +
                "concurrentCadenceMs=$CONCURRENT_ROUND_CADENCE_MS widgetOffsetMs=$CONCURRENT_WIDGET_OFFSET_MS"
        )
        report.appendLine(
            "scale | workload | mode | ok(app/widget) | rejected | avgBytes | " +
                "queue_p50/p95(ms) | tx_p50/p95(ms) | ser_p50/p95(ms) | flush_p50/p95(ms) | total_p50/p95(ms)"
        )

        for (scale in listOf(1, 50, 500)) {
            val seedText = snapshotJson.encodeToString(buildSeedRecords(scale))

            val volBefore = runSequentialWorkload(
                scale, "volume_up_30", volUpButton.id, seedText, CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE
            )
            val volAfter = runSequentialWorkload(
                scale, "volume_up_30", volUpButton.id, seedText, CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION
            )
            assertEquals(MEASURED_OPS, volBefore.succeeded)
            assertEquals(MEASURED_OPS, volAfter.succeeded)
            assertEquals(0, volBefore.explicitlyRejected)
            assertEquals(0, volAfter.explicitlyRejected)
            assertEquals(volBefore.emittedHeadMicros, volAfter.emittedHeadMicros)
            assertEquals(volBefore.finalRecord.toggles, volAfter.finalRecord.toggles)
            assertEquals(volBefore.finalRecord.buttonId, volAfter.finalRecord.buttonId)

            val altBefore = runSequentialWorkload(
                scale, "alternating_30", alternatingButton.id, seedText, CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE
            )
            val altAfter = runSequentialWorkload(
                scale, "alternating_30", alternatingButton.id, seedText, CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION
            )
            assertEquals(MEASURED_OPS, altBefore.succeeded)
            assertEquals(MEASURED_OPS, altAfter.succeeded)
            assertEquals(altBefore.emittedHeadMicros, altAfter.emittedHeadMicros)
            assertEquals(MEASURED_OPS, altAfter.emittedHeadMicros.size)
            for (i in 1 until altAfter.emittedHeadMicros.size) {
                assertTrue(
                    "Alternating signal must flip on every press at index $i",
                    altAfter.emittedHeadMicros[i] != altAfter.emittedHeadMicros[i - 1]
                )
            }
            assertEquals(altBefore.finalRecord.toggles, altAfter.finalRecord.toggles)

            val concBefore = runConcurrentAppWidgetWorkload(
                scale, seedText, CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE
            )
            val concAfter = runConcurrentAppWidgetWorkload(
                scale, seedText, CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION
            )

            if (scale >= 50) {
                assertTrue(
                    "Append delta payload (${volAfter.avgPayloadBytes} B) must stay smaller than full rewrite (${volBefore.avgPayloadBytes} B)",
                    volAfter.avgPayloadBytes < volBefore.avgPayloadBytes
                )
                assertTrue(
                    "Append delta payload (${altAfter.avgPayloadBytes} B) must stay smaller than full rewrite (${altBefore.avgPayloadBytes} B)",
                    altAfter.avgPayloadBytes < altBefore.avgPayloadBytes
                )
                assertTrue(
                    "Append delta payload (${concAfter.avgPayloadBytes} B) must stay smaller than full rewrite (${concBefore.avgPayloadBytes} B)",
                    concAfter.avgPayloadBytes < concBefore.avgPayloadBytes
                )
            }

            listOf(volBefore, volAfter, altBefore, altAfter, concBefore, concAfter).forEach { m ->
                val modeTag = if (m.mode == CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE) "BEFORE" else "AFTER"
                report.appendLine(
                    String.format(
                        Locale.US,
                        "%5d | %-24s | %-6s | %2d (%2d/%2d) | %8d | %8d | " +
                            "%7.3f/%7.3f | %7.3f/%7.3f | %7.3f/%7.3f | %7.3f/%7.3f | %7.3f/%7.3f",
                        m.scale,
                        m.workload,
                        modeTag,
                        m.succeeded,
                        m.appSucceeded,
                        m.widgetSucceeded,
                        m.explicitlyRejected,
                        m.avgPayloadBytes,
                        m.queue.medianMs,
                        m.queue.p95Ms,
                        m.transmit.medianMs,
                        m.transmit.p95Ms,
                        m.serialize.medianMs,
                        m.serialize.p95Ms,
                        m.flush.medianMs,
                        m.flush.p95Ms,
                        m.total.medianMs,
                        m.total.p95Ms
                    )
                )
            }
        }
        println(report.toString())
    }

    @Test
    fun preservesOrderAcCounterAlternatingCodesAndRealMockIsolationAcrossRestart() = runBlocking {
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val tv = targetTvProfile()
        var ac = targetAcProfile(AcSettings(temperature = 26, mode = AcMode.COOL, counter = 0))
        var route = TransmitterType.BUILT_IN

        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val sentOwners = CopyOnWriteArrayList<String>()
        val sentHeads = CopyOnWriteArrayList<Int>()
        val encodedCounters = CopyOnWriteArrayList<Int>()
        var signalsPerAcEncode = 1

        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
                encodedCounters += settings.counter
                return List(signalsPerAcEncode) {
                    IrSignal.Raw(patternMicros = intArrayOf(9000 + settings.temperature, 4500, 560))
                }
            }
        }

        val journal = RemoteCommandJournal(journalFile)
        val executor = RemoteCommandExecutor(
            readProfile = { id ->
                when (id) {
                    tv.id -> tv
                    ac.id -> ac
                    else -> null
                }
            },
            commitSettings = { id, settings ->
                if (id == ac.id) ac = ac.copy(acSettings = settings)
            },
            encoder = encoder,
            route = { route },
            transmit = { signals, owner, selectedRoute, before ->
                before()
                if (owner == "order_0") {
                    firstEntered.complete(Unit)
                    releaseFirst.await()
                }
                owner?.let { sentOwners += it }
                signals.forEach { sentHeads += (it as IrSignal.Raw).patternMicros.first() }
                TransmissionReceipt(simulated = selectedRoute == TransmitterType.MOCK)
            },
            journal = journal
        )

        // 1) Strict FIFO order for queued commands using deterministic synchronization.
        withTimeout(5_000) {
            val j0 = launch(Dispatchers.Default) { executor.executeButton(tv.id, alternatingButton.id, owner = "order_0") }
            firstEntered.await()
            val j1 = launch(start = CoroutineStart.UNDISPATCHED) { executor.executeButton(tv.id, alternatingButton.id, owner = "order_1") }
            val j2 = launch(start = CoroutineStart.UNDISPATCHED) { executor.executeButton(tv.id, alternatingButton.id, owner = "order_2") }
            releaseFirst.complete(Unit)
            listOf(j0, j1, j2).forEach { it.join() }
        }
        assertEquals(listOf("order_0", "order_1", "order_2"), sentOwners.toList())
        assertEquals(listOf(9000, 8000, 9000), sentHeads.toList())

        // 2) Mock mode maintains an independent alternating parity and never mutates real toggles.
        route = TransmitterType.MOCK
        executor.executeButton(tv.id, alternatingButton.id, owner = "mock_0")
        executor.executeButton(tv.id, alternatingButton.id, owner = "mock_1")
        route = TransmitterType.BUILT_IN
        executor.executeButton(tv.id, alternatingButton.id, owner = "real_resume")
        assertEquals(listOf(9000, 8000, 9000, 9000, 8000, 8000), sentHeads.toList())

        // 3) Stateful AC counter & real/mock isolation.
        signalsPerAcEncode = 1
        executor.executeAcCommand(ac.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP), owner = "ac_real_1")
        assertEquals(27, ac.acSettings.temperature)
        assertEquals(1, ac.acSettings.counter)

        signalsPerAcEncode = 2
        executor.executeAcCommand(ac.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP), owner = "ac_real_2")
        assertEquals(28, ac.acSettings.temperature)
        assertEquals(1, ac.acSettings.counter) // (1 + 2) and 1 == 1

        route = TransmitterType.MOCK
        signalsPerAcEncode = 1
        executor.executeAcCommand(ac.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP), owner = "ac_mock_1")
        assertEquals(28, ac.acSettings.temperature)
        assertEquals(1, ac.acSettings.counter)
        assertEquals(29, journal.records.value.getValue(ac.id).demoSettings?.temperature)
        assertEquals(0, journal.records.value.getValue(ac.id).demoSettings?.counter)

        route = TransmitterType.BUILT_IN
        executor.executeAcCommand(ac.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP), owner = "ac_real_3")
        assertEquals(29, ac.acSettings.temperature)
        assertEquals(0, ac.acSettings.counter)
        assertEquals(listOf(0, 1, 1, 1), encodedCounters.toList())

        // 4) Cold restart restores both TV toggles and AC records identically.
        val reloaded = RemoteCommandJournal(journalFile)
        reloaded.load()
        assertEquals(journal.records.value, reloaded.records.value)
        assertEquals(0, reloaded.records.value.getValue(tv.id).toggles["false:${alternatingButton.id}"])
        assertEquals(0, reloaded.records.value.getValue(tv.id).toggles["true:${alternatingButton.id}"])
        assertNull(reloaded.records.value.getValue(ac.id).demoSettings)
    }

    @Test
    fun boundedBusyRejectionNeverQueuesOrSilentlyDropsOrReplays() = runBlocking {
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val tv = targetTvProfile()
        val txEntered = CompletableDeferred<Unit>()
        val allowTxFinish = CompletableDeferred<Unit>()
        val transmitCount = AtomicInteger(0)

        val executor = RemoteCommandExecutor(
            readProfile = { id -> if (id == tv.id) tv else null },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, owner, _, before ->
                before()
                transmitCount.incrementAndGet()
                if (owner == "app_active") {
                    txEntered.complete(Unit)
                    allowTxFinish.await()
                }
                TransmissionReceipt(simulated = false)
            },
            journal = RemoteCommandJournal(journalFile)
        )

        withTimeout(5_000) {
            val active = async(Dispatchers.Default) {
                executor.executeButton(tv.id, volUpButton.id, owner = "app_active", rejectIfBusy = false)
            }
            txEntered.await()

            val widgetOutcomes = (1..5).map { idx ->
                async(Dispatchers.Default) {
                    runCatching {
                        executor.executeButton(tv.id, widgetButton.id, owner = "widget_$idx", rejectIfBusy = true)
                    }
                }
            }.awaitAll()

            assertEquals(5, widgetOutcomes.count { outcome ->
                val ex = outcome.exceptionOrNull() as? UiTextException
                ex?.uiText == UiText.Resource(R.string.msg_sending_busy)
            })
            assertEquals(1, transmitCount.get())

            allowTxFinish.complete(Unit)
            assertNotNull(active.await())
        }

        // Rejected commands must never be queued or replayed after unlock.
        assertEquals(1, transmitCount.get())
        val afterUnlock = executor.executeButton(tv.id, widgetButton.id, owner = "widget_after", rejectIfBusy = true)
        assertNotNull(afterUnlock)
        assertEquals(2, transmitCount.get())
    }

    @Test
    fun writeFailureSurfacesWarningRecoversPendingAcAndRejectsDirectoryTarget() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val tv = targetTvProfile()
        val failAppends = AtomicBoolean(true)
        val transmitCount = AtomicInteger(0)

        val flakyIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) {
                CommandJournalFileIo.Default.writeSnapshot(target, text)
            }

            override fun appendDelta(logFile: File, lineWithNewline: String) {
                if (failAppends.get()) throw IOException("Injected append failure")
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)
            }

            override fun deleteDeltaLog(logFile: File): Boolean =
                CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }

        val journal = RemoteCommandJournal.create(file = journalFile, fileIo = flakyIo)
        val executor = RemoteCommandExecutor(
            readProfile = { id -> if (id == tv.id) tv else null },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                transmitCount.incrementAndGet()
                TransmissionReceipt(simulated = false)
            },
            journal = journal
        )

        // 1) Journal append failure surfaces warning without swallowing or replaying transmission.
        val failedResult = executor.executeButton(tv.id, volUpButton.id)!!
        assertEquals(1, transmitCount.get())
        assertEquals(UiText.Resource(R.string.msg_sent_record_failed), failedResult.warning)
        assertNull(journal.records.value[tv.id])

        // 2) Subsequent write succeeds after storage recovers and persists across restart.
        failAppends.set(false)
        val recoveredResult = executor.executeButton(tv.id, volUpButton.id)!!
        assertEquals(2, transmitCount.get())
        assertNull(recoveredResult.warning)
        val reloadedTv = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(volUpButton.id, reloadedTv.records.value.getValue(tv.id).buttonId)

        // 3) Authoritative AC commit failure surfaces warning without mutating persisted settings; recovery sends cleanly.
        val acJournalFile = File(temporary.newFolder(), "ac-commands.json")
        var acProfile = targetAcProfile(AcSettings(temperature = 26, mode = AcMode.COOL))
        val failAcCommit = AtomicBoolean(true)
        val acTransmitCount = AtomicInteger(0)
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
        }
        val acExecutor = RemoteCommandExecutor(
            readProfile = { id -> if (id == acProfile.id) acProfile else null },
            commitSettings = { _, settings ->
                if (failAcCommit.get()) throw IOException("Authoritative DB unavailable")
                acProfile = acProfile.copy(acSettings = settings)
            },
            encoder = encoder,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                acTransmitCount.incrementAndGet()
                TransmissionReceipt(simulated = false)
            },
            journal = RemoteCommandJournal(acJournalFile)
        )

        val failedCommitResult = acExecutor.executeAcCommand(acProfile.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP))!!
        assertEquals(1, acTransmitCount.get())
        assertTrue(failedCommitResult.persistenceFailed)
        assertEquals(UiText.Resource(R.string.msg_sent_settings_failed), failedCommitResult.warning)
        assertEquals(26, acProfile.acSettings.temperature)

        val coldAcJournal = RemoteCommandJournal(acJournalFile).apply { load() }
        val resolved = resolveAcControlState(
            profile = acProfile,
            simulated = false,
            record = coldAcJournal.records.value[acProfile.id]
        )
        assertEquals(26, resolved.settings.temperature)

        failAcCommit.set(false)
        val recoveredAcResult = acExecutor.executeAcCommand(acProfile.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP))!!
        assertEquals(2, acTransmitCount.get())
        assertFalse(recoveredAcResult.persistenceFailed)
        assertNull(recoveredAcResult.warning)
        assertEquals(27, acProfile.acSettings.temperature)

        // 4) Directory occupying target snapshot path rejects append without creating a stray sidecar log.
        val blockedDir = temporary.newFolder()
        val blockedTarget = File(blockedDir, "remote-commands.json")
        val blockedJournal = RemoteCommandJournal(blockedTarget)
        blockedJournal.load()
        assertTrue(blockedTarget.mkdir())
        val blockedExecutor = RemoteCommandExecutor(
            readProfile = { id -> if (id == tv.id) tv else null },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                TransmissionReceipt(simulated = false)
            },
            journal = blockedJournal
        )
        val blockedResult = blockedExecutor.executeButton(tv.id, volUpButton.id)!!
        assertEquals(UiText.Resource(R.string.msg_sent_record_failed), blockedResult.warning)
        assertFalse(deltaLogFileFor(blockedTarget).exists())
        assertTrue(blockedTarget.delete())
    }

    @Test
    fun crashRecoveryHandlesLegacySnapshotTruncatedDeltaLogUncertainAcAndCompaction() = runBlocking {
        // 1) Legacy snapshot compatibility + delta overlay + truncated/corrupt UTF-8 trailing delta recovery.
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val legacySeed = mapOf(
            "legacy_tv" to RemoteCommandRecord(label = "Power", sentAt = 10L, buttonId = "power")
        )
        journalFile.writeText(snapshotJson.encodeToString(legacySeed))

        val journal = RemoteCommandJournal(journalFile)
        journal.load()
        assertEquals(legacySeed, journal.records.value)

        for (i in 1..5) {
            journal.record(
                "tv_$i",
                RemoteCommandRecord(
                    label = "Vol+$i",
                    sentAt = 100L + i,
                    buttonId = "vol_up",
                    toggles = mapOf("false:vol_up" to (i and 1))
                )
            )
        }
        val expectedBeforeCrash = journal.records.value
        val logFile = deltaLogFileFor(journalFile)
        assertTrue(logFile.exists())

        // Append a truncated JSON line ending in a split multi-byte UTF-8 sequence (simulated power loss).
        logFile.appendBytes("""{"op":"put","id":"crashed","record":{"label":"音""".toByteArray(Charsets.UTF_8) + byteArrayOf(0xE9.toByte()))

        val recovered = RemoteCommandJournal(journalFile)
        recovered.load()
        assertEquals(expectedBeforeCrash, recovered.records.value)
        assertFalse("Healing load should compact truncated delta log away", logFile.exists())

        val postHealRecord = RemoteCommandRecord(label = "AfterHeal", sentAt = 999L, buttonId = "mute")
        recovered.record("tv_after", postHealRecord)
        val reopenedAfterHeal = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(postHealRecord, reopenedAfterHeal.records.value["tv_after"])

        // 2) Legacy journal snapshot with retired AC metadata fields deserializes safely with zero auto-replay.
        val legacyAcDir = temporary.newFolder()
        val legacyAcFile = File(legacyAcDir, "remote-commands.json")
        var acProfile = targetAcProfile(AcSettings(temperature = 26, mode = AcMode.COOL))
        legacyAcFile.writeText(
            """{"${acProfile.id}":{"label":"升温","sentAt":100,"simulated":false,"acStateUncertain":true,"pendingAcSettings":{"temperature":27,"settingOrigin":"REAL_SEND","lastRealSentAtEpochMs":100}}}"""
        )
        val restartedJournal = RemoteCommandJournal(legacyAcFile).apply { load() }
        val restartedState = resolveAcControlState(
            profile = acProfile,
            simulated = false,
            record = restartedJournal.records.value[acProfile.id]
        )
        assertEquals(26, restartedState.settings.temperature)

        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL)
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) =
                listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
        }
        val manualSends = AtomicInteger(0)
        val restartedExecutor = RemoteCommandExecutor(
            readProfile = { id -> if (id == acProfile.id) acProfile else null },
            commitSettings = { _, settings -> acProfile = acProfile.copy(acSettings = settings) },
            encoder = encoder,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                manualSends.incrementAndGet()
                TransmissionReceipt(simulated = false)
            },
            journal = restartedJournal
        )
        assertEquals(0, manualSends.get())
        restartedExecutor.executeAcCommand(acProfile.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP))
        assertEquals(1, manualSends.get())
        assertEquals(27, acProfile.acSettings.temperature)

        // 3) Bounded compaction + crash between atomic snapshot write and delta-log deletion is idempotent.
        val compactDir = temporary.newFolder()
        val compactFile = File(compactDir, "remote-commands.json")
        val blockDelete = AtomicBoolean(true)
        val compactionIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) =
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

            override fun deleteDeltaLog(logFile: File): Boolean =
                if (blockDelete.get()) false else CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }
        val compactJournal = RemoteCommandJournal.create(
            file = compactFile,
            compactionEntryThreshold = 4,
            fileIo = compactionIo
        )
        for (step in 1..4) {
            compactJournal.record(
                TARGET_REMOTE_ID,
                RemoteCommandRecord(
                    label = "Step $step",
                    sentAt = step.toLong(),
                    buttonId = volUpButton.id,
                    toggles = mapOf("false:${volUpButton.id}" to (step and 1))
                )
            )
        }
        val compactLog = deltaLogFileFor(compactFile)
        assertTrue("Snapshot must be written at compaction threshold", compactFile.exists())
        assertTrue("Simulated crash left delta log alongside updated snapshot", compactLog.exists())

        // Cold reload replays [D1..D4] onto S4 and must converge to exact S4 without rolling back.
        val afterCrashReload = RemoteCommandJournal(compactFile).apply { load() }
        assertEquals("Step 4", afterCrashReload.records.value.getValue(TARGET_REMOTE_ID).label)
        assertEquals(0, afterCrashReload.records.value.getValue(TARGET_REMOTE_ID).toggles["false:${volUpButton.id}"])

        // Once deletion works again, the next write completes compaction and removes the delta log.
        blockDelete.set(false)
        compactJournal.record(
            TARGET_REMOTE_ID,
            RemoteCommandRecord(
                label = "Step 5",
                sentAt = 5L,
                buttonId = volUpButton.id,
                toggles = mapOf("false:${volUpButton.id}" to 1)
            )
        )
        assertFalse("Compaction must remove delta log once snapshot is updated", compactLog.exists())
        val finalReload = RemoteCommandJournal(compactFile).apply { load() }
        assertEquals("Step 5", finalReload.records.value.getValue(TARGET_REMOTE_ID).label)
        assertEquals(1, finalReload.records.value.getValue(TARGET_REMOTE_ID).toggles["false:${volUpButton.id}"])
    }

    @Test
    fun cancellationWhileQueuedNeverTransmitsAndPostTransmitCommitSurvivesCancellation() = runBlocking {
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val tv = targetTvProfile()

        // Part 1: Cancellation while waiting on the shared executor mutex prevents transmission.
        val firstTxEntered = CompletableDeferred<Unit>()
        val allowFirstTx = CompletableDeferred<Unit>()
        val transmitted = CopyOnWriteArrayList<Pair<String?, Int>>()

        val writeEntered = CompletableDeferred<Unit>()
        val allowWriteFinish = CountDownLatch(1)
        val pauseNextAppend = AtomicBoolean(false)
        val controlledIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) {
                if (pauseNextAppend.compareAndSet(true, false)) {
                    writeEntered.complete(Unit)
                    check(allowWriteFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting for test gate" }
                }
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)
            }

            override fun deleteDeltaLog(logFile: File): Boolean =
                CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }

        val journal = RemoteCommandJournal.create(file = journalFile, fileIo = controlledIo)
        val executor = RemoteCommandExecutor(
            readProfile = { id -> if (id == tv.id) tv else null },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { signals, owner, _, before ->
                before()
                transmitted += owner to (signals.single() as IrSignal.Raw).patternMicros.first()
                if (owner == "cmd_a") {
                    firstTxEntered.complete(Unit)
                    allowFirstTx.await()
                }
                TransmissionReceipt(simulated = false)
            },
            journal = journal
        )

        withTimeout(5_000) {
            val jobA = launch(Dispatchers.Default) {
                executor.executeButton(tv.id, alternatingButton.id, owner = "cmd_a", rejectIfBusy = false)
            }
            firstTxEntered.await()

            val jobB = launch(start = CoroutineStart.UNDISPATCHED) {
                executor.executeButton(tv.id, alternatingButton.id, owner = "cmd_b_cancelled", rejectIfBusy = false)
            }
            jobB.cancelAndJoin()
            assertTrue(jobB.isCancelled)

            allowFirstTx.complete(Unit)
            jobA.join()
        }
        assertEquals(listOf("cmd_a" to 9000), transmitted.toList())
        assertEquals(1, journal.records.value.getValue(tv.id).toggles["false:${alternatingButton.id}"])

        // Part 2: Cancellation after physical transmission still finishes NonCancellable delta persistence.
        pauseNextAppend.set(true)
        withTimeout(5_000) {
            val jobC = launch(Dispatchers.Default) {
                executor.executeButton(tv.id, alternatingButton.id, owner = "cmd_c_post_tx_cancel", rejectIfBusy = false)
            }
            writeEntered.await()
            jobC.cancel()
            allowWriteFinish.countDown()
            jobC.join()
        }
        // Toggle parity advanced to 0 because cmd_c transmitted 8000 and durably persisted under NonCancellable.
        assertEquals(0, journal.records.value.getValue(tv.id).toggles["false:${alternatingButton.id}"])

        // Follow-up command acquires unlocked mutex and emits primary 9000 next.
        val resultD = executor.executeButton(tv.id, alternatingButton.id, owner = "cmd_d_followup", rejectIfBusy = false)
        assertNotNull(resultD)
        assertEquals(
            listOf("cmd_a" to 9000, "cmd_c_post_tx_cancel" to 8000, "cmd_d_followup" to 9000),
            transmitted.toList()
        )
        val reloaded = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(1, reloaded.records.value.getValue(tv.id).toggles["false:${alternatingButton.id}"])
    }

    @Test
    fun rapidBurstRecordingSkipsHotPathFsyncCoalescesIdleSyncAndReloadsConsistently() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val appendCalls = AtomicInteger(0)
        val syncCalls = AtomicInteger(0)
        val snapshotCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)

        val spyIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) {
                snapshotCalls.incrementAndGet()
                CommandJournalFileIo.Default.writeSnapshot(target, text)
            }

            override fun appendDelta(logFile: File, lineWithNewline: String) {
                appendCalls.incrementAndGet()
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)
            }

            override fun syncDeltaLog(logFile: File) {
                syncCalls.incrementAndGet()
                CommandJournalFileIo.Default.syncDeltaLog(logFile)
            }

            override fun deleteDeltaLog(logFile: File): Boolean {
                deleteCalls.incrementAndGet()
                return CommandJournalFileIo.Default.deleteDeltaLog(logFile)
            }
        }

        val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val journal = RemoteCommandJournal.create(
                file = journalFile,
                compactionEntryThreshold = 128,
                fileIo = spyIo,
                syncScope = syncScope,
                syncDebounceMs = 80L
            )

            // 1) Rapid burst updates in-memory StateFlow immediately without calling fsync on any press.
            val burstCount = 40
            for (step in 1..burstCount) {
                val targetId = if (step % 4 == 0) "tv_burst_secondary" else TARGET_REMOTE_ID
                val nextParity = step and 1
                val record = RemoteCommandRecord(
                    label = "Burst $step",
                    sentAt = 10_000L + step,
                    simulated = false,
                    buttonId = alternatingButton.id,
                    toggles = mapOf("false:${alternatingButton.id}" to nextParity)
                )
                journal.record(targetId, record)
                assertEquals(record, journal.records.value[targetId])
            }
            assertEquals(burstCount, appendCalls.get())
            assertEquals("Hot-path delta appends must never invoke blocking fsync", 0, syncCalls.get())
            assertEquals(0, snapshotCalls.get())
            assertTrue(deltaLogFileFor(journalFile).exists())

            // Cold reload immediately sees all OS page-cache appended lines with zero async race.
            val reloadedBeforeFlush = RemoteCommandJournal(journalFile).apply { load() }
            assertEquals(journal.records.value, reloadedBeforeFlush.records.value)

            // 2) Explicit deterministic flush coalesces the entire burst into a single sync call.
            journal.flush()
            assertEquals(1, syncCalls.get())
            journal.flush()
            assertEquals("Second flush with no new dirty writes must be a no-op", 1, syncCalls.get())

            // 3) Debounced background sync coalesces another rapid burst into one idle sync.
            for (step in 1..5) {
                journal.record(
                    TARGET_REMOTE_ID,
                    RemoteCommandRecord(
                        label = "IdleSync $step",
                        sentAt = 20_000L + step,
                        buttonId = volUpButton.id,
                        toggles = mapOf("false:${volUpButton.id}" to (step and 1))
                    )
                )
            }
            withTimeout(3_000) {
                while (syncCalls.get() < 2) {
                    delay(10)
                }
            }
            assertEquals(2, syncCalls.get())
            val reloadedAfterIdleSync = RemoteCommandJournal(journalFile).apply { load() }
            assertEquals(journal.records.value, reloadedAfterIdleSync.records.value)
        } finally {
            syncScope.cancel()
        }

        // 4) Real-filesystem burst with default I/O reloads identically and flushes cleanly.
        val defaultFile = File(temporary.newFolder(), "remote-commands.json")
        val defaultJournal = RemoteCommandJournal(defaultFile)
        for (step in 1..50) {
            defaultJournal.record(
                "remote_${step % 5}",
                RemoteCommandRecord(
                    label = "Fast $step",
                    sentAt = 30_000L + step,
                    buttonId = volUpButton.id,
                    toggles = mapOf("false:${volUpButton.id}" to (step and 1))
                )
            )
        }
        val reloadedDefault = RemoteCommandJournal(defaultFile).apply { load() }
        assertEquals(defaultJournal.records.value, reloadedDefault.records.value)
        defaultJournal.flush()
        val reloadedAfterFlush = RemoteCommandJournal(defaultFile).apply { load() }
        assertEquals(defaultJournal.records.value, reloadedAfterFlush.records.value)
    }

    @Test
    fun flushCompactAndThresholdCompactionConsolidateDeltaLogDeterministically() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val snapshotWrites = AtomicInteger(0)
        val countingIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) {
                snapshotWrites.incrementAndGet()
                CommandJournalFileIo.Default.writeSnapshot(target, text)
            }

            override fun appendDelta(logFile: File, lineWithNewline: String) =
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

            override fun syncDeltaLog(logFile: File) =
                CommandJournalFileIo.Default.syncDeltaLog(logFile)

            override fun deleteDeltaLog(logFile: File): Boolean =
                CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }

        val journal = RemoteCommandJournal.create(
            file = journalFile,
            compactionEntryThreshold = 5,
            fileIo = countingIo
        )
        val deltaLog = deltaLogFileFor(journalFile)

        // 1) Explicit compact() folds pending deltas into an atomic snapshot and deletes the log.
        journal.record("tv_a", RemoteCommandRecord(label = "Power", sentAt = 1L, buttonId = "power"))
        journal.record("tv_b", RemoteCommandRecord(label = "Mute", sentAt = 2L, buttonId = "mute"))
        assertTrue(deltaLog.exists())
        assertFalse(journalFile.exists())
        assertEquals(0, snapshotWrites.get())

        journal.compact()
        assertEquals(1, snapshotWrites.get())
        assertTrue(journalFile.exists())
        assertFalse(deltaLog.exists())
        val afterManualCompact = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(journal.records.value, afterManualCompact.records.value)

        // Repeating compact() when already clean does not trigger redundant snapshot rewrites.
        journal.compact()
        assertEquals(1, snapshotWrites.get())

        // 2) Reaching the threshold compacts deterministically and leaves subsequent appends clean.
        for (step in 1..5) {
            journal.record(
                "tv_a",
                RemoteCommandRecord(
                    label = "Vol+$step",
                    sentAt = 10L + step,
                    buttonId = volUpButton.id,
                    toggles = mapOf("false:${volUpButton.id}" to (step and 1))
                )
            )
        }
        assertEquals(2, snapshotWrites.get())
        assertFalse(deltaLog.exists())

        journal.record("tv_c", RemoteCommandRecord(label = "Input", sentAt = 99L, buttonId = "input"))
        assertTrue(deltaLog.exists())
        journal.flush(compact = true)
        assertEquals(3, snapshotWrites.get())
        assertFalse(deltaLog.exists())

        val finalReload = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(setOf("tv_a", "tv_b", "tv_c"), finalReload.records.value.keys)
        assertEquals(journal.records.value, finalReload.records.value)
    }

    @Test
    fun removeRemoteAndRemoveRemotesPurgeOrphansFromMemoryAndDiskWhilePreservingSurvivors() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val journal = RemoteCommandJournal(journalFile)

        val tvKeepRecord = RemoteCommandRecord(
            label = "Volume+",
            sentAt = 100L,
            buttonId = volUpButton.id,
            toggles = mapOf("false:${volUpButton.id}" to 1)
        )
        val acKeepRecord = RemoteCommandRecord(
            label = AcAction.TEMP_UP.label,
            sentAt = 101L,
            simulated = true,
            demoSettings = AcSettings(temperature = 25, mode = AcMode.COOL)
        )
        val deleteSingleRecord = RemoteCommandRecord(label = "Power", sentAt = 102L, buttonId = "power")
        val deleteBatch1Record = RemoteCommandRecord(label = "Mute", sentAt = 103L, buttonId = "mute")
        val deleteBatch2Record = RemoteCommandRecord(label = "Home", sentAt = 104L, buttonId = "home")

        // Seed snapshot-persisted entries + delta-only entries.
        journal.record("tv_keep", tvKeepRecord)
        journal.record("ac_keep", acKeepRecord)
        journal.record("tv_delete_single", deleteSingleRecord)
        journal.record("tv_delete_batch_1", deleteBatch1Record)
        journal.compact()

        // Add delta-only entries and a delta-removed entry whose ID still appears in the sidecar log.
        journal.record("tv_delete_batch_2", deleteBatch2Record)
        journal.record("tv_removed_in_delta", RemoteCommandRecord(label = "Temp", sentAt = 105L, buttonId = "temp"))
        journal.remove("tv_removed_in_delta")
        assertTrue(deltaLog.exists())

        // 1) Single permanent deletion removes target from memory, compacts disk, and leaves no orphan.
        journal.removeRemote("tv_delete_single")
        assertNull(journal.records.value["tv_delete_single"])
        assertEquals(tvKeepRecord, journal.records.value["tv_keep"])
        assertEquals(acKeepRecord, journal.records.value["ac_keep"])
        assertEquals(deleteBatch1Record, journal.records.value["tv_delete_batch_1"])
        assertEquals(deleteBatch2Record, journal.records.value["tv_delete_batch_2"])
        assertFalse("Permanent deletion cleanup must compact away delta log", deltaLog.exists())
        assertFalse(journalFile.readText().contains("tv_delete_single"))
        assertFalse(journalFile.readText().contains("tv_removed_in_delta"))

        val reloadedAfterSingle = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(journal.records.value, reloadedAfterSingle.records.value)

        // 2) Batch permanent deletion (e.g., emptying trash) clears multiple IDs across snapshot & delta log.
        val updatedTvKeep = tvKeepRecord.copy(sentAt = 200L, toggles = mapOf("false:${volUpButton.id}" to 0))
        journal.record("tv_keep", updatedTvKeep)
        journal.record("tv_delete_batch_1", deleteBatch1Record.copy(sentAt = 201L))
        assertTrue(deltaLog.exists())

        journal.removeRemotes(setOf("tv_delete_batch_1", "tv_delete_batch_2", "never_existed"))
        assertEquals(mapOf("tv_keep" to updatedTvKeep, "ac_keep" to acKeepRecord), journal.records.value)
        assertFalse(deltaLog.exists())
        val rawSnapshot = journalFile.readText()
        assertFalse(rawSnapshot.contains("tv_delete_batch_1"))
        assertFalse(rawSnapshot.contains("tv_delete_batch_2"))
        assertTrue(rawSnapshot.contains("tv_keep"))
        assertTrue(rawSnapshot.contains("ac_keep"))

        val reloadedAfterBatch = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(mapOf("tv_keep" to updatedTvKeep, "ac_keep" to acKeepRecord), reloadedAfterBatch.records.value)

        // 3) Cold-start cleanup works even before load() has been invoked on a fresh instance.
        val coldJournal = RemoteCommandJournal(journalFile)
        coldJournal.removeRemote("ac_keep")
        assertEquals(mapOf("tv_keep" to updatedTvKeep), coldJournal.records.value)
        assertFalse(journalFile.readText().contains("ac_keep"))
        val reloadedAfterCold = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(mapOf("tv_keep" to updatedTvKeep), reloadedAfterCold.records.value)

        // 4) Even if delta-log deletion fails during cleanup, tombstones prevent resurrection on reload.
        val lockedDir = temporary.newFolder()
        val lockedFile = File(lockedDir, "remote-commands.json")
        val blockDelete = AtomicBoolean(true)
        val lockedIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) =
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

            override fun deleteDeltaLog(logFile: File): Boolean =
                if (blockDelete.get()) false else CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }
        val lockedJournal = RemoteCommandJournal.create(file = lockedFile, fileIo = lockedIo)
        lockedJournal.record("keep_me", tvKeepRecord)
        lockedJournal.record("purge_me", deleteSingleRecord)
        lockedJournal.removeRemote("purge_me")
        assertEquals(mapOf("keep_me" to tvKeepRecord), lockedJournal.records.value)

        val reloadedWithLingeringLog = RemoteCommandJournal(lockedFile).apply { load() }
        assertEquals(mapOf("keep_me" to tvKeepRecord), reloadedWithLingeringLog.records.value)

        // 5) In-memory journal removes targets cleanly as well.
        val inMemory = RemoteCommandJournal(file = null)
        inMemory.record("keep_mem", tvKeepRecord)
        inMemory.record("drop_mem_1", deleteSingleRecord)
        inMemory.record("drop_mem_2", deleteBatch1Record)
        inMemory.removeRemote("drop_mem_1")
        inMemory.removeRemotes(listOf("drop_mem_2", "missing_mem"))
        assertEquals(mapOf("keep_mem" to tvKeepRecord), inMemory.records.value)
    }

    private companion object {
        const val TARGET_REMOTE_ID = "tv_target"
        const val AC_REMOTE_ID = "ac_target"
        const val WARMUP_OPS = 5
        const val MEASURED_OPS = 30
        const val TRANSMIT_DELAY_MS = 2.0
        const val SYNC_BASE_DELAY_MS = 1.0
        const val ATOMIC_REPLACE_OVERHEAD_MS = 2.0
        const val PER_KIB_WRITE_DELAY_MS = 0.08
        const val CONCURRENT_ROUND_CADENCE_MS = 6.0
        const val CONCURRENT_WIDGET_OFFSET_MS = 4.0

        fun preciseDelayNanos(durationNanos: Long) {
            if (durationNanos <= 0L) return
            val deadline = System.nanoTime() + durationNanos
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                if (remaining > 2_000_000L) {
                    LockSupport.parkNanos(remaining - 2_000_000L)
                } else {
                    Thread.onSpinWait()
                }
            }
        }
    }
}
