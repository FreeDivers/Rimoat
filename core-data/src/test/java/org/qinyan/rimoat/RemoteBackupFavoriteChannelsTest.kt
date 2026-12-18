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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteBackupFavoriteChannelsTest {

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
    fun v2BackupPreservesFavoriteChannelsAndIgnoresObsoleteBindings() {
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
                favoriteChannels = channels
            )
        )
        val row = RemoteEntityMapper.toEntity(stb)
        val oldRow = row.copy(panelLayoutJson = row.panelLayoutJson.replaceFirst(
            "{", """{"comboBindings":{"volumeRemoteId":"living_amp"},"""
        ))
        val stored = RemoteEntityMapper.toProfile(oldRow, RemoteEntityMapper.toButtonEntities(stb))
        assertEquals(stb.panelLayout, stored.panelLayout)
        assertEquals(stb.buttons, stored.buttons)

        val backup = RemoteBackup(remotes = listOf(stb), rooms = listOf("Living Room"))
        val exported = RemoteBackupCodec.encodeValidatedExport(backup)
        val legacyLayout = exported.text.replaceFirst(
            "\"panelLayout\": {",
            """"panelLayout": {"comboBindings":{"volumeRemoteId":"living_amp"},"""
        )
        assertTrue(legacyLayout.contains("comboBindings"))
        val decoded = RemoteBackupCodec.decodeBackup(legacyLayout)
        val restored = decoded.remotes.single()

        assertEquals(stb.panelLayout, restored.panelLayout)
        assertEquals(stb.buttons.map { it.id }, restored.buttons.map { it.id })
        assertTrue("comboBindings" !in RemoteBackupCodec.encodeValidatedExport(decoded).text)
        assertEquals(channels, restored.favoriteChannels)

        // Existing v1/v2 backup payloads without favoriteChannels still decode cleanly.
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
        assertTrue(legacyDecoded.favoriteChannels.isEmpty())
    }

    @Test
    fun backupValidationRejectsMalformedFavoriteChannels() {
        val base = RemoteProfile(
            id = "tv_1",
            name = "TV",
            category = DeviceCategory.TV,
            buttons = listOf(btn("power", "Power", ButtonKey.POWER, 560))
        )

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
    fun roomPersistsFavoriteChannelsAfterReopening() = runBlocking {
        val dir = Files.createTempDirectory("room-favorite-channels-").toFile()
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
        val expectedMacros = listOf(
            FavoriteChannelMacro(id = "ch_1", name = "CCTV-1", digits = "101", stepDelayMs = 150)
        )
        try {
            val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val repo = RemoteRepository(isolatedContext(dir), writeScope)
            try {
                repo.awaitLoaded()
                repo.saveRemote(stb)
                repo.updatePanelLayout(
                    stb.id,
                    RemotePanelLayout(
                        favoriteChannels = expectedMacros
                    )
                )
            } finally {
                writeScope.coroutineContext[Job]?.cancelAndJoin()
                repo.close()
            }

            val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val coldRepo = RemoteRepository(isolatedContext(dir), readScope)
            try {
                coldRepo.awaitLoaded()
                val loadedStb = checkNotNull(coldRepo.getRemote(stb.id))
                assertEquals(expectedMacros, loadedStb.favoriteChannels)
            } finally {
                readScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
