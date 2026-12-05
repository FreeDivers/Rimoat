package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.CatalogUpgrade
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.learning.WizardBrandPicker
import org.qinyan.rimoat.ui.screens.AddRemoteScreen
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class BrandSearchNormalizationRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/brand_search_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun createTestCatalogRepository(): IrDatabaseRepository {
        val dbFile = app.getDatabasePath("catalog_v1.db")
        dbFile.parentFile!!.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("CREATE TABLE categories (id INTEGER, name_cn TEXT, name_en TEXT, code TEXT)")
            db.execSQL("INSERT INTO categories VALUES (1, '电视', 'TV', 'tv')")
            db.execSQL("INSERT INTO categories VALUES (2, '空调', 'AC', 'ac')")

            db.execSQL("CREATE TABLE brands (brand_idx INTEGER, name_cn TEXT, name_en TEXT, pinyin TEXT)")
            db.execSQL("CREATE TABLE remotes (remote_id TEXT, category_id INTEGER, brand_idx INTEGER, brand_cn TEXT, brand_en TEXT)")

            val tvBrands = listOf(
                IrBrand(49, "飞利浦", "Philips", "feilipu", 1),
                IrBrand(48, "松下", "Panasonic", "songxia", 1),
                IrBrand(59, "索尼", "Sony", "suoni", 1),
                IrBrand(61, "东芝", "Toshiba", "dongzhi", 1),
                IrBrand(10, "长虹", "Changhong", "changhong", 1),
                IrBrand(100, "100%", "100%", "100%", 1),
                IrBrand(101, "A_B", "A_B", "a_b", 1)
            )
            val acBrands = listOf(
                IrBrand(18, "大金", "Daikin", "dajin", 1),
                IrBrand(164, "三菱电机", "Mitsubishi Electric", "sanlingdianji", 1)
            )
            for (brand in tvBrands) {
                db.execSQL(
                    "INSERT INTO brands VALUES (?, ?, ?, ?)",
                    arrayOf(brand.brandIdx, brand.nameCn, brand.nameEn, brand.pinyin)
                )
                db.execSQL(
                    "INSERT INTO remotes VALUES (?, 1, ?, ?, ?)",
                    arrayOf("R_tv_${brand.brandIdx}", brand.brandIdx, brand.nameCn, brand.nameEn)
                )
            }
            for (brand in acBrands) {
                db.execSQL(
                    "INSERT INTO brands VALUES (?, ?, ?, ?)",
                    arrayOf(brand.brandIdx, brand.nameCn, brand.nameEn, brand.pinyin)
                )
                db.execSQL(
                    "INSERT INTO remotes VALUES (?, 2, ?, ?, ?)",
                    arrayOf("R_ac_${brand.brandIdx}", brand.brandIdx, brand.nameCn, brand.nameEn)
                )
            }
        }
        app.getSharedPreferences("ir_db_meta", Context.MODE_PRIVATE).edit()
            .putInt("installed_db_version", CatalogUpgrade.VERSION).commit()
        return IrDatabaseRepository(app)
    }

    @Test
    fun catalogGetBrandsForCategorySupportsTraditionalChineseAndJapaneseAliases() = runBlocking {
        val repo = createTestCatalogRepository()

        // Traditional Chinese -> Simplified Chinese
        assertEquals(listOf(49), repo.getBrandsForCategory(1, "飛利浦").map { it.brandIdx })
        assertEquals(listOf(10), repo.getBrandsForCategory(1, "長虹").map { it.brandIdx })
        assertEquals(listOf(61), repo.getBrandsForCategory(1, "東芝").map { it.brandIdx })

        // Japanese Katakana, Hiragana, and product/Kanji aliases
        assertEquals(listOf(48), repo.getBrandsForCategory(1, "パナソニック").map { it.brandIdx })
        assertEquals(listOf(48), repo.getBrandsForCategory(1, "ぱなそにっく").map { it.brandIdx })
        assertEquals(listOf(59), repo.getBrandsForCategory(1, "そにー").map { it.brandIdx })
        assertEquals(listOf(18), repo.getBrandsForCategory(2, "だいきん").map { it.brandIdx })
        assertEquals(listOf(164), repo.getBrandsForCategory(2, "霧ヶ峰").map { it.brandIdx })

        // Category scoping is preserved
        assertTrue(repo.getBrandsForCategory(1, "だいきん").isEmpty())

        // Shared searchBrands helper still works as expected
        assertEquals(listOf(49), repo.searchBrands("飛利浦").map { it.brandIdx })
        assertEquals(listOf(18), repo.searchBrands("だいきん").map { it.brandIdx })

        // Wildcard escaping remains literal
        assertEquals(listOf(100), repo.getBrandsForCategory(1, "%").map { it.brandIdx })
        assertEquals(listOf(101), repo.getBrandsForCategory(1, "_").map { it.brandIdx })
    }

    @Test
    fun addRemoteBrandScreenFiltersTraditionalChineseAndJapaneseAliases() {
        val catalog = createTestCatalogRepository()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitter = IrTransmitterManager(app, scope)
        val store = ViewModelStore()
        val vm = AddRemoteViewModel(catalog, repository, transmitter).also { store.put("add", it) }

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty()
            }
            val tvCategory = vm.uiState.value.categories.first { it.id == 1 }
            compose.runOnIdle { vm.selectCategory(tvCategory) }
            compose.waitUntil(5_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isLoading && vm.uiState.value.brands.size == 7
            }
            capture("add_remote_before")

            compose.onNode(hasSetTextAction()).performTextInput("飛利浦")
            compose.waitUntil(5_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isLoading && vm.uiState.value.brands.map { it.brandIdx } == listOf(49)
            }
            compose.onNode(hasText("飞利浦") and hasClickAction()).assertIsDisplayed()
            compose.onNode(hasText("索尼") and hasClickAction()).assertDoesNotExist()
            capture("add_remote_traditional")

            compose.onNode(hasSetTextAction()).performTextReplacement("そにー")
            compose.waitUntil(5_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isLoading && vm.uiState.value.brands.map { it.brandIdx } == listOf(59)
            }
            compose.onNode(hasText("索尼") and hasClickAction()).assertIsDisplayed()
            compose.onNode(hasText("飞利浦") and hasClickAction()).assertDoesNotExist()
            capture("add_remote_jp_alias")
        } finally {
            compose.runOnIdle { store.clear() }
            scope.cancel()
        }
    }

    @Test
    fun wizardBrandPickerFiltersTraditionalChineseAndJapaneseAliases() {
        val sampleBrands = listOf(
            IrBrand(49, "飞利浦", "Philips", "feilipu", 50),
            IrBrand(48, "松下", "Panasonic", "songxia", 76),
            IrBrand(59, "索尼", "Sony", "suoni", 158),
            IrBrand(61, "东芝", "Toshiba", "dongzhi", 40),
            IrBrand(10, "长虹", "Changhong", "changhong", 30)
        )
        val library = object : IrCatalog by IrDatabaseRepository(app) {
            override suspend fun getCategories(): List<IrCategory> =
                listOf(IrCategory(1, "电视", "TV", "tv"))

            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
                sampleBrands
        }
        val vm = CustomRemoteWizardViewModel(brandLibrary = library)
        val store = ViewModelStore().apply { put("wizard", vm) }
        var backed = false

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    WizardBrandPicker(
                        viewModel = vm,
                        state = CustomRemoteWizardUiState(applianceType = ApplianceType.TV),
                        wide = false,
                        onBack = { backed = true }
                    )
                }
            }
            compose.waitUntil(5_000) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                compose.onAllNodes(hasText("飞利浦") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
            }
            capture("wizard_before")

            compose.onNode(hasSetTextAction()).performTextInput("飛利浦")
            compose.waitForIdle()
            compose.onNode(hasText("飞利浦") and hasClickAction()).assertIsDisplayed()
            compose.onNode(hasText("松下") and hasClickAction()).assertDoesNotExist()
            capture("wizard_traditional")

            compose.onNode(hasSetTextAction()).performTextReplacement("ぱなそにっく")
            compose.waitForIdle()
            compose.onNode(hasText("松下") and hasClickAction()).assertIsDisplayed()
            compose.onNode(hasText("飞利浦") and hasClickAction()).assertDoesNotExist()
            capture("wizard_jp_alias")

            compose.onNode(hasText("松下") and hasClickAction()).performClick()
            compose.waitForIdle()
            assertEquals(48, vm.uiState.value.catalogBrand?.brandIdx)
            assertTrue(backed)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }
}
