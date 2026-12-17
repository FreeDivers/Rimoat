package org.qinyan.rimoat

import android.app.Application
import android.content.ContextWrapper
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ComboRemoteBindings
import org.qinyan.rimoat.data.ComboRemoteRole
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteBackupComboAndMacrosTest {

    @get:Rule
    val strings = AppStringsResourceRule()

    private fun isolatedContext(dir: File) = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir(): File = dir
    }

    private fun btn(id: String, label: String, key: ButtonKey, pulse: Int) = RemoteButton(
        id = id,
        label = label,
        key = key,
        rawPattern = listOf(9000, 4500, 560, pulse)
    )

    @Test
    fun v2BackupRoundTripsComboBindingsAndFavoriteChannelsAndReadsLegacyPayloads() {
        val bindings = ComboRemoteBindings(
            powerAndSourceRemoteId = "living_tv",
            navigationAndChannelRemoteId = null,
            volumeRemoteId = "living_soundbar"
        )
        val channels = listOf(
            FavoriteChannelMacro(id = "ch_cctv1", name = "CCTV-1", digits = "101", stepDelayMs = 220),
            FavoriteChannelMacro(id = "ch_sports", name = "Sports HD", digits = "508", stepDelayMs = 380)
        )
        val stb = RemoteProfile(
            id = "living_stb",
            name = "Living Room STB",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            room = "Living Room",
            buttons = listOf(
                btn("power", "Power", ButtonKey.POWER, 560),
                btn("num_0", "0", ButtonKey.DIGIT_0, 600),
                btn("num_1", "1", ButtonKey.DIGIT_1, 610),
                btn("num_5", "5", ButtonKey.DIGIT_5, 650),
                btn("num_8", "8", ButtonKey.DIGIT_8, 680)
            ),
            panelLayout = RemotePanelLayout(
                order = listOf("key:power"),
                hidden = emptySet(),
                comboBindings = bindings,
                favoriteChannels = channels
            )
        )
        val backup = RemoteBackup(remotes = listOf(stb), rooms = listOf("Living Room"))
        val exported = RemoteBackupCodec.encodeValidatedExport(backup)
        val decoded = RemoteBackupCodec.decodeBackup(exported.text)
        val restored = decoded.remotes.single()

        assertEquals(bindings, restored.comboBindings)
        assertEquals(channels, restored.favoriteChannels)

        // Existing v1/v2 backup payloads without comboBindings or favoriteChannels still decode cleanly.
        val legacyBackupJson = """
            {
              "format": "rimoat.backup",
              "version": 2,
              "remotes": [
                {
                  "id": "legacy_tv",
                  "name": "Legacy TV",
                  "category": "TV",
                  "buttons": [
                    {"id": "power", "label": "Power", "rawPattern": [9000, 4500, 560, 560]}
                  ],
                  "panelLayout": {"order": ["key:power"], "hidden": []}
                }
              ]
            }
        """.trimIndent()
        val legacyDecoded = RemoteBackupCodec.decodeBackup(legacyBackupJson).remotes.single()
        assertEquals(ComboRemoteBindings(), legacyDecoded.comboBindings)
        assertTrue(legacyDecoded.favoriteChannels.isEmpty())
    }

    @Test
    fun backupValidationRejectsMalformedComboIdsAndFavoriteChannels() {
        val base = RemoteProfile(
            id = "tv_1",
            name = "TV",
            category = DeviceCategory.TV,
            buttons = listOf(btn("power", "Power", ButtonKey.POWER, 560))
        )

        val badCombo = base.copy(
            panelLayout = RemotePanelLayout(
                comboBindings = ComboRemoteBindings(volumeRemoteId = "../bad id!")
            )
        )
        assertTrue(runCatching { RemoteBackupCodec.validate(badCombo) }.isFailure)

        val badDigits = base.copy(
            panelLayout = RemotePanelLayout(
                favoriteChannels = listOf(FavoriteChannelMacro("c1", "News", "12345", 220))
            )
        )
        assertTrue(runCatching { RemoteBackupCodec.validate(badDigits) }.isFailure)

        val badDelay = base.copy(
            panelLayout = RemotePanelLayout(
                favoriteChannels = listOf(FavoriteChannelMacro("c1", "News", "101", 25))
            )
        )
        assertTrue(runCatching { RemoteBackupCodec.validate(badDelay) }.isFailure)

        val duplicateIds = base.copy(
            panelLayout = RemotePanelLayout(
                favoriteChannels = listOf(
                    FavoriteChannelMacro("dup", "A", "1", 220),
                    FavoriteChannelMacro("dup", "B", "2", 220)
                )
            )
        )
        assertTrue(runCatching { RemoteBackupCodec.validate(duplicateIds) }.isFailure)
    }

    @Test
    fun roomPersistenceRoundTripsComboAndMacrosAndDegradesCleanlyWhenLinkedRemoteTrashed() = runBlocking {
        val dir = Files.createTempDirectory("room-combo-macros-").toFile()
        val tv = RemoteProfile(
            id = "living_tv",
            name = "Living Room TV",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            room = "Living Room",
            buttons = listOf(
                btn("tv_power", "Power", ButtonKey.POWER, 700),
                btn("tv_source", "Input", ButtonKey.SOURCE, 710)
            )
        )
        val soundbar = RemoteProfile(
            id = "living_amp",
            name = "Living Room Soundbar",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            room = "Living Room",
            buttons = listOf(
                btn("amp_vol_up", "Volume +", ButtonKey.VOLUME_UP, 800),
                btn("amp_vol_down", "Volume -", ButtonKey.VOLUME_DOWN, 810)
            )
        )
        val stb = RemoteProfile(
            id = "living_stb",
            name = "Living Room STB",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            room = "Living Room",
            buttons = listOf(
                btn("stb_power", "Power", ButtonKey.POWER, 900),
                btn("stb_vol_up", "Volume +", ButtonKey.VOLUME_UP, 910),
                btn("num_1", "1", ButtonKey.DIGIT_1, 920),
                btn("num_0", "0", ButtonKey.DIGIT_0, 930)
            )
        )
        val expectedBindings = ComboRemoteBindings(
            powerAndSourceRemoteId = tv.id,
            volumeRemoteId = soundbar.id
        )
        val expectedMacros = listOf(
            FavoriteChannelMacro(id = "ch_1", name = "CCTV-1", digits = "101", stepDelayMs = 150)
        )
        try {
            val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val repo = RemoteRepository(isolatedContext(dir), writeScope)
            try {
                repo.awaitLoaded()
                repo.saveRemote(tv)
                repo.saveRemote(soundbar)
                repo.saveRemote(stb)
                repo.updatePanelLayout(
                    stb.id,
                    RemotePanelLayout(
                        comboBindings = expectedBindings.copy(navigationAndChannelRemoteId = stb.id),
                        favoriteChannels = expectedMacros
                    )
                )
            } finally {
                writeScope.coroutineContext[Job]?.cancelAndJoin()
                repo.close()
            }

            // Cold reload from Room verifies zero-migration persistence and self-reference stripping.
            val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val coldRepo = RemoteRepository(isolatedContext(dir), readScope)
            try {
                coldRepo.awaitLoaded()
                val loadedStb = checkNotNull(coldRepo.getRemote(stb.id))
                assertEquals(expectedBindings, loadedStb.comboBindings)
                assertNull(loadedStb.comboBindings.navigationAndChannelRemoteId)
                assertEquals(expectedMacros, loadedStb.favoriteChannels)

                // Move linked Soundbar to Trash -> active resolution gracefully falls back without crashing.
                assertTrue(coldRepo.deleteRemote(soundbar.id))
                val targetsAfterTrash = loadedStb.comboBindings.resolveActiveTargets(
                    primaryRemoteId = loadedStb.id,
                    availableRemotes = coldRepo.remotes.value.associateBy { it.id }
                )
                assertEquals(tv.id, targetsAfterTrash.powerAndSource?.id)
                assertNull(targetsAfterTrash.volume)
                assertTrue(targetsAfterTrash.isMissing(ComboRemoteRole.VOLUME))

                // Restoring Soundbar from Trash seamlessly re-activates the combo volume link.
                val trashEntry = coldRepo.deletedEntries().single { it.profile.id == soundbar.id }
                coldRepo.restoreDeleted(soundbar.id, trashEntry.entryId)
                val targetsAfterRestore = loadedStb.comboBindings.resolveActiveTargets(
                    primaryRemoteId = loadedStb.id,
                    availableRemotes = coldRepo.remotes.value.associateBy { it.id }
                )
                assertEquals(soundbar.id, targetsAfterRestore.volume?.id)
            } finally {
                readScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
