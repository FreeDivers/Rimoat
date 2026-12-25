package org.qinyan.rimoat

import org.junit.Assert.assertThrows
import org.junit.Test
import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.ac.AcProtocolEngine

class ModelConsistencyTest {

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
