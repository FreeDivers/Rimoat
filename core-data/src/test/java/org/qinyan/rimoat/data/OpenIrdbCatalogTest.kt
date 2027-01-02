package org.qinyan.rimoat.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.cleanCatalogModelName
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenIrdbCatalogTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var repository: IrDatabaseRepository

    private fun bundledCatalogDbFile(): File = listOf(
        File("app/src/main/assets/catalog_v1.db"),
        File("../app/src/main/assets/catalog_v1.db")
    ).first { it.isFile }

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        val target = app.getDatabasePath("catalog_v1.db")
        target.parentFile?.mkdirs()
        bundledCatalogDbFile().copyTo(target, overwrite = true)
        app.getSharedPreferences("ir_db_meta", Context.MODE_PRIVATE)
            .edit()
            .putInt("installed_db_version", CatalogUpgrade.VERSION)
            .commit()
        repository = IrDatabaseRepository(app)
    }

    @Test
    fun modelNameCleanerRejectsLegacySerialsAndPreservesRealHardwareModels() {
        assertNull(cleanCatalogModelName("TCL_电视_型号57", "TCL", "TCL"))
        assertNull(cleanCatalogModelName("宏碁_方案2", "宏碁", "Acer"))
        assertNull(cleanCatalogModelName("戴森_专用方案", "戴森", "Dyson"))
        assertNull(cleanCatalogModelName("美的_变频挂机(4.3ms/199脉冲)", "美的", "Midea"))
        assertNull(cleanCatalogModelName("约克_York4", "约克", "York"))
        assertNull(cleanCatalogModelName(";", "其它", "Other"))
        assertNull(cleanCatalogModelName("\uFFFD", "其它", "Other"))

        assertEquals("RN02 / R51", cleanCatalogModelName("美的_标准挂机(4.4ms/199脉冲/RN02/R51)", "美的", "Midea"))
        assertEquals("ARC470A / ARC466A", cleanCatalogModelName("大金_大金5(标准变频挂机ARC470A/ARC466A)", "大金", "Daikin"))
        assertEquals("SG10A / WG114 / PG04", cleanCatalogModelName("三菱_三菱电机标准(SG10A/WG114/PG04)", "三菱", "Mitsubishi"))
        assertEquals("RAR_5E2_22B", cleanCatalogModelName("日立_日立RAR_5E2_22B", "日立", "Hitachi"))
        assertEquals("HotCool HP10", cleanCatalogModelName("HotCool HP10", "戴森", "Dyson"))
        assertEquals("Purify Humidify PH04", cleanCatalogModelName("Purify Humidify PH04", "戴森", "Dyson"))
        assertEquals("Roomba Combo (R1118)", cleanCatalogModelName("Roomba Combo (R1118)", "iRobot", "iRobot"))
        assertEquals("Bravia K-65XR70M2", cleanCatalogModelName("Bravia K-65XR70M2", "索尼", "Sony"))
        assertEquals("STR-DN1080", cleanCatalogModelName("STR-DN1080", "索尼", "Sony"))
        assertEquals("FW-M55", cleanCatalogModelName("FW-M55", "飞利浦", "Philips"))
    }

    @Test
    fun newCategories12To14MapToApplianceTypesAndBuildValidProfiles() = runBlocking {
        val categories = repository.getCategories().associateBy { it.id }
        assertEquals("purifier", categories[12]?.code)
        assertEquals("heater", categories[13]?.code)
        assertEquals("vacuum", categories[14]?.code)

        val purifierBrands = repository.getBrandsForCategory(12)
        val heaterBrands = repository.getBrandsForCategory(13)
        val vacuumBrands = repository.getBrandsForCategory(14)
        assertTrue(purifierBrands.any { it.nameEn == "Dyson" })
        assertTrue(purifierBrands.any { it.nameEn == "Blueair" })
        assertTrue(heaterBrands.any { it.nameEn == "Rinnai" })
        assertFalse(heaterBrands.any { it.nameEn == "Dimplex" || it.nameEn == "Whalen Furniture" })
        assertTrue(vacuumBrands.any { it.nameEn == "iRobot" })

        val dysonModels = repository.getRemotesForBrand(12, 12479)
        val hp10 = dysonModels.first { it.realModelName == "HotCool HP10" }
        val hp10Profile = repository.buildRemoteProfile(hp10)
        assertEquals(ApplianceType.AIR_PURIFIER, hp10Profile.applianceType)
        assertEquals(DeviceCategory.FAN, hp10Profile.category)
        assertEquals("戴森 HotCool HP10", hp10Profile.name)
        assertEquals(CatalogUpgrade.VERSION, hp10Profile.catalogVersion)
        assertTrue(hp10Profile.buttons.isNotEmpty())

        val rinnaiModels = repository.getRemotesForBrand(13, 12718)
        val heaterProfile = repository.buildRemoteProfile(rinnaiModels.first())
        assertEquals(ApplianceType.WATER_HEATER, heaterProfile.applianceType)
        assertEquals(DeviceCategory.CUSTOM, heaterProfile.category)

        val roombaModels = repository.getRemotesForBrand(14, 22851)
        assertTrue(roombaModels.size >= 4)
        val roombaCombo = roombaModels.first { it.remoteId == "R_spec_vacuum_22851_open_1" }
        val roombaProfile = repository.buildRemoteProfile(roombaCombo)
        assertEquals(ApplianceType.ROBOT_VACUUM, roombaProfile.applianceType)
        assertEquals(DeviceCategory.CUSTOM, roombaProfile.category)
        assertEquals("iRobot Roomba Combo (R1118)", roombaProfile.name)
    }

    @Test
    fun searchModelsAndBrandsResolveRealModelsWhileFilteringOutFakePlaceholders() = runBlocking {
        val hp10Hits = repository.searchModels("HP10")
        assertTrue(hp10Hits.any { it.remoteId == "R_spec_purifier_12479_open_1" && it.realModelName == "HotCool HP10" })

        val brandPlusModelHits = repository.searchModels("戴森 PH04")
        assertEquals(listOf("R_spec_purifier_12479_open_2"), brandPlusModelHits.map { it.remoteId })

        val jpAliasPlusModelHits = repository.searchModels("ダイソン HP10")
        assertEquals(listOf("R_spec_purifier_12479_open_1"), jpAliasPlusModelHits.map { it.remoteId })

        val compactSonyHits = repository.searchModels("STRDN1080")
        assertTrue(compactSonyHits.any { it.remoteId == "R_spec_amp_59_open_4" && it.realModelName == "STR-DN1080" })

        val roombaBrandHits = repository.searchBrands("Roomba")
        assertTrue(roombaBrandHits.any { it.brandIdx == 22851 && it.nameEn == "iRobot" })

        val categoryScopedBrands = repository.getBrandsForCategory(12, "HP10")
        assertEquals(listOf(12479), categoryScopedBrands.map { it.brandIdx })

        assertTrue(repository.searchModels("RN02").any { it.remoteId == "R_air_40_1" && it.realModelName == "RN02 / R51" })
        assertTrue(repository.searchModels("R51").any { it.remoteId == "R_air_40_1" && it.realModelName == "RN02 / R51" })
        assertTrue(repository.searchModels("ARC470A").any { it.remoteId == "R_air_18_1" && it.realModelName == "ARC470A / ARC466A" })
        assertTrue(repository.searchModels("SG10A").any { it.remoteId == "R_air_42_1" && it.realModelName == "SG10A / WG114 / PG04" })
        assertTrue(repository.searchModels("RAR_5E2_22B").any { it.remoteId == "R_air_28_1" && it.realModelName == "RAR_5E2_22B" })

        val receiverAv2Hits = repository.searchModels("Receiver (AV2)")
        assertTrue(receiverAv2Hits.isNotEmpty() && receiverAv2Hits.all { it.categoryId == 9 })
        assertTrue(repository.searchModels("Vaio PC").isEmpty())
        assertTrue(repository.searchModels("Videoconferencing Unit").isEmpty())

        assertTrue(repository.searchModels("型号57").isEmpty())
        assertTrue(repository.searchModels("方案1").isEmpty())
        assertTrue(repository.searchModels("格力").isEmpty())
    }

    @Test
    fun non38kHzCarriersAndRc5Rc6DualStateToggleWaveformsRoundTripIntoRemoteProfile() = runBlocking {
        // 1. Sony SIRC 40000 Hz
        val sonyTv = repository.getRemotesForBrand(1, 59).first { it.remoteId == "R_spec_tv_59_open_1" }
        assertEquals("Bravia K-65XR70M2", sonyTv.realModelName)
        val sonyProfile = repository.buildRemoteProfile(sonyTv)
        assertTrue(sonyProfile.buttons.isNotEmpty())
        assertTrue(sonyProfile.buttons.all { it.frequencyHz == 40000 })
        val sonyPowerSignal = sonyProfile.buttons.first().toIrSignal() as IrSignal.Raw
        assertEquals(40000, sonyPowerSignal.frequencyHz)

        // 2. Panasonic Kaseikyo 37000 Hz
        val panasonicAmp = repository.getRemotesForBrand(9, 48).first { it.remoteId == "R_spec_amp_48_open_1" }
        assertEquals("N2QAYB001009", panasonicAmp.realModelName)
        val panasonicProfile = repository.buildRemoteProfile(panasonicAmp)
        assertTrue(panasonicProfile.buttons.isNotEmpty())
        assertTrue(panasonicProfile.buttons.all { it.frequencyHz == 37000 })

        // 3. Denon Raw 38029 Hz exact carrier preserved (not flattened to 38000 Hz)
        val denonAmp = repository.getRemotesForBrand(9, 426).first { it.remoteId == "R_spec_amp_426_open_2" }
        val denonProfile = repository.buildRemoteProfile(denonAmp)
        assertTrue(denonProfile.buttons.isNotEmpty())
        assertTrue(denonProfile.buttons.all { it.frequencyHz == 38029 })

        // 4. Philips RC5/RC6 36000 Hz with toggle=0 / toggle=1 dual-state waveforms
        val philipsAmp = repository.getRemotesForBrand(9, 49).first { it.remoteId == "R_spec_amp_49_open_2" }
        assertEquals("FW-M55", philipsAmp.realModelName)
        val philipsProfile = repository.buildRemoteProfile(philipsAmp)
        assertEquals(46, philipsProfile.buttons.size)
        for (button in philipsProfile.buttons) {
            assertEquals(36000, button.frequencyHz)
            assertEquals(36000, button.alternateFrequencyHz)
            assertTrue(button.rawPattern.isNotEmpty())
            assertTrue(button.alternateRawPattern.isNotEmpty())
            assertNotEquals(button.rawPattern, button.alternateRawPattern)

            val toggle0 = button.toIrSignal(0) as IrSignal.Raw
            val toggle1 = button.toIrSignal(1) as IrSignal.Raw
            assertEquals(36000, toggle0.frequencyHz)
            assertEquals(36000, toggle1.frequencyHz)
            assertFalse(toggle0.patternMicros.contentEquals(toggle1.patternMicros))
        }

        val (primaryTest, secondaryTest) = repository.getTestKeysForRemote(philipsAmp.remoteId)
        assertNotNull(primaryTest)
        assertEquals(36000, primaryTest!!.frequencyHz)
        assertTrue(primaryTest.alternateRawPattern.isNotEmpty())
        assertNotNull(secondaryTest)
    }

    @Test
    fun multiSourceScaleCatalogCoversLircSmartIrGirrLibAndPreservesPhysicalWaveforms() = runBlocking {
        assertEquals(10, CatalogUpgrade.VERSION)

        val bfEntries = mutableListOf<Triple<Int, String, String>>()
        SQLiteDatabase.openDatabase(
            bundledCatalogDbFile().absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            val metadata = mutableMapOf<String, String>()
            db.rawQuery("SELECT key, value FROM catalog_metadata", null).use { c ->
                while (c.moveToNext()) metadata[c.getString(0)] = c.getString(1)
            }
            assertEquals("10", metadata["version"])
            assertEquals("fb3b471d73e118463cf609e096188f837fa8d684", metadata["irext_database_commit"])
            assertTrue(metadata["open_irdb_source"].orEmpty().contains("irext/database"))
            assertTrue(metadata["open_irdb_license"].orEmpty().split(",").contains("MIT"))

            val totalRemotes = db.rawQuery("SELECT COUNT(*) FROM remotes", null).use { c ->
                c.moveToFirst()
                c.getInt(0)
            }
            val openRemotes = db.rawQuery(
                "SELECT COUNT(*) FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'",
                null
            ).use { c ->
                c.moveToFirst()
                c.getInt(0)
            }
            assertEquals(13651, totalRemotes - openRemotes)
            assertTrue("Expected >= 7300 open-source remotes, got $openRemotes", openRemotes >= 7300)
            assertTrue("Expected >= 20900 total remotes, got $totalRemotes", totalRemotes >= 20900)
            val orphanBrands = db.rawQuery(
                "SELECT COUNT(*) FROM brands b WHERE NOT EXISTS (SELECT 1 FROM remotes r WHERE r.brand_idx = b.brand_idx)",
                null
            ).use { c ->
                c.moveToFirst()
                c.getInt(0)
            }
            assertEquals(0, orphanBrands)

            // Spot-check a backfilled baseline remote (Samsung TV R_tv_54_12_154) for non-duplicate bf_* signals.
            val rawKeySet = db.rawQuery(
                "SELECT data FROM key_sets WHERE remote_id = 'R_tv_54_12_154' AND legacy = 0",
                null
            ).use { c ->
                assertTrue(c.moveToFirst())
                c.getBlob(0)
            }
            val keySetJson = java.util.zip.InflaterInputStream(rawKeySet.inputStream())
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val keysArray = org.json.JSONArray(keySetJson)
            for (i in 0 until keysArray.length()) {
                val item = keysArray.getJSONArray(i)
                val slot = item.optString(3, "")
                if (slot.startsWith("bf_")) {
                    bfEntries += Triple(item.getInt(0), item.getString(1), item.getString(2))
                }
            }
            assertEquals(2, bfEntries.size)
            assertEquals(bfEntries.size, bfEntries.map { it.third }.toSet().size)
        }

        // Verify the backfilled buttons round-trip through RemoteProfile with distinct, valid non-zero waveforms.
        val samsungBackfill = repository.getRemotesForBrand(1, 54).first { it.remoteId == "R_tv_54_12_154" }
        val samsungProfile = repository.buildRemoteProfile(samsungBackfill)
        val backfilledButtons = bfEntries.map { (keyType, _, _) ->
            samsungProfile.buttons.first { it.sourceKeyType == keyType }
        }
        assertEquals(2, backfilledButtons.map { it.rawPattern }.toSet().size)
        for (button in backfilledButtons) {
            val sig = button.toIrSignal() as IrSignal.Raw
            assertEquals(38000, sig.frequencyHz)
            assertTrue("Expected >= 60 pulses for ${button.label}, got ${sig.patternMicros.size}", sig.patternMicros.size >= 60)
            assertTrue("Pulses must be strictly positive for ${button.label}", sig.patternMicros.all { it > 0 })
            val isNecZeroPlaceholder = sig.patternMicros.size == 67 &&
                sig.patternMicros[0] in 8500..9500 &&
                (0 until 32).map { idx -> if (sig.patternMicros[2 + idx * 2 + 1] > 1100) 1 else 0 }
                    .chunked(8)
                    .map { byteBits -> byteBits.foldIndexed(0) { bit, acc, v -> acc or (v shl bit) } } ==
                listOf(0x00, 0x00, 0x00, 0xFF)
            assertFalse("Backfilled button ${button.label} must not be NEC 00 00 00 FF placeholder", isNecZeroPlaceholder)
        }

        // All 14 categories exist and build clean profiles
        val categories = repository.getCategories()
        assertEquals((1..14).toList(), categories.map { it.id }.sorted())

        // 1. LIRC multi-block coalesced Sony RM-ED006 TV remote (12-bit + 15-bit SIRC @ 40 kHz, 38 buttons)
        val sonyRmEd006 = repository.searchModels("RM-ED006").first { it.remoteId == "R_spec_tv_59_open_32" }
        assertEquals("RM-ED006", sonyRmEd006.realModelName)
        val rmEd006Profile = repository.buildRemoteProfile(sonyRmEd006)
        assertEquals(ApplianceType.TV, rmEd006Profile.applianceType)
        assertEquals("索尼 RM-ED006", rmEd006Profile.name)
        assertEquals(38, rmEd006Profile.buttons.size)
        assertTrue(rmEd006Profile.buttons.all { it.frequencyHz == 40000 })
        val rmEd006SourceSignal = rmEd006Profile.buttons.first().toIrSignal() as IrSignal.Raw
        assertEquals(40000, rmEd006SourceSignal.frequencyHz)
        assertTrue(rmEd006SourceSignal.patternMicros[0] in 2300..2600)

        // 2. LIRC Philips RC6 TV remote (26PFL5604H @ 36 kHz with dual-state toggle waveforms & ~2666/889 µs leader)
        val philipsRc6Tv = repository.searchModels("26PFL5604H").single { it.remoteId == "R_spec_tv_49_open_4" }
        val rc6Profile = repository.buildRemoteProfile(philipsRc6Tv)
        assertTrue(rc6Profile.buttons.size >= 40)
        val rc6Power = rc6Profile.buttons.first()
        assertEquals(36000, rc6Power.frequencyHz)
        assertEquals(36000, rc6Power.alternateFrequencyHz)
        val rc6T0 = rc6Power.toIrSignal(0) as IrSignal.Raw
        val rc6T1 = rc6Power.toIrSignal(1) as IrSignal.Raw
        assertTrue(rc6T0.patternMicros[0] in 2500..2850)
        assertTrue(rc6T0.patternMicros[1] in 750..1050)
        assertFalse(rc6T0.patternMicros.contentEquals(rc6T1.patternMicros))

        // 3. LIRC Roomba Discovery 4220 robot vacuum, Dyson fan 922662-06, and Nikon ML-L3 camera shutter
        val roombaDiscovery = repository.searchModels("Discovery 4220").single()
        assertEquals(14, roombaDiscovery.categoryId)
        assertEquals(ApplianceType.ROBOT_VACUUM, repository.buildRemoteProfile(roombaDiscovery).applianceType)

        val dysonFan = repository.searchModels("922662-06").single()
        assertEquals(3, dysonFan.categoryId)
        assertEquals("戴森 922662-06", repository.buildRemoteProfile(dysonFan).name)

        val nikonMlL3 = repository.searchModels("ML-L3").first { it.brandIdx == 45 }
        assertEquals(7, nikonMlL3.categoryId)
        val nikonProfile = repository.buildRemoteProfile(nikonMlL3)
        assertEquals(ApplianceType.CAMERA, nikonProfile.applianceType)
        assertTrue(nikonProfile.buttons.any { it.label == "快门" })

        // 4. SmartIR Broadlink 0x26 physical NEC timing verification (Rinnai heater & Optoma HD27 projector)
        val rinnaiHeater = repository.searchModels("Enduro 13").single()
        assertEquals("R_spec_heater_12718_open_1", rinnaiHeater.remoteId)
        val rinnaiProfile = repository.buildRemoteProfile(rinnaiHeater)
        assertEquals(ApplianceType.WATER_HEATER, rinnaiProfile.applianceType)
        assertTrue(rinnaiProfile.name.startsWith("林内 Enduro 13"))
        val rinnaiOff = rinnaiProfile.buttons.first().toIrSignal() as IrSignal.Raw
        assertEquals(38000, rinnaiOff.frequencyHz)
        // Verify Broadlink 0x26 32.768 kHz crystal tick decoding hits exact NEC ~9000 / ~4500 / ~560 µs timings
        assertTrue("Expected ~9000us NEC header mark, got ${rinnaiOff.patternMicros[0]}", rinnaiOff.patternMicros[0] in 8700..9300)
        assertTrue("Expected ~4500us NEC header space, got ${rinnaiOff.patternMicros[1]}", rinnaiOff.patternMicros[1] in 4250..4750)
        assertTrue("Expected ~560us NEC bit mark, got ${rinnaiOff.patternMicros[2]}", rinnaiOff.patternMicros[2] in 480..650)

        val xiaomiMiBox = repository.searchModels("MiBox").first { it.brandIdx == 483 }
        assertEquals(11, xiaomiMiBox.categoryId)
        assertEquals("小米 MiBox / MItv", repository.buildRemoteProfile(xiaomiMiBox).name)

        val atombergStudio = repository.searchModels("Studio+").first { it.categoryId == 3 }
        assertEquals("Atomberg Studio+", repository.buildRemoteProfile(atombergStudio).name)

        // 5. GirrLib Sennheiser Ambeo soundbar (36045 Hz exact carrier preserved)
        val ambeo = repository.searchModels("Ambeo").single()
        val ambeoProfile = repository.buildRemoteProfile(ambeo)
        assertEquals("森海塞尔 Ambeo", ambeoProfile.name)
        assertTrue(ambeoProfile.buttons.all { it.frequencyHz == 36045 })
    }
}
