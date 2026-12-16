package org.qinyan.rimoat.data

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AcSignalStoreTest {

    @get:Rule
    val strings = AppStringsResourceRule()

    private lateinit var app: Context
    private val storesToClose = mutableListOf<AcSignalStore>()
    private val protocolId = 27
    private val sampleSettings = AcSettings(
        powerOn = true,
        temperature = 26,
        mode = AcMode.COOL,
        fanSpeed = AcFanSpeed.AUTO,
        isSwingOn = false,
        counter = 0
    )

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        runBlocking {
            storesToClose.forEach { it.closeDatabaseForTest() }
            storesToClose.clear()
        }
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun newStore(): AcSignalStore = AcSignalStore(app).also { storesToClose += it }

    @Test
    fun encodesPureKotlinFramesWithoutTouchingLegacySqliteFilesOnDisk() = runBlocking {
        val target = app.getDatabasePath(AcSignalStore.DB_FILE_NAME)
        target.parentFile?.mkdirs()
        target.writeBytes("corrupted legacy sqlite bytes".toByteArray())

        val store = newStore()
        assertTrue(store.supportsAction(protocolId, sampleSettings, AcAction.TEMP_UP))
        val encoded = store.encode(protocolId, sampleSettings, AcAction.TEMP_UP)

        assertEquals(1, encoded.size)
        assertTrue(encoded.single().patternMicros.size > 50)
        assertFalse(File(target.path + ".tmp").exists())
    }

    @Test
    fun compactExistingCacheDeletesObsoleteDatabaseSidecarsAndMetadata() = runBlocking {
        val target = app.getDatabasePath(AcSignalStore.DB_FILE_NAME)
        target.parentFile?.mkdirs()
        val files = listOf(
            target,
            File(target.path + ".tmp"),
            File(target.path + "-journal"),
            File(target.path + "-wal"),
            File(target.path + "-shm")
        )
        files.forEach { it.writeBytes(byteArrayOf(0x53, 0x51, 0x4C)) }

        val prefs = app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(AcSignalStore.KEY_INSTALLED_AC_DB_VERSION, CatalogUpgrade.VERSION)
            .putLong(AcSignalStore.KEY_INSTALLED_AC_APP_VERSION_CODE, 6L)
            .putString("unrelated_catalog_key", "keep")
            .commit()

        val store = newStore()
        store.compactExistingCache()

        files.forEach { file ->
            assertFalse("Expected ${file.name} to be removed", file.exists())
        }
        assertFalse(prefs.contains(AcSignalStore.KEY_INSTALLED_AC_DB_VERSION))
        assertFalse(prefs.contains(AcSignalStore.KEY_INSTALLED_AC_APP_VERSION_CODE))
        assertEquals("keep", prefs.getString("unrelated_catalog_key", null))

        // Encoding after compaction must not recreate ac_states_v2.db.
        assertTrue(store.encode(protocolId, sampleSettings, AcAction.FAN).isNotEmpty())
        assertFalse(target.exists())
    }

    @Test
    fun exposesDeclaredBasicExtendedAndTimerActionsAcrossAllPlatforms() = runBlocking {
        val swingAndExtendedProtocol = 628
        val store = newStore()

        val actions = store.availableActions(swingAndExtendedProtocol)
        assertTrue(AcAction.FAN in actions)
        assertTrue(AcAction.SWING in actions)
        assertTrue(AcAction.HORIZONTAL_SWING in actions)
        assertTrue(AcAction.TURBO in actions)
        assertTrue(AcAction.SLEEP in actions)
        assertTrue(AcAction.TIMER in actions)
        assertFalse(AcAction.ION in actions)

        assertNull(store.unavailableReason(swingAndExtendedProtocol, sampleSettings, AcAction.FAN))
        assertNull(store.unavailableReason(swingAndExtendedProtocol, sampleSettings, AcAction.SWING))
        assertNull(store.unavailableReason(swingAndExtendedProtocol, sampleSettings, AcAction.HORIZONTAL_SWING))
        assertNull(store.unavailableReason(swingAndExtendedProtocol, sampleSettings, AcAction.TIMER))
        assertEquals(
            AcUnavailableReason.MISSING_SIGNAL,
            store.unavailableReason(swingAndExtendedProtocol, sampleSettings, AcAction.ION)
        )

        val hSwingState = sampleSettings.apply(AcAction.HORIZONTAL_SWING)
        val baseFrame = store.encode(swingAndExtendedProtocol, sampleSettings, AcAction.TEMP_UP).single()
        val hSwingFrame = store.encode(swingAndExtendedProtocol, hSwingState, AcAction.HORIZONTAL_SWING).single()
        assertFalse(baseFrame.patternMicros.contentEquals(hSwingFrame.patternMicros))

        // Defensive cache cloning protects cached waveform arrays from caller mutation.
        val first = store.encode(protocolId, sampleSettings, AcAction.FAN)
        val lead = first[0].patternMicros[0]
        first[0].patternMicros[0] = 55_555
        val second = store.encode(protocolId, sampleSettings, AcAction.FAN)
        assertEquals(lead, second[0].patternMicros[0])
        assertNotEquals(first[0].patternMicros[0], second[0].patternMicros[0])
    }
}
