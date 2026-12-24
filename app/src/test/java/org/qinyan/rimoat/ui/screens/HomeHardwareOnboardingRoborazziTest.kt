package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.AppNavHost
import org.qinyan.rimoat.MainEntryPoint
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.applicationGraph
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.ControllerTestUsbManagerShadow
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbPermissionController
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.components.HardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.LocalHardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.LocalThemePreferences
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = Application::class,
    shadows = [FakeConsumerIrManager::class, ControllerTestUsbManagerShadow::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeHardwareOnboardingRoborazziTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val learners = mutableListOf<IrLearnerManager>()
    private val repositories = mutableListOf<RemoteRepository>()
    private val koinGraphs = mutableListOf<org.koin.core.Koin>()

    private lateinit var shadowIr: FakeConsumerIrManager
    private lateinit var shadowUsb: ControllerTestUsbManagerShadow
    private lateinit var audioManager: AudioManager

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        shadowIr = Shadow.extract(consumerIr)
        shadowIr.hasEmitter = false

        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        shadowUsb = Shadow.extract(usbManager)
        shadowUsb.reset()

        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setOutputDevices(emptyList())
        app.getSharedPreferences("rimoat_transmitter", Context.MODE_PRIVATE).edit().clear().commit()
        cleanStorage()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
        shadowIr.hasEmitter = false
        shadowUsb.reset()
        shadowOf(audioManager).setOutputDevices(emptyList())
        learners.forEach { it.unregisterReceiver() }
        learners.clear()
        managers.forEach { it.release() }
        managers.clear()
        koinGraphs.forEach { koin ->
            runCatching { koin.get<IrTransmitterManager>().release() }
            runCatching { koin.get<IrLearnerManager>().unregisterReceiver() }
            runCatching { koin.get<RemoteRepository>().close() }
            runCatching { koin.close() }
        }
        koinGraphs.clear()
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
        app.filesDir.resolve("wizard-drafts").deleteRecursively()
    }

    private class FakeIrLearner(
        override val type: LearnerType,
        available: Boolean = true
    ) : IrLearner {
        private val _available = MutableStateFlow(available)
        override val isAvailable: StateFlow<Boolean> = _available
        override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
        fun setAvailable(value: Boolean) {
            _available.value = value
        }
        override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> =
            Result.success(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        override fun cancel() {}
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

    private fun createFixture(
        profiles: List<RemoteProfile> = emptyList(),
        builtInReceiver: () -> IrLearner? = { null }
    ): PageViewModelFixture {
        val repo = RemoteRepository(app, scope).also { repositories += it }
        runBlocking {
            repo.awaitLoaded()
            profiles.forEach { repo.saveRemote(it) }
        }
        val tx = IrTransmitterManager(app, scope).also { managers += it }
        val rx = IrLearnerManager(app, scope) { builtInReceiver() }.also { learners += it }
        return PageViewModelFixture(
            repository = repo,
            transmitterManager = tx,
            themePreferences = ThemePreferences(app),
            backupFiles = BackupFileStore(app),
            learnerManager = rx
        )
    }

    private fun assertTransmitHint(expected: Int? = null) {
        if (expected == null) {
            compose.onAllNodesWithTag("home_empty_transmit_hint").assertCountEquals(0)
        } else {
            compose.onNodeWithTag("home_empty_transmit_hint")
                .assert(hasText(app.getString(expected)))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            target.captureRoboImage(
                "src/test/screenshots/home_hardware_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun fakeHardwareMatrixCoversSixCapabilitiesReuseFlowsNoDuplicateRequestsAndHotPlug() {
        val dynamicReceiver = FakeIrLearner(LearnerType.HUAWEI_OEM, available = false)
        val vm = createFixture(builtInReceiver = { dynamicReceiver })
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
                        onLearnRemoteClick = {},
                        backupViewModel = vm.homeBackup
                    )
                }
            }
        }

        fun waitState(predicate: (HomeHardwareState) -> Boolean) {
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                predicate(vm.home.homeHardwareState.value)
            }
            compose.waitForIdle()
        }

        // 1. No hardware -> Clean empty state without hardware card; Match enabled, Learn disabled.
        waitState {
            it.transmit == HomeTransmitCapability.DemoNoHardware &&
                it.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
        compose.onAllNodesWithTag("home_empty_learn_hardware_hint").assertCountEquals(0)
        compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("home_empty_restore_backup_button").assertIsDisplayed().assertIsEnabled()
        assertTransmitHint(R.string.home_empty_connect_transmitter)
        capture("no_hardware_light")

        // 2. Built-in transmit only -> Ready(BUILT_IN) + DemoNoHardware -> Learn remains disabled.
        shadowIr.hasEmitter = true
        runBlocking { vm.home.transmitterManager.refreshHardware() }
        waitState {
            it.transmit == HomeTransmitCapability.Ready(TransmitterType.BUILT_IN) &&
                it.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        assertTransmitHint()
        capture("builtin_tx_only_light")

        // 3. Receive only -> Built-in receiver ready while no emitter is present -> Learn immediately enabled.
        shadowIr.hasEmitter = false
        dynamicReceiver.setAvailable(true)
        runBlocking { vm.home.transmitterManager.refreshHardware() }
        waitState {
            it.transmit == HomeTransmitCapability.DemoNoHardware &&
                it.receive == HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM)
        }
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled()
        assertTransmitHint(R.string.home_empty_connect_transmitter)
        capture("rx_only_light")
        dynamicReceiver.setAvailable(false)

        // 4. Ordinary headphones plugged in -> unconfirmed audio (Demo only); top-bar channel button opens sheet + warning dialog.
        val headset = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            .build()
        shadowOf(audioManager).setOutputDevices(listOf(headset))
        runBlocking { vm.home.transmitterManager.refreshHardware() }
        waitState {
            it.transmit == HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = false) &&
                it.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        assertTransmitHint()
        capture("ordinary_headphones_light")

        // Clicking top-bar channel status button opens existing TransmitterSelectionBottomSheet -> Audio confirmation dialog.
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        val audioRow = compose.onNode(
            hasText(app.getString(R.string.control_audio_ir)) and hasClickAction() and hasAnyAncestor(isDialog())
        )
        audioRow.performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.audio_ir_message)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.control_cancel)).performClick()
        compose.waitForIdle()
        assertFalse(vm.home.transmitterManager.audioTransmitter.isReady.value)
        compose.onNode(hasText(app.getString(R.string.control_done)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()

        // Unplugging headphones immediately refreshes back to No hardware.
        shadowOf(audioManager).setOutputDevices(emptyList())
        app.sendBroadcast(Intent(Intent.ACTION_HEADSET_PLUG).putExtra("state", 0))
        waitState { it.transmit == HomeTransmitCapability.DemoNoHardware }

        // 5. USB transceiver attached without permission -> no automatic duplicate request -> denied -> reauthorized -> both ready.
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = false
        app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
        waitState {
            it.transmit == HomeTransmitCapability.UsbPermissionRequired &&
                it.receive == HomeReceiveCapability.UsbPermissionRequired
        }
        assertEquals("Empty home screen itself must not auto-request USB permission", 0, shadowUsb.requested.size)
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()

        assertTransmitHint(R.string.home_empty_allow_usb)
        capture("permission_required_light")

        // Open existing channel sheet via top-bar channel button and authorize once; pending disables button.
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(
            hasText(app.getString(R.string.control_authorize_device)) and hasAnyAncestor(isDialog())
        ).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, shadowUsb.requested.size)
        compose.onNode(
            hasText(app.getString(R.string.control_waiting_permission)) and hasAnyAncestor(isDialog())
        ).assertIsNotEnabled()
        compose.onNode(hasText(app.getString(R.string.control_done)) and hasAnyAncestor(isDialog())).performClick()
        waitState {
            it.transmit == HomeTransmitCapability.WaitingUsbPermission &&
                it.receive == HomeReceiveCapability.WaitingUsbPermission
        }
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()

        assertTransmitHint()

        // System denies permission -> Permission denied state keeps Learn disabled.
        app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
        waitState {
            it.transmit == HomeTransmitCapability.UsbPermissionDenied &&
                it.receive == HomeReceiveCapability.UsbPermissionDenied
        }
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        assertTransmitHint(R.string.home_empty_allow_usb)
        capture("permission_denied_light")

        // 6. Reauthorize from top-bar channel sheet while built-in IR is ready, then grant via broadcast -> both ready!
        shadowIr.hasEmitter = true
        runBlocking { vm.home.transmitterManager.refreshHardware() }
        waitState {
            it.transmit == HomeTransmitCapability.Ready(TransmitterType.BUILT_IN) &&
                it.receive == HomeReceiveCapability.UsbPermissionDenied
        }
        assertTransmitHint()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(
            hasText(app.getString(R.string.control_reauthorize)) and hasAnyAncestor(isDialog())
        ).performScrollTo().performClick()
        assertEquals(2, shadowUsb.requested.size)
        compose.onNode(hasText(app.getString(R.string.control_done)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()

        // Grant permission via broadcast -> hot-plug immediately refreshes to Both transmit & receive ready!
        shadowUsb.permissions[tiqiaa.deviceName] = true
        app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
        waitState {
            it.transmit == HomeTransmitCapability.Ready(TransmitterType.USB_TIQIAA) &&
                it.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled()
        assertTransmitHint()
        capture("both_tx_rx_ready_light")
        assertEquals(2, shadowUsb.requested.size)
        assertEquals(0, clickSounds)
    }

    @Test
    fun checkingAndManualDemoStatesRenderAndTransitionSmoothly() {
        val stateFlow = androidx.compose.runtime.mutableStateOf(
            HomeHardwareState(
                transmit = HomeTransmitCapability.Checking,
                receive = HomeReceiveCapability.Checking
            )
        )
        var learnClicks = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas {
                    androidx.compose.material3.Surface(
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        color = org.qinyan.rimoat.ui.theme.ExpressiveSurface.canvas
                    ) {
                        HomeFirstUseEmptyState(
                            hardwareState = stateFlow.value,
                            wide = false,
                            actionsEnabled = true,
                            transferBusy = false,
                            onMatchRemote = {},
                            onLearnRemote = { learnClicks++ },
                            onRestoreBackup = {}
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
        compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        assertTransmitHint()
        capture("checking_light")

        compose.runOnIdle {
            stateFlow.value = HomeHardwareState(
                transmit = HomeTransmitCapability.DemoNoHardware,
                receive = HomeReceiveCapability.Checking
            )
        }
        assertTransmitHint(R.string.home_empty_connect_transmitter)

        // Selecting demo hides the previous transmitter hint, independently of the receiver.
        compose.runOnIdle {
            stateFlow.value = HomeHardwareState(
                transmit = HomeTransmitCapability.DemoSelected,
                receive = HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM)
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, learnClicks)
        assertTransmitHint()
        capture("demo_manual_with_rx_light")
    }

    @Test
    fun emptyLearnButtonIgnoresTouchesWhileBusyOrInactive() {
        val busy = androidx.compose.runtime.mutableStateOf(true)
        val active = androidx.compose.runtime.mutableStateOf(true)
        var explanations = 0
        var learnClicks = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                HomeFirstUseEmptyState(
                    hardwareState = HomeHardwareState(
                        HomeTransmitCapability.DemoNoHardware,
                        HomeReceiveCapability.DemoNoHardware
                    ),
                    wide = false,
                    actionsEnabled = active.value,
                    transferBusy = busy.value,
                    onMatchRemote = {},
                    onLearnRemote = { learnClicks++ },
                    onRestoreBackup = {},
                    onDisabledLearnTap = { explanations++ },
                    onShowDisabledLearnReason = {
                        explanations++
                        true
                    }
                )
            }
        }
        val learn = compose.onNodeWithTag("home_empty_learn_button")
        fun checkBlocked() {
            val node = learn.assertIsDisplayed().assertIsNotEnabled().fetchSemanticsNode()
            assertFalse(SemanticsActions.CustomActions in node.config)
            learn.performTouchInput { click() }
            compose.runOnIdle { assertEquals(0, explanations) }
        }
        checkBlocked()
        compose.runOnIdle {
            busy.value = false
            active.value = false
        }
        checkBlocked()
        compose.runOnIdle { active.value = true }
        learn.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, explanations)
            assertEquals(0, learnClicks)
        }
    }

    @Test
    fun existingRemotesEmptySearchFilterEmptyAndLoadFailureNeverEnterFirstUsePage() {
        val repo = RemoteRepository(app, scope).also { repositories += it }
        runBlocking {
            repo.awaitLoaded()
            repo.editRoom(null, "卧室")
            repo.saveRemote(RemoteProfile("corrupt_1", "客厅电视", category = DeviceCategory.TV))
        }
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        db.execSQL("UPDATE remotes SET panelLayoutJson = '{' WHERE id = 'corrupt_1'")
        runBlocking {
            assertTrue(repo.loadAllRemotes().isEmpty())
        }

        val tx = IrTransmitterManager(app, scope).also { managers += it }
        val rx = IrLearnerManager(app, scope).also { learners += it }
        val vm = PageViewModelFixture(repo, tx, ThemePreferences(app), BackupFileStore(app), learnerManager = rx)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitForIdle()

        // 1. Load failure with 0 readable remotes shows error state, NEVER first-use onboarding (even after snackbar clears).
        compose.onNodeWithTag("home_load_error_state").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.home_load_failed_title)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
        assertTransmitHint()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
        compose.mainClock.advanceTimeBy(10_000)
        compose.waitForIdle()
        compose.onNodeWithTag("home_load_error_state").assertIsDisplayed()
        compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
        assertTransmitHint()
        capture("load_failure_error_state")

        // 2. Repair database row and tap Retry -> transitions straight to existing remotes grid without first-use page.
        db.execSQL("UPDATE remotes SET panelLayoutJson = '{}' WHERE id = 'corrupt_1'")
        compose.onNodeWithTag("home_load_error_retry_button").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == 1
        }
        compose.waitForIdle()
        compose.onNodeWithText("客厅电视").assertIsDisplayed()
        compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
        assertTransmitHint()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)

        // 3. Filter empty (only TV exists -> AC absent from category menu; filter to empty room) -> shows filter-empty message, NOT first-use page.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(app.getString(R.string.screen_category_ac)).assertCountEquals(0)
        compose.onNodeWithTag("home_filter_parent_room").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("卧室").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_filter_empty)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
        assertTransmitHint()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)

        // 4. Empty search result -> shows search-empty message, NOT first-use page.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("不存在的设备XYZ")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.searchQuery.value == "不存在的设备XYZ" && vm.home.searchResults.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_search_empty)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
        assertTransmitHint()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
    }

    @Test
    fun threeEntryPointsBackAndImportSuccessNavigateThroughFullAppNavHost() {
        shadowIr.hasEmitter = true
        val koin = applicationGraph(app).also { koinGraphs += it }
        val entry = koin.get<MainEntryPoint>()
        runBlocking {
            entry.repository.awaitLoaded()
            entry.irDatabaseRepository.getCategories()
            entry.transmitterManager.refreshHardware()
            entry.learnerManager.scanUsbDevices()
        }

        val backupFile = File(app.cacheDir, "home-onboarding-backup.json")
        val importedRemote = RemoteProfile(
            id = "imported_living_tv",
            name = "客厅索尼电视",
            brand = "索尼",
            room = "客厅",
            category = DeviceCategory.TV,
            buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560, 560)))
        )
        backupFile.writeText(
            RemoteBackupCodec.encode(RemoteBackup(remotes = listOf(importedRemote), rooms = listOf("客厅")))
        )
        val inputUri = Uri.Builder()
            .scheme("content")
            .authority("org.qinyan.rimoat.test.homebackup")
            .appendPath(backupFile.name)
            .build()
        shadowOf(app.contentResolver).registerInputStreamSupplier(inputUri) { backupFile.inputStream() }
        val picker = TestDocumentPicker()
        val volumeDispatcher = HardwareVolumeKeyDispatcher()

        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides picker,
                    LocalHardwareVolumeKeyDispatcher provides volumeDispatcher,
                    LocalThemePreferences provides entry.themePreferences
                ) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        AppNavHost(
                            entry = entry,
                            widgetDestination = null,
                            onWidgetDestinationConsumed = {}
                        )
                    }
                }
            }

            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_first_use_empty").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            // Entry 1: Match remote -> navigates to category selection -> top-bar Back returns to first-use empty home.
            compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().performClick()
            compose.waitUntil(15_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_category_tv)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_first_use_empty").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            // Entry 2: Learn remote is disabled without receiving hardware, then immediately enabled when USB receiver is attached & authorized.
            compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
            compose.onAllNodesWithTag("home_empty_learn_hardware_hint").assertCountEquals(0)

            val tiqiaa = fakeTiqiaaDevice()
            shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
            shadowUsb.permissions[tiqiaa.deviceName] = true
            app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                entry.learnerManager.learnerType.value == LearnerType.USB_TIQIAA
            }
            compose.waitForIdle()

            compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.screen_category_tv)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_first_use_empty").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            shadowUsb.devices.clear()
            shadowUsb.permissions.clear()
            app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).setPackage(app.packageName))
            compose.waitForIdle()

            // Entry 3: Restore backup -> cancel returns cleanly to first-use empty home; confirm populates grid & navigates.
            compose.onNodeWithTag("home_empty_restore_backup_button").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertTrue(picker.launchedContract is ActivityResultContracts.OpenDocument)
            compose.runOnIdle { picker.select(inputUri) }
            compose.waitUntil(10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.migration_import_title)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(importedRemote.name).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_first_use_empty").assertIsDisplayed()

            // Re-open Restore backup and commit import.
            compose.onNodeWithTag("home_empty_restore_backup_button").performClick()
            compose.waitForIdle()
            compose.runOnIdle { picker.select(inputUri) }
            compose.waitUntil(10_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithText(app.getString(R.string.migration_import_confirm)).fetchSemanticsNodes().isNotEmpty()
            }
            val importFinishedText = app.resources.getQuantityString(R.plurals.msg_import_finished, 1, 1)
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithText(app.getString(R.string.migration_import_confirm)).performClick()
                runBlocking {
                    withTimeout(15_000) {
                        while (entry.repository.remotes.value.size != 1 || "客厅" !in entry.repository.rooms.value) {
                            Shadows.shadowOf(Looper.getMainLooper()).idle()
                            delay(10)
                        }
                        // Wait for BackupViewModel to finish closing the dialog and emitting completion
                        // while advancing Compose frames manually so LinearWavyProgressIndicator never hangs.
                        while (
                            compose.onAllNodesWithText(app.getString(R.string.migration_import_confirm))
                                .fetchSemanticsNodes().isNotEmpty() ||
                            compose.onAllNodesWithText(importFinishedText, substring = true)
                                .fetchSemanticsNodes().isEmpty()
                        ) {
                            compose.mainClock.advanceTimeBy(100)
                            Shadows.shadowOf(Looper.getMainLooper()).idle()
                            delay(10)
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
            compose.onNodeWithText(importFinishedText, substring = true).assertIsDisplayed()
            assertTrue(
                "Expected imported remote card after backup restore",
                compose.onAllNodesWithTag("home_remote_card_${importedRemote.id}").fetchSemanticsNodes().isNotEmpty()
            )
            // Dismiss transient import snackbar duration so populated home screenshot is deterministic.
            compose.mainClock.advanceTimeUntil(10_000) {
                compose.onAllNodesWithText(importFinishedText, substring = true).fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()

            compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
            assertTransmitHint()
            compose.onNodeWithTag("home_floating_toolbar").assertIsDisplayed()
            compose.onNodeWithTag("home_fab_toggle").assertIsDisplayed()
            capture("after_backup_import_populated")

            // Tapping the imported remote card navigates to RemoteControlScreen; Back returns to populated home.
            compose.onNodeWithTag("home_remote_card_${importedRemote.id}").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithContentDescription(app.getString(R.string.control_power))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                compose.onAllNodesWithTag("home_remote_card_${importedRemote.id}").fetchSemanticsNodes().isNotEmpty()
            }
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            compose.onAllNodesWithTag("home_first_use_empty").assertCountEquals(0)
            assertTransmitHint()
        } finally {
            backupFile.delete()
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h740dp-port-mdpi")
    fun narrow320LargeFont200AndTalkBackReadingOrderAreAccessible() {
        RuntimeEnvironment.setFontScale(2f)
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = false

        val vm = createFixture()
        // Include the permission hint in the reading order.
        vm.home.transmitterManager.requestUsbPermission(tiqiaa.deviceName)
        app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))

        var actualFontScale = 0f
        compose.setContent {
            actualFontScale = LocalDensity.current.fontScale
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
            vm.home.homeHardwareState.value.transmit == HomeTransmitCapability.UsbPermissionDenied &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.UsbPermissionDenied
        }
        compose.waitForIdle()
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        assertEquals(2f, actualFontScale, 0f)
        assertTransmitHint(R.string.home_empty_allow_usb)
        capture("narrow_320_en_200_top")

        // Verify semantics properties: heading and logical top-to-bottom reading order.
        val headingText = app.getString(R.string.screen_no_saved_remotes)
        val headingNode = compose.onNodeWithText(headingText)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .fetchSemanticsNode()
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)

        // Verify TalkBack reading order inside the empty state:
        // Heading -> permission hint -> Match -> Learn -> Restore.
        val rootChildrenOrder = collectSemanticsOrder(compose.onNodeWithTag("home_first_use_empty").fetchSemanticsNode())
        val expectedTagsOrTexts = listOf(
            headingText,
            "home_empty_transmit_hint",
            "home_empty_match_button",
            "home_empty_learn_button",
            "home_empty_restore_backup_button"
        )
        val indices = expectedTagsOrTexts.map { marker ->
            rootChildrenOrder.indexOfFirst { entry -> entry == marker }
        }
        assertTrue(
            "Expected all empty-state landmarks in semantics tree, got indices=$indices from $rootChildrenOrder",
            indices.all { it >= 0 }
        )
        assertEquals("TalkBack reading order must be strictly monotonic", indices.sorted(), indices)

        // Scroll to bottom action buttons and verify >= 48dp touch targets and >= 8dp vertical spacing at 320dp + 200%.
        val minTouchPx = with(compose.density) { 48.dp.toPx() }
        val minGapPx = with(compose.density) { 8.dp.toPx() } - 1f
        // Scroll to the bottom once so Match, Learn, and Restore share the same scroll offset when comparing bounds.
        compose.onNodeWithTag("home_empty_restore_backup_button").performScrollTo()
        compose.waitForIdle()
        val matchBounds = compose.onNodeWithTag("home_empty_match_button")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val learnBounds = compose.onNodeWithTag("home_empty_learn_button")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val restoreBounds = compose.onNodeWithTag("home_empty_restore_backup_button")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertTrue(headingNode.boundsInRoot.bottom <= matchBounds.top)
        assertTrue(matchBounds.height >= minTouchPx)
        assertTrue(learnBounds.height >= minTouchPx)
        assertTrue(restoreBounds.height >= minTouchPx)
        assertTrue("Match and Learn must stack at 320dp + 200%", learnBounds.top - matchBounds.bottom >= minGapPx)
        assertTrue("Restore must sit >= 8dp below Learn", restoreBounds.top - learnBounds.bottom >= minGapPx)
        capture("narrow_320_en_200_actions")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeTwoColumnPreservesLogicalTraversalOrderAndAllEntriesVisible() {
        shadowIr.hasEmitter = true
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = true
        val vm = createFixture()

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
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
            vm.home.homeHardwareState.value.transmit == HomeTransmitCapability.Ready(TransmitterType.USB_TIQIAA) &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        compose.waitForIdle()

        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
        compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("home_empty_restore_backup_button").assertIsDisplayed().assertIsEnabled()

        // Verify traversalIndex order in wide layout orders Heading (0f) -> Actions (1f).
        val orderedMarkers = collectSemanticsOrder(compose.onNodeWithTag("home_first_use_empty").fetchSemanticsNode())
        val expected = listOf(
            app.getString(R.string.screen_no_saved_remotes),
            "home_empty_match_button",
            "home_empty_learn_button",
            "home_empty_restore_backup_button"
        )
        val indices = expected.map { orderedMarkers.indexOf(it) }
        assertTrue("Expected all landscape markers present: $indices in $orderedMarkers", indices.all { it >= 0 })
        assertEquals(indices.sorted(), indices)
        assertTransmitHint()
        capture("landscape_amoled_both_ready")
    }

    @Test
    fun disabledEmptyLearnButtonShowsReasonOnFirstTapAndAccessibilityAction() {
        val vm = createFixture()
        var learnClicks = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = { learnClicks++ },
                    backupViewModel = vm.homeBackup
                )
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.isRepositoryLoaded.value &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.waitForIdle()

        val reasonActionLabel = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonActionLabel } == true
        }
        val noReceiverMsg = app.getString(R.string.home_learn_unavailable_no_receiver)
        val usbPermMsg = app.getString(R.string.home_learn_unavailable_usb_permission_required)

        // The first physical tap explains the restriction without navigating.
        val learnButton = compose.onNodeWithTag("home_empty_learn_button")
        learnButton.assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction)
        learnButton.performTouchInput { click() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(0, learnClicks)
        compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
        capture("empty_learn_no_receiver_hint")

        // More taps while visible must leave no message queued after dismissal.
        repeat(3) { learnButton.performTouchInput { click() } }
        compose.waitForIdle()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(1)
        compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)

        // 2. Attach USB receiver without permission -> TalkBack custom action reports USB permission reason in one action.
        val tiqiaa = fakeTiqiaaDevice()
        shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
        shadowUsb.permissions[tiqiaa.deviceName] = false
        app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.homeHardwareState.value.receive == HomeReceiveCapability.UsbPermissionRequired
        }
        compose.waitForIdle()

        val learnNode = learnButton.assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction).fetchSemanticsNode()
        val reasonAction = learnNode.config[SemanticsActions.CustomActions].first { it.label == reasonActionLabel }
        compose.runOnIdle { assertTrue(reasonAction.action()) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(usbPermMsg).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(0, learnClicks)
        compose.onNodeWithText(usbPermMsg).assertIsDisplayed()
        capture("empty_learn_usb_permission_hint")

        // 3. Grant USB permission -> button enables, clears disabled custom action, and navigates on click.
        shadowUsb.permissions[tiqiaa.deviceName] = true
        app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.homeHardwareState.value.receive is HomeReceiveCapability.Ready
        }
        compose.waitForIdle()
        compose.onAllNodesWithText(usbPermMsg).assertCountEquals(0)
        assertTrue(shadowUsb.requested.isEmpty())
        compose.runOnIdle { assertFalse(reasonAction.action()) }
        learnButton.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        assertEquals(1, learnClicks)
    }

    private fun collectSemanticsOrder(node: SemanticsNode): List<String> {
        val result = mutableListOf<String>()
        fun visit(current: SemanticsNode) {
            if (SemanticsProperties.TestTag in current.config) {
                result += current.config[SemanticsProperties.TestTag]
            }
            if (SemanticsProperties.Text in current.config) {
                current.config[SemanticsProperties.Text].forEach { annotated -> result += annotated.text }
            }
            val sortedChildren = current.children.sortedWith(
                compareBy<SemanticsNode> {
                    if (SemanticsProperties.TraversalIndex in it.config) {
                        it.config[SemanticsProperties.TraversalIndex]
                    } else {
                        0f
                    }
                }.thenBy { it.positionInRoot.y }
                    .thenBy { it.positionInRoot.x }
            )
            sortedChildren.forEach(::visit)
        }
        visit(node)
        return result
    }

    private class TestDocumentPicker : ActivityResultRegistryOwner {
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
}
