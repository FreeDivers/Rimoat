package org.qinyan.rimoat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcStateCommand
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ac.AcProtocolEngine
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType

class ModelConsistencyTest {

    @Test
    fun executorUsesNullableDefaultLabelWithoutChineseSentinelBranch() = runBlocking {
        var profile = RemoteProfile(
            id = "ac_1",
            name = "AC",
            category = DeviceCategory.AC,
            acProtocolId = 670,
            acSettings = AcSettings(powerOn = true, temperature = 24),
            updatedAt = 1L
        )
        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String): Int = 670
            override suspend fun supportedModes(protocol: Int): List<AcMode> = AcMode.entries
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> =
                listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560, 560)))
        }
        val executor = RemoteCommandExecutor(
            readProfile = { id -> profile.takeIf { it.id == id } },
            commitSettings = { _, next -> profile = profile.copy(acSettings = next) },
            encoder = encoder,
            route = { TransmitterType.BUILT_IN },
            transmit = { _, _, _, before ->
                before()
                TransmissionReceipt(simulated = false)
            },
            nowMillis = { 10_000L }
        )

        executor.executeAcCommand("ac_1", AcStateCommand.StepTemperature(AcAction.TEMP_UP))
        assertEquals(AcAction.TEMP_UP.label, executor.journal.records.value.getValue("ac_1").label)

        executor.executeAcCommand("ac_1", AcStateCommand.StepTemperature(AcAction.TEMP_UP), label = "   ")
        assertEquals(AcAction.TEMP_UP.label, executor.journal.records.value.getValue("ac_1").label)

        executor.executeAcCommand("ac_1", AcStateCommand.StepTemperature(AcAction.TEMP_UP), label = "状态")
        assertEquals("状态", executor.journal.records.value.getValue("ac_1").label)

        executor.executeAcCommand("ac_1", AcStateCommand.StepTemperature(AcAction.TEMP_DOWN), label = "Widget Temp")
        assertEquals("Widget Temp", executor.journal.records.value.getValue("ac_1").label)
    }

    @Test
    fun backupAndEngineShareAcTempRange() {
        RemoteBackupCodec.validateAcSettings(AcSettings(temperature = AC_TEMP_RANGE.first))
        RemoteBackupCodec.validateAcSettings(AcSettings(temperature = AC_TEMP_RANGE.last))
        AcProtocolEngine.validateSettingsBounds(AcSettings(temperature = AC_TEMP_RANGE.first))
        AcProtocolEngine.validateSettingsBounds(AcSettings(temperature = AC_TEMP_RANGE.last))

        for (invalidTemp in listOf(AC_TEMP_RANGE.first - 1, AC_TEMP_RANGE.last + 1)) {
            val invalid = AcSettings(temperature = invalidTemp)
            assertThrows(IllegalArgumentException::class.java) {
                AcProtocolEngine.validateSettingsBounds(invalid)
            }
            assertThrows(Exception::class.java) {
                RemoteBackupCodec.validateAcSettings(invalid)
            }
        }
    }
}
