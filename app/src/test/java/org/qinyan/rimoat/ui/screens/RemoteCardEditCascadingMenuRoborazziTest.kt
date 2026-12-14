package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.getBrandsForApplianceType
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.EditRemoteBrandViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class RemoteCardEditCascadingMenuRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val store = ViewModelStore()
    private val repositories = mutableListOf<RemoteRepository>()
    private var manager: IrTransmitterManager? = null
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private val sonyBrand = IrBrand(59, "索尼", "Sony", "suoni", 158)
    private val greeBrand = IrBrand(101, "格力", "Gree", "geli", 240)
    private val mideaBrand = IrBrand(102, "美的", "Midea", "meidi", 220)
    private val panasonicBrand = IrBrand(103, "松下", "Panasonic", "songxia", 180)

    private val fakeCatalog = object : IrCatalog {
        override suspend fun getCategories(): List<IrCategory> = listOf(
            IrCategory(1, "电视", "TV", "tv"),
            IrCategory(2, "空调", "AC", "air")
        )

        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
            when (categoryId) {
                1 -> listOf(sonyBrand, panasonicBrand)
                2 -> listOf(greeBrand, mideaBrand)
                else -> emptyList()
            }

        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> = emptyList()
        override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> = null to null
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
            error("Unused in brand edit test")
    }

    private val tvRemote = RemoteProfile(
        id = "tv-1",
        name = "客厅电视",
        brand = sonyBrand.canonicalName,
        brandIdx = sonyBrand.brandIdx,
        category = DeviceCategory.TV,
        applianceType = ApplianceType.TV,
        room = "客厅",
        buttons = listOf(RemoteButton(id = "power", label = "电源"))
    )

    private val acRemote = RemoteProfile(
        id = "ac-1",
        name = "卧室空调",
        brand = greeBrand.canonicalName,
        brandIdx = greeBrand.brandIdx,
        category = DeviceCategory.AC,
        applianceType = ApplianceType.AC,
        room = "卧室",
        buttons = listOf(RemoteButton(id = "power", label = "电源"))
    )

    @Before
    fun setUp() {
        clearStorage()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        compose.runOnUiThread { store.clear() }
        manager?.release()
        runBlocking { job.cancelAndJoin() }
        repositories.forEach { it.close() }
        repositories.clear()
        clearStorage()
    }

    private fun clearStorage() {
        File(app.filesDir, "remotes_v1.json").delete()
        File(app.filesDir, "rooms_v1.json").delete()
        File(app.filesDir, "trash_v1.json").delete()
        app.deleteDatabase("rimoat_app.db")
        app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("rimoat_ir_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureScreen(name: String) {
        compose.waitForIdle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        captureScreenRoboImage(
            filePath = "src/test/screenshots/remote_edit_cascading_$name.webp",
            roborazziOptions = options
        )
    }

    private fun captureRoot(name: String) {
        compose.waitForIdle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.onRoot(useUnmergedTree = true).captureRoboImage(
            filePath = "src/test/screenshots/remote_edit_cascading_$name.webp",
            roborazziOptions = options
        )
    }

    private fun createRepository(initial: List<RemoteProfile>): RemoteRepository {
        AppStrings.initialize(app)
        return RemoteRepository(app, scope).also { repo ->
            repositories += repo
            runBlocking {
                repo.awaitLoaded()
                assertNull(repo.errorAppMessage.value)
                initial.forEach { repo.saveRemote(it) }
            }
        }
    }

    private fun waitMainUntil(predicate: () -> Boolean) {
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            predicate()
        }
        compose.waitForIdle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w412dp-h915dp-port-mdpi")
    fun cascadingEditMenuExpandsOnBothGridColumnsAndRoutesToNameRoomBrand() {
        val repository = createRepository(listOf(tvRemote, acRemote))
        manager = IrTransmitterManager(app, scope)
        val brandsById = mapOf(
            sonyBrand.brandIdx to sonyBrand,
            greeBrand.brandIdx to greeBrand,
            mideaBrand.brandIdx to mideaBrand,
            panasonicBrand.brandIdx to panasonicBrand
        )
        val listVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager!!,
            loadBrands = { ids -> brandsById.filterKeys { it in ids } }
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), false)
        val editedBrandIds = mutableListOf<String>()

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = listVm,
                    backupViewModel = backupVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onEditBrandClick = { editedBrandIds += it }
                )
            }
        }
        waitMainUntil { listVm.filteredRemotes.value.size == 2 }

        // Right-column card ("客厅电视") -> cascading submenu expands toward start (left)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tvRemote.name)).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_name").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_room").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_brand").assertIsDisplayed()
        captureScreen("right_card_submenu_light")

        // Click "名称" -> edit name dialog updates only name, keeps room & brand
        compose.onNodeWithTag("remote_menu_edit_name").performClick()
        waitMainUntil {
            compose.onAllNodes(hasText(app.getString(R.string.screen_edit_name)) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        captureScreen("edit_name_dialog_light")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("客厅大电视")
        compose.onNode(hasText(app.getString(R.string.screen_save)) and hasAnyAncestor(isDialog())).performClick()
        waitMainUntil {
            repository.remotes.value.first { it.id == tvRemote.id }.name == "客厅大电视" &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        val afterNameEdit = repository.remotes.value.first { it.id == tvRemote.id }
        assertEquals("客厅", afterNameEdit.room)
        assertEquals(sonyBrand.canonicalName, afterNameEdit.brand)
        assertEquals(sonyBrand.brandIdx, afterNameEdit.brandIdx)

        // Left-column card ("卧室空调") -> cascading submenu expands toward end (right)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, acRemote.name)).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        captureScreen("left_card_submenu_light")

        // Click "房间" -> edit room dialog updates only room, keeps name & brand
        compose.onNodeWithTag("remote_menu_edit_room").performClick()
        waitMainUntil {
            compose.onAllNodes(hasText(app.getString(R.string.screen_edit_room)) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("卧室").assertIsSelected()
        captureScreen("edit_room_dialog_light")
        compose.onNodeWithText("客厅").performScrollTo().performClick()
        compose.onNode(hasText(app.getString(R.string.screen_save)) and hasAnyAncestor(isDialog())).performClick()
        waitMainUntil {
            repository.remotes.value.first { it.id == acRemote.id }.room == "客厅" &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        val afterRoomEdit = repository.remotes.value.first { it.id == acRemote.id }
        assertEquals(acRemote.name, afterRoomEdit.name)
        assertEquals(greeBrand.canonicalName, afterRoomEdit.brand)
        assertEquals(greeBrand.brandIdx, afterRoomEdit.brandIdx)

        // Click "品牌" -> triggers onEditBrandClick with remote id
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, acRemote.name)).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_brand").assertIsDisplayed().performClick()
        waitMainUntil { editedBrandIds == listOf(acRemote.id) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi")
    fun cascadingEditMenuStacksVerticallyOnNarrowLargeFontDarkMode() {
        RuntimeEnvironment.setFontScale(2f)
        val repository = createRepository(listOf(tvRemote))
        manager = IrTransmitterManager(app, scope)
        val listVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager!!,
            loadBrands = { mapOf(sonyBrand.brandIdx to sonyBrand) }
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), false)

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                RemoteListScreen(
                    viewModel = listVm,
                    backupViewModel = backupVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {}
                )
            }
        }
        compose.waitForIdle()
        assertEquals(2f, app.resources.configuration.fontScale, 0f)

        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tvRemote.name)).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_name").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_room").assertIsDisplayed()
        compose.onNodeWithTag("remote_menu_edit_brand").assertIsDisplayed()
        captureScreen("narrow_large_submenu_amoled")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w412dp-h915dp-port-mdpi")
    fun cascadingEditMenuClearlySeparatesFromDarkModeHomeCards() {
        val repository = createRepository(listOf(tvRemote, acRemote))
        manager = IrTransmitterManager(app, scope)
        val listVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager!!,
            loadBrands = {
                mapOf(
                    sonyBrand.brandIdx to sonyBrand,
                    greeBrand.brandIdx to greeBrand
                )
            }
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), false)

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = false) {
                RemoteListScreen(
                    viewModel = listVm,
                    backupViewModel = backupVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {}
                )
            }
        }
        waitMainUntil { listVm.filteredRemotes.value.size == 2 }

        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, acRemote.name)).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        captureScreen("left_card_submenu_dark")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w412dp-h915dp-port-mdpi")
    fun editRemoteBrandScreenFiltersByApplianceAndSavesCatalogCustomAndClearWithoutRenaming() {
        val repository = createRepository(listOf(acRemote))
        val buttonsBefore = repository.remotes.value.single().buttons
        val vm = EditRemoteBrandViewModel(
            remoteId = acRemote.id,
            repository = repository,
            loadBrandsForAppliance = fakeCatalog::getBrandsForApplianceType,
            loadBrandsById = { ids ->
                mapOf(
                    greeBrand.brandIdx to greeBrand,
                    mideaBrand.brandIdx to mideaBrand
                ).filterKeys { it in ids }
            }
        )
        var backCalls = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface(modifier = Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                    EditRemoteBrandScreen(viewModel = vm, onBack = { backCalls++ })
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("美的")).fetchSemanticsNodes().isNotEmpty()
        }

        // AC remote should show AC brands (格力, 美的), not TV-only brands (索尼)
        compose.onNodeWithText("美的").assertIsDisplayed()
        compose.onNodeWithText("索尼").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_custom_brand)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_clear_brand)).assertIsDisplayed()
        captureRoot("brand_picker_ac_light")

        // 1. Select catalog brand -> updates brand + brandIdx, preserves name & room & buttons
        compose.onNodeWithText("美的").performClick()
        waitMainUntil { backCalls == 1 && repository.remotes.value.single().brandIdx == mideaBrand.brandIdx }
        val afterCatalog = repository.remotes.value.single()
        assertEquals(mideaBrand.canonicalName, afterCatalog.brand)
        assertEquals(mideaBrand.brandIdx, afterCatalog.brandIdx)
        assertEquals(acRemote.name, afterCatalog.name)
        assertEquals(acRemote.room, afterCatalog.room)
        assertEquals(buttonsBefore, afterCatalog.buttons)

        // 2. Set custom brand via dialog -> updates brand, clears brandIdx, preserves name
        compose.onNodeWithText(app.getString(R.string.screen_custom_brand)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("海信定制")
        compose.onNode(hasText(app.getString(R.string.screen_confirm)) and hasAnyAncestor(isDialog())).performClick()
        waitMainUntil { backCalls == 2 && repository.remotes.value.single().brand == "海信定制" }
        val afterCustom = repository.remotes.value.single()
        assertNull(afterCustom.brandIdx)
        assertEquals(acRemote.name, afterCustom.name)

        // 3. Clear brand -> clears brand & brandIdx, preserves name & room
        compose.onNodeWithText(app.getString(R.string.screen_clear_brand)).performClick()
        waitMainUntil { backCalls == 3 && repository.remotes.value.single().brand == "" }
        val afterClear = repository.remotes.value.single()
        assertNull(afterClear.brandIdx)
        assertEquals(acRemote.name, afterClear.name)
        assertEquals(acRemote.room, afterClear.room)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w412dp-h915dp-port-mdpi")
    fun searchResultCardEditBrandExitsSearchAndTriggersCallback() {
        val repository = createRepository(listOf(tvRemote))
        manager = IrTransmitterManager(app, scope)
        val listVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager!!,
            loadBrands = { mapOf(sonyBrand.brandIdx to sonyBrand) }
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), false)
        val editedBrandIds = mutableListOf<String>()

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = listVm,
                    backupViewModel = backupVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onEditBrandClick = { editedBrandIds += it }
                )
            }
        }
        waitMainUntil { listVm.filteredRemotes.value.size == 1 }

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        waitMainUntil {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("home_search_expanded_input"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("电视")
        waitMainUntil {
            compose.onAllNodes(
                androidx.compose.ui.test.hasContentDescription(app.getString(R.string.screen_manage_name, tvRemote.name)) and
                    hasAnyAncestor(androidx.compose.ui.test.hasTestTag("home_search_results"))
            ).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNode(
            androidx.compose.ui.test.hasContentDescription(app.getString(R.string.screen_manage_name, tvRemote.name)) and
                hasAnyAncestor(androidx.compose.ui.test.hasTestTag("home_search_results"))
        ).performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_brand").assertIsDisplayed()
        captureScreen("search_card_submenu_light")
        compose.onNodeWithTag("remote_menu_edit_brand").performClick()
        waitMainUntil { editedBrandIds == listOf(tvRemote.id) }
    }
}
