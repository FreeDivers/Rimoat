package org.qinyan.rimoat.data

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.os.LocaleList
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Shower
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrBrandKind
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.matchCapturedSignal
import org.qinyan.rimoat.data.db.prepareStatefulAcTrialStep
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.localizedLabel
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.learning.labelRes
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp-mdpi", application = Application::class)
class CoreDataFoundationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val openScopes = mutableListOf<CoroutineScope>()
    private val openRepos = mutableListOf<RemoteRepository>()
    private val openAcStores = mutableListOf<AcSignalStore>()
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        app.deleteDatabase("rimoat.db")
        app.deleteDatabase("catalog_v1.db")
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences("ir_db_meta", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("rimoat_touchpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        RemoteTouchpadPreferences.get(app).replaceAll(emptySet())
    }

    @After
    fun tearDown() {
        openRepos.forEach { it.close() }
        openRepos.clear()
        openScopes.forEach { it.cancel() }
        openScopes.clear()
        runBlocking {
            openAcStores.forEach { it.closeDatabaseForTest() }
            openAcStores.clear()
        }
        tempFiles.forEach {
            it.delete()
            File("${it.path}.log").delete()
        }
        tempFiles.clear()
        app.deleteDatabase("rimoat.db")
        app.deleteDatabase("catalog_v1.db")
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("rimoat_touchpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        RemoteTouchpadPreferences.get(app).replaceAll(emptySet())
    }

    private fun newRepository(): RemoteRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { openScopes += it }
        return RemoteRepository(app, scope).also { openRepos += it }
    }

    private fun newAcStore(): AcSignalStore = AcSignalStore(app).also { openAcStores += it }

    private fun newJournalFile(prefix: String): File =
        File(app.filesDir, "$prefix-${System.nanoTime()}.json").also { tempFiles += it }

    private fun localizedContext(languageTag: String): Context {
        val config = Configuration(app.resources.configuration)
        config.setLocales(LocaleList(Locale.forLanguageTag(languageTag)))
        return app.createConfigurationContext(config)
    }

    private fun sampleProfile(
        id: String,
        name: String = "Sample Remote",
        category: DeviceCategory = DeviceCategory.TV,
        applianceType: ApplianceType? = ApplianceType.TV
    ): RemoteProfile {
        val powerBase = RemoteButton(
            id = "${id}_power",
            label = "Power",
            key = ButtonKey.POWER,
            builtinLabel = ButtonKey.POWER.name,
            frequencyHz = 38_000,
            rawPattern = listOf(9000, 4500, 560, 1690, 560, 560)
        )
        return LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = id,
                name = name,
                brand = "Sony",
                category = category,
                applianceType = applianceType,
                room = "Living Room",
                buttons = listOf(
                    powerBase.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "POWER",
                            signalVersion = powerBase.signalVersion(),
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    ),
                    RemoteButton(
                        id = "${id}_vol_up",
                        label = "Vol+",
                        key = ButtonKey.VOLUME_UP,
                        builtinLabel = ButtonKey.VOLUME_UP.name,
                        frequencyHz = 38_000,
                        rawPattern = listOf(9000, 4500, 560, 560, 560, 1690)
                    )
                ),
                panelLayout = RemotePanelLayout(
                    order = listOf("${id}_power", "${id}_vol_up"),
                    hidden = setOf("${id}_vol_up")
                )
            )
        )
    }

    // ── 1. New ApplianceType labels/icons, catalog buildRemoteProfile, updateApplianceType, deletion hooks ──

    @Test
    fun newApplianceTypesAndLightLabelExposeAllFourLocalesAndDistinctIcons() {
        val en = localizedContext("en")
        val zh = localizedContext("zh-CN")
        val zhHant = localizedContext("zh-Hant")
        val ja = localizedContext("ja")

        assertEquals("Air purifier", ApplianceType.AIR_PURIFIER.label(en))
        assertEquals("空气净化器", ApplianceType.AIR_PURIFIER.label(zh))
        assertEquals("空氣清淨機", ApplianceType.AIR_PURIFIER.label(zhHant))
        assertEquals("空気清浄機", ApplianceType.AIR_PURIFIER.label(ja))

        assertEquals("Water heater", ApplianceType.WATER_HEATER.label(en))
        assertEquals("热水器", ApplianceType.WATER_HEATER.label(zh))
        assertEquals("熱水器", ApplianceType.WATER_HEATER.label(zhHant))
        assertEquals("給湯器", ApplianceType.WATER_HEATER.label(ja))

        assertEquals("Robot vacuum", ApplianceType.ROBOT_VACUUM.label(en))
        assertEquals("扫地机器人", ApplianceType.ROBOT_VACUUM.label(zh))
        assertEquals("掃地機器人", ApplianceType.ROBOT_VACUUM.label(zhHant))
        assertEquals("ロボット掃除機", ApplianceType.ROBOT_VACUUM.label(ja))

        assertEquals("Light / Switch", ApplianceType.LIGHT.label(en))
        assertEquals("灯具 / 开关", ApplianceType.LIGHT.label(zh))
        assertEquals("燈具 / 開關", ApplianceType.LIGHT.label(zhHant))
        assertEquals("照明 / スイッチ", ApplianceType.LIGHT.label(ja))

        for (type in listOf(
            ApplianceType.AIR_PURIFIER,
            ApplianceType.WATER_HEATER,
            ApplianceType.ROBOT_VACUUM,
            ApplianceType.LIGHT
        )) {
            assertEquals(en.getString(type.labelRes), localizedLabel(type, en))
            assertEquals(zh.getString(type.labelRes), localizedLabel(type, zh))
            assertFalse(localizedLabel(type, zh).contains('\u00B7'))
        }

        assertEquals(Icons.Rounded.Air, getCategoryIcon(ApplianceType.AIR_PURIFIER))
        assertEquals(Icons.Rounded.Shower, getCategoryIcon(ApplianceType.WATER_HEATER))
        assertEquals(Icons.Rounded.CleaningServices, getCategoryIcon(ApplianceType.ROBOT_VACUUM))
        assertEquals(Icons.Rounded.Air, getCategoryIcon("purifier"))
        assertEquals(Icons.Rounded.Shower, getCategoryIcon("heater"))
        assertEquals(Icons.Rounded.CleaningServices, getCategoryIcon("vacuum"))

        val fallbackIcon = getCategoryIcon(ApplianceType.CUSTOM)
        assertNotEquals(fallbackIcon, getCategoryIcon(ApplianceType.AIR_PURIFIER))
        assertNotEquals(fallbackIcon, getCategoryIcon(ApplianceType.WATER_HEATER))
        assertNotEquals(fallbackIcon, getCategoryIcon(ApplianceType.ROBOT_VACUUM))
    }

    @Test
    fun buildRemoteProfileExplicitlyPersistsApplianceTypeAcrossCatalogCategories() = runBlocking {
        val acStore = newAcStore()
        val catalog = IrDatabaseRepository(app, acStore)
        val expectedByCategory = listOf(
            1 to ApplianceType.TV,
            2 to ApplianceType.AC,
            3 to ApplianceType.FAN,
            5 to ApplianceType.SET_TOP_BOX,
            8 to ApplianceType.LIGHT
        )

        for ((categoryId, expectedType) in expectedByCategory) {
            val brand = catalog.getBrandsForCategory(categoryId).first()
            val model = catalog.getRemotesForBrand(categoryId, brand.brandIdx).first()
            val built = catalog.buildRemoteProfile(model)
            assertEquals(
                "Category $categoryId (${model.remoteId}) should persist explicit applianceType",
                expectedType,
                built.applianceType
            )
            assertEquals(expectedType.category, built.category)
        }
    }

    @Test
    fun updateApplianceTypeUpdatesLinkedCategoryWithoutAlteringButtonsOrLayout() = runBlocking {
        val repo1 = newRepository()
        repo1.awaitLoaded()
        val original = sampleProfile(
            id = "purifier_candidate",
            name = "Bedroom Unit",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.CUSTOM
        )
        repo1.saveRemote(original)
        val beforeVersion = repo1.remoteInstanceVersion(original.id)!!

        val updated = repo1.updateApplianceType(original.id, ApplianceType.AIR_PURIFIER)
        assertEquals(ApplianceType.AIR_PURIFIER, updated.applianceType)
        assertEquals(DeviceCategory.FAN, updated.category)
        assertEquals(original.buttons, updated.buttons)
        assertEquals(original.panelLayout, updated.panelLayout)
        assertTrue(repo1.remoteInstanceVersion(original.id)!! > beforeVersion)

        repo1.close()

        val repo2 = newRepository()
        repo2.awaitLoaded()
        val reloaded = repo2.getRemote(original.id)
        assertNotNull(reloaded)
        assertEquals(ApplianceType.AIR_PURIFIER, reloaded!!.applianceType)
        assertEquals(DeviceCategory.FAN, reloaded.category)
        assertEquals(original.buttons, reloaded.buttons)
        assertEquals(original.panelLayout, reloaded.panelLayout)

        val sameCategoryUpdate = repo2.updateApplianceType(original.id, ApplianceType.ROBOT_VACUUM)
        assertEquals(ApplianceType.ROBOT_VACUUM, sameCategoryUpdate.applianceType)
        assertEquals(DeviceCategory.CUSTOM, sameCategoryUpdate.category)
        assertEquals(original.buttons, sameCategoryUpdate.buttons)
    }

    @Test
    fun permanentDeletionListenersFireOnlyForPermanentlyRemovedIdsAndCleanTouchpadPrefs() = runBlocking {
        val repo = newRepository()
        repo.awaitLoaded()
        val touchpadPrefs = RemoteTouchpadPreferences.get(app)

        val permanentlyDeletedBatches = mutableListOf<Set<String>>()
        val listener: (Set<String>) -> Unit = { ids ->
            permanentlyDeletedBatches += ids
            touchpadPrefs.removeAll(ids)
        }
        repo.addPermanentDeletionListener(listener)

        val r1 = sampleProfile("remote_one", "Living TV")
        val r2 = sampleProfile("remote_two", "Bedroom TV")
        val r3 = sampleProfile("remote_three", "Study TV")
        repo.saveRemote(r1)
        repo.saveRemote(r2)
        repo.saveRemote(r3)
        touchpadPrefs.replaceAll(setOf(r1.id, r2.id, r3.id))

        // Soft delete moves to trash without firing permanent deletion listeners.
        repo.deleteRemote(r1.id)
        assertTrue(permanentlyDeletedBatches.isEmpty())
        assertTrue(r1.id in touchpadPrefs.enabledRemoteIds.value)

        // Permanently deleting the lone trash entry notifies listeners and scrubs touchpad prefs.
        val r1Entry = repo.deletedEntries().single { it.profile.id == r1.id }
        repo.permanentlyDelete(r1Entry.entryId)
        assertEquals(listOf(setOf(r1.id)), permanentlyDeletedBatches)
        assertFalse(r1.id in touchpadPrefs.enabledRemoteIds.value)
        assertTrue(r2.id in touchpadPrefs.enabledRemoteIds.value)

        // When an active copy with the same ID still exists (e.g. restored or overwritten), deleting its trash entry must NOT fire.
        repo.deleteRemote(r2.id)
        repo.saveRemote(r2.copy(name = "Bedroom TV Recreated"))
        val staleR2Entry = repo.deletedEntries().single { it.profile.id == r2.id }
        repo.permanentlyDelete(staleR2Entry.entryId)
        assertEquals(1, permanentlyDeletedBatches.size)
        assertTrue(r2.id in touchpadPrefs.enabledRemoteIds.value)

        // emptyTrash fires only for remote IDs that are no longer active.
        repo.deleteRemote(r3.id)
        repo.deleteRemote(r2.id)
        repo.saveRemote(r2.copy(name = "Bedroom TV Active Again"))
        repo.emptyTrash()
        assertEquals(listOf(setOf(r1.id), setOf(r3.id)), permanentlyDeletedBatches)
        assertEquals(setOf(r2.id), touchpadPrefs.enabledRemoteIds.value)

        repo.removePermanentDeletionListener(listener)
    }

    // ── 2. External IR importer semantic key resolution & target ApplianceType ──

    @Test
    fun flipperImporterMapsSemanticButtonKeysInfersTypeAndRespectsTargetApplianceType() {
        val content = """
            Filetype: IR signals file
            Version: 1
            #
            name: Power
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 560
            #
            name: Vol_up
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1690
            #
            name: Volume_Up
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1690
            #
            name: Vol_dn
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1120
            #
            name: Mute
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 800
            #
            name: Ch_next
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 900
            #
            name: Ch_prev
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 950
            #
            name: Up
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1000
            #
            name: Down
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1010
            #
            name: Left
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1020
            #
            name: Right
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1030
            #
            name: Ok
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1040
            #
            name: Enter
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1050
            #
            name: Back
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1060
            #
            name: Return
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1070
            #
            name: Home
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1080
            #
            name: Menu
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1090
            #
            name: Source
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1100
            #
            name: 0
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1110
            #
            name: 9
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1120
            #
            name: Play
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1130
            #
            name: Pause
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1140
            #
            name: Stop
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1150
            #
            name: Focus_plus
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1160
            #
            name: Focus_minus
            type: raw
            frequency: 38000
            duty_cycle: 0.33
            data: 9000 4500 560 1170
        """.trimIndent()

        val inferredDoc = IrFileImporter.decode(content, "BenQ_Projector.ir")
        assertEquals(ApplianceType.PROJECTOR, inferredDoc.suggestedApplianceType)
        val remote = inferredDoc.backup.remotes.single()
        assertEquals(ApplianceType.PROJECTOR, remote.applianceType)
        assertEquals(DeviceCategory.PROJECTOR, remote.category)

        val byLabel = remote.buttons.associateBy { it.label }
        val expectedKeys = mapOf(
            "Power" to ButtonKey.POWER,
            "Vol_up" to ButtonKey.VOLUME_UP,
            "Volume_Up" to ButtonKey.VOLUME_UP,
            "Vol_dn" to ButtonKey.VOLUME_DOWN,
            "Mute" to ButtonKey.MUTE,
            "Ch_next" to ButtonKey.CHANNEL_UP,
            "Ch_prev" to ButtonKey.CHANNEL_DOWN,
            "Up" to ButtonKey.UP,
            "Down" to ButtonKey.DOWN,
            "Left" to ButtonKey.LEFT,
            "Right" to ButtonKey.RIGHT,
            "Ok" to ButtonKey.OK,
            "Enter" to ButtonKey.OK,
            "Back" to ButtonKey.BACK,
            "Return" to ButtonKey.BACK,
            "Home" to ButtonKey.HOME,
            "Menu" to ButtonKey.MENU,
            "Source" to ButtonKey.SOURCE,
            "0" to ButtonKey.DIGIT_0,
            "9" to ButtonKey.DIGIT_9,
            "Play" to ButtonKey.PLAY,
            "Pause" to ButtonKey.PAUSE,
            "Stop" to ButtonKey.STOP,
            "Focus_plus" to ButtonKey.FOCUS_PLUS,
            "Focus_minus" to ButtonKey.FOCUS_MINUS
        )
        for ((label, key) in expectedKeys) {
            val button = byLabel.getValue(label)
            assertEquals("Button $label key", key, button.key)
            assertEquals("Button $label builtinLabel", key.name, button.builtinLabel)
        }

        // Caller can override target ApplianceType directly or via ImportDocument.withApplianceType.
        val overriddenDoc = IrFileImporter.decode(content, "BenQ_Projector.ir", targetApplianceType = ApplianceType.TV)
        assertEquals(ApplianceType.PROJECTOR, overriddenDoc.suggestedApplianceType)
        assertEquals(ApplianceType.TV, overriddenDoc.backup.remotes.single().applianceType)
        assertEquals(DeviceCategory.TV, overriddenDoc.backup.remotes.single().category)

        val reassigned = inferredDoc.withApplianceType(ApplianceType.AIR_PURIFIER)
        assertEquals(ApplianceType.AIR_PURIFIER, reassigned.backup.remotes.single().applianceType)
        assertEquals(DeviceCategory.FAN, reassigned.backup.remotes.single().category)
    }

    @Test
    fun lircAndProntoImportersParseSemanticKeysAndApplyTargetApplianceType() {
        val lirc = """
            begin remote
              name  Xiaomi_Air_Purifier
              flags RAW_CODES
              eps   30
              aeps  100
              frequency 38000
              begin raw_codes
                name KEY_POWER
                  9000 4500 560 560
                name KEY_VOLUMEUP
                  9000 4500 560 1690
                name KEY_NUMERIC_5
                  9000 4500 560 1120
                name Ch_up
                  9000 4500 560 800
              end raw_codes
            end remote
        """.trimIndent()

        val lircDoc = IrFileImporter.decode(lirc, "purifier.lircd.conf")
        assertEquals(ApplianceType.AIR_PURIFIER, lircDoc.suggestedApplianceType)
        val lircRemote = lircDoc.backup.remotes.single()
        assertEquals(ApplianceType.AIR_PURIFIER, lircRemote.applianceType)
        assertEquals(DeviceCategory.FAN, lircRemote.category)
        val lircButtons = lircRemote.buttons.associateBy { it.label }
        assertEquals(ButtonKey.POWER, lircButtons.getValue("KEY_POWER").key)
        assertEquals(ButtonKey.VOLUME_UP, lircButtons.getValue("KEY_VOLUMEUP").key)
        assertEquals(ButtonKey.DIGIT_5, lircButtons.getValue("KEY_NUMERIC_5").key)
        assertEquals(ButtonKey.CHANNEL_UP, lircButtons.getValue("Ch_up").key)

        val lircOverridden = LircIrImporter.decode(lirc, "purifier.lircd.conf", targetApplianceType = ApplianceType.WATER_HEATER)
        assertEquals(ApplianceType.WATER_HEATER, lircOverridden.backup.remotes.single().applianceType)
        assertEquals(DeviceCategory.CUSTOM, lircOverridden.backup.remotes.single().category)

        val pronto = """
            Power: 0000 006D 0002 0000 0156 00AB 0016 0015
            Vol_dn: 0000 006D 0002 0000 0156 00AB 0016 0041
            Focus_plus: 0000 006D 0002 0000 0156 00AB 0016 002B
        """.trimIndent()
        val prontoDoc = IrFileImporter.decode(pronto, "office_beamer.txt")
        assertEquals(ApplianceType.PROJECTOR, prontoDoc.suggestedApplianceType)
        val prontoRemote = prontoDoc.backup.remotes.single()
        assertEquals(ApplianceType.PROJECTOR, prontoRemote.applianceType)
        assertEquals(DeviceCategory.PROJECTOR, prontoRemote.category)
        val prontoButtons = prontoRemote.buttons.associateBy { it.label }
        assertEquals(ButtonKey.POWER, prontoButtons.getValue("Power").key)
        assertEquals(ButtonKey.VOLUME_DOWN, prontoButtons.getValue("Vol_dn").key)
        assertEquals(ButtonKey.FOCUS_PLUS, prontoButtons.getValue("Focus_plus").key)

        val prontoCustomTarget = ProntoHexImporter.decode(pronto, "office_beamer.txt", targetApplianceType = ApplianceType.ROBOT_VACUUM)
        assertEquals(ApplianceType.ROBOT_VACUUM, prontoCustomTarget.backup.remotes.single().applianceType)
        assertEquals(DeviceCategory.CUSTOM, prontoCustomTarget.backup.remotes.single().category)
    }

    // ── 3. AC active timer preservation, power-off restriction, fan fake-temp detection, native diagnostic ──

    private class ProtocolRecordingAcEncoder(
        private val protocol: Int
    ) : AcSignalEncoder {
        val requests = mutableListOf<Pair<AcSettings, AcAction>>()

        override suspend fun protocolFor(sourceRemoteId: String): Int = protocol
        override suspend fun supportedModes(protocol: Int): List<AcMode> = AcMode.entries
        override suspend fun availableActions(protocol: Int): Set<AcAction> = AcAction.entries.toSet()
        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean {
            if (settings.powerOffRestrictionReason(action) != null) return false
            if (action == AcAction.TIMER) return AcTimerOptions.supports(protocol, settings)
            return settings.timerMinutes == 0 ||
                (AcTimerOptions.supportsMixedTimerInNonTimerAction(protocol, settings.powerOn) &&
                    AcTimerOptions.supports(protocol, settings))
        }

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            requests += settings to action
            return listOf(IrSignal.Raw(38_000, intArrayOf(4500, 4500, 560, 1690)))
        }
    }

    private fun newAcExecutor(
        repository: RemoteRepository,
        encoder: AcSignalEncoder,
        journalFile: File,
        clock: () -> Long,
        onTransmit: () -> Unit = {}
    ): RemoteCommandExecutor = RemoteCommandExecutor(
        readProfile = { id -> repository.awaitLoaded(); repository.getRemote(id) },
        commitSettings = repository::updateAcSettings,
        encoder = encoder,
        route = { TransmitterType.BUILT_IN },
        transmit = { _, _, _, before ->
            before()
            onTransmit()
            TransmissionReceipt(simulated = false)
        },
        journal = RemoteCommandJournal(journalFile),
        readInstanceVersion = { id -> repository.awaitLoaded(); repository.remoteInstanceVersion(id) },
        commitCheckedSettings = repository::updateAcSettingsChecked,
        nowMillis = clock
    )

    @Test
    fun executorPreservesRemainingActiveTimerMinutesForFullStateProtocolsAndFlagsUncertaintyForDedicatedOnes() = runBlocking {
        val baseTime = 1_700_000_000_000L
        var now = baseTime

        val repo = newRepository()
        repo.awaitLoaded()

        // Protocol 639 supports 30-minute timer steps in full-state frames.
        val ac639 = RemoteProfile(
            id = "ac_639",
            name = "Full State 30m AC",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 639,
            acSettings = AcSettings(powerOn = true, temperature = 25)
        )
        repo.saveRemote(ac639)
        val encoder639 = ProtocolRecordingAcEncoder(639)
        val executor639 = newAcExecutor(repo, encoder639, newJournalFile("ac639"), clock = { now })

        // Arm a 2-hour off-timer at t=0.
        executor639.executeAcCommand(ac639.id, AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes = 120))
        // After 42 minutes, 78 minutes remain -> nearest positive 30-min step is 90 minutes.
        now = baseTime + 42L * AC_TIMER_MILLIS_PER_MINUTE
        val afterTempUp639 = executor639.executeAcCommand(ac639.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP))!!
        val settings639 = afterTempUp639.settings!!
        assertEquals(26, settings639.temperature)
        assertEquals(90, encoder639.requests.last().first.timerMinutes)
        assertEquals(AcAction.TEMP_UP, encoder639.requests.last().second)
        assertEquals(90, settings639.timerMinutes)
        assertFalse(settings639.timerStateUncertain)
        val eval639 = settings639.evaluateTimerRecord(now)
        assertTrue("Expected ActiveWithEta, got $eval639", eval639 is AcTimerRecordState.ActiveWithEta)
        assertEquals(
            now + 90L * AC_TIMER_MILLIS_PER_MINUTE,
            (eval639 as AcTimerRecordState.ActiveWithEta).estimatedTriggerEpochMs
        )

        // Protocol 628 supports 1-minute timer steps in full-state frames.
        now = baseTime
        val ac628 = RemoteProfile(
            id = "ac_628",
            name = "Full State 1m AC",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 628,
            acSettings = AcSettings(powerOn = true, temperature = 24)
        )
        repo.saveRemote(ac628)
        val encoder628 = ProtocolRecordingAcEncoder(628)
        val executor628 = newAcExecutor(repo, encoder628, newJournalFile("ac628"), clock = { now })

        executor628.executeAcCommand(ac628.id, AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes = 90))
        now = baseTime + 23L * AC_TIMER_MILLIS_PER_MINUTE
        val afterFan628 = executor628.executeAcCommand(ac628.id, AcStateCommand.PerformAction(AcAction.FAN))!!
        val settings628 = afterFan628.settings!!
        assertEquals(67, encoder628.requests.last().first.timerMinutes)
        assertFalse(settings628.timerStateUncertain)
        val eval628 = settings628.evaluateTimerRecord(now)
        assertTrue("Expected ActiveWithEta, got $eval628", eval628 is AcTimerRecordState.ActiveWithEta)
        assertEquals(
            now + 67L * AC_TIMER_MILLIS_PER_MINUTE,
            (eval628 as AcTimerRecordState.ActiveWithEta).estimatedTriggerEpochMs
        )

        // Protocol 670 uses a dedicated timer command and cannot mix timer into TEMP_UP.
        now = baseTime
        val ac670 = RemoteProfile(
            id = "ac_670",
            name = "Dedicated Timer AC",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 670,
            acSettings = AcSettings(powerOn = true, temperature = 25)
        )
        repo.saveRemote(ac670)
        val encoder670 = ProtocolRecordingAcEncoder(670)
        val executor670 = newAcExecutor(repo, encoder670, newJournalFile("ac670"), clock = { now })

        executor670.executeAcCommand(ac670.id, AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes = 120))
        now = baseTime + 30L * AC_TIMER_MILLIS_PER_MINUTE
        val afterTempUp670 = executor670.executeAcCommand(ac670.id, AcStateCommand.StepTemperature(AcAction.TEMP_UP))!!
        assertEquals(0, encoder670.requests.last().first.timerMinutes)
        assertTrue(afterTempUp670.settings!!.timerStateUncertain)
    }

    @Test
    fun poweredOffAcBlocksTemperatureStepsWithoutSendingIrOrImplicitPowerOn() = runBlocking {
        val repo = newRepository()
        repo.awaitLoaded()
        val offProfile = RemoteProfile(
            id = "ac_off_guard",
            name = "Off AC",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 27,
            acSettings = AcSettings(powerOn = false, temperature = 24, mode = AcMode.COOL)
        )
        repo.saveRemote(offProfile)
        var transmitCount = 0
        val encoder = ProtocolRecordingAcEncoder(27)
        val executor = newAcExecutor(
            repo,
            encoder,
            newJournalFile("ac_off_guard"),
            clock = { 1_700_000_000_000L },
            onTransmit = { transmitCount++ }
        )

        val blockedCommands = listOf(
            AcStateCommand.StepTemperature(AcAction.TEMP_UP),
            AcStateCommand.StepTemperature(AcAction.TEMP_DOWN),
            AcStateCommand.PerformAction(AcAction.TEMP_UP),
            AcStateCommand.PerformAction(AcAction.TEMP_DOWN)
        )
        for (command in blockedCommands) {
            val error = runCatching { executor.executeAcCommand(offProfile.id, command) }.exceptionOrNull()
            assertTrue("Expected UiTextException for $command, got $error", error is UiTextException)
            assertEquals(UiText.Resource(R.string.msg_ac_power_off_temperature), (error as UiTextException).uiText)
        }
        assertEquals(0, transmitCount)
        assertTrue(encoder.requests.isEmpty())
        val persisted = repo.getRemote(offProfile.id)!!.acSettings
        assertFalse(persisted.powerOn)
        assertEquals(24, persisted.temperature)

        // Trial step helper also blocks powered-off temperature adjustment.
        val trialBlocked = prepareStatefulAcTrialStep(encoder, 27, offProfile.acSettings, AcAction.TEMP_UP)
        assertTrue(trialBlocked is AcTrialStepResult.Blocked)
        trialBlocked as AcTrialStepResult.Blocked
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, trialBlocked.reason)
        assertEquals(UiText.Resource(R.string.msg_ac_power_off_temperature), trialBlocked.message)
        assertTrue(encoder.requests.isEmpty())

        // Explicit POWER_ON still succeeds cleanly.
        val turnedOn = executor.executeAcCommand(offProfile.id, AcStateCommand.PerformAction(AcAction.POWER_ON))!!
        assertTrue(turnedOn.settings!!.powerOn)
        assertEquals(1, transmitCount)
    }

    @Test
    fun acSignalStoreDetectsTemperatureInvariantFanModesAndRecordsNativeLoadDiagnostic() = runBlocking {
        val store = newAcStore()

        // Protocol 27: FAN and AUTO share a single frame across 16..30C; COOL and HEAT vary by temperature.
        val p27Fan = AcSettings(powerOn = true, temperature = 24, mode = AcMode.FAN)
        val p27FanAtMin = AcSettings(powerOn = true, temperature = 16, mode = AcMode.FAN)
        val p27Auto = AcSettings(powerOn = true, temperature = 24, mode = AcMode.AUTO)
        val p27Cool = AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL)
        val p27Heat = AcSettings(powerOn = true, temperature = 24, mode = AcMode.HEAT)

        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(27, p27Fan, AcAction.TEMP_UP))
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(27, p27Fan, AcAction.TEMP_DOWN))
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(27, p27FanAtMin, AcAction.TEMP_DOWN))
        assertFalse(store.supportsAction(27, p27Fan, AcAction.TEMP_UP))
        assertFalse(store.supportsAction(27, p27Fan, AcAction.TEMP_DOWN))

        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(27, p27Auto, AcAction.TEMP_UP))
        assertFalse(store.supportsAction(27, p27Auto, AcAction.TEMP_UP))

        assertNull(store.unavailableReason(27, p27Cool, AcAction.TEMP_UP))
        assertTrue(store.supportsAction(27, p27Cool, AcAction.TEMP_UP))
        assertNull(store.unavailableReason(27, p27Heat, AcAction.TEMP_DOWN))
        assertTrue(store.supportsAction(27, p27Heat, AcAction.TEMP_DOWN))

        // Protocol 628: FAN, DRY, AUTO are invariant; COOL varies.
        assertEquals(
            AcUnavailableReason.STATE_RESTRICTED,
            store.unavailableReason(628, AcSettings(powerOn = true, temperature = 24, mode = AcMode.FAN), AcAction.TEMP_UP)
        )
        assertEquals(
            AcUnavailableReason.STATE_RESTRICTED,
            store.unavailableReason(628, AcSettings(powerOn = true, temperature = 24, mode = AcMode.DRY), AcAction.TEMP_DOWN)
        )
        assertNull(
            store.unavailableReason(628, AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL), AcAction.TEMP_UP)
        )

        // Protocol 184: FAN actually varies by temperature, while AUTO is invariant.
        assertNull(
            store.unavailableReason(184, AcSettings(powerOn = true, temperature = 24, mode = AcMode.FAN), AcAction.TEMP_UP)
        )
        assertEquals(
            AcUnavailableReason.STATE_RESTRICTED,
            store.unavailableReason(184, AcSettings(powerOn = true, temperature = 24, mode = AcMode.AUTO), AcAction.TEMP_UP)
        )

        // Pure-Kotlin engine supports declared extended and timer actions offline without extracting ac_states_v2.db.
        assertFalse(app.getDatabasePath(AcSignalStore.DB_FILE_NAME).exists())
        val extendedState = AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL, horizontalSwingOn = true)
        assertTrue(store.supportsAction(628, extendedState, AcAction.HORIZONTAL_SWING))
        assertTrue(store.encode(628, extendedState, AcAction.HORIZONTAL_SWING).single().patternMicros.isNotEmpty())
        assertFalse(app.getDatabasePath(AcSignalStore.DB_FILE_NAME).exists())
    }

    // ── 4. Offline signal matching, broadcast operator classification, catalog_v1.db integrity ──

    @Test
    fun catalogMatchesCapturedSignalsAcrossExactJitteredAndAcFrames() = runBlocking {
        val acStore = newAcStore()
        val catalog = IrDatabaseRepository(app, acStore)

        // Pick a real TV remote from the bundled catalog and capture one of its raw keys.
        val tvBrand = catalog.getBrandsForCategory(1).first()
        val tvModel = catalog.getRemotesForBrand(1, tvBrand.brandIdx).first()
        val tvProfile = catalog.buildRemoteProfile(tvModel)
        val sourceButton = tvProfile.buttons.first { it.rawPattern.size >= 16 }
        val captured = IrSignal.Raw(sourceButton.frequencyHz, sourceButton.rawPattern.toIntArray())

        // Scoped exact match (a large TV brand can have many models sharing the same exact signal, sorted by keyCount desc).
        val scopedMatches = catalog.matchCapturedSignal(
            signal = captured,
            categoryId = tvModel.categoryId,
            brandIdx = tvBrand.brandIdx,
            limit = 60
        )
        assertTrue("Expected scoped match for ${tvModel.remoteId}", scopedMatches.isNotEmpty())
        assertTrue(scopedMatches.first().score >= 0.99f)
        val exactHit = scopedMatches.firstOrNull { it.model.remoteId == tvModel.remoteId }
        assertNotNull("Expected ${tvModel.remoteId} in scoped results", exactHit)
        assertTrue(exactHit!!.score >= 0.99f)

        // Jittered (+/-5%) signal with trailing silence and repeated second burst.
        val jitteredBody = captured.patternMicros.mapIndexed { idx, value ->
            val factor = if (idx % 2 == 0) 1.05 else 0.95
            (value * factor).toInt().coerceAtLeast(100)
        }
        val singleFrame = if (jitteredBody.size % 2 == 0) jitteredBody.dropLast(1) else jitteredBody
        val repeatedWithTrailingGap = (singleFrame + listOf(45_000) + singleFrame + listOf(60_000)).toIntArray()
        val noisyCapture = IrSignal.Raw(captured.frequencyHz, repeatedWithTrailingGap)
        val noisyMatches = catalog.matchCapturedSignal(
            signal = noisyCapture,
            applianceType = ApplianceType.TV,
            brandIdx = tvBrand.brandIdx,
            limit = 60
        )
        val noisyHit = noisyMatches.firstOrNull { it.model.remoteId == tvModel.remoteId }
        assertNotNull("Expected ${tvModel.remoteId} under jitter + repeat burst", noisyHit)
        assertTrue("Expected high score under +/-5% jitter, was ${noisyHit!!.score}", noisyHit.score >= 0.85f)

        // Unscoped match across the full catalog.
        val unscopedMatches = catalog.matchCapturedSignal(signal = captured, limit = 20)
        assertTrue("Expected unscoped match to return high-confidence candidates", unscopedMatches.isNotEmpty())
        assertTrue(unscopedMatches.first().score >= 0.95f)

        // AC signal capture resolves bundled AC protocol candidate.
        val acFrame = acStore.encode(
            protocol = 27,
            settings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO),
            action = AcAction.POWER_ON
        ).first()
        val acMatches = catalog.matchCapturedSignal(signal = acFrame, applianceType = ApplianceType.AC, limit = 10)
        assertTrue("Expected AC protocol 27 candidate", acMatches.any { it.acProtocolId == 27 && it.score >= 0.9f })

        // Unrelated malformed/random burst should not produce high-confidence matches.
        val noise = IrSignal.Raw(38_000, intArrayOf(137, 2911, 777, 13, 8191, 211, 4441, 199))
        val noiseMatches = catalog.matchCapturedSignal(
            signal = noise,
            categoryId = tvModel.categoryId,
            brandIdx = tvBrand.brandIdx,
            limit = 5
        )
        assertTrue(noiseMatches.all { it.score < 0.95f })
    }

    @Test
    fun bundledCatalogPassesQuickCheckHasCleanEnglishBrandNamesAndClassifiesBroadcastOperators() = runBlocking {
        val catalog = IrDatabaseRepository(app, newAcStore())
        // Trigger bundled catalog extraction and verification.
        val categories = catalog.getCategories()
        assertTrue(categories.isNotEmpty())

        val dbFile = app.getDatabasePath("catalog_v1.db")
        assertTrue(dbFile.exists())
        val hanRegex = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")

        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(1, db.version)
            db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ok", cursor.getString(0))
            }
            db.rawQuery("SELECT value FROM catalog_metadata WHERE key = 'version'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(CatalogUpgrade.VERSION.toString(), cursor.getString(0))
            }
            db.rawQuery("SELECT brand_idx, name_cn, name_en FROM brands", null).use { cursor ->
                var brandCount = 0
                while (cursor.moveToNext()) {
                    brandCount++
                    val nameEn = cursor.getString(2).orEmpty()
                    assertFalse(
                        "Expected clean ASCII/Latin name_en for brand ${cursor.getInt(0)} (${cursor.getString(1)}), got '$nameEn'",
                        hanRegex.containsMatchIn(nameEn)
                    )
                }
                assertTrue(brandCount > 1000)
            }
            db.rawQuery("SELECT COUNT(*) FROM remotes WHERE brand_en GLOB '*[一-龥]*'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }

        // STB category (id = 5) distinguishes regional cable/broadcast operators from hardware makers.
        val stbBrands = catalog.getBrandsForCategory(5)
        val byCn = stbBrands.associateBy { it.nameCn }
        val expectedOperators = listOf("广东", "山东", "浙江", "广东广电网络", "东方有线", "中国电信")
        for (name in expectedOperators) {
            val brand = byCn[name]
            assertNotNull("Expected STB brand $name in catalog", brand)
            assertEquals("Expected $name to be BROADCAST_OPERATOR", IrBrandKind.BROADCAST_OPERATOR, brand!!.brandKind)
            assertTrue(brand.isBroadcastOperator)
        }

        val expectedHardware = listOf("创维", "华为", "同洲", "小米", "长虹")
        for (name in expectedHardware) {
            val brand = byCn[name]
            assertNotNull("Expected STB brand $name in catalog", brand)
            assertEquals("Expected $name to be HARDWARE_MANUFACTURER", IrBrandKind.HARDWARE_MANUFACTURER, brand!!.brandKind)
            assertFalse(brand.isBroadcastOperator)
        }
    }

    // ── 5. RemoteBackup JSON v2 optional portable touchpad & widget snapshot fields ──

    @Test
    fun backupV2RoundTripsOptionalTouchpadIdsAndWidgetSnapshotsWhileStayingBackwardCompatible() = runBlocking {
        val remote = sampleProfile("living_tv", "Living Room TV", DeviceCategory.TV, ApplianceType.TV)
        val bindings = listOf(
            WidgetBindingSnapshot(
                kind = "REMOTE_CARD",
                remoteId = remote.id,
                shortcuts = listOf(
                    WidgetShortcutSnapshot(remoteId = remote.id, buttonId = remote.buttons.first().id),
                    WidgetShortcutSnapshot(remoteId = remote.id, buttonId = remote.buttons.last().id, timerMinutes = 60)
                ),
                arrangement = "GRID"
            )
        )
        val prefs = PortablePreferences(
            dynamicColors = true,
            pureBlack = false,
            volumeKeyMapping = true,
            homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_AND_BRAND,
            touchpadEnabledRemoteIds = setOf(remote.id)
        )
        assertTrue(prefs.hasAny())
        assertTrue(PortablePreferences(touchpadEnabledRemoteIds = setOf(remote.id)).hasAny())
        assertFalse(PortablePreferences().hasAny())

        val backup = RemoteBackup(
            remotes = listOf(remote),
            rooms = listOf("Living Room"),
            preferences = prefs,
            widgetBindings = bindings
        )
        val encoded = RemoteBackupCodec.encode(backup)
        val decoded = RemoteBackupCodec.decodeBackup(encoded)
        assertEquals(setOf(remote.id), decoded.preferences?.touchpadEnabledRemoteIds)
        assertEquals(bindings, decoded.widgetBindings)
        assertEquals(listOf(remote), decoded.remotes)

        // Legacy v2 payload omitting both new optional fields decodes cleanly with empty defaults.
        val legacyV2Json = """
            {
              "format": "rimoat.backup",
              "version": 2,
              "exportedAt": 1700000000000,
              "remotes": [
                {
                  "id": "legacy_tv",
                  "name": "Legacy TV",
                  "category": "TV",
                  "buttons": [
                    {
                      "id": "pwr",
                      "label": "Power",
                      "signalType": "RAW",
                      "frequencyHz": 38000,
                      "rawPattern": [9000, 4500, 560]
                    }
                  ]
                }
              ],
              "rooms": ["Den"],
              "preferences": {
                "dynamicColors": true,
                "pureBlack": false
              }
            }
        """.trimIndent()
        val legacyDecoded = RemoteBackupCodec.decodeBackup(legacyV2Json)
        assertEquals(emptySet<String>(), legacyDecoded.preferences?.touchpadEnabledRemoteIds)
        assertEquals(emptyList<WidgetBindingSnapshot>(), legacyDecoded.widgetBindings)
        assertEquals(true, legacyDecoded.preferences?.dynamicColors)

        // PortablePreferenceStore round-trips touchpadEnabledRemoteIds alongside theme preferences.
        PortablePreferenceStore.write(app, prefs)
        val readBack = PortablePreferenceStore.read(app)
        assertEquals(setOf(remote.id), readBack.touchpadEnabledRemoteIds)
        assertEquals(setOf(remote.id), RemoteTouchpadPreferences.get(app).enabledRemoteIds.value)
        assertEquals(true, readBack.dynamicColors)

        // PortablePreferenceStore.write with empty touchpad set preserves existing touchpad bindings.
        PortablePreferenceStore.write(app, PortablePreferences(pureBlack = true))
        assertEquals(setOf(remote.id), PortablePreferenceStore.read(app).touchpadEnabledRemoteIds)
        assertEquals(setOf(remote.id), RemoteTouchpadPreferences.get(app).enabledRemoteIds.value)

        // RemoteRepository.exportBackup carries both touchpad IDs and caller-supplied widget bindings.
        val repo = newRepository()
        repo.awaitLoaded()
        repo.saveRemote(remote)
        val exportedJson = repo.exportBackup(
            scope = BackupExportScope.Full(includePreferences = true),
            widgetBindings = bindings
        ).text
        val exportedBackup = RemoteBackupCodec.decodeBackup(exportedJson)
        assertEquals(setOf(remote.id), exportedBackup.preferences?.touchpadEnabledRemoteIds)
        assertEquals(bindings, exportedBackup.widgetBindings)

        // Validation rejects invalid touchpad IDs and malformed widget bindings.
        val invalidTouchpadBackup = backup.copy(
            preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf("../escape"))
        )
        assertTrue(runCatching { RemoteBackupCodec.validateBackup(invalidTouchpadBackup) }.isFailure)

        val invalidWidgetKind = backup.copy(
            widgetBindings = listOf(WidgetBindingSnapshot(kind = "   ", remoteId = remote.id))
        )
        assertTrue(runCatching { RemoteBackupCodec.validateBackup(invalidWidgetKind) }.isFailure)

        val invalidWidgetRemote = backup.copy(
            widgetBindings = listOf(WidgetBindingSnapshot(kind = "REMOTE_CARD", remoteId = "../bad"))
        )
        assertTrue(runCatching { RemoteBackupCodec.validateBackup(invalidWidgetRemote) }.isFailure)

        val invalidShortcutTimer = backup.copy(
            widgetBindings = listOf(
                WidgetBindingSnapshot(
                    kind = "SHORTCUT_GRID",
                    shortcuts = listOf(WidgetShortcutSnapshot(remoteId = remote.id, buttonId = "b1", timerMinutes = -5))
                )
            )
        )
        assertTrue(runCatching { RemoteBackupCodec.validateBackup(invalidShortcutTimer) }.isFailure)
    }
}
