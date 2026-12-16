package org.qinyan.rimoat.data

import android.app.Application
import android.content.Context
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
        assertNull(cleanCatalogModelName("美的_标准挂机(4.4ms/199脉冲/RN02/R51)", "美的", "Midea"))
        assertNull(cleanCatalogModelName("约克_York4", "约克", "York"))
        assertNull(cleanCatalogModelName(";", "其它", "Other"))
        assertNull(cleanCatalogModelName("\uFFFD", "其它", "Other"))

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
        assertTrue(heaterBrands.any { it.nameEn == "Dimplex" })
        assertTrue(vacuumBrands.any { it.nameEn == "iRobot" })

        val dysonModels = repository.getRemotesForBrand(12, 12479)
        val hp10 = dysonModels.first { it.realModelName == "HotCool HP10" }
        val hp10Profile = repository.buildRemoteProfile(hp10)
        assertEquals(ApplianceType.AIR_PURIFIER, hp10Profile.applianceType)
        assertEquals(DeviceCategory.FAN, hp10Profile.category)
        assertEquals("戴森 HotCool HP10", hp10Profile.name)
        assertEquals(CatalogUpgrade.VERSION, hp10Profile.catalogVersion)
        assertTrue(hp10Profile.buttons.isNotEmpty())

        val dimplexModels = repository.getRemotesForBrand(13, 22847)
        val heaterProfile = repository.buildRemoteProfile(dimplexModels.first())
        assertEquals(ApplianceType.WATER_HEATER, heaterProfile.applianceType)
        assertEquals(DeviceCategory.CUSTOM, heaterProfile.category)

        val roombaModels = repository.getRemotesForBrand(14, 22851)
        val roombaProfile = repository.buildRemoteProfile(roombaModels.single())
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
}
