package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FlipperIrExporter
import org.qinyan.rimoat.data.FlipperIrImporter
import org.qinyan.rimoat.data.IrFileImporter
import org.qinyan.rimoat.data.LircIrImporter
import org.qinyan.rimoat.data.ProntoHexImporter
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.SkippedIrSignal
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IrFormatMigrationTest {
    @get:Rule val strings = AppStringsResourceRule()

    @Test
    fun flipperImporterSupportsAllTwelveParsedProtocolsAndDualToggleSignals() {
        val content = """
            Filetype: IR signals file
            Version: 1
            #
            name: NecKey
            type: parsed
            protocol: NEC
            address: 12 00 00 00
            command: 34 00 00 00
            #
            name: NecExtKey
            type: parsed
            protocol: NECext
            address: 34 12 00 00
            command: 78 56 00 00
            #
            name: Nec42Key
            type: parsed
            protocol: NEC42
            address: A3 15 00 00
            command: 4C 00 00 00
            #
            name: Nec42ExtKey
            type: parsed
            protocol: NEC42ext
            address: EF CD AB 02
            command: AB 89 00 00
            #
            name: SamsungKey
            type: parsed
            protocol: Samsung32
            address: 07 00 00 00
            command: 02 00 00 00
            #
            name: Sirc12Key
            type: parsed
            protocol: SIRC
            address: 01 00 00 00
            command: 15 00 00 00
            #
            name: Sirc15Key
            type: parsed
            protocol: SIRC15
            address: 90 00 00 00
            command: 12 00 00 00
            #
            name: Sirc20Key
            type: parsed
            protocol: SIRC20
            address: 34 12 00 00
            command: 5A 00 00 00
            #
            name: Rc5Key
            type: parsed
            protocol: RC5
            address: 05 00 00 00
            command: 0C 00 00 00
            #
            name: Rc5xKey
            type: parsed
            protocol: RC5X
            address: 05 00 00 00
            command: 4C 00 00 00
            #
            name: Rc6Key
            type: parsed
            protocol: RC6
            address: 04 00 00 00
            command: 0C 00 00 00
            #
            name: KaseikyoKey
            type: parsed
            protocol: Kaseikyo
            address: 80 02 20 00
            command: D0 03 00 00
            #
            name: UnknownKey
            type: parsed
            protocol: Pioneer
            address: 01 00 00 00
            command: 02 00 00 00
        """.trimIndent()

        val document = FlipperIrImporter.decode(content, "multi-protocol.ir")
        RemoteBackupCodec.validateBackup(document.backup)

        assertEquals(listOf(SkippedIrSignal("UnknownKey", "Pioneer")), document.skippedSignals)
        val buttons = document.backup.remotes.single().buttons.associateBy { it.label }
        assertEquals(12, buttons.size)

        assertEquals(SignalType.NEC, buttons.getValue("NecKey").signalType)
        assertEquals(0x12, buttons.getValue("NecKey").necAddress)
        assertEquals(0x34, buttons.getValue("NecKey").necCommand)
        assertFalse(buttons.getValue("NecKey").necExtended)

        assertEquals(
            IrProtocolEncoder.encodeNecExt(0x1234, 0x5678).patternMicros.toList(),
            buttons.getValue("NecExtKey").rawPattern
        )
        assertEquals(
            IrProtocolEncoder.encodeNec42(0x15A3, 0x4C, extended = false).patternMicros.toList(),
            buttons.getValue("Nec42Key").rawPattern
        )
        assertEquals(
            IrProtocolEncoder.encodeNec42(0x02ABCDEF, 0x89AB, extended = true).patternMicros.toList(),
            buttons.getValue("Nec42ExtKey").rawPattern
        )
        assertEquals(
            IrProtocolEncoder.encodeSamsung32(0x07, 0x02).patternMicros.toList(),
            buttons.getValue("SamsungKey").rawPattern
        )
        assertEquals(40000, buttons.getValue("Sirc12Key").frequencyHz)
        assertEquals(77, buttons.getValue("Sirc12Key").rawPattern.size)
        assertEquals(95, buttons.getValue("Sirc15Key").rawPattern.size)
        assertEquals(125, buttons.getValue("Sirc20Key").rawPattern.size)
        assertEquals(37000, buttons.getValue("KaseikyoKey").frequencyHz)
        assertEquals(99, buttons.getValue("KaseikyoKey").rawPattern.size)

        for (toggleName in listOf("Rc5Key", "Rc5xKey", "Rc6Key")) {
            val button = buttons.getValue(toggleName)
            assertEquals(36000, button.frequencyHz)
            assertEquals(36000, button.alternateFrequencyHz)
            assertTrue(button.rawPattern.isNotEmpty())
            assertTrue(button.alternateRawPattern.isNotEmpty())
            val firstPress = button.toIrSignal(pressIndex = 0) as IrSignal.Raw
            val secondPress = button.toIrSignal(pressIndex = 1) as IrSignal.Raw
            assertFalse(firstPress.patternMicros.contentEquals(secondPress.patternMicros))
            assertArrayEquals(firstPress.patternMicros, (button.toIrSignal(pressIndex = 2) as IrSignal.Raw).patternMicros)
        }
    }

    @Test
    fun flipperExportAndReimportRoundTripPreservesNecNecExtAndRawSignals() {
        val original = RemoteProfile(
            id = "round_trip_tv",
            name = "Living Room TV",
            category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("std_nec", "Power\nKey", signalType = SignalType.NEC, necAddress = 0x04, necCommand = 0x08, necExtended = false),
                RemoteButton("ext_nec", "Volume Up", signalType = SignalType.NEC, necAddress = 0x00FE, necCommand = 0x45, necExtended = true),
                RemoteButton("raw_key", "Mute", signalType = SignalType.RAW, frequencyHz = 38500, rawPattern = listOf(9000, -4500, 560, -1690, 560)),
                RemoteButton("blank_id_fallback", "  \n ", signalType = SignalType.RAW, frequencyHz = 38000, rawPattern = listOf(1000, 500, 500)),
                RemoteButton("empty_key", "NoSignal", signalType = SignalType.RAW, rawPattern = emptyList())
            )
        )

        val exported = FlipperIrExporter.encode(original)
        assertTrue(exported.startsWith("Filetype: IR signals file\nVersion: 1\n# Exported by Rimoat\n"))
        assertTrue(exported.contains("protocol: NEC\naddress: 04 00 00 00\ncommand: 08 00 00 00"))
        assertTrue(exported.contains("protocol: NECext\naddress: FE 00 00 00\ncommand: 45 BA 00 00"))
        assertTrue(exported.contains("data: 9000 4500 560 1690 560"))
        assertTrue(exported.contains("name: blank_id_fallback"))
        assertFalse(exported.contains("NoSignal"))

        val reimported = FlipperIrImporter.decode(exported, "Living Room TV.ir")
        RemoteBackupCodec.validateBackup(reimported.backup)
        val buttons = reimported.backup.remotes.single().buttons
        assertEquals(4, buttons.size)

        assertEquals("Power Key", buttons[0].label)
        assertEquals(SignalType.NEC, buttons[0].signalType)
        assertEquals(0x04, buttons[0].necAddress)
        assertEquals(0x08, buttons[0].necCommand)

        assertEquals("Volume Up", buttons[1].label)
        assertEquals(SignalType.RAW, buttons[1].signalType)
        assertEquals(
            IrProtocolEncoder.encodeNec(IrSignal.Nec(0x00FE, 0x45, extended = true)).patternMicros.toList(),
            buttons[1].rawPattern
        )

        assertEquals("Mute", buttons[2].label)
        assertEquals(38500, buttons[2].frequencyHz)
        assertEquals(listOf(9000, 4500, 560, 1690, 560), buttons[2].rawPattern)

        assertEquals("blank_id_fallback", buttons[3].label)
    }

    @Test
    fun flipperExportRejectsPureDynamicAcRemoteAndAllowsAcRawExtensions() {
        val pureDynamicAc = RemoteProfile(
            id = "dynamic_ac",
            name = "Bedroom AC",
            category = DeviceCategory.AC,
            acProtocolId = 27,
            useStaticAcButtons = false,
            buttons = listOf(
                RemoteButton("ac_power", "Power", acAction = AcAction.POWER_ON, isLearned = false, rawPattern = listOf(9000, 4500, 560))
            )
        )
        val exception = runCatching { FlipperIrExporter.encode(pureDynamicAc) }.exceptionOrNull()
        assertTrue(exception is UiTextException)
        assertEquals(UiText.Resource(R.string.migration_ir_export_no_signals), (exception as UiTextException).uiText)

        val acWithRawExtension = pureDynamicAc.copy(
            buttons = pureDynamicAc.buttons + RemoteButton(
                id = "ac_light",
                label = "Display Light",
                signalType = SignalType.RAW,
                frequencyHz = 38000,
                rawPattern = listOf(4500, 4500, 560)
            )
        )
        val exported = FlipperIrExporter.encode(acWithRawExtension)
        assertTrue(exported.contains("name: Display Light"))
        assertFalse(exported.contains("name: Power"))
    }

    @Test
    fun repositoryExportFlipperIrMatchesExporterOutput() = runBlocking {
        val dir = Files.createTempDirectory("rimoat-flipper-export-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir() = dir
        }
        var repoRef: RemoteRepository? = null
        try {
            val repo = RemoteRepository(context, scope).also { repoRef = it }
            repo.awaitLoaded()
            val profile = RemoteProfile(
                id = "repo_tv",
                name = "Desk TV",
                category = DeviceCategory.TV,
                buttons = listOf(RemoteButton("pwr", "Power", signalType = SignalType.NEC, necAddress = 0x20, necCommand = 0x10))
            )
            repo.saveRemote(profile)
            val exported = repo.exportFlipperIr(profile.id)
            assertEquals(FlipperIrExporter.encode(profile), exported)
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            repoRef?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun prontoHexImporterDecodesSingleAndMultiKeyFormats() {
        val singleWrapped = """
            0000 006D 0002 0001
            0155 00AA 0015 0015
            0015 0040
        """.trimIndent()
        val singleDoc = ProntoHexImporter.decode(singleWrapped, "TV Power.txt")
        RemoteBackupCodec.validateBackup(singleDoc.backup)
        val singleBtn = singleDoc.backup.remotes.single().buttons.single()
        assertEquals("TV Power", singleBtn.label)
        assertEquals(38029, singleBtn.frequencyHz)
        // 2 once pairs + 1 repeat pair = 6 pulses concatenated
        assertEquals(6, singleBtn.rawPattern.size)
        assertEquals(8967, singleBtn.rawPattern[0])
        assertEquals(4470, singleBtn.rawPattern[1])

        val multiKey = """
            # Multi-key Pronto sample
            Power: 0000 006D 0002 0000 0155 00AA 0015 0015
            # Volume Up
            0000 006D 0000 0002 0155 00AA 0015 0040
        """.trimIndent()
        val multiDoc = ProntoHexImporter.decode(multiKey, "Receiver.pronto")
        RemoteBackupCodec.validateBackup(multiDoc.backup)
        val multiButtons = multiDoc.backup.remotes.single().buttons
        assertEquals(listOf("Power", "Volume Up"), multiButtons.map { it.label })
        assertEquals(4, multiButtons[0].rawPattern.size)
        assertEquals(4, multiButtons[1].rawPattern.size)

        val invalidSamples = listOf(
            "5000 006D 0000 0001 0000 0001", // non-0000 learned header
            "0000 0000 0001 0000 0015 0015", // zero frequency word
            "0000 006D 0002 0000 0155 00AA", // truncated pulse count
            "0000 006D 0001 0000 0000 0015", // zero pulse duration
            "0000 006D 0000 0000"            // zero burst pairs
        )
        invalidSamples.forEach { sample ->
            assertTrue("Should reject: $sample", runCatching { ProntoHexImporter.decode(sample, "bad.txt") }.isFailure)
        }
    }

    @Test
    fun lircImporterDecodesRawCodesSpaceEncMultiRemoteAndSkipsUnsupportedModulation() {
        val conf = """
            # Multi-remote LIRC config
            begin remote
              name  Living_TV
              bits           16
              flags SPACE_ENC|CONST_LENGTH
              frequency   38000
              header       9000  4500
              one           560  1690
              zero          560   560
              ptrail        560
              pre_data_bits   16
              pre_data       0x00FF
              begin codes
                KEY_POWER  0xA25D
                KEY_MUTE   0xE21D
              end codes
            end remote

            begin remote
              name  Raw_Fan
              frequency 36000
              begin raw_codes
                name Power
                  2400 600 1200 600
                  600 600 1200
              end raw_codes
            end remote

            begin remote
              name  Legacy_RC5
              bits 13
              flags RC5|CONST_LENGTH
              begin codes
                KEY_OK 0x100C
              end codes
            end remote
        """.trimIndent()

        val doc = LircIrImporter.decode(conf, "home.conf")
        RemoteBackupCodec.validateBackup(doc.backup)

        assertEquals(2, doc.backup.remotes.size)
        assertEquals(listOf("Living_TV", "Raw_Fan"), doc.backup.remotes.map { it.name })
        assertEquals(listOf(SkippedIrSignal("KEY_OK", "RC5")), doc.skippedSignals)

        val tvPower = doc.backup.remotes[0].buttons.first { it.label == "KEY_POWER" }
        assertEquals(38000, tvPower.frequencyHz)
        // header(2) + (16 pre_data + 16 code)*2 + ptrail(1) = 67
        assertEquals(67, tvPower.rawPattern.size)
        assertEquals(9000, tvPower.rawPattern[0])
        assertEquals(4500, tvPower.rawPattern[1])
        assertEquals(560, tvPower.rawPattern[66])

        val fanPower = doc.backup.remotes[1].buttons.single()
        assertEquals(36000, fanPower.frequencyHz)
        assertEquals(listOf(2400, 600, 1200, 600, 600, 600, 1200), fanPower.rawPattern)
    }

    @Test
    fun lircImporterSkipsPleadAndSpaceFirstAndPreservesSpaceEncPulseParity() {
        val conf = """
            begin remote
              name  Plead_Remote
              bits  4
              flags SPACE_ENC
              header 9000 4500
              plead  600
              one    560 1690
              zero   560  560
              ptrail 560
              begin codes
                KEY_POWER 0xA
              end codes
            end remote

            begin remote
              name  SpaceFirst_Remote
              bits  4
              flags SPACE_FIRST|REVERSE
              header 400 300
              plead  700
              one    700 300
              zero   300 700
              begin codes
                KEY_LIGHT 0x5
              end codes
            end remote

            begin remote
              name  ZeroPlead_WithPtrail
              bits  2
              flags SPACE_ENC
              header 9000 4500
              plead  0
              one    560 1690
              zero   560  560
              ptrail 560
              begin codes
                KEY_OK 0x2
              end codes
            end remote

            begin remote
              name  NoPtrail_EvenParity
              bits  2
              flags SPACE_ENC
              header 9000 4500
              one    560 1690
              zero   560  560
              begin codes
                KEY_MENU 0x1
              end codes
            end remote
        """.trimIndent()

        val doc = LircIrImporter.decode(conf, "plead_parity.conf")
        RemoteBackupCodec.validateBackup(doc.backup)

        assertEquals(
            listOf(
                SkippedIrSignal("KEY_POWER", "LIRC (plead)"),
                SkippedIrSignal("KEY_LIGHT", "SPACE_FIRST")
            ),
            doc.skippedSignals
        )
        assertEquals(
            listOf("ZeroPlead_WithPtrail", "NoPtrail_EvenParity"),
            doc.backup.remotes.map { it.name }
        )

        // With ptrail: odd pulse count, starts with header mark (9000) and ends with ptrail mark (560)
        val withPtrail = doc.backup.remotes[0].buttons.single().rawPattern
        assertEquals(listOf(9000, 4500, 560, 1690, 560, 560, 560), withPtrail)
        assertEquals(1, withPtrail.size % 2)
        assertEquals(9000, withPtrail.first())
        assertEquals(560, withPtrail.last())

        // Without ptrail: even pulse count, starts with header mark (9000) and ends with last bit space (1690)
        val withoutPtrail = doc.backup.remotes[1].buttons.single().rawPattern
        assertEquals(listOf(9000, 4500, 560, 560, 560, 1690), withoutPtrail)
        assertEquals(0, withoutPtrail.size % 2)
        assertEquals(9000, withoutPtrail.first())
        assertEquals(1690, withoutPtrail.last())
    }

    @Test
    fun irFileImporterAutoDetectsAllFormatsAndRejectsInvalidInput() {
        val flipper = "Filetype: IR signals file\nVersion: 1\nname: Power\ntype: raw\nfrequency: 38000\nduty_cycle: 0.33\ndata: 9000 4500 560"
        val pronto = "0000 006D 0002 0000 0155 00AA 0015 0015"
        val lirc = "begin remote\nname Test\nbegin raw_codes\nname Power\n9000 4500 560\nend raw_codes\nend remote"

        assertEquals(1, IrFileImporter.decode(flipper, "a.ir").backup.remotes.size)
        assertEquals(1, IrFileImporter.decode(pronto, "b.txt").backup.remotes.size)
        assertEquals(1, IrFileImporter.decode(lirc, "c.conf").backup.remotes.size)

        val invalid = listOf("", "not an ir file", """{"format":"rimoat.backup","version":2,"remotes":[]}""")
        for (sample in invalid) {
            val error = runCatching { IrFileImporter.decode(sample, "bad.dat") }.exceptionOrNull()
            assertTrue("Expected UiTextException for '$sample'", error is UiTextException)
            assertEquals(UiText.Resource(R.string.migration_ir_invalid), (error as UiTextException).uiText)
        }
    }
}
