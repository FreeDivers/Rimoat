package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.ObservePortableBackupRestore
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.BackupImportUndoPreview
import org.qinyan.rimoat.data.BackupImportUndoStatus
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FlipperIrImporter
import org.qinyan.rimoat.data.ImportDocument
import org.qinyan.rimoat.data.IrFileImporter
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.UndoPreferenceField
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.widget.WidgetKind
import org.qinyan.rimoat.widget.WidgetRuntime
import org.qinyan.rimoat.data.update.ShadowFileProvider
import org.qinyan.rimoat.hardware.ControllerTestUsbManagerShadow
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.screens.settings.BackupExportActionDialog
import org.qinyan.rimoat.ui.screens.settings.ExportShareHelper
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormat
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormatDialog
import org.qinyan.rimoat.ui.screens.settings.hasExportableFlipperIrSignals
import org.qinyan.rimoat.ui.screens.settings.isDynamicCatalogAcWithoutStaticSignals
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = Application::class,
    shadows = [FakeConsumerIrManager::class, ControllerTestUsbManagerShadow::class, ShadowFileProvider::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeShareAndApplianceTypeRoborazziTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val learners = mutableListOf<IrLearnerManager>()
    private val repositories = mutableListOf<RemoteRepository>()

    private lateinit var shadowIr: FakeConsumerIrManager
    private lateinit var shadowUsb: ControllerTestUsbManagerShadow

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        shadowIr = Shadow.extract(consumerIr)
        shadowIr.hasEmitter = true

        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        shadowUsb = Shadow.extract(usbManager)
        shadowUsb.reset()
        app.getSharedPreferences("rimoat_transmitter", Context.MODE_PRIVATE).edit().clear().commit()
        cleanStorage()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        shadowIr.hasEmitter = false
        shadowUsb.reset()
        learners.forEach { it.unregisterReceiver() }
        learners.clear()
        managers.forEach { it.release() }
        managers.clear()
        runBlocking { job.cancelAndJoin() }
        repositories.forEach { it.close() }
        repositories.clear()
        cleanStorage()
    }

    private fun cleanStorage() {
        val dbFile = app.getDatabasePath("rimoat.db")
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
        app.filesDir.resolve("rooms.json").delete()
        app.filesDir.resolve("remotes").deleteRecursively()
        app.cacheDir.resolve(ExportShareHelper.SHARE_CACHE_DIR).deleteRecursively()
    }

    private fun fakeTiqiaaDevice(
        deviceName: String = "/dev/bus/usb/001/001",
        productName: String = "Tiqiaa IR"
    ): UsbDevice = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
        ReflectionHelpers.setField(dev, "mName", deviceName)
        ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
        ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
        ReflectionHelpers.setField(dev, "mProductName", productName)
    }

    private fun createFixture(profiles: List<RemoteProfile> = emptyList()): PageViewModelFixture {
        val repo = RemoteRepository(app, scope).also { repositories += it }
        runBlocking {
            repo.awaitLoaded()
            profiles.forEach { repo.saveRemote(it) }
        }
        val tx = IrTransmitterManager(app, scope).also { managers += it }
        val rx = IrLearnerManager(app, scope) { null }.also { learners += it }
        return PageViewModelFixture(
            repository = repo,
            transmitterManager = tx,
            themePreferences = ThemePreferences(app),
            backupFiles = BackupFileStore(app),
            learnerManager = rx
        )
    }

    private fun captureRoot(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/home_share_$name.webp",
            roborazziOptions = screenshotOptions
        )
    }

    private fun captureDialog(name: String) {
        compose.waitForIdle()
        compose.onNode(isDialog()).captureToImage().asAndroidBitmap().captureRoboImage(
            "src/test/screenshots/home_share_$name.webp",
            roborazziOptions = screenshotOptions
        )
    }

    private fun performAsyncAndWait(
        action: () -> Unit,
        done: () -> Boolean
    ) {
        compose.mainClock.autoAdvance = false
        try {
            action()
            runBlocking {
                withTimeout(15_000) {
                    while (!done()) {
                        Shadows.shadowOf(Looper.getMainLooper()).idle()
                        delay(10)
                    }
                    repeat(5) {
                        delay(10)
                        Shadows.shadowOf(Looper.getMainLooper()).idle()
                    }
                }
            }
            repeat(12) {
                compose.mainClock.advanceTimeBy(100)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
    }

    @Test
    fun emptyStateAndFabMenuGateLearningByReceiverHardwareAndRecoverOnUsbHotPlug() {
        val vm = createFixture(emptyList())
        var matchClicks = 0
        var learnClicks = 0
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = vm.home,
                        onRemoteClick = {},
                        onAddRemoteClick = { matchClicks++ },
                        onLearnRemoteClick = { learnClicks++ },
                        backupViewModel = vm.homeBackup
                    )
                }
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.isRepositoryLoaded.value &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.waitForIdle()

            // 1. Empty home without IR receiver: Match is primary & enabled; Learn is grayed/disabled without permanent prose.
        compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithTag("home_empty_learn_hardware_hint").assertCountEquals(0)
        captureRoot("empty_no_receiver_light")

        compose.onNodeWithTag("home_empty_match_button").performClick()
        assertEquals(1, matchClicks)
        assertEquals(0, learnClicks)

        // 2. Attach authorized USB learner -> empty state Learn button immediately becomes enabled & hint disappears.
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = true
        app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.homeHardwareState.value.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        compose.waitForIdle()

        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled()
        compose.onAllNodesWithTag("home_empty_learn_hardware_hint").assertCountEquals(0)
        captureRoot("empty_receiver_ready_light")
        compose.onNodeWithTag("home_empty_learn_button").performClick()
        assertEquals(1, learnClicks)

        // 3. Populate a remote and detach USB receiver -> FAB menu gates Learn with concise hint.
        shadowUsb.devices.clear()
        shadowUsb.permissions.clear()
        app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).setPackage(app.packageName))
        runBlocking {
            repositories.last().saveRemote(
                RemoteProfile(
                    id = "tv_1",
                    name = "客厅电视",
                    brand = "索尼",
                    room = "客厅",
                    category = DeviceCategory.TV,
                    applianceType = ApplianceType.TV
                )
            )
        }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == 1 &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.home_action_learn_remote)).assertCountEquals(0)

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithTag("home_fab_learn_hardware_hint", useUnmergedTree = true).assertCountEquals(0)
        captureRoot("fab_no_receiver_light")

        // Closing the FAB menu via the toggle button must completely hide the disabled Learn item too.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.home_action_learn_remote)).assertCountEquals(0)
        captureRoot("fab_no_receiver_collapsed_light")

        // Re-open FAB menu, then re-attach authorized USB learner -> Learn item immediately becomes enabled & clickable.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed().assertIsNotEnabled()

        // 4. Re-attach authorized USB learner -> FAB menu Learn item immediately becomes enabled & clickable.
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = true
        app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.homeHardwareState.value.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed().assertIsEnabled()
        compose.onAllNodesWithTag("home_fab_learn_hardware_hint", useUnmergedTree = true).assertCountEquals(0)
        captureRoot("fab_receiver_ready_light")

        compose.onNodeWithTag("home_fab_learn_remote").performClick()
        assertEquals(2, learnClicks)
        assertEquals(0, clickSounds)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun fabMenuNoReceiverRendersCleanlyInDarkAndLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        val vm = createFixture(
            listOf(
                RemoteProfile(
                    id = "tv_dark",
                    name = "客厅电视",
                    room = "客厅",
                    category = DeviceCategory.TV,
                    applianceType = ApplianceType.TV
                )
            )
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == 1 &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.waitForIdle()
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithTag("home_fab_learn_hardware_hint", useUnmergedTree = true).assertCountEquals(0)
        captureRoot("fab_no_receiver_dark_large")

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
    }

    @Test
    fun editApplianceTypeFromCardMenuUpdatesRepositoryAndSupportsAllNewCategories() {
        val originalButton = RemoteButton(
            id = "power",
            label = "电源",
            signalType = SignalType.NEC,
            necAddress = 0x04,
            necCommand = 0x08
        )
        val remote = RemoteProfile(
            id = "custom_device_1",
            name = "卧室设备",
            room = "卧室",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.CUSTOM,
            buttons = listOf(originalButton)
        )
        val vm = createFixture(listOf(remote))
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = vm.home,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        backupViewModel = vm.homeBackup
                    )
                }
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.waitForIdle()
        val savedBefore = vm.home.allRemotes.value.single()

        // Open card overflow menu -> Edit -> Appliance type
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, remote.name)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote_menu_edit").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote_menu_edit_appliance_type").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText(app.getString(R.string.home_edit_appliance_type_title)).assertIsDisplayed()
        compose.onNodeWithTag("edit_appliance_type_custom")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        // Verify all new & renamed categories are present and select Air Purifier
        compose.onNodeWithTag("edit_appliance_type_light").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("edit_appliance_type_heater").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("edit_appliance_type_vacuum").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("edit_appliance_type_purifier").performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("edit_appliance_type_purifier").assertIsSelected()
        captureDialog("edit_appliance_type_light")

        compose.onNode(hasText(app.getString(R.string.screen_save)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.allRemotes.value.single().applianceType == ApplianceType.AIR_PURIFIER
        }
        compose.waitForIdle()

        val updated = vm.home.allRemotes.value.single()
        assertEquals(ApplianceType.AIR_PURIFIER, updated.applianceType)
        assertEquals(DeviceCategory.FAN, updated.category)
        assertEquals(savedBefore.buttons, updated.buttons)
        assertEquals(0, clickSounds)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun editApplianceTypeDialogDarkLargeFontKeepsButtonsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        var savedType: ApplianceType? = null
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        val profile = RemoteProfile(
            id = "vacuum_edit",
            name = "客厅机器人",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.LIGHT
        )
        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteEditApplianceTypeDialog(
                        profile = profile,
                        displayedError = null,
                        onDismiss = {},
                        onSave = { savedType = it }
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)

        compose.onNodeWithTag("edit_appliance_type_vacuum").performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("edit_appliance_type_vacuum").assertIsSelected()
        captureDialog("edit_appliance_type_dark_large")

        compose.onNodeWithText(app.getString(R.string.screen_save)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(ApplianceType.ROBOT_VACUUM, savedType) }
        assertEquals(0, clickSounds)
    }

    @Test
    fun externalIrImportDialogDisplaysSuggestedApplianceTypeAndPersistsOverride() {
        val vm = createFixture(emptyList())
        val irFile = File(app.cacheDir, "客厅风扇.ir")
        try {
            irFile.writeText(
                """
                Filetype: IR signals file
                Version: 1
                name: Power
                type: parsed
                protocol: NEC
                address: 04 00 00 00
                command: 08 00 00 00
                name: Fan_Speed
                type: parsed
                protocol: NEC
                address: 04 00 00 00
                command: 09 00 00 00
                """.trimIndent()
            )
            val inputUri = Uri.Builder()
                .scheme("content")
                .authority("org.qinyan.rimoat.test.irimport")
                .appendPath(irFile.name)
                .build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { irFile.inputStream() }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = vm.home,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        backupViewModel = vm.homeBackup
                    )
                }
            }
            performAsyncAndWait(
                action = { vm.homeBackup.readInfraredImport(inputUri) },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value != null }
            )

            // Verify auto-detected appliance type (Fan) is pre-selected without redundant suggested label
            val fanLabel = app.getString(R.string.screen_category_fan)
            val purifierLabel = app.getString(R.string.screen_category_air_purifier)
            compose.onAllNodesWithTag("import_appliance_type_suggested").assertCountEquals(0)
            compose.onNodeWithTag("import_appliance_type_selector")
                .assertIsDisplayed()
                .assert(hasText(fanLabel))
            captureDialog("import_type_suggested_light")

            // Open dropdown and switch target appliance type to Air Purifier
            compose.onNodeWithTag("import_appliance_type_selector").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("import_appliance_type_option_purifier")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("import_appliance_type_selector").assert(hasText(purifierLabel))
            captureDialog("import_type_selected_light")

            // Confirm import and verify persisted profile has Air Purifier applianceType + FAN category
            performAsyncAndWait(
                action = { compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick() },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value == null && vm.home.allRemotes.value.size == 1 }
            )
            val saved = vm.home.allRemotes.value.single()
            assertEquals("客厅风扇", saved.name)
            assertEquals(ApplianceType.AIR_PURIFIER, saved.applianceType)
            assertEquals(DeviceCategory.FAN, saved.category)
        } finally {
            irFile.delete()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun externalIrImportDialogDarkLargeFontSwitchesToWaterHeater() {
        RuntimeEnvironment.setFontScale(2f)
        val prontoText = "Power: 0000 006D 0000 0002 0156 00AB 0015 0015"
        val doc = IrFileImporter.decode(prontoText, "未知遥控.txt")
        assertEquals(ApplianceType.CUSTOM, doc.suggestedApplianceType)

        var chosenType: ApplianceType? = null
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    MigrationImportDialog(
                        document = doc,
                        existingIds = emptySet(),
                        busy = false,
                        onDismiss = {},
                        onImport = { _, _, targetType -> chosenType = targetType }
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)

        compose.onNodeWithTag("import_appliance_type_selector").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("import_appliance_type_option_heater").performScrollTo().performClick()
        compose.waitForIdle()
        captureDialog("import_type_dark_large")

        compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(ApplianceType.WATER_HEATER, chosenType) }
        assertEquals(0, clickSounds)
    }

    @Test
    fun directShareSingleRemoteJsonAndFlipperIrUsesFileProviderWithoutSafAndCleansStaleCache() {
        val tv = RemoteProfile(
            id = "tv_share_1",
            name = "客厅电视",
            room = "客厅",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            buttons = listOf(
                RemoteButton("power", "电源", signalType = SignalType.NEC, necAddress = 0x04, necCommand = 0x08)
            )
        )
        val vm = createFixture(listOf(tv))
        val picker = UnusedDocumentPicker()

        // Plant a stale >24h temporary share file to verify automatic cache cleanup.
        val staleDir = File(ExportShareHelper.shareCacheDirectory(app.cacheDir), "stale_session").apply { mkdirs() }
        val staleFile = File(staleDir, "old.json").apply { writeText("{}") }
        val staleTs = System.currentTimeMillis() - ExportShareHelper.SHARE_CACHE_MAX_AGE_MS - 60_000L
        staleFile.setLastModified(staleTs)
        staleDir.setLastModified(staleTs)
        assertTrue(staleFile.exists())

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    RemoteListScreen(
                        viewModel = vm.home,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        backupViewModel = vm.homeBackup
                    )
                }
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.waitForIdle()
        val savedBefore = vm.home.allRemotes.value.single()

        // 1. Direct share Rimoat JSON via FileProvider (no SAF picker launched).
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote_menu_export").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("export_format_json").assertIsSelected()
        compose.onNodeWithTag("export_format_flipper_ir").assertIsEnabled()
        compose.onNodeWithTag("export_direct_share_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("export_save_to_device_button").assertIsDisplayed().assertIsEnabled()
        captureDialog("direct_dialog_light")

        performAsyncAndWait(
            action = { compose.onNodeWithTag("export_direct_share_button").performClick() },
            done = { !vm.homeBackup.transferBusy.value && Shadows.shadowOf(app).peekNextStartedActivity() != null }
        )
        assertNull("Direct share must not launch SAF picker", picker.launchedContract)
        assertFalse("Stale share cache should be cleaned automatically", staleDir.exists())

        val jsonChooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, jsonChooser.action)
        @Suppress("DEPRECATION")
        val jsonSend = jsonChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(jsonSend)
        assertEquals(Intent.ACTION_SEND, jsonSend!!.action)
        assertEquals("application/json", jsonSend.type)
        assertTrue((jsonSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        val jsonUri = jsonSend.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertNotNull(jsonUri)
        assertEquals("content", jsonUri!!.scheme)
        assertEquals("${app.packageName}.updates", jsonUri.authority)
        assertTrue("Expected clean filename in FileProvider URI: $jsonUri", jsonUri.toString().endsWith("Rimoat-%E5%AE%A2%E5%8E%85%E7%94%B5%E8%A7%86.json") || jsonUri.lastPathSegment == "Rimoat-客厅电视.json")

        val sharedJsonFile = ExportShareHelper.shareCacheDirectory(app.cacheDir)
            .walkTopDown()
            .firstOrNull { it.isFile && it.name == "Rimoat-客厅电视.json" }
        assertNotNull(sharedJsonFile)
        val decodedJson = RemoteBackupCodec.decodeBackup(sharedJsonFile!!.readText(Charsets.UTF_8))
        assertEquals(listOf(tv.id), decodedJson.remotes.map { it.id })

        // 2. Direct share Flipper .ir via FileProvider.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote_menu_export").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("export_format_flipper_ir").performClick()
        compose.waitForIdle()
        performAsyncAndWait(
            action = { compose.onNodeWithTag("export_direct_share_button").performClick() },
            done = { !vm.homeBackup.transferBusy.value && Shadows.shadowOf(app).peekNextStartedActivity() != null }
        )
        assertNull(picker.launchedContract)

        val irChooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, irChooser.action)
        @Suppress("DEPRECATION")
        val irSend = irChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(irSend)
        assertEquals(Intent.ACTION_SEND, irSend!!.action)
        assertEquals("text/plain", irSend.type)
        assertTrue((irSend.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        val sharedIrFile = ExportShareHelper.shareCacheDirectory(app.cacheDir)
            .walkTopDown()
            .firstOrNull { it.isFile && it.name == "客厅电视.ir" }
        assertNotNull(sharedIrFile)
        val decodedIr = FlipperIrImporter.decode(sharedIrFile!!.readText(Charsets.UTF_8), sharedIrFile.name)
        assertEquals(1, decodedIr.backup.remotes.single().buttons.size)
    }

    @Test
    fun dynamicCatalogAcDisablesFlipperIrWithReasonInLightTheme() {
        val dynamicAc = RemoteProfile(
            id = "ac_dynamic_1",
            name = "主卧格力空调",
            brand = "格力",
            room = "主卧",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 670,
            useStaticAcButtons = false,
            buttons = listOf(
                RemoteButton("ac_power_on", "开机", acAction = AcAction.POWER_ON, isLearned = false),
                RemoteButton("ac_power_off", "关机", acAction = AcAction.POWER_OFF, isLearned = false)
            )
        )
        assertFalse(dynamicAc.hasExportableFlipperIrSignals())
        assertTrue(dynamicAc.isDynamicCatalogAcWithoutStaticSignals())

        val vm = createFixture(listOf(dynamicAc))
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.waitForIdle()
        val savedBefore = vm.home.allRemotes.value.single()

        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, dynamicAc.name)).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote_menu_export").performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("export_format_json").assertIsSelected().assertIsEnabled()
        compose.onNodeWithTag("export_format_flipper_ir").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.home_share_flipper_ir_unavailable_dynamic_ac)).assertIsDisplayed()
        captureDialog("dynamic_ac_ir_disabled_light")

        // Direct share still works seamlessly using Rimoat JSON.
        performAsyncAndWait(
            action = { compose.onNodeWithTag("export_direct_share_button").performClick() },
            done = { !vm.homeBackup.transferBusy.value && Shadows.shadowOf(app).peekNextStartedActivity() != null }
        )
        val chooser = Shadows.shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val sendIntent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals("application/json", sendIntent?.type)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun dynamicCatalogAcDialogDarkLargeFontAndBackupActionDialogRenderCleanly() {
        RuntimeEnvironment.setFontScale(2f)
        var directShareFormat: RemoteExportFormat? = null
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteExportFormatDialog(
                    onDismiss = {},
                    onConfirm = {},
                    initialFormat = RemoteExportFormat.FLIPPER_IR,
                    onDirectShare = { directShareFormat = it },
                    flipperIrEnabled = false,
                    flipperIrDisabledReason = app.getString(R.string.home_share_flipper_ir_unavailable_dynamic_ac)
                )
            }
        }
        compose.waitForIdle()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        // Even if initialFormat was FLIPPER_IR, disabled state falls back to RIMOAT_JSON.
        compose.onNodeWithTag("export_format_json").assertIsSelected()
        compose.onNodeWithTag("export_format_flipper_ir").performScrollTo().assertIsNotEnabled()
        captureDialog("dynamic_ac_ir_disabled_dark_large")

        compose.onNodeWithTag("export_direct_share_button").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(RemoteExportFormat.RIMOAT_JSON, directShareFormat) }
    }

    @Test
    fun backupExportActionDialogAndHelperCoverFullBackupDirectShareAndCacheLimits() {
        var directShareClicked = 0
        var saveToDeviceClicked = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                BackupExportActionDialog(
                    onDismiss = {},
                    onDirectShare = { directShareClicked++ },
                    onSaveToDevice = { saveToDeviceClicked++ }
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("backup_export_direct_share_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("backup_export_save_to_device_button").assertIsDisplayed().assertIsEnabled()
        captureDialog("backup_action_dialog_dark")

        compose.onNodeWithTag("backup_export_direct_share_button").performClick()
        compose.onNodeWithTag("backup_export_save_to_device_button").performClick()
        assertEquals(1, directShareClicked)
        assertEquals(1, saveToDeviceClicked)

        // Verify ExportShareHelper filename sanitization & excess cache cap cleanup.
        assertEquals("Rimoat-TV__room.json", ExportShareHelper.sanitizeShareFileName("../dir/Rimoat-TV:?room.json"))
        val now = 10_000_000_000L
        repeat(15) { i ->
            ExportShareHelper.writeShareFile(
                cacheDir = app.cacheDir,
                fileName = "backup_$i.json",
                text = "{}",
                nowMs = now + i * 1_000L
            )
        }
        ExportShareHelper.cleanupStaleShareCache(cacheDir = app.cacheDir, nowMs = now + 20_000L, maxEntries = 5)
        val remaining = ExportShareHelper.shareCacheDirectory(app.cacheDir).listFiles().orEmpty()
        assertEquals(5, remaining.size)

        // Verify full backup direct share via BackupViewModel writes valid JSON with preferences.
        val vm = createFixture(
            listOf(
                RemoteProfile(
                    id = "full_share_tv",
                    name = "客厅电视",
                    category = DeviceCategory.TV,
                    applianceType = ApplianceType.TV,
                    buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560, 560)))
                )
            )
        )
        var readyFile: File? = null
        var readyMime: String? = null
        compose.runOnIdle {
            vm.backup.prepareShareExport(
                cacheDir = app.cacheDir,
                id = null,
                fileName = "Rimoat-backup.json",
                includePreferences = true
            ) { file, mime ->
                readyFile = file
                readyMime = mime
            }
        }
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            readyFile != null
        }
        assertEquals("application/json", readyMime)
        assertTrue(readyFile!!.isFile)
        val intent = ExportShareHelper.buildDirectShareIntent(app, readyFile!!, readyMime!!, "Share")
        assertEquals(Intent.ACTION_CHOOSER, intent.action)
        val decoded = RemoteBackupCodec.decodeBackup(readyFile!!.readText(Charsets.UTF_8))
        assertEquals(listOf("full_share_tv"), decoded.remotes.map { it.id })
        assertNotNull(decoded.preferences)

        // Dynamic AC with at least one learned static button CAN export Flipper .ir.
        val hybridAc = RemoteProfile(
            id = "hybrid_ac",
            name = "混合空调",
            category = DeviceCategory.AC,
            applianceType = ApplianceType.AC,
            acProtocolId = 670,
            useStaticAcButtons = false,
            buttons = listOf(
                RemoteButton("ac_power_on", "开机", acAction = AcAction.POWER_ON, isLearned = false),
                RemoteButton("learned_light", "灯光", isLearned = true, rawPattern = listOf(9000, 4500, 560, 560))
            )
        )
        assertTrue(hybridAc.hasExportableFlipperIrSignals())
        assertFalse(hybridAc.isDynamicCatalogAcWithoutStaticSignals())
    }

    @Test
    fun homeEmptyStateImportWithTouchpadAndWidgetBindingsUsesUndoTransaction() {
        val touchpad = RemoteTouchpadPreferences.get(app)
        touchpad.replaceAll(emptySet())
        val vm = createFixture(emptyList())
        val repo = vm.homeBackup.allRemotes
        val repository = repositories.single()
        val tx = managers.single()
        val themePrefs = ThemePreferences(app)
        val acSignals = AcSignalStore(app)
        val commands = RemoteCommandExecutor.create(
            repository = repository,
            encoder = acSignals,
            transmitterManager = tx,
            invalidationScope = scope
        )
        val widgets = WidgetRuntime(
            app = app,
            applicationScope = scope,
            repository = repository,
            commands = commands,
            themePreferences = themePrefs,
            transmitterManager = tx,
            acSignals = acSignals
        )
        widgets.updateDebounceMs = 0L
        widgets.updateAllWidgets = {}
        val picker = DispatchingDocumentPicker()
        val tempDir = File(app.cacheDir, "home-touchpad-import-test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        ObservePortableBackupRestore(vm.homeBackup, repository, widgets)
                        RemoteListScreen(
                            viewModel = vm.home,
                            onRemoteClick = {},
                            onAddRemoteClick = {},
                            backupViewModel = vm.homeBackup
                        )
                    }
                }
            }
            compose.waitForIdle()

            // 1. Trigger import directly from Home empty state button -> MigrationImportDialog -> ObservePortableBackupRestore.
            val importedTv = RemoteProfile(
                id = "home_tp_tv",
                name = "首页客厅电视",
                category = DeviceCategory.TV,
                room = "客厅",
                buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
            )
            val fullBackup = RemoteBackup(
                remotes = listOf(importedTv),
                rooms = listOf("客厅"),
                preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(importedTv.id)),
                widgetBindings = listOf(
                    WidgetBindingSnapshot(
                        kind = "SINGLE",
                        remoteId = importedTv.id,
                        shortcuts = listOf(WidgetShortcutSnapshot(importedTv.id, "pwr")),
                        arrangement = "GRID"
                    )
                )
            )
            val fullFile = File(tempDir, "home-full.json").apply {
                writeText(RemoteBackupCodec.encode(fullBackup))
            }
            val fullUri = Uri.Builder()
                .scheme("content")
                .authority("org.qinyan.rimoat.test.home.backups")
                .appendPath(fullFile.name)
                .build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(fullUri) { fullFile.inputStream() }

            compose.onNodeWithText(app.getString(R.string.home_empty_action_restore_backup)).performClick()
            compose.waitForIdle()
            assertTrue(picker.launchedContract is ActivityResultContracts.OpenDocument)
            performAsyncAndWait(
                action = { picker.select(fullUri) },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value != null }
            )
            compose.onNodeWithText(app.getString(R.string.migration_import_title)).assertIsDisplayed()
            captureDialog("home_tp_import_dialog")

            performAsyncAndWait(
                action = { compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick() },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value == null }
            )
            compose.waitForIdle()

            assertEquals(listOf(importedTv.id), repo.value.map { it.id })
            assertEquals(setOf(importedTv.id), touchpad.enabledRemoteIds.value)
            val preview = runBlocking { repository.prepareUndoLastImport() } as BackupImportUndoPreview.Ready
            assertTrue(preview.canCommit)
            assertEquals(
                listOf(UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS),
                preview.restoredPreferenceFields
            )
            assertEquals(PortablePreferences(touchpadEnabledRemoteIds = emptySet()), preview.preferencesToRestore)
            compose.waitUntil(timeoutMillis = 10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                runBlocking {
                    widgets.store.suggestedInitialConfiguration(WidgetKind.SINGLE, setOf(importedTv.id))
                }?.remoteId == importedTv.id
            }
            compose.onNodeWithText(importedTv.name).assertIsDisplayed()
            captureRoot("home_tp_import_after")

            // Undo restores both the empty library and the empty touchpad set.
            runBlocking { repository.undoLastImport(expectedPreview = preview) }
            compose.waitForIdle()
            assertTrue(repo.value.isEmpty())
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(BackupImportUndoStatus.None, repository.undoImportStatus.value)

            // 2. KEEP conflict on Home keeps local touchpad OFF (no outside-transaction write).
            val localTv = importedTv.copy(id = "home_keep_tv", name = "首页保留电视")
            runBlocking { repository.saveRemote(localTv) }
            val conflictFile = File(tempDir, "home-conflict.json").apply {
                writeText(
                    RemoteBackupCodec.encode(
                        RemoteBackup(
                            remotes = listOf(localTv.copy(name = "导入冲突电视")),
                            preferences = PortablePreferences(touchpadEnabledRemoteIds = setOf(localTv.id))
                        )
                    )
                )
            }
            val conflictUri = Uri.Builder()
                .scheme("content")
                .authority("org.qinyan.rimoat.test.home.backups")
                .appendPath(conflictFile.name)
                .build()
            Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(conflictUri) { conflictFile.inputStream() }

            performAsyncAndWait(
                action = { vm.homeBackup.readImport(conflictUri) },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value != null }
            )
            performAsyncAndWait(
                action = { compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick() },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value == null }
            )
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(BackupImportUndoStatus.None, repository.undoImportStatus.value)

            // 3. COPY conflict on Home binds touchpad to the new copy UUID without polluting localTv.
            performAsyncAndWait(
                action = { vm.homeBackup.readImport(conflictUri) },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value != null }
            )
            compose.onNodeWithContentDescription(
                app.getString(R.string.migration_conflict_action, "导入冲突电视", app.getString(R.string.migration_keep))
            ).performClick()
            compose.onNodeWithText(app.getString(R.string.migration_copy)).performClick()
            performAsyncAndWait(
                action = { compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick() },
                done = { !vm.homeBackup.transferBusy.value && vm.homeBackup.pendingImport.value == null }
            )
            val copiedId = repository.remotes.value.single { it.id != localTv.id }.id
            assertEquals(setOf(copiedId), touchpad.enabledRemoteIds.value)
            assertFalse(localTv.id in touchpad.enabledRemoteIds.value)
            runBlocking { repository.undoLastImport() }
            assertEquals(emptySet<String>(), touchpad.enabledRemoteIds.value)
            assertEquals(listOf(localTv.id), repository.remotes.value.map { it.id })
        } finally {
            touchpad.replaceAll(emptySet())
            tempDir.deleteRecursively()
        }
    }

    private class DispatchingDocumentPicker : ActivityResultRegistryOwner {
        var launchedContract: ActivityResultContract<*, *>? = null
            private set
        private var pendingRequestCode: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launchedContract = contract
                pendingRequestCode = requestCode
            }
        }

        fun select(uri: Uri) {
            assertTrue(
                "ActivityResultRegistry failed to dispatch result",
                activityResultRegistry.dispatchResult(checkNotNull(pendingRequestCode), uri)
            )
        }
    }

    private class UnusedDocumentPicker : ActivityResultRegistryOwner {
        var launchedContract: ActivityResultContract<*, *>? = null
            private set

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                launchedContract = contract
            }
        }
    }
}
