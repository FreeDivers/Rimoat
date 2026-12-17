package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.*
import org.qinyan.rimoat.widget.*
import org.qinyan.rimoat.ui.components.RemoteKeyFallbackIcon
import org.qinyan.rimoat.ui.components.resolveButtonIcon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetCommandsTest {
    @get:Rule val strings = org.qinyan.rimoat.testing.AppStringsResourceRule()
    @get:Rule val temporary = TemporaryFolder()
    private val power = RemoteButton("power", "电源", "power", rawPattern = listOf(9000, 4500, 560),
        alternateRawPattern = listOf(8000, 4000, 560), key = ButtonKey.POWER)
    private fun tv() = RemoteProfile("tv", "电视", category = DeviceCategory.TV, buttons = listOf(power))
    private fun ac() = RemoteProfile("ac", "空调", category = DeviceCategory.AC, acProtocolId = 27)
    private class Encoder : AcSignalEncoder {
        val temperatures = mutableListOf<Int>()
        var beforeEncode: suspend () -> Unit = {}
        override suspend fun protocolFor(sourceRemoteId: String) = 27
        override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.HEAT)
        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            beforeEncode()
            temperatures += settings.temperature
            return listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
        }
    }
    private inner class Rig(initial: RemoteProfile = ac()) {
        var profile: RemoteProfile? = initial
        var mock = false
        var failure = false
        var persistenceFailure = false
        var beforeSend: suspend () -> Unit = {}
        val encoder = Encoder()
        val sent = mutableListOf<IrSignal>()
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val journal = RemoteCommandJournal(journalFile)
        val executor = RemoteCommandExecutor({ profile }, { _, settings ->
            if (persistenceFailure) error("disk full")
            profile = profile!!.copy(acSettings = settings)
        }, encoder, { if (mock) TransmitterType.MOCK else TransmitterType.BUILT_IN }, { signals, _, _, before ->
            beforeSend(); before()
            if (failure) error("detached")
            sent += signals
            TransmissionReceipt(mock)
        }, journal)
        suspend fun up(reject: Boolean = false) = executor.changeAc("ac", rejectIfBusy = reject) { state, _ -> state.apply(AcAction.TEMP_UP) to AcAction.TEMP_UP }
    }

    @Test fun dynamicAcRequiresAllThreeIdentityFields() {
        assertTrue(ac().isWidgetDynamicAc)
        for (profile in listOf(ac().copy(category = DeviceCategory.TV), ac().copy(acProtocolId = null),
            ac().copy(useStaticAcButtons = true))) {
            assertFalse(profile.isWidgetDynamicAc)
            assertTrue(WidgetCommands.choices(profile).none { it.id.startsWith(WidgetCommands.PREFIX) })
        }
    }

    @Test fun preferredOrderAndTemperaturePairsRemainStableAcrossColumnCounts() {
        val profile = ac()
        val commands = WidgetCommands.choices(profile)
        assertEquals(listOf("@ac:power", "@ac:MODE", "@ac:TEMP_DOWN", "@ac:TEMP_UP"), commands.take(4).map { it.id })
        val keys = commands.map { WidgetShortcut(profile.id, it.id) }
        for (columns in 1..4) {
            val rows = widgetCommandRows(keys, columns, mapOf(profile.id to commands), listOf(profile))
            assertEquals(keys, rows.flatten())
            assertTrue(rows.all { it.size <= columns })
            if (columns > 1) assertTrue(rows.any { row ->
                row.any { it.buttonId == "@ac:TEMP_DOWN" } && row.any { it.buttonId == "@ac:TEMP_UP" }
            })
        }
    }

    @Test fun widgetAvailabilityUsesTheSharedTemperatureBoundaryIncludingSimulationAndRawActions() {
        for (temperature in listOf(AC_TEMP_RANGE.first, AC_TEMP_RANGE.first + 1, AC_TEMP_RANGE.last - 1, AC_TEMP_RANGE.last)) {
            val settings = AcSettings(temperature = temperature)
            val profile = ac().copy(acSettings = settings, buttons = listOf(
                power.copy(id = "up", acAction = AcAction.TEMP_UP),
                power.copy(id = "down", acAction = AcAction.TEMP_DOWN)))
            for ((action, rawId) in listOf(AcAction.TEMP_UP to "up", AcAction.TEMP_DOWN to "down")) {
                val enabled = settings.temperatureBoundaryReason(action) == null
                assertEquals(enabled, widgetCommandEnabled(WidgetShortcut(profile.id, "@ac:" + action.name), profile, null, false))
                assertEquals(enabled, widgetCommandEnabled(WidgetShortcut(profile.id, rawId), profile, null, false))
                assertTrue(settings.apply(action).temperature in AC_TEMP_RANGE)
                val real = profile.copy(acSettings = AcSettings(temperature = 24))
                val receipt = RemoteCommandRecord(demoBase = real.acSettings, demoSettings = settings, simulated = true)
                assertEquals(enabled, widgetCommandEnabled(WidgetShortcut(profile.id, "@ac:" + action.name), real, receipt, true))
            }
        }
    }

    @Test fun instancePersistenceOrderAndRestoreAreIsolated() = runBlocking {
        val file = File(temporary.newFolder(), "widgets.json")
        val store = WidgetStore(file)
        val first = WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(WidgetShortcut("tv", "power"), WidgetShortcut("ac", WidgetCommands.POWER)), arrangement = WidgetArrangement.LIST)
        val second = WidgetConfiguration(WidgetKind.SINGLE, "tv", listOf(WidgetShortcut("tv", "power")))
        store.save(1, first); store.save(2, second)
        store.remap(intArrayOf(1, 2), intArrayOf(2, 3)) // overlapping restore IDs must not destroy a source
        val restored = WidgetStore(file); restored.load()
        restored.remap(intArrayOf(1, 2), intArrayOf(2, 3)) // restarting the metadata worker is idempotent
        assertEquals(first, restored.configurations.value[2]); assertEquals(second, restored.configurations.value[3])
        restored.remove(2)
        assertEquals(mapOf(3 to second), restored.configurations.value)
    }
    @Test fun corruptWidgetStoreRecoversAndPreservesOriginalBytes() = runBlocking {
        val content = "{\"configurations\":".encodeToByteArray() + 0xFF.toByte()
        val file = File(temporary.newFolder(), "widgets.json").apply { writeBytes(content) }
        val store = WidgetStore(file)

        store.load()

        assertTrue(store.configurations.value.isEmpty())
        val backup = file.parentFile.listFiles()!!.filter { it != file }.single()
        assertArrayEquals(content, backup.readBytes())

        val configuration = WidgetConfiguration(WidgetKind.PANEL)
        WidgetStore(file).save(1, configuration)
        val restored = WidgetStore(file)
        restored.load()

        assertEquals(mapOf(1 to configuration), restored.configurations.value)
        assertEquals(listOf(backup), file.parentFile.listFiles()!!.filter { it != file })
        assertArrayEquals(content, backup.readBytes())
    }

    @Test fun invalidWidgetBindingDoesNotBlockOtherConfigurationsOrReconfiguration() = runBlocking {
        val tvPower = WidgetShortcut("tv", "power")
        val fanPower = WidgetShortcut("fan", "power")
        val first = WidgetConfiguration(WidgetKind.SINGLE, "tv", listOf(tvPower))
        val invalid = first.copy(shortcuts = listOf(fanPower))
        val replacement = invalid.copy(remoteId = "fan")
        val panel = WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(tvPower, fanPower))
        val entries = Json.encodeToString(mapOf(1 to first, 2 to invalid, 3 to panel))
        val undecodable = """{"1":${Json.encodeToString(first)},"2":{"kind":"UNKNOWN"},"3":${Json.encodeToString(panel)}}"""

        for (content in listOf(entries, """{"configurations":$entries,"completedRestores":[]}""", undecodable)) {
            val file = File(temporary.newFolder(), "widgets.json").apply { writeText(content) }
            val store = WidgetStore(file)
            store.load()

            assertEquals(mapOf(1 to first, 3 to panel), store.configurations.value)

            WidgetStore(file).remove(3)
            WidgetStore(file).save(2, replacement)
            val restored = WidgetStore(file)
            restored.load()

            assertEquals(mapOf(1 to first, 2 to replacement), restored.configurations.value)
        }
    }
    @Test fun invalidBindingsAreRejected() {
        val wrongRemote = assertThrows(IllegalArgumentException::class.java) {
            WidgetConfiguration(WidgetKind.SINGLE, "tv", listOf(WidgetShortcut("ac", "x"))).validate()
        }
        assertEquals(org.qinyan.rimoat.i18n.AppStrings.get(R.string.widget_wrong_remote), wrongRemote.message)
        val duplicate = assertThrows(IllegalArgumentException::class.java) {
            WidgetConfiguration(WidgetKind.PANEL, shortcuts = List(2) { WidgetShortcut("a", "b") }).validate()
        }
        val tooMany = assertThrows(IllegalArgumentException::class.java) {
            WidgetConfiguration(WidgetKind.PANEL, shortcuts = List(13) { WidgetShortcut("a", "$it") }).validate()
        }
        val expected = org.qinyan.rimoat.i18n.AppStrings.get(R.string.widget_max_shortcuts, WidgetConfiguration.MAX_SHORTCUTS)
        assertEquals(expected, duplicate.message)
        assertEquals(expected, tooMany.message)
    }
    @Test fun defaultPowerHonorsCapabilitiesAndLearnedSignals() {
        assertEquals("power", WidgetCommands.default(tv())?.buttonId)
        assertEquals(WidgetCommands.POWER, WidgetCommands.default(ac())?.buttonId)
        assertTrue(WidgetCommands.choices(ac(), emptySet()).isEmpty())
        assertNull(WidgetCommands.default(tv().copy(buttons = listOf(RemoteButton("blank", "电源")))))
        assertTrue(WidgetCommands.choices(ac().copy(useStaticAcButtons = true)).isEmpty())
    }

    @Test fun learnedAcShortcutReplaysRawWhileDynamicShortcutStillChangesTemperature() = runBlocking {
        val raw = IrSignal.Raw(39500, intArrayOf(2400, 1200, 600))
        val learned = RemoteButton("temperature", AcAction.TEMP_UP.label, sourceKeyType = AcAction.TEMP_UP.keyType)
            .withLearnedSignal(raw)
        val rig = Rig(ac().copy(buttons = listOf(learned)))
        val choices = WidgetCommands.choices(rig.profile!!)
        assertTrue(choices.any { it.id == WidgetCommands.PREFIX + "TEMP_UP" })
        assertTrue(choices.any { it.id == learned.id })
        assertNotEquals(choices.first { it.id == learned.id }.displayLabel(rig.profile),
            choices.first { it.id == WidgetCommands.PREFIX + "TEMP_UP" }.displayLabel(rig.profile))
        rig.executor.executeButton("ac", learned.id)
        assertEquals(listOf(raw), rig.sent)
        assertTrue(rig.encoder.temperatures.isEmpty())
        assertEquals(26, rig.profile!!.acSettings.temperature)
        rig.up()
        assertEquals(listOf(27), rig.encoder.temperatures)
        assertEquals(27, rig.profile!!.acSettings.temperature)
    }
    @Test fun defaultPowerPrefersStableMetadataOverNames() {
        val named = power.copy(id = "named", iconName = null, key = null)
        val candidates = listOf(ButtonKey.POWER, ButtonKey.POWER_ON, ButtonKey.POWER_OFF, ButtonKey.SECOND_POWER)
            .map { power.copy(label = "Custom key", iconName = null, key = it) }
        for (candidate in candidates) {
            val profile = tv().copy(buttons = listOf(named, candidate))
            assertEquals(candidate.toString(), candidate.id, WidgetCommands.default(profile)?.buttonId)
            assertTrue(WidgetCommands.choices(profile).last().isPower(profile))
        }
    }
    @Test fun defaultPowerUsesStableKeysAndOnlyAvailableChoices() {
        val input = power.copy(id = "input", label = "Input", iconName = null, key = ButtonKey.SOURCE)
        val renamed = tv().copy(buttons = listOf(input, power.copy(label = "Custom key", iconName = null)))
        assertEquals(power.id, WidgetCommands.default(renamed)?.buttonId)
        assertEquals(input.id, WidgetCommands.default(renamed, WidgetCommands.choices(renamed).take(1))?.buttonId)
        assertNull(WidgetCommands.default(renamed, emptyList()))
        val profile = tv().copy(buttons = listOf(input, power.copy(rawPattern = emptyList())))
        assertEquals(input.id, WidgetCommands.default(profile)?.buttonId)
        for (button in listOf(
            power.copy(id = "custom", label = "Power", iconName = null, key = null),
            power.copy(id = "power_saving", label = "Power", iconName = null, key = ButtonKey.ECO),
            power.copy(label = "电源", iconName = null, key = ButtonKey.VOLUME_UP),
            power.copy(label = "开关", iconName = null, key = null),
            power.copy(label = "Power", iconName = null, acAction = AcAction.MODE, key = ButtonKey.MODE)
        )) {
            val nonPower = tv().copy(buttons = listOf(input, button))
            assertFalse(WidgetCommands.choices(nonPower).last().isPower(nonPower))
            assertEquals(input.id, WidgetCommands.default(nonPower)?.buttonId)
        }
    }
    @Test fun widgetIconsUseStableIdentityAndMatchTheRemotePanel() {
        val source = power.copy(id = "learned_source", label = "Custom input", iconName = null,
            key = ButtonKey.SOURCE, isLearned = true)
        val confirm = power.copy(id = "learned_confirm", label = "My confirmation", iconName = null,
            key = ButtonKey.OK, isLearned = true)
        val custom = power.copy(id = "custom", label = "OK", iconName = null, key = null)
        val profile = tv().copy(buttons = listOf(source, confirm, custom))
        val commands = WidgetCommands.choices(profile)
        val state = WidgetSnapshot(profiles = listOf(profile), commands = mapOf(profile.id to commands))
        assertEquals(resolveButtonIcon(source), widgetCommandVector(profile, commands[0], state))
        assertEquals(Icons.Rounded.Check, widgetCommandVector(profile, commands[1], state))
        assertEquals(RemoteKeyFallbackIcon, widgetCommandVector(profile, commands[2], state))
        for (name in listOf("确认", "确定", "Power", "开关")) {
            val renamed = profile.copy(buttons = listOf(custom.copy(label = name)))
            val command = WidgetCommands.choices(renamed).single()
            assertEquals(RemoteKeyFallbackIcon, widgetCommandVector(renamed, command, state))
            assertFalse(command.isPower(renamed))
        }
    }
    @Test fun syntheticPowerActionsDoNotDependOnTheirLabels() {
        val profile = ac()
        for (id in listOf(WidgetCommands.POWER, "@ac:POWER_ON", "@ac:POWER_OFF")) {
            val command = WidgetCommand(id, "Custom key", null)
            assertTrue(command.isPower(profile))
            assertEquals(id, WidgetCommands.default(profile, listOf(WidgetCommand("other", "Other", null), command))?.buttonId)
        }
    }
    @Test fun stateDoesNotInventPowerOrVolumeForIndependentCodes() {
        assertNull(lastCommand(tv(), null, false))
        assertEquals("电源", lastCommand(tv(), RemoteCommandRecord(label = "电源", buttonId = "power"), false)?.label)
        assertEquals(26, widgetAcSettings(ac(), null, false).temperature)
        assertFalse(widgetCommandEnabled(WidgetShortcut("ac", "@ac:TEMP_UP"), ac().copy(acSettings = AcSettings(temperature = 30)), null, false))
        assertFalse(widgetCommandEnabled(WidgetShortcut("ac", "@ac:TEMP_DOWN"), ac().copy(acSettings = AcSettings(temperature = 16)), null, false))
        assertTrue(widgetCommandEnabled(WidgetShortcut("tv", "power"), tv(), null, false))
    }
    @Test fun independentStatusUsesCurrentStableButtonAndSeparatesSimulation() = runBlocking {
        val rig = Rig(tv()); rig.mock = true
        rig.executor.executeButton("tv", "power")
        val record = rig.journal.records.value.getValue("tv")
        assertEquals("power", record.buttonId)
        for (category in listOf(DeviceCategory.TV, DeviceCategory.FAN, DeviceCategory.AUDIO, DeviceCategory.PROJECTOR, DeviceCategory.CUSTOM)) {
            val profile = tv().copy(category = category, buttons = listOf(power.copy(label = "新名称")))
            assertEquals("新名称", lastCommand(profile, record, true)?.label)
            assertNull(lastCommand(profile, record, false))
            assertNull(lastCommand(profile.copy(buttons = emptyList()), record, true))
        }
        val legacy = RemoteCommandRecord(label = "电源")
        assertEquals("power", lastCommand(tv(), legacy, false)?.id)
        assertNull(lastCommand(tv().copy(buttons = listOf(power, power.copy(id = "second"))), legacy, false))
        val restored = RemoteCommandJournal(File(temporary.newFolder(), "old.json").apply {
            writeText("""{"tv":{"label":"电源","sentAt":1,"simulated":false}}""")
        })
        restored.load()
        assertEquals("power", lastCommand(tv(), restored.records.value["tv"], false)?.id)
    }
    @Test fun concurrentCommandsReadCommittedState() = runBlocking {
        val rig = Rig()
        withTimeout(5000) { coroutineScope { List(4) { async { rig.up() } }.awaitAll() } }
        assertEquals(listOf(27, 28, 29, 30), rig.encoder.temperatures)
        assertEquals(30, rig.profile!!.acSettings.temperature)
    }
    @Test fun simulationIsSharedAndNeverCommitsRealSettings() = runBlocking {
        val rig = Rig(); rig.mock = true
        rig.up(); rig.up()
        assertEquals(26, rig.profile!!.acSettings.temperature)
        assertEquals(28, widgetAcSettings(rig.profile!!, rig.journal.records.value["ac"], true).temperature)
        rig.mock = false; rig.up()
        assertEquals(27, rig.profile!!.acSettings.temperature)
        assertNull(rig.journal.records.value["ac"]!!.demoSettings)
    }
    @Test fun changingProfileInvalidatesSimulationBase() = runBlocking {
        val rig = Rig(); rig.mock = true; rig.up()
        rig.profile = ac().copy(acSettings = AcSettings(temperature = 19))
        rig.up()
        assertEquals(20, rig.journal.records.value["ac"]!!.demoSettings!!.temperature)
        assertEquals(19, rig.profile!!.acSettings.temperature)
    }
    @Test fun deletionDuringEncodingPreventsPhysicalSend() = runBlocking {
        val rig = Rig(); rig.encoder.beforeEncode = { rig.profile = null }
        assertTrue(runCatching { rig.up() }.isFailure)
        assertTrue(rig.sent.isEmpty())
    }
    @Test fun editedButtonDuringHardwareWaitDoesNotSendStaleSignal() = runBlocking {
        val rig = Rig(tv()); rig.beforeSend = { rig.profile = tv().copy(buttons = emptyList()) }
        assertTrue(runCatching { rig.executor.executeButton("tv", "power") }.isFailure)
        assertTrue(rig.sent.isEmpty())
    }
    @Test fun failedSendKeepsSettingsAndRecord() = runBlocking {
        val rig = Rig(); rig.failure = true
        assertTrue(runCatching { rig.up() }.isFailure)
        assertEquals(26, rig.profile!!.acSettings.temperature)
        assertTrue(rig.journal.records.value.isEmpty())
    }
    @Test fun busyWidgetDoesNotAccumulateCommands() = runBlocking {
        val rig = Rig(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        rig.encoder.beforeEncode = { entered.complete(Unit); release.await() }
        withTimeout(5000) {
            val first = async { rig.up() }; entered.await()
            assertTrue(runCatching { rig.up(reject = true) }.isFailure)
            release.complete(Unit); first.await()
        }
        assertEquals(1, rig.sent.size)
    }
    @Test fun alternatingSignalCounterIsSharedAndSeparatesSimulation() = runBlocking {
        val rig = Rig(tv())
        rig.executor.executeButton("tv", "power"); rig.executor.executeButton("tv", "power")
        rig.mock = true; rig.executor.executeButton("tv", "power")
        assertEquals(listOf(9000, 8000, 9000), rig.sent.map { (it as IrSignal.Raw).patternMicros.first() })
    }
    @Test fun persistenceFailureAfterSendIsAWarningWithoutRetry() = runBlocking {
        val rig = Rig(); rig.persistenceFailure = true
        assertEquals(org.qinyan.rimoat.i18n.UiText.Resource(R.string.msg_sent_settings_failed), rig.up()!!.warning)
        assertEquals(1, rig.sent.size)
    }
    @Test fun journalConcurrentInitializationDoesNotEraseReceipt() = runBlocking {
        val journal = RemoteCommandJournal(File(temporary.newFolder(), "commands.json"))
        withTimeout(5000) { coroutineScope {
            val loads = List(10) { async { journal.load() } }
            val saves = List(10) { id -> async { journal.record("$id", RemoteCommandRecord(label = "$id")) } }
            (loads + saves).awaitAll()
        } }
        assertEquals(10, journal.records.value.size)
    }
    @Test fun corruptJournalIsPreservedAndRecoversAcrossReloads() = runBlocking {
        for (content in listOf("", "{\"tv\":", """{"tv":{"sentAt":"invalid"}}""")) {
            val file = File(temporary.newFolder(), "remote-commands.json").apply { writeText(content) }
            val journal = RemoteCommandJournal(file)

            journal.load()

            assertTrue(journal.records.value.isEmpty())
            assertCorruptJournalBackup(file, content)
            val restored = RemoteCommandJournal(file)
            restored.load()
            assertTrue(restored.records.value.isEmpty())
            assertCorruptJournalBackup(file, content)

            val record = RemoteCommandRecord(label = "power", buttonId = "power")
            journal.record("tv", record)
            val saved = RemoteCommandJournal(file)
            saved.load()
            assertEquals(mapOf("tv" to record), saved.records.value)
        }
    }
    @Test fun corruptJournalDoesNotBlockButtonTransmission() = runBlocking {
        val rig = Rig(tv())
        val content = "{\"tv\":"
        rig.journalFile.writeText(content)

        val result = rig.executor.executeButton("tv", "power")

        assertNotNull(result)
        assertNull(result!!.warning)
        assertEquals(listOf(9000), rig.sent.map { (it as IrSignal.Raw).patternMicros.first() })
        assertEquals("power", rig.journal.records.value.getValue("tv").buttonId)
        assertCorruptJournalBackup(rig.journalFile, content)
    }
    @Test fun corruptJournalDoesNotBlockAcTransmission() = runBlocking {
        val rig = Rig()
        val content = "{\"ac\":"
        rig.journalFile.writeText(content)

        val result = rig.up()

        assertNotNull(result)
        assertNull(result!!.warning)
        assertEquals(1, rig.sent.size)
        assertEquals(listOf(27), rig.encoder.temperatures)
        assertEquals(27, rig.profile!!.acSettings.temperature)
        assertEquals(result.label, rig.journal.records.value.getValue("ac").label)
        assertCorruptJournalBackup(rig.journalFile, content)
    }
    @Test fun journalReadFailurePropagatesAndAllowsRetry() = runBlocking {
        val file = File(temporary.newFolder(), "remote-commands.json")
        assertTrue(file.mkdir())
        val sentinel = File(file, "sentinel").apply { writeText("retained") }
        val journal = RemoteCommandJournal(file)

        assertTrue(runCatching { journal.load() }.exceptionOrNull() is IOException)
        assertEquals("retained", sentinel.readText())
        assertEquals(listOf(file), file.parentFile.listFiles()!!.toList())

        assertTrue(sentinel.delete())
        assertTrue(file.delete())
        file.writeText("""{"tv":{"label":"power","buttonId":"power"}}""")
        journal.load()
        assertEquals("power", journal.records.value.getValue("tv").buttonId)
    }

    private fun assertCorruptJournalBackup(file: File, content: String) {
        val backups = file.parentFile.listFiles()!!.filter { it.name.startsWith("remote-commands-corrupt-") }
        assertEquals(1, backups.size)
        assertTrue(backups.single().name.matches(Regex("""remote-commands-corrupt-\d+-[0-9a-f-]{36}\.json""")))
        assertEquals(content, backups.single().readText())
    }

    @Test fun widgetStoreMigratesLegacyDirectionShortcutIdsAndPersists() = runBlocking {
        val file = File(temporary.newFolder(), "widgets.json")
        val legacy = WidgetConfiguration(
            WidgetKind.PANEL,
            shortcuts = listOf(WidgetShortcut("tv", "direction_上"), WidgetShortcut("tv", "direction_up"), WidgetShortcut("tv", "direction_下"))
        )
        file.writeText("""{"configurations":{"1":${Json.encodeToString(legacy)}},"completedRestores":[]}""")
        val store = WidgetStore(file)
        store.load()
        assertEquals(
            listOf(WidgetShortcut("tv", "direction_up"), WidgetShortcut("tv", "direction_down")),
            store.configurations.value.getValue(1).shortcuts
        )
        assertFalse(file.readText().contains("direction_上"))
    }

    @Test fun timerChoicesExposeGenericAndValidPresetsOnlyForSupportedProtocols() {
        val ac670 = ac().copy(id = "ac670", acProtocolId = 670)
        val choices670 = WidgetCommands.choices(ac670)
        assertEquals(listOf("@ac:power", "@ac:MODE", "@ac:TEMP_DOWN", "@ac:TEMP_UP"), choices670.take(4).map { it.id })
        assertTrue(choices670.any { it.id == WidgetCommands.TIMER && it.timerMinutes == null })
        assertEquals(
            listOf(30, 60, 120, 240),
            choices670.mapNotNull { it.timerMinutes }
        )

        val ac647 = ac().copy(id = "ac647", acProtocolId = 647)
        val choices647 = WidgetCommands.choices(ac647)
        assertTrue(choices647.any { it.id == WidgetCommands.TIMER })
        assertEquals(listOf(60, 120, 240, 480), choices647.mapNotNull { it.timerMinutes })

        val ac673 = ac().copy(id = "ac673", acProtocolId = 673)
        assertEquals(listOf(60, 120, 240), WidgetCommands.choices(ac673).mapNotNull { it.timerMinutes })

        // Protocol 27 has no timer options in AcTimerOptions, so dynamic timer choices and unlearned timer buttons are hidden.
        val unlearnedTimer = RemoteButton("timer_btn", AcAction.TIMER.label, acAction = AcAction.TIMER)
        val ac27 = ac().copy(acProtocolId = 27, buttons = listOf(unlearnedTimer))
        val choices27 = WidgetCommands.choices(ac27)
        assertTrue(choices27.none { it.id == WidgetCommands.TIMER || it.timerMinutes != null || it.id == unlearnedTimer.id })

        // Static AC and TV never synthesize dynamic timer entries, while learned raw buttons remain available.
        val learnedTimer = RemoteButton("raw_timer", "Timer", rawPattern = listOf(9000, 4500, 560), acAction = AcAction.TIMER, isLearned = true)
        val staticAc = ac670.copy(useStaticAcButtons = true, buttons = listOf(learnedTimer))
        assertEquals(listOf("raw_timer"), WidgetCommands.choices(staticAc).map { it.id })

        // Default shortcut selection never auto-binds an explicit timer preset.
        val onlyTimerChoices = choices670.filter { it.id == WidgetCommands.TIMER || it.timerMinutes != null }
        assertEquals(WidgetCommands.TIMER, WidgetCommands.default(ac670, onlyTimerChoices)?.buttonId)
    }

    @Test fun timerShortcutExecutionIntentSeparatesGenericExplicitPresetsInvalidAndLearned() {
        val unlearnedTimer = RemoteButton("legacy_timer", AcAction.TIMER.label, acAction = AcAction.TIMER)
        val learnedTimer = RemoteButton("learned_timer", "Learned Timer", rawPattern = listOf(9000, 4500, 560), acAction = AcAction.TIMER, isLearned = true)
        val profile = ac().copy(id = "ac670", acProtocolId = 670, buttons = listOf(unlearnedTimer, learnedTimer))
        val choices = WidgetCommands.choices(profile)
        val settings = profile.acSettings

        // Generic dynamic timer shortcuts open the app's timer setup flow instead of emitting IR.
        assertEquals(
            WidgetShortcutIntent.OpenTimerConfig(profile.id),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, WidgetCommands.TIMER), profile, choices, settings)
        )
        assertEquals(
            WidgetShortcutIntent.OpenTimerConfig(profile.id),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, unlearnedTimer.id), profile, choices, settings)
        )

        // Explicit valid presets (standard, custom protocol-supported, and field-based) emit exact minutes.
        assertEquals(
            WidgetShortcutIntent.TransmitAc(AcStateCommand.PerformAction(AcAction.TIMER, 60)),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, WidgetCommands.timerPresetId(60)), profile, choices, settings)
        )
        assertEquals(
            WidgetShortcutIntent.TransmitAc(AcStateCommand.PerformAction(AcAction.TIMER, 90)),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, WidgetCommands.timerPresetId(90)), profile, choices, settings)
        )
        assertEquals(
            WidgetShortcutIntent.TransmitAc(AcStateCommand.PerformAction(AcAction.TIMER, 120)),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, WidgetCommands.TIMER, timerMinutes = 120), profile, choices, settings)
        )

        // Learned raw timer button still replays its raw IR signal.
        assertEquals(
            WidgetShortcutIntent.TransmitButton(learnedTimer.id),
            WidgetCommands.resolveExecutionIntent(WidgetShortcut(profile.id, learnedTimer.id), profile, choices, settings)
        )

        // Zero, negative, out-of-range, malformed, conflicting, or non-timer preset values are always rejected.
        val invalidShortcuts = listOf(
            WidgetShortcut(profile.id, "@ac:TIMER:0"),
            WidgetShortcut(profile.id, WidgetCommands.TIMER, timerMinutes = 0),
            WidgetShortcut(profile.id, "@ac:TIMER:-30"),
            WidgetShortcut(profile.id, WidgetCommands.TIMER, timerMinutes = -15),
            WidgetShortcut(profile.id, "@ac:TIMER:1441"),
            WidgetShortcut(profile.id, "@ac:TIMER:abc"),
            WidgetShortcut(profile.id, "@ac:TIMER:060"),
            WidgetShortcut(profile.id, "@ac:TIMER:60", timerMinutes = 30),
            WidgetShortcut(profile.id, "@ac:TEMP_UP", timerMinutes = 60),
            WidgetShortcut(profile.id, learnedTimer.id, timerMinutes = 60)
        )
        for (bad in invalidShortcuts) {
            assertTrue("Malformed shortcut must be Unavailable: $bad",
                WidgetCommands.resolveExecutionIntent(bad, profile, choices, settings) is WidgetShortcutIntent.Unavailable)
            assertFalse("Malformed shortcut must not be enabled: $bad",
                widgetCommandEnabled(bad, profile, null, false))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(WidgetShortcut(profile.id, "@ac:TIMER:0"))).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(WidgetShortcut(profile.id, WidgetCommands.TIMER, timerMinutes = 0))).validate()
        }
    }

    @Test fun timerShortcutsRevalidateOnProtocolAndPowerStateChanges() {
        val preset30 = WidgetShortcut("ac", WidgetCommands.timerPresetId(30))
        val preset60 = WidgetShortcut("ac", WidgetCommands.timerPresetId(60))
        val generic = WidgetShortcut("ac", WidgetCommands.TIMER)

        // Switching 670 -> 647 (hourly only) invalidates 30m while keeping 60m and generic entry.
        val ac647 = ac().copy(acProtocolId = 647)
        val choices647 = WidgetCommands.choices(ac647)
        assertTrue(WidgetCommands.resolveExecutionIntent(preset30, ac647, choices647, ac647.acSettings) is WidgetShortcutIntent.Unavailable)
        assertFalse(widgetCommandEnabled(preset30, ac647, null, false))
        assertEquals(
            WidgetShortcutIntent.TransmitAc(AcStateCommand.PerformAction(AcAction.TIMER, 60)),
            WidgetCommands.resolveExecutionIntent(preset60, ac647, choices647, ac647.acSettings)
        )
        assertEquals(
            WidgetShortcutIntent.OpenTimerConfig("ac"),
            WidgetCommands.resolveExecutionIntent(generic, ac647, choices647, ac647.acSettings)
        )

        // Switching to protocol 27 (no timer support) invalidates all dynamic timer bindings.
        val ac27 = ac().copy(acProtocolId = 27)
        val choices27 = WidgetCommands.choices(ac27)
        assertTrue(WidgetCommands.resolveExecutionIntent(generic, ac27, choices27, ac27.acSettings) is WidgetShortcutIntent.Unavailable)
        assertTrue(WidgetCommands.resolveExecutionIntent(preset60, ac27, choices27, ac27.acSettings) is WidgetShortcutIntent.Unavailable)
        assertFalse(widgetCommandEnabled(generic, ac27, null, false))
        assertFalse(widgetCommandEnabled(preset60, ac27, null, false))

        // Power-on-only protocol 673 disables explicit preset when power is off (both real and simulated).
        val ac673On = ac().copy(acProtocolId = 673, acSettings = AcSettings(powerOn = true))
        val ac673Off = ac().copy(acProtocolId = 673, acSettings = AcSettings(powerOn = false))
        val choices673 = WidgetCommands.choices(ac673On)
        assertTrue(widgetCommandEnabled(preset60, ac673On, null, false))
        assertFalse(widgetCommandEnabled(preset60, ac673Off, null, false))
        assertTrue(WidgetCommands.resolveExecutionIntent(preset60, ac673Off, choices673, ac673Off.acSettings) is WidgetShortcutIntent.Unavailable)
        val simOffRecord = RemoteCommandRecord(demoBase = ac673On.acSettings, demoSettings = ac673Off.acSettings, simulated = true)
        assertFalse(widgetCommandEnabled(preset60, ac673On, simOffRecord, simulated = true))

        // Protocol 657 allows 30m only when powered off.
        val ac657On = ac().copy(acProtocolId = 657, acSettings = AcSettings(powerOn = true))
        val ac657Off = ac().copy(acProtocolId = 657, acSettings = AcSettings(powerOn = false))
        assertFalse(widgetCommandEnabled(preset30, ac657On, null, false))
        assertTrue(widgetCommandEnabled(preset30, ac657Off, null, false))
    }

    @Test fun widgetStorePreservesLegacyTimerBindingsAndIsolatesInvalidZeroPreset() = runBlocking {
        val json = """
            {
              "configurations": {
                "1": {
                  "kind": "STATUS",
                  "remoteId": "ac",
                  "shortcuts": [
                    {"remoteId": "ac", "buttonId": "@ac:TIMER"},
                    {"remoteId": "ac", "buttonId": "legacy_timer"}
                  ]
                },
                "2": {
                  "kind": "PANEL",
                  "shortcuts": [
                    {"remoteId": "ac", "buttonId": "@ac:TIMER:60"},
                    {"remoteId": "ac", "buttonId": "@ac:TIMER", "timerMinutes": 90}
                  ]
                },
                "3": {
                  "kind": "SINGLE",
                  "remoteId": "ac",
                  "shortcuts": [{"remoteId": "ac", "buttonId": "@ac:TIMER:0"}]
                },
                "4": {
                  "kind": "SINGLE",
                  "remoteId": "ac",
                  "shortcuts": [{"remoteId": "ac", "buttonId": "@ac:TIMER", "timerMinutes": 0}]
                }
              },
              "completedRestores": []
            }
        """.trimIndent()
        val file = File(temporary.newFolder(), "widgets.json").apply { writeText(json) }
        val store = WidgetStore(file)
        store.load()

        assertEquals(setOf(1, 2), store.configurations.value.keys)
        assertEquals(
            listOf(WidgetShortcut("ac", "@ac:TIMER", null), WidgetShortcut("ac", "legacy_timer", null)),
            store.configurations.value.getValue(1).shortcuts
        )
        assertEquals(
            listOf(WidgetShortcut("ac", "@ac:TIMER:60", null), WidgetShortcut("ac", "@ac:TIMER", 90)),
            store.configurations.value.getValue(2).shortcuts
        )
    }

    @Test fun widgetTimerFreshnessKeyTracksActiveExpiredUnknownUncertainAndSimulatedTransitions() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val sentAt = 1_777_669_200_000L // 2026-05-01 21:00:00 UTC
        val activeNow = sentAt + 15 * AC_TIMER_MILLIS_PER_MINUTE
        val stillActiveNow = sentAt + 45 * AC_TIMER_MILLIS_PER_MINUTE
        val expiredNow = sentAt + 95 * AC_TIMER_MILLIS_PER_MINUTE
        val baseAc = ac().copy(
            id = "ac670",
            acProtocolId = 670,
            acSettings = AcSettings(
                powerOn = true,
                temperature = 26,
                timerMinutes = 90,
                timerSentAtEpochMs = sentAt,
                timerTargetPowerOn = false
            )
        )
        val snapshotActive = WidgetSnapshot(loaded = true, profiles = listOf(baseAc), evaluatedAtEpochMs = activeNow)
        val snapshotStillActive = snapshotActive.copy(evaluatedAtEpochMs = stillActiveNow)
        val snapshotExpired = snapshotActive.copy(evaluatedAtEpochMs = expiredNow)
        val snapshotUnknown = snapshotActive.copy(
            profiles = listOf(baseAc.copy(acSettings = baseAc.acSettings.copy(timerSentAtEpochMs = 0L)))
        )
        val snapshotUncertain = snapshotActive.copy(
            profiles = listOf(baseAc.copy(acSettings = AcSettings(powerOn = true, timerMinutes = 0, timerStateUncertain = true, timerTargetPowerOn = false)))
        )
        val snapshotZero = snapshotActive.copy(
            profiles = listOf(baseAc.copy(acSettings = AcSettings(powerOn = true, timerMinutes = 0)))
        )
        val simRecord = RemoteCommandRecord(
            demoBase = baseAc.acSettings,
            demoSettings = AcSettings(powerOn = true, timerMinutes = 120, timerSentAtEpochMs = sentAt, timerTargetPowerOn = false),
            simulated = true
        )
        val snapshotSimulated = snapshotActive.copy(records = mapOf(baseAc.id to simRecord), simulated = true)

        assertTrue(widgetAcTimerRecordState(baseAc, snapshotActive) is AcTimerRecordState.ActiveWithEta)
        assertTrue(widgetAcTimerRecordState(baseAc, snapshotExpired) is AcTimerRecordState.PastEstimatedTime)
        assertTrue(widgetAcTimerRecordState(snapshotUnknown.profiles.single(), snapshotUnknown) is AcTimerRecordState.ActiveUnknownTimestamp)
        assertTrue(widgetAcTimerRecordState(snapshotUncertain.profiles.single(), snapshotUncertain) is AcTimerRecordState.Uncertain)
        assertEquals(AcTimerRecordState.None, widgetAcTimerRecordState(snapshotZero.profiles.single(), snapshotZero))
        val simState = widgetAcTimerRecordState(baseAc, snapshotSimulated) as AcTimerRecordState.ActiveWithEta
        assertEquals(120, simState.durationMinutes)

        // Same active timer on same day keeps the same preview freshness key; expiry/simulated/clock-format changes invalidate it.
        assertEquals(
            widgetTimerFreshnessKey(snapshotActive, utc, use24HourClock = true),
            widgetTimerFreshnessKey(snapshotStillActive, utc, use24HourClock = true)
        )
        assertNotEquals(
            widgetTimerFreshnessKey(snapshotActive, utc, use24HourClock = true),
            widgetTimerFreshnessKey(snapshotExpired, utc, use24HourClock = true)
        )
        assertNotEquals(
            widgetTimerFreshnessKey(snapshotActive, utc, use24HourClock = true),
            widgetTimerFreshnessKey(snapshotSimulated, utc, use24HourClock = true)
        )
        assertNotEquals(
            widgetTimerFreshnessKey(snapshotActive, utc, use24HourClock = true),
            widgetTimerFreshnessKey(snapshotActive, utc, use24HourClock = false)
        )
    }

    @Test fun staticButtonRecordsSkipSingleAndPanelAndOnlyRefreshStatusWhenLastCommandChanges() {
        val volUp = power.copy(id = "vol_up", label = "音量+", iconName = "add", key = ButtonKey.VOLUME_UP)
        val tvProfile = tv().copy(buttons = listOf(power, volUp))
        val acProfile = ac()
        val configs = mapOf(
            1 to WidgetConfiguration(WidgetKind.SINGLE, tvProfile.id, listOf(WidgetShortcut(tvProfile.id, volUp.id))),
            2 to WidgetConfiguration(WidgetKind.PANEL, tvProfile.id, listOf(WidgetShortcut(tvProfile.id, power.id), WidgetShortcut(tvProfile.id, volUp.id))),
            3 to WidgetConfiguration(WidgetKind.STATUS, tvProfile.id, listOf(WidgetShortcut(tvProfile.id, power.id), WidgetShortcut(tvProfile.id, volUp.id))),
            4 to WidgetConfiguration(WidgetKind.STATUS, acProfile.id, listOf(WidgetShortcut(acProfile.id, WidgetCommands.POWER)))
        )
        val commands = mapOf(
            tvProfile.id to WidgetCommands.choices(tvProfile),
            acProfile.id to WidgetCommands.choices(acProfile)
        )
        val base = WidgetSnapshot(
            loaded = true,
            profiles = listOf(tvProfile, acProfile),
            configurations = configs,
            commands = commands,
            evaluatedAtEpochMs = 1_777_669_200_000L
        )
        val global = widgetGlobalVisualState(base)
        fun signatures(snapshot: WidgetSnapshot, feedback: Map<Int, WidgetFeedback> = emptyMap()) =
            configs.keys.mapNotNull { id -> widgetRenderedSignature(id, snapshot, feedback[id])?.let { id to it } }.toMap()

        val initialSigs = signatures(base)

        // 1) First TV Volume+ tap updates STATUS lastCommand (null -> vol_up) without touching SINGLE, PANEL, or AC.
        val firstTap = base.copy(
            records = mapOf(
                tvProfile.id to RemoteCommandRecord(
                    label = volUp.label,
                    sentAt = 100L,
                    simulated = false,
                    buttonId = volUp.id,
                    toggles = mapOf("false:vol_up" to 1)
                )
            )
        )
        val firstTapSigs = signatures(firstTap)
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(3)),
            computeWidgetRefreshTarget(global, global, initialSigs, firstTapSigs)
        )

        // 2) Repeated TV Volume+ tap changes only sentAt/toggles -> zero widgets visibly changed.
        val secondTap = firstTap.copy(
            records = mapOf(
                tvProfile.id to RemoteCommandRecord(
                    label = volUp.label,
                    sentAt = 250L,
                    simulated = false,
                    buttonId = volUp.id,
                    toggles = mapOf("false:vol_up" to 0)
                )
            )
        )
        val secondTapSigs = signatures(secondTap)
        assertEquals(
            WidgetRefreshTarget.None,
            computeWidgetRefreshTarget(global, global, firstTapSigs, secondTapSigs)
        )

        // 3) Switching to TV Power refreshes only STATUS widget 3.
        val powerTap = secondTap.copy(
            records = mapOf(
                tvProfile.id to RemoteCommandRecord(
                    label = power.label,
                    sentAt = 400L,
                    simulated = false,
                    buttonId = power.id
                )
            )
        )
        val powerTapSigs = signatures(powerTap)
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(3)),
            computeWidgetRefreshTarget(global, global, secondTapSigs, powerTapSigs)
        )

        // 4) Error feedback appearing and clearing targets only the affected widget 1.
        val errorFeedback = mapOf(
            1 to WidgetFeedback(
                text = org.qinyan.rimoat.i18n.UiText.Resource(R.string.widget_send_failed),
                error = true,
                shortcut = WidgetShortcut(tvProfile.id, volUp.id)
            )
        )
        val errorSigs = signatures(powerTap, errorFeedback)
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(1)),
            computeWidgetRefreshTarget(global, global, powerTapSigs, errorSigs)
        )
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(1)),
            computeWidgetRefreshTarget(global, global, errorSigs, powerTapSigs)
        )
    }

    @Test fun statefulAcAndBindingChangesTargetOnlyAffectedWidgetsWhileCounterOnlySkipsRefresh() {
        val ac1 = ac().copy(id = "ac_living", name = "Living AC", acProtocolId = 670)
        val ac2 = ac().copy(id = "ac_bed", name = "Bedroom AC", acProtocolId = 670)
        val tvProfile = tv()
        val configs = mapOf(
            10 to WidgetConfiguration(WidgetKind.STATUS, ac1.id, listOf(WidgetShortcut(ac1.id, WidgetCommands.POWER))),
            11 to WidgetConfiguration(WidgetKind.SINGLE, ac1.id, listOf(WidgetShortcut(ac1.id, WidgetCommands.PREFIX + AcAction.TEMP_UP.name))),
            12 to WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(WidgetShortcut(ac1.id, WidgetCommands.POWER), WidgetShortcut(tvProfile.id, power.id))),
            13 to WidgetConfiguration(WidgetKind.STATUS, ac2.id, listOf(WidgetShortcut(ac2.id, WidgetCommands.POWER))),
            14 to WidgetConfiguration(WidgetKind.SINGLE, tvProfile.id, listOf(WidgetShortcut(tvProfile.id, power.id)))
        )
        val commands = mapOf(
            ac1.id to WidgetCommands.choices(ac1),
            ac2.id to WidgetCommands.choices(ac2),
            tvProfile.id to WidgetCommands.choices(tvProfile)
        )
        val base = WidgetSnapshot(
            loaded = true,
            profiles = listOf(ac1, ac2, tvProfile),
            configurations = configs,
            commands = commands,
            evaluatedAtEpochMs = 1_777_669_200_000L
        )
        val global = widgetGlobalVisualState(base)
        fun signatures(snapshot: WidgetSnapshot) =
            configs.keys.mapNotNull { id -> widgetRenderedSignature(id, snapshot, null)?.let { id to it } }.toMap()

        val baseSigs = signatures(base)

        // 1) Counter-only toggle on AC1 does not change any visible widget state.
        val counterOnly = base.copy(
            profiles = listOf(ac1.copy(acSettings = ac1.acSettings.copy(counter = 1)), ac2, tvProfile)
        )
        assertEquals(
            WidgetRefreshTarget.None,
            computeWidgetRefreshTarget(global, global, baseSigs, signatures(counterOnly))
        )

        // 2) Visible AC1 temperature change targets only AC1 widgets (10, 11, 12), leaving AC2 (13) and TV (14) untouched.
        val tempChanged = base.copy(
            profiles = listOf(ac1.copy(acSettings = ac1.acSettings.copy(temperature = 27)), ac2, tvProfile)
        )
        val tempChangedSigs = signatures(tempChanged)
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(10, 11, 12)),
            computeWidgetRefreshTarget(global, global, baseSigs, tempChangedSigs)
        )

        // 3) Deleting AC1 invalidates only widgets referencing AC1 while other profiles still exist.
        val ac1Deleted = tempChanged.copy(profiles = listOf(ac2, tvProfile))
        assertEquals(
            WidgetRefreshTarget.Specific(setOf(10, 11, 12)),
            computeWidgetRefreshTarget(global, global, tempChangedSigs, signatures(ac1Deleted))
        )

        // 4) Global appearance/mode change triggers WidgetRefreshTarget.All.
        val darkGlobal = widgetGlobalVisualState(base.copy(colorMode = AppColorMode.DARK))
        assertEquals(
            WidgetRefreshTarget.All,
            computeWidgetRefreshTarget(global, darkGlobal, baseSigs, baseSigs)
        )
    }
}
