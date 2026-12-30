package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.CatalogUpgrade
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.expandSearchQueries
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 28], application = Application::class)
class LegacyBrandSearchTest {
    @get:Rule
    val strings = AppStringsResourceRule()

    private fun createTestContext(dir: File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
            override fun getApplicationContext(): Context = this
        }

    private fun createCatalogRepository(
        context: Context,
        includeNameTw: Boolean
    ): IrDatabaseRepository {
        val dbFile = context.getDatabasePath("catalog_v1.db")
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("CREATE TABLE categories (id INTEGER, name_cn TEXT, name_en TEXT, code TEXT)")
            db.execSQL("INSERT INTO categories VALUES (1, '电视', 'TV', 'tv')")
            db.execSQL("INSERT INTO categories VALUES (2, '空调', 'AC', 'ac')")

            val brandColumns = if (includeNameTw) {
                "brand_idx INTEGER, name_cn TEXT, name_en TEXT, name_tw TEXT, pinyin TEXT"
            } else {
                "brand_idx INTEGER, name_cn TEXT, name_en TEXT, pinyin TEXT"
            }
            db.execSQL("CREATE TABLE brands ($brandColumns)")
            db.execSQL(
                """
                CREATE TABLE remotes (
                    remote_id TEXT,
                    category_id INTEGER,
                    category_name TEXT,
                    brand_idx INTEGER,
                    brand_cn TEXT,
                    brand_en TEXT,
                    model_id INTEGER,
                    model_name TEXT,
                    key_count INTEGER
                )
                """.trimIndent()
            )

            data class SeedBrand(
                val brand: IrBrand,
                val categoryId: Int,
                val categoryName: String,
                val modelName: String
            )

            val seeds = listOf(
                SeedBrand(IrBrand(49, "飞利浦", "Philips", "feilipu", 1, nameTw = "飛利浦"), 1, "电视", "26PFL5604H"),
                SeedBrand(IrBrand(10, "长虹", "Changhong", "changhong", 1, nameTw = "長虹"), 1, "电视", ""),
                SeedBrand(IrBrand(61, "东芝", "Toshiba", "dongzhi", 1, nameTw = "東芝"), 1, "电视", ""),
                SeedBrand(IrBrand(48, "松下", "Panasonic", "songxia", 1, nameTw = "松下"), 1, "电视", ""),
                SeedBrand(IrBrand(59, "索尼", "Sony", "suoni", 1, nameTw = "索尼"), 1, "电视", ""),
                SeedBrand(IrBrand(100, "100%", "100%", "100%", 1, nameTw = "100%"), 1, "电视", ""),
                SeedBrand(IrBrand(101, "A_B", "A_B", "a_b", 1, nameTw = "A_B"), 1, "电视", ""),
                SeedBrand(IrBrand(102, "A\\B", "A\\B", "a\\b", 1, nameTw = "A\\B"), 1, "电视", ""),
                SeedBrand(IrBrand(18, "大金", "Daikin", "dajin", 1, nameTw = "大金"), 2, "空调", ""),
                SeedBrand(IrBrand(164, "三菱电机", "Mitsubishi Electric", "sanlingdianji", 1, nameTw = "三菱電機"), 2, "空调", "")
            )

            for ((index, seed) in seeds.withIndex()) {
                val brand = seed.brand
                if (includeNameTw) {
                    db.execSQL(
                        "INSERT INTO brands VALUES (?, ?, ?, ?, ?)",
                        arrayOf(brand.brandIdx, brand.nameCn, brand.nameEn, brand.nameTw, brand.pinyin)
                    )
                } else {
                    db.execSQL(
                        "INSERT INTO brands VALUES (?, ?, ?, ?)",
                        arrayOf(brand.brandIdx, brand.nameCn, brand.nameEn, brand.pinyin)
                    )
                }
                val suffix = if (seed.categoryId == 1) "tv" else "ac"
                db.execSQL(
                    "INSERT INTO remotes VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf(
                        "R_${suffix}_${brand.brandIdx}",
                        seed.categoryId,
                        seed.categoryName,
                        brand.brandIdx,
                        brand.nameCn,
                        brand.nameEn,
                        index + 1,
                        seed.modelName,
                        10
                    )
                )
            }
        }
        context.getSharedPreferences("ir_db_meta", Context.MODE_PRIVATE).edit()
            .putInt("installed_db_version", CatalogUpgrade.VERSION).commit()
        return IrDatabaseRepository(context)
    }

    @Test
    fun catalogSearchMatchesNameTwAndPreservesOtherQueriesOnApi24To28() = runBlocking {
        assertTrue(Build.VERSION.SDK_INT in 24..28)
        assertEquals(listOf("飛利浦"), expandSearchQueries("飛利浦"))

        val dir = Files.createTempDirectory("legacy-brand-search-tw-").toFile()
        try {
            val repo = createCatalogRepository(createTestContext(dir), includeNameTw = true)

            // Traditional Chinese matches via brands.name_tw without API 29+ transliteration.
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "飛利浦").map { it.brandIdx })
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "飛利").map { it.brandIdx })
            assertEquals(listOf(10), repo.getBrandsForCategory(1, "長虹").map { it.brandIdx })
            assertEquals(listOf(61), repo.getBrandsForCategory(1, "東芝").map { it.brandIdx })
            assertEquals(listOf(49), repo.searchBrands("飛利浦").map { it.brandIdx })
            assertEquals(listOf(10), repo.searchBrands("長虹").map { it.brandIdx })
            assertEquals(listOf("R_tv_49"), repo.searchModels("飛利浦 26PFL5604H").map { it.remoteId })

            // Category scoping stays intact.
            assertTrue(repo.getBrandsForCategory(2, "飛利浦").isEmpty())
            assertTrue(repo.getBrandsForCategory(1, "だいきん").isEmpty())

            // English, Pinyin, Simplified Chinese, and Japanese aliases remain intact.
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "Philips").map { it.brandIdx })
            assertEquals(listOf(49), repo.searchBrands("philips").map { it.brandIdx })
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "feilipu").map { it.brandIdx })
            assertEquals(listOf(49), repo.searchBrands("feilipu").map { it.brandIdx })
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "飞利浦").map { it.brandIdx })
            assertEquals(listOf(10), repo.searchBrands("长虹").map { it.brandIdx })
            assertEquals(listOf(48), repo.getBrandsForCategory(1, "パナソニック").map { it.brandIdx })
            assertEquals(listOf(48), repo.getBrandsForCategory(1, "ぱなそにっく").map { it.brandIdx })
            assertEquals(listOf(59), repo.getBrandsForCategory(1, "そにー").map { it.brandIdx })
            assertEquals(listOf(18), repo.searchBrands("だいきん").map { it.brandIdx })
            assertEquals(listOf(164), repo.getBrandsForCategory(2, "霧ヶ峰").map { it.brandIdx })

            // Wildcard escaping remains literal and blank/zero-limit guards stay intact.
            assertEquals(listOf(100), repo.getBrandsForCategory(1, "%").map { it.brandIdx })
            assertEquals(listOf(101), repo.getBrandsForCategory(1, "_").map { it.brandIdx })
            assertEquals(listOf(102), repo.getBrandsForCategory(1, "\\").map { it.brandIdx })
            assertTrue(repo.searchBrands("   ").isEmpty())
            assertTrue(repo.searchBrands("飛利浦", limit = 0).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun catalogSearchSafelyFallsBackWhenLegacyDatabaseLacksNameTwColumn() = runBlocking {
        assertTrue(Build.VERSION.SDK_INT in 24..28)

        val dir = Files.createTempDirectory("legacy-brand-search-notw-").toFile()
        try {
            val repo = createCatalogRepository(createTestContext(dir), includeNameTw = false)

            // Without name_tw and without API 29+ transliteration, no SQLiteException is thrown.
            assertTrue(repo.getBrandsForCategory(1, "飛利浦").isEmpty())
            assertTrue(repo.getBrandsForCategory(1, "長虹").isEmpty())
            assertTrue(repo.searchBrands("飛利浦").isEmpty())
            assertTrue(repo.searchBrands("長虹").isEmpty())
            assertTrue(repo.searchModels("飛利浦 26PFL5604H").isEmpty())

            // Existing Simplified, English, Pinyin, Japanese, and wildcard queries still work.
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "飞利浦").map { it.brandIdx })
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "Philips").map { it.brandIdx })
            assertEquals(listOf(49), repo.getBrandsForCategory(1, "feilipu").map { it.brandIdx })
            assertEquals(listOf(59), repo.getBrandsForCategory(1, "そにー").map { it.brandIdx })
            assertEquals(listOf(49), repo.searchBrands("Philips").map { it.brandIdx })
            assertEquals(listOf(49), repo.searchBrands("飞利浦").map { it.brandIdx })
            assertEquals(listOf(18), repo.searchBrands("だいきん").map { it.brandIdx })
            assertEquals(listOf(61), repo.searchBrands("東芝").map { it.brandIdx })
            assertEquals(listOf("R_tv_49"), repo.searchModels("Philips 26PFL5604H").map { it.remoteId })
            assertEquals(listOf(100), repo.getBrandsForCategory(1, "%").map { it.brandIdx })
            assertEquals(listOf(101), repo.getBrandsForCategory(1, "_").map { it.brandIdx })
            assertEquals(listOf(102), repo.getBrandsForCategory(1, "\\").map { it.brandIdx })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun homeSearchMatchesTraditionalCatalogBrandAndPreservesOtherQueriesOnApi24To28() = runTest {
        assertTrue(Build.VERSION.SDK_INT in 24..28)

        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("legacy-home-brand-search-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val catalog = createCatalogRepository(context, includeNameTw = true)
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.saveRemote(
                RemoteProfile(
                    id = "r_philips",
                    name = "客厅电视",
                    brand = "飞利浦",
                    brandIdx = 49,
                    category = DeviceCategory.TV,
                    room = "客厅"
                )
            )
            repo.saveRemote(
                RemoteProfile(
                    id = "r_sony",
                    name = "Bedroom TV",
                    brand = "索尼",
                    brandIdx = 59,
                    category = DeviceCategory.TV,
                    room = "卧室"
                )
            )
            repo.saveRemote(
                RemoteProfile(
                    id = "r_panasonic",
                    name = "书房电视",
                    brand = "松下",
                    brandIdx = 48,
                    category = DeviceCategory.TV,
                    room = "书房"
                )
            )

            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = RemoteListViewModel(
                repository = repo,
                transmitterManager = manager,
                loadBrands = catalog::getBrandsById,
                searchCatalogBrands = catalog::searchBrands,
                searchCatalogModels = { query, limit -> catalog.searchModels(query, limit = limit) },
                brandSearchDebounceMs = 0L
            ).also { store.put("home", it) }

            val collectors = listOf(
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.catalogBrands.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.searchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.brandSearchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.catalogModelSearchResults.collect {} }
            )
            runCurrent()
            assertEquals("飛利浦", vm.catalogBrands.first { it.containsKey(49) }[49]?.nameTw)

            // Traditional Chinese matches saved remote, catalog brand, and catalog brand+model.
            vm.setSearchQuery("飛利浦")
            runCurrent()
            assertEquals(listOf("r_philips"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_philips") }.map(RemoteProfile::id))
            assertEquals(listOf(49), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(49) }.map(IrBrand::brandIdx))

            vm.setSearchQuery("飛利浦 26PFL5604H")
            runCurrent()
            assertEquals(listOf("R_tv_49"), vm.catalogModelSearchResults.first { it.map { m -> m.remoteId } == listOf("R_tv_49") }.map { it.remoteId })

            // Interleave distinct expected results so each assertion waits for a fresh emission.
            vm.setSearchQuery("そにー")
            runCurrent()
            assertEquals(listOf("r_sony"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_sony") }.map(RemoteProfile::id))
            assertEquals(listOf(59), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(59) }.map(IrBrand::brandIdx))

            vm.setSearchQuery("飞利浦")
            runCurrent()
            assertEquals(listOf("r_philips"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_philips") }.map(RemoteProfile::id))
            assertEquals(listOf(49), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(49) }.map(IrBrand::brandIdx))

            vm.setSearchQuery("ぱなそにっく")
            runCurrent()
            assertEquals(listOf("r_panasonic"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_panasonic") }.map(RemoteProfile::id))
            assertEquals(listOf(48), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(48) }.map(IrBrand::brandIdx))

            vm.setSearchQuery("Philips")
            runCurrent()
            assertEquals(listOf("r_philips"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_philips") }.map(RemoteProfile::id))
            assertEquals(listOf(49), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(49) }.map(IrBrand::brandIdx))

            vm.setSearchQuery("__no_brand_match__")
            runCurrent()
            assertTrue(vm.searchResults.first { it.isEmpty() }.isEmpty())
            assertTrue(vm.brandSearchResults.first { it.isEmpty() }.isEmpty())

            vm.setSearchQuery("feilipu")
            runCurrent()
            assertEquals(listOf("r_philips"), vm.searchResults.first { it.map(RemoteProfile::id) == listOf("r_philips") }.map(RemoteProfile::id))
            assertEquals(listOf(49), vm.brandSearchResults.first { it.map(IrBrand::brandIdx) == listOf(49) }.map(IrBrand::brandIdx))

            // Saved brand string stays untouched.
            assertEquals("飞利浦", repo.remotes.value.first { it.id == "r_philips" }.brand)

            collectors.forEach { it.cancel() }
            runCurrent()
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }
}
