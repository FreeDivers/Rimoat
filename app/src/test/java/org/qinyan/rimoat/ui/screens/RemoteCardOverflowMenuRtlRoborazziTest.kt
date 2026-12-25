package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi", application = Application::class)
@OptIn(ExperimentalRoborazziApi::class)
class RemoteCardOverflowMenuRtlRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val repositories = mutableListOf<RemoteRepository>()
    private var manager: IrTransmitterManager? = null
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        clearStorage()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        RuntimeEnvironment.setFontScale(2f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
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

    private fun createRemotes(count: Int): List<RemoteProfile> =
        (1..count).map { index ->
            RemoteProfile(
                id = "remote-$index",
                name = "遥控器 $index",
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                room = "客厅",
                buttons = listOf(RemoteButton(id = "power", label = "电源"))
            )
        }

    private fun launchList(
        remotes: List<RemoteProfile>,
        layoutDirection: LayoutDirection
    ) {
        AppStrings.initialize(app)
        val repository = RemoteRepository(app, scope).also { repo ->
            repositories += repo
            runBlocking {
                repo.awaitLoaded()
                assertNull(repo.errorAppMessage.value)
                remotes.forEach { repo.saveRemote(it) }
            }
        }
        manager = IrTransmitterManager(app, scope)
        val listVm = RemoteListViewModel(repository = repository, transmitterManager = manager!!)
        val backupVm = BackupViewModel(repository, BackupFileStore(app), false)

        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = listVm,
                        backupViewModel = backupVm,
                        onRemoteClick = {},
                        onAddRemoteClick = {}
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            listVm.filteredRemotes.value.size == remotes.size
        }
        compose.waitForIdle()
    }

    @Test
    fun verticalStackArrowPointsDownWhenExpandingBelowInRtl() {
        val remotes = createRemotes(1)
        launchList(remotes, LayoutDirection.Rtl)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, remotes.first().name))
            .performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        captureScreenRoboImage(
            filePath = "src/test/screenshots/remote_menu_vertical_arrow_rtl_below.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun verticalStackArrowPointsUpWhenExpandingAboveInRtl() {
        val remotes = createRemotes(6)
        launchList(remotes, LayoutDirection.Rtl)
        compose.onNode(hasScrollAction()).performScrollToIndex(remotes.lastIndex)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, remotes.last().name))
            .performClick()
        compose.onNodeWithTag("remote_menu_edit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("remote_menu_edit_submenu").assertIsDisplayed()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        captureScreenRoboImage(
            filePath = "src/test/screenshots/remote_menu_vertical_arrow_rtl_above.webp",
            roborazziOptions = options
        )
    }
}
