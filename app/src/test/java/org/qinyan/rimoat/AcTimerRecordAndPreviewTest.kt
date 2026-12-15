package org.qinyan.rimoat

import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AC_TIMER_MILLIS_PER_MINUTE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcStateCommand
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerDraftPreview
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.previewAcTimerDraft
import org.qinyan.rimoat.data.resolveAcControlState
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.TimerCalendarDay
import org.qinyan.rimoat.i18n.localizedAcTimerSummary
import org.qinyan.rimoat.i18n.localizedDateTimeFormatter
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.i18n.localizedTimerEpochLabel
import org.qinyan.rimoat.i18n.timerCalendarDay
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
class AcTimerRecordAndPreviewTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openRepos = mutableListOf<RemoteRepository>()
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        app.deleteDatabase("rimoat.db")
        File(app.filesDir, "remotes.json").delete()
        File(app.filesDir, "rooms.json").delete()
        File(app.filesDir, "trash.json").delete()
    }

    @After
    fun tearDown() {
        openRepos.forEach { it.close() }
        openRepos.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        tempFiles.forEach { it.delete(); File("${it.path}.log").delete() }
        tempFiles.clear()
        app.deleteDatabase("rimoat.db")
    }

    private fun newRepository(): RemoteRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        return RemoteRepository(app, scope).also { openRepos += it }
    }

    private fun newJournalFile(name: String): File =
        File(app.filesDir, "$name-${System.nanoTime()}.json").also { tempFiles += it }

    private fun utcMillis(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int): Long =
        GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month1Based - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private class RecordingTimerEncoder : AcSignalEncoder {
        val encodedRequests = mutableListOf<Pair<AcSettings, AcAction>>()

        override suspend fun protocolFor(sourceRemoteId: String) = 670
        override suspend fun supportedModes(protocol: Int) = AcMode.entries
        override suspend fun availableActions(protocol: Int) = AcAction.entries.toSet()
        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean =
            action != AcAction.TIMER || AcTimerOptions.supports(protocol, settings)

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            encodedRequests += settings to action
            return listOf(IrSignal.Raw(38_000, intArrayOf(3000, 1500, 550, 550)))
        }
    }

    private fun newExecutor(
        repository: RemoteRepository,
        encoder: AcSignalEncoder,
        journal: RemoteCommandJournal,
        clock: () -> Long,
        routeProvider: () -> TransmitterType = { TransmitterType.BUILT_IN },
        shouldFailTransmit: () -> Boolean = { false },
        onPhysicalTransmit: () -> Unit = {}
    ): RemoteCommandExecutor = RemoteCommandExecutor(
        readProfile = { id -> repository.awaitLoaded(); repository.getRemote(id) },
        commitSettings = repository::updateAcSettings,
        encoder = encoder,
        route = routeProvider,
        transmit = { _, _, selectedRoute, before ->
            before()
            if (shouldFailTransmit()) throw IOException("IR transmit failed")
            val simulated = selectedRoute == TransmitterType.MOCK
            if (!simulated) onPhysicalTransmit()
            TransmissionReceipt(simulated = simulated)
        },
        journal = journal,
        readInstanceVersion = { id -> repository.awaitLoaded(); repository.remoteInstanceVersion(id) },
        commitCheckedSettings = repository::updateAcSettingsChecked,
        nowMillis = clock
    )

    private fun baseAcProfile(
        id: String = "ac_living",
        settings: AcSettings = AcSettings(powerOn = true, temperature = 26)
    ): RemoteProfile = RemoteProfile(
        id = id,
        name = "Living Room AC",
        category = DeviceCategory.AC,
        acProtocolId = 670,
        acSettings = settings
    )

    @Test
    fun scenario2200To2300ReplacementExpiryAndColdRestartPreserveRecordWithZeroSpuriousEmissions() = runBlocking {
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2300 = utcMillis(2026, 11, 8, 23, 0)
        val t0000 = utcMillis(2026, 11, 9, 0, 0)
        val t0100 = utcMillis(2026, 11, 9, 1, 0)
        val t0105 = utcMillis(2026, 11, 9, 1, 5)
        var clockMs = t2200
        var physicalTransmits = 0

        val journalFile = newJournalFile("timer-restart")
        val encoder = RecordingTimerEncoder()
        val repo1 = newRepository()
        repo1.awaitLoaded()
        repo1.saveRemote(baseAcProfile())
        val executor1 = newExecutor(
            repository = repo1,
            encoder = encoder,
            journal = RemoteCommandJournal(journalFile),
            clock = { clockMs },
            onPhysicalTransmit = { physicalTransmits++ }
        )

        // 22:00: Send 2-hour off-timer.
        executor1.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 120))
        assertEquals(1, physicalTransmits)

        val persistedAfter2200 = repo1.loadAllRemotes().single { it.id == "ac_living" }.acSettings
        assertEquals(120, persistedAfter2200.timerMinutes)
        assertEquals(t2200, persistedAfter2200.timerSentAtEpochMs)
        assertEquals(false, persistedAfter2200.timerTargetPowerOn)
        assertFalse(persistedAfter2200.timerStateUncertain)
        assertTrue(persistedAfter2200.powerOn)

        // Simulate cold restart at 23:00 (new repository + new journal + new executor).
        repo1.close()
        clockMs = t2300
        val repo2 = newRepository()
        val reloaded = repo2.loadAllRemotes().single { it.id == "ac_living" }
        assertEquals(persistedAfter2200, reloaded.acSettings)
        assertEquals(1, physicalTransmits) // Reload triggers zero IR emissions.

        val at2300 = reloaded.acSettings.evaluateTimerRecord(clockMs) as AcTimerRecordState.ActiveWithEta
        assertEquals(t0000, at2300.estimatedTriggerEpochMs)
        assertEquals(AcTimerDirection.TURN_OFF, at2300.direction)
        val draftAt2300 = previewAcTimerDraft(120, reloaded.acSettings.powerOn, clockMs) as AcTimerDraftPreview.Scheduled
        assertEquals(t0100, draftAt2300.estimatedTriggerEpochMs)
        assertEquals(1, physicalTransmits)

        // Confirming 2h at 23:00 replaces the committed record with 23:00 -> 01:00.
        val executor2 = newExecutor(
            repository = repo2,
            encoder = encoder,
            journal = RemoteCommandJournal(journalFile),
            clock = { clockMs },
            onPhysicalTransmit = { physicalTransmits++ }
        )
        executor2.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 120))
        assertEquals(2, physicalTransmits)
        val replaced = repo2.loadAllRemotes().single { it.id == "ac_living" }.acSettings
        assertEquals(t2300, replaced.timerSentAtEpochMs)
        assertEquals(120, replaced.timerMinutes)
        assertEquals(t0100, (replaced.evaluateTimerRecord(t2300) as AcTimerRecordState.ActiveWithEta).estimatedTriggerEpochMs)

        // Advance past estimated time (01:05) -> PastEstimatedTime, powerOn remains true, zero emissions!
        clockMs = t0105
        val pastState = replaced.evaluateTimerRecord(clockMs) as AcTimerRecordState.PastEstimatedTime
        assertEquals(t0100, pastState.estimatedTriggerEpochMs)
        assertEquals(5L * AC_TIMER_MILLIS_PER_MINUTE, pastState.elapsedPastMillis)
        assertTrue("Expiry must not assert the AC powered off", replaced.powerOn)
        assertEquals(2, physicalTransmits)

        val utc = TimeZone.getTimeZone("UTC")
        val summary = localizedAcTimerSummary(
            state = pastState,
            nowEpochMs = clockMs,
            context = app,
            timeFormatter = localizedDateTimeFormatter(app, includeDate = false, use24HourClock = true, timeZone = utc),
            dateTimeFormatter = localizedDateTimeFormatter(app, includeDate = true, use24HourClock = true, timeZone = utc)
        )
        assertNotNull(summary)
        assertEquals(app.getString(R.string.ac_timer_record_past_off, app.getString(R.string.control_today_time, "01:00")), summary!!.statusLine)
        assertEquals(app.getString(R.string.ac_timer_record_past_off_note), summary.cautionLine)
        assertEquals(2, physicalTransmits)
    }

    @Test
    fun failedSendAndSimulatedOperationsNeverOverwriteCommittedRealTimerRecord() = runBlocking {
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2300 = utcMillis(2026, 11, 8, 23, 0)
        var clockMs = t2200
        var route = TransmitterType.BUILT_IN
        var failTransmit = false
        var physicalTransmits = 0

        val repo = newRepository()
        repo.awaitLoaded()
        repo.saveRemote(baseAcProfile())
        val journal = RemoteCommandJournal(newJournalFile("timer-sim-fail"))
        val executor = newExecutor(
            repository = repo,
            encoder = RecordingTimerEncoder(),
            journal = journal,
            clock = { clockMs },
            routeProvider = { route },
            shouldFailTransmit = { failTransmit },
            onPhysicalTransmit = { physicalTransmits++ }
        )

        // Real send at 22:00.
        executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 120))
        val realBaseline = repo.loadAllRemotes().single { it.id == "ac_living" }.acSettings
        assertEquals(t2200, realBaseline.timerSentAtEpochMs)
        assertEquals(1, physicalTransmits)

        // Failed real send at 23:00 (new timer and cancel) must keep original record intact.
        clockMs = t2300
        failTransmit = true
        assertThrows(IOException::class.java) {
            runBlocking {
                executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 60))
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking {
                executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 0))
            }
        }
        assertEquals(realBaseline, repo.loadAllRemotes().single { it.id == "ac_living" }.acSettings)
        assertEquals(1, physicalTransmits)

        // Simulated send at 23:00 writes only to demoSettings in journal, never to Room acSettings.
        failTransmit = false
        route = TransmitterType.MOCK
        val simResult = executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 240))
        assertTrue(simResult?.simulated == true)
        assertEquals(1, physicalTransmits)
        assertEquals(realBaseline, repo.loadAllRemotes().single { it.id == "ac_living" }.acSettings)

        val simProfile = repo.getRemote("ac_living")
        val demoResolved = resolveAcControlState(simProfile, simulated = true, record = journal.records.value["ac_living"])
        assertEquals(240, demoResolved.settings.timerMinutes)
        assertEquals(t2300, demoResolved.settings.timerSentAtEpochMs)
        assertEquals(realBaseline, demoResolved.realSettings)

        // Switching back to real transmitter restores exact committed 22:00 record with 0 IR sends.
        val realResolved = resolveAcControlState(simProfile, simulated = false, record = journal.records.value["ac_living"])
        assertEquals(realBaseline, realResolved.settings)
        assertEquals(1, physicalTransmits)
    }

    @Test
    fun temperatureStepAvoidsImplicitExtensionMarksUncertaintyAndExplicitCancelClearsIt() = runBlocking {
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2230 = utcMillis(2026, 11, 8, 22, 30)
        val t2240 = utcMillis(2026, 11, 8, 22, 40)
        var clockMs = t2200

        val repo = newRepository()
        repo.awaitLoaded()
        repo.saveRemote(baseAcProfile(settings = AcSettings(powerOn = true, temperature = 25)))
        val encoder = RecordingTimerEncoder()
        val executor = newExecutor(
            repository = repo,
            encoder = encoder,
            journal = RemoteCommandJournal(newJournalFile("timer-temp")),
            clock = { clockMs }
        )

        executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 120))
        assertEquals(120, encoder.encodedRequests.last().first.timerMinutes)

        // Adjust temperature while timer is active.
        clockMs = t2230
        executor.executeAcCommand("ac_living", AcStateCommand.StepTemperature(AcAction.TEMP_UP))
        val tempRequest = encoder.encodedRequests.last()
        assertEquals(AcAction.TEMP_UP, tempRequest.second)
        assertEquals(0, tempRequest.first.timerMinutes)
        assertEquals(0, tempRequest.first.nativeState()[10].toInt())

        val afterTemp = repo.loadAllRemotes().single { it.id == "ac_living" }.acSettings
        assertEquals(26, afterTemp.temperature)
        assertEquals(0, afterTemp.timerMinutes)
        assertEquals(0L, afterTemp.timerSentAtEpochMs)
        assertEquals(false, afterTemp.timerTargetPowerOn)
        assertTrue(afterTemp.timerStateUncertain)
        assertTrue(afterTemp.isLegacyState())
        assertEquals(AcTimerRecordState.Uncertain(AcTimerDirection.TURN_OFF), afterTemp.evaluateTimerRecord(t2230))

        // Explicit cancel (0 minutes) resolves uncertainty cleanly.
        clockMs = t2240
        executor.executeAcCommand("ac_living", AcStateCommand.PerformAction(AcAction.TIMER, 0))
        val afterCancel = repo.loadAllRemotes().single { it.id == "ac_living" }.acSettings
        assertEquals(0, afterCancel.timerMinutes)
        assertEquals(0L, afterCancel.timerSentAtEpochMs)
        assertNull(afterCancel.timerTargetPowerOn)
        assertFalse(afterCancel.timerStateUncertain)
        assertEquals(AcTimerRecordState.None, afterCancel.evaluateTimerRecord(t2240))
    }

    @Test
    fun fullDayOnAndOffTimersRoundTripThroughExecutorAndRoom() = runBlocking {
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val tNextDay2200 = utcMillis(2026, 11, 9, 22, 0)
        val repo = newRepository()
        repo.awaitLoaded()
        repo.saveRemote(baseAcProfile(id = "ac_off", settings = AcSettings(powerOn = false, temperature = 24)))
        val executor = newExecutor(
            repository = repo,
            encoder = RecordingTimerEncoder(),
            journal = RemoteCommandJournal(newJournalFile("timer-1440")),
            clock = { t2200 }
        )

        executor.executeAcCommand("ac_off", AcStateCommand.PerformAction(AcAction.TIMER, 1440))
        val saved = repo.loadAllRemotes().single { it.id == "ac_off" }.acSettings
        assertFalse(saved.powerOn)
        assertEquals(1440, saved.timerMinutes)
        assertEquals(t2200, saved.timerSentAtEpochMs)
        assertEquals(true, saved.timerTargetPowerOn)

        val state = saved.evaluateTimerRecord(t2200 + 60_000L) as AcTimerRecordState.ActiveWithEta
        assertEquals(AcTimerDirection.TURN_ON, state.direction)
        assertEquals(tNextDay2200, state.estimatedTriggerEpochMs)
    }

    @Test
    fun legacyBackupImportWithoutTimerTimestampDoesNotGuessAndNewBackupRoundTripsTimerFields() = runBlocking {
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2300 = utcMillis(2026, 11, 8, 23, 0)
        val legacyJson = """
            {
              "format": "rimoat.backup",
              "version": 2,
              "exportedAt": $t2200,
              "remotes": [
                {
                  "id": "legacy_ac",
                  "name": "Bedroom AC",
                  "category": "AC",
                  "acProtocolId": 670,
                  "lastSentAt": $t2200,
                  "acSettings": {
                    "powerOn": true,
                    "temperature": 24,
                    "mode": "COOL",
                    "fanSpeed": "AUTO",
                    "timerMinutes": 120
                  }
                }
              ]
            }
        """.trimIndent()

        val decodedLegacy = RemoteBackupCodec.decodeBackup(legacyJson)
        val repo = newRepository()
        repo.awaitLoaded()
        repo.importBackup(decodedLegacy, mapOf("legacy_ac" to ConflictChoice.OVERWRITE))

        val imported = repo.loadAllRemotes().single { it.id == "legacy_ac" }
        assertEquals(t2200, imported.lastSentAt)
        assertEquals(120, imported.acSettings.timerMinutes)
        assertEquals(0L, imported.acSettings.timerSentAtEpochMs)
        assertNull(imported.acSettings.timerTargetPowerOn)
        assertFalse(imported.acSettings.timerStateUncertain)

        val recordState = imported.acSettings.evaluateTimerRecord(t2300)
        assertEquals(
            AcTimerRecordState.ActiveUnknownTimestamp(120, AcTimerDirection.TURN_OFF),
            recordState
        )
        val summary = localizedAcTimerSummary(recordState, t2300, app)!!
        assertEquals(
            app.getString(R.string.ac_timer_record_unknown_time_off, localizedTimerDurationLabel(120, app)),
            summary.statusLine
        )
        assertEquals(app.getString(R.string.ac_timer_record_unknown_time_note), summary.detailLine)

        // New backup round-trip preserves committed timestamp, direction, and uncertainty flag.
        val recordedProfile = baseAcProfile(
            id = "recorded_ac",
            settings = AcSettings(
                powerOn = true,
                temperature = 25,
                timerMinutes = 120,
                timerSentAtEpochMs = t2200,
                timerTargetPowerOn = false,
                timerStateUncertain = false
            )
        )
        val uncertainProfile = baseAcProfile(
            id = "uncertain_ac",
            settings = AcSettings(
                powerOn = true,
                temperature = 26,
                timerMinutes = 0,
                timerSentAtEpochMs = 0L,
                timerTargetPowerOn = false,
                timerStateUncertain = true
            )
        )
        val encoded = RemoteBackupCodec.encode(RemoteBackup(remotes = listOf(recordedProfile, uncertainProfile)))
        val roundTripped = RemoteBackupCodec.decodeBackup(encoded)
        assertEquals(recordedProfile.acSettings, roundTripped.remotes.single { it.id == "recorded_ac" }.acSettings)
        assertEquals(uncertainProfile.acSettings, roundTripped.remotes.single { it.id == "uncertain_ac" }.acSettings)
    }

    @Test
    fun crossDayCrossYearTimeZoneAnd12vs24HourFormattingReflectExactInstant() {
        val t2200Utc = utcMillis(2026, 11, 8, 22, 0)
        val t2300Utc = utcMillis(2026, 11, 8, 23, 0)
        val t0000Utc = utcMillis(2026, 11, 9, 0, 0)
        val t0005Utc = utcMillis(2026, 11, 9, 0, 5)
        val t0100Utc = utcMillis(2026, 11, 9, 1, 0)
        val tThreeDaysLaterUtc = utcMillis(2026, 11, 12, 10, 0)

        val utc = TimeZone.getTimeZone("UTC")
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        val enContext = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })

        // 24-hour UTC at 23:00: sent Today 22:00, original ETA Tomorrow 00:00, new 2h preview Tomorrow 01:00.
        assertEquals("Today 22:00", localizedTimerEpochLabel(enContext, t2300Utc, t2200Utc, use24HourClock = true, timeZone = utc))
        assertEquals("Tomorrow 00:00", localizedTimerEpochLabel(enContext, t2300Utc, t0000Utc, use24HourClock = true, timeZone = utc))
        assertEquals("Tomorrow 01:00", localizedTimerEpochLabel(enContext, t2300Utc, t0100Utc, use24HourClock = true, timeZone = utc))

        // 12-hour UTC at 23:00.
        val sent12h = localizedTimerEpochLabel(enContext, t2300Utc, t2200Utc, use24HourClock = false, timeZone = utc)
        val eta12h = localizedTimerEpochLabel(enContext, t2300Utc, t0000Utc, use24HourClock = false, timeZone = utc)
        val preview12h = localizedTimerEpochLabel(enContext, t2300Utc, t0100Utc, use24HourClock = false, timeZone = utc)
        assertTrue("Expected Today 10:00 PM in 12h clock, got $sent12h", sent12h.startsWith("Today ") && sent12h.contains("10:00"))
        assertTrue("Expected Tomorrow 12:00 AM in 12h clock, got $eta12h", eta12h.startsWith("Tomorrow ") && eta12h.contains("12:00"))
        assertTrue("Expected Tomorrow 1:00 AM in 12h clock, got $preview12h", preview12h.startsWith("Tomorrow ") && preview12h.contains("1:00"))

        // Asia/Tokyo (+9): 22:00 UTC -> 07:00 JST, 23:00 UTC -> 08:00 JST, 00:00 UTC -> 09:00 JST (all Today!).
        assertEquals("Today 07:00", localizedTimerEpochLabel(enContext, t2300Utc, t2200Utc, use24HourClock = true, timeZone = tokyo))
        assertEquals("Today 09:00", localizedTimerEpochLabel(enContext, t2300Utc, t0000Utc, use24HourClock = true, timeZone = tokyo))
        assertEquals("Today 10:00", localizedTimerEpochLabel(enContext, t2300Utc, t0100Utc, use24HourClock = true, timeZone = tokyo))

        // Past due at 00:05 UTC: sent Yesterday 22:00, ETA Today 00:00.
        assertEquals(TimerCalendarDay.YESTERDAY, timerCalendarDay(t0005Utc, t2200Utc, utc))
        assertEquals(TimerCalendarDay.TODAY, timerCalendarDay(t0005Utc, t0000Utc, utc))
        assertEquals("Yesterday 22:00", localizedTimerEpochLabel(enContext, t0005Utc, t2200Utc, use24HourClock = true, timeZone = utc))
        assertEquals("Today 00:00", localizedTimerEpochLabel(enContext, t0005Utc, t0000Utc, use24HourClock = true, timeZone = utc))

        // Three days later must show full date+time rather than mislabeling as Tomorrow or Today.
        assertEquals(TimerCalendarDay.OTHER_DATE, timerCalendarDay(tThreeDaysLaterUtc, t0000Utc, utc))
        val multiDayLabel = localizedTimerEpochLabel(enContext, tThreeDaysLaterUtc, t0000Utc, use24HourClock = true, timeZone = utc)
        assertFalse(multiDayLabel.startsWith("Today"))
        assertFalse(multiDayLabel.startsWith("Tomorrow"))
        assertFalse(multiDayLabel.startsWith("Yesterday"))
        assertTrue(multiDayLabel.contains("2026"))

        // Cross-year boundary: Dec 31 22:00 UTC + 120m -> Jan 1 00:00 UTC.
        val dec31At2300 = utcMillis(2026, 12, 31, 23, 0)
        val jan01At0000 = utcMillis(2027, 1, 1, 0, 0)
        assertEquals(TimerCalendarDay.TOMORROW, timerCalendarDay(dec31At2300, jan01At0000, utc))
        assertEquals("Tomorrow 00:00", localizedTimerEpochLabel(enContext, dec31At2300, jan01At0000, use24HourClock = true, timeZone = utc))
    }
}
