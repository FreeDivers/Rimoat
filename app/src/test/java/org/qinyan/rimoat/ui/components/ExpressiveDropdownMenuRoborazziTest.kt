package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.serial.SerialDeviceOption
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.motion.MotionPopup
import org.qinyan.rimoat.ui.screens.SettingsScreen
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ExpressiveDropdownMenuRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    private var expanded by mutableStateOf(false)
    private var selectedIndex by mutableIntStateOf(0)
    private var selections = 0
    private var clickSounds = 0
    private lateinit var popupView: View
    private val app get() = RuntimeEnvironment.getApplication()
    private val menuTitle get() = app.getString(R.string.settings_color_mode)
    private val lightLabel get() = app.getString(R.string.color_mode_light)

    private fun openMenu() {
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(contentAlignment = Alignment.Center) {
                            Box {
                                Button(onClick = { expanded = true }) { Text(menuTitle) }
                                val options = listOf(
                                    R.string.color_mode_system,
                                    R.string.color_mode_light,
                                    R.string.color_mode_dark
                                )
                                ExpressiveDropdownMenu(
                                    expanded = expanded,
                                    onDismissRequest = { expanded = false },
                                    selectable = true
                                ) {
                                    val view = LocalView.current
                                    SideEffect { popupView = view }
                                    options.forEachIndexed { index, label ->
                                        ExpressiveSelectableMenuItem(
                                            selected = selectedIndex == index,
                                            onClick = {
                                                selections++
                                                selectedIndex = index
                                                expanded = false
                                            },
                                            text = { Text(app.getString(label)) },
                                            index = index,
                                            count = options.size
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithText(menuTitle).performClick()
        composeRule.onNode(isPopup()).assertIsDisplayed()
        composeRule.mainClock.autoAdvance = false
    }

    private fun assertClosing() {
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.onNode(isPopup()).assertExists()
    }

    private fun finishClosing() {
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertDoesNotExist()
        composeRule.onNodeWithText(menuTitle).assertIsDisplayed()
        composeRule.mainClock.autoAdvance = false
    }

    @Test
    fun selectingOptionAnimatesPopupExitAndSilencesClickSound() {
        openMenu()
        val popupWindow = popupView.parent as View
        val initialPosition = IntArray(2).also { popupWindow.getLocationOnScreen(it) }
        popupWindow.captureRoboImage(
            "src/test/screenshots/expressive_dropdown_exit_open.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.onNodeWithText(lightLabel).performTouchInput { click() }
        assertClosing()
        composeRule.onNodeWithText(lightLabel).assertIsSelected().assertIsNotEnabled()
        composeRule.runOnIdle {
            assertEquals(1, selections)
            assertEquals(0, clickSounds)
            val closingPosition = IntArray(2).also { popupWindow.getLocationOnScreen(it) }
            assertEquals(initialPosition.toList(), closingPosition.toList())
        }
        popupWindow.captureRoboImage(
            "src/test/screenshots/expressive_dropdown_exit_closing.webp",
            roborazziOptions = screenshotOptions
        )

        finishClosing()
        composeRule.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_dropdown_exit_closed.webp",
            roborazziOptions = screenshotOptions
        )
    }

    @Test
    fun outsideTapAnimatesDismissal() {
        openMenu()
        composeRule.runOnUiThread {
            val event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_OUTSIDE, -1f, -1f, 0)
            try {
                (popupView.parent as View).dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        assertClosing()
        finishClosing()
        assertEquals(0, selections)
    }

    @Test
    fun backKeyAnimatesDismissal() {
        openMenu()
        composeRule.runOnUiThread {
            val window = popupView.parent as View
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        assertClosing()
        finishClosing()
        assertEquals(0, selections)
    }

    @Test
    fun reopeningDuringExitRestoresPopupAndAcceptsSelection() {
        openMenu()
        composeRule.runOnUiThread { expanded = false }
        assertClosing()
        composeRule.runOnUiThread { expanded = true }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertIsDisplayed()

        composeRule.onNodeWithText(lightLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertDoesNotExist()
        assertEquals(1, selections)

        composeRule.onNodeWithText(menuTitle).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(lightLabel).assertIsSelected().assertIsDisplayed()
    }

    @Test
    fun segmentedMenuItemShapeMatchesGroupConcentricCorners() {
        val density = Density(1f)
        val size = Size(200f, 48f)

        val trailingSingle = segmentedMenuItemShape(
            index = 0,
            count = 1,
            groupPosition = MenuGroupPosition(isFirstGroup = false, isLastGroup = true)
        )
        assertEquals(4f, trailingSingle.topStart.toPx(size, density))
        assertEquals(4f, trailingSingle.topEnd.toPx(size, density))
        assertEquals(12f, trailingSingle.bottomStart.toPx(size, density))
        assertEquals(12f, trailingSingle.bottomEnd.toPx(size, density))

        val leadingLast = segmentedMenuItemShape(
            index = 2,
            count = 3,
            groupPosition = MenuGroupPosition(isFirstGroup = true, isLastGroup = false)
        )
        assertEquals(4f, leadingLast.topStart.toPx(size, density))
        assertEquals(4f, leadingLast.bottomStart.toPx(size, density))

        val leadingFirst = segmentedMenuItemShape(
            index = 0,
            count = 3,
            groupPosition = MenuGroupPosition(isFirstGroup = true, isLastGroup = false)
        )
        assertEquals(12f, leadingFirst.topStart.toPx(size, density))
        assertEquals(4f, leadingFirst.bottomStart.toPx(size, density))

        val standaloneSingle = segmentedMenuItemShape(
            index = 0,
            count = 1,
            groupPosition = MenuGroupPosition(isFirstGroup = true, isLastGroup = true)
        )
        assertEquals(12f, standaloneSingle.topStart.toPx(size, density))
        assertEquals(12f, standaloneSingle.bottomStart.toPx(size, density))
    }

    @Test
    fun segmentedActionMenuRendersTwoExpressiveGroups() {
        var open by mutableStateOf(false)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) {
                        Box {
                            Button(onClick = { open = true }) { Text("Actions") }
                            ExpressiveDropdownMenuPopup(
                                expanded = open,
                                onDismissRequest = { open = false }
                            ) {
                                ExpressiveDropdownMenuGroup(index = 0, count = 2) {
                                    ExpressiveMenuItem(
                                        onClick = { open = false },
                                        text = { Text(app.getString(R.string.screen_favorite)) },
                                        index = 0,
                                        count = 3,
                                        leadingIcon = { Icon(Icons.Rounded.Star, null) }
                                    )
                                    ExpressiveMenuItem(
                                        onClick = { open = false },
                                        text = { Text(app.getString(R.string.screen_edit_details)) },
                                        index = 1,
                                        count = 3,
                                        leadingIcon = { Icon(Icons.Rounded.Edit, null) }
                                    )
                                    ExpressiveMenuItem(
                                        onClick = { open = false },
                                        text = { Text(app.getString(R.string.screen_export_remote)) },
                                        index = 2,
                                        count = 3,
                                        leadingIcon = { Icon(Icons.Rounded.Upload, null) }
                                    )
                                }
                                ExpressiveDropdownMenuGroup(index = 1, count = 2) {
                                    ExpressiveMenuItem(
                                        onClick = { open = false },
                                        text = { Text(app.getString(R.string.screen_trash_remote)) },
                                        index = 0,
                                        count = 1,
                                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithText("Actions").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertIsDisplayed().captureRoboImage(
            filePath = "src/test/screenshots/expressive_dropdown_segmented.webp",
            roborazziOptions = screenshotOptions
        )

        val trashLabel = app.getString(R.string.screen_trash_remote)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNode(hasText(trashLabel) and hasAnyAncestor(isPopup())).performTouchInput {
            down(center)
        }
        composeRule.mainClock.advanceTimeBy(120)
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertIsDisplayed().captureRoboImage(
            filePath = "src/test/screenshots/expressive_dropdown_segmented_pressed.webp",
            roborazziOptions = screenshotOptions
        )
        composeRule.onNode(hasText(trashLabel) and hasAnyAncestor(isPopup())).performTouchInput {
            cancel()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    @Test
    fun settingsDropdownUsesExpressiveMenuAndUpdatesSelection() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        themePreferences.setColorMode(AppColorMode.SYSTEM)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(viewModel = viewModel.settings, onBack = {}, backupViewModel = viewModel.backup)
                }
            }

            val colorModeTitle = app.getString(R.string.settings_color_mode)
            val systemLabel = app.getString(R.string.color_mode_system)
            val lightLabel = app.getString(R.string.color_mode_light)
            val darkLabel = app.getString(R.string.color_mode_dark)

            composeRule.onNodeWithText(colorModeTitle).assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            val popupNode = composeRule.onNode(isPopup())
            popupNode.assertIsDisplayed()
            popupNode.captureRoboImage(
                filePath = "src/test/screenshots/expressive_dropdown_before.webp",
                roborazziOptions = screenshotOptions
            )

            val systemOption = composeRule.onNode(hasText(systemLabel) and hasAnyAncestor(isPopup()))
            val lightOption = composeRule.onNode(hasText(lightLabel) and hasAnyAncestor(isPopup()))
            val darkOption = composeRule.onNode(hasText(darkLabel) and hasAnyAncestor(isPopup()))

            systemOption.assertIsSelected()
            lightOption.assertIsNotSelected()
            darkOption.assertIsNotSelected()

            composeRule.mainClock.autoAdvance = false
            darkOption.performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(80)
            composeRule.onNode(isPopup()).assertExists().captureRoboImage(
                filePath = "src/test/screenshots/expressive_dropdown_settings_closing.webp",
                roborazziOptions = screenshotOptions
            )
            assertEquals(AppColorMode.SYSTEM, themePreferences.colorMode.value)
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onNode(isPopup()).assertDoesNotExist()
            assertEquals(AppColorMode.DARK, themePreferences.colorMode.value)
            composeRule.onRoot().captureRoboImage(
                filePath = "src/test/screenshots/expressive_dropdown_settings_closed.webp",
                roborazziOptions = screenshotOptions
            )

            composeRule.onNodeWithText(colorModeTitle).performClick()
            composeRule.waitForIdle()

            val reopenedDarkOption = composeRule.onNode(hasText(darkLabel) and hasAnyAncestor(isPopup()))
            reopenedDarkOption.assertIsSelected()
            composeRule.onNode(hasText(systemLabel) and hasAnyAncestor(isPopup())).assertIsNotSelected()

            composeRule.onNode(isPopup()).captureRoboImage(
                filePath = "src/test/screenshots/expressive_dropdown_after.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun anchoredMenuExpandsAndCollapsesSmoothlyWithoutClickSound() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        var anchoredOpen by mutableStateOf(false)
        var anchoredSelections = 0
        var anchoredClickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                anchoredClickSounds++
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(contentAlignment = Alignment.Center) {
                            Box {
                                Button(onClick = { anchoredOpen = true }) { Text("Anchored") }
                                ExpressiveAnchoredDropdownMenu(expanded = anchoredOpen) {
                                    ExpressiveMenuItem(
                                        onClick = {
                                            anchoredSelections++
                                            anchoredOpen = false
                                        },
                                        text = { Text("Item A") },
                                        index = 0,
                                        count = 2
                                    )
                                    ExpressiveMenuItem(
                                        onClick = { anchoredOpen = false },
                                        text = { Text("Item B") },
                                        index = 1,
                                        count = 2
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithText("Anchored").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Item A").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/screenshots/expressive_anchored_menu_open.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Item A").performTouchInput { click() }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(80)
        composeRule.waitForIdle()
        assertEquals(1, anchoredSelections)
        assertEquals(0, anchoredClickSounds)
        composeRule.onNodeWithText("Item A").assertExists().assertIsNotEnabled()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Item A").assertDoesNotExist()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/screenshots/expressive_anchored_menu_closed.webp",
            roborazziOptions = screenshotOptions
        )
    }

    @Test
    fun menuSurfaceTokensStepAboveCardsAndDialogsAcrossThemes() {
        var lightPageMenu = Color.Unspecified
        var lightDialogMenu = Color.Unspecified
        var lightExpected = Color.Unspecified
        var darkPageMenu = Color.Unspecified
        var darkPageCard = Color.Unspecified
        var darkSheetMenu = Color.Unspecified
        var darkDialogMenu = Color.Unspecified
        var darkExpectedPage = Color.Unspecified
        var darkExpectedDialog = Color.Unspecified
        var amoledPageMenu = Color.Unspecified
        var amoledPageCard = Color.Unspecified
        var amoledCanvas = Color.Unspecified
        var selectableUnselected = Color.Unspecified
        var selectableDisabled = Color.Unspecified
        var selectableSelected = Color.Unspecified
        var selectableSelectedText = Color.Unspecified
        var expectedPrimaryContainer = Color.Unspecified
        var expectedOnPrimaryContainer = Color.Unspecified

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                lightExpected = MaterialTheme.colorScheme.surfaceContainerLowest
                ProvideExpressiveCanvas {
                    lightPageMenu = ExpressiveSurface.menu
                }
                CompositionLocalProvider(LocalExpressiveDialogSurface provides true) {
                    lightDialogMenu = ExpressiveSurface.menu
                }
            }
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = false) {
                val scheme = MaterialTheme.colorScheme
                darkExpectedPage = scheme.surfaceContainerHigh
                darkExpectedDialog = scheme.surfaceContainerHighest
                expectedPrimaryContainer = scheme.primaryContainer
                expectedOnPrimaryContainer = scheme.onPrimaryContainer
                ProvideExpressiveCanvas {
                    darkPageCard = ExpressiveSurface.card
                    darkPageMenu = ExpressiveSurface.menu
                }
                ProvideExpressiveSheetSurface {
                    darkSheetMenu = ExpressiveSurface.menu
                }
                CompositionLocalProvider(LocalExpressiveDialogSurface provides true) {
                    darkDialogMenu = ExpressiveSurface.menu
                }
                val itemColors = expressiveSelectableMenuItemColors()
                selectableUnselected = itemColors.containerColor
                selectableDisabled = itemColors.disabledContainerColor
                selectableSelected = itemColors.selectedContainerColor
                selectableSelectedText = itemColors.selectedTextColor
            }
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                ProvideExpressiveCanvas {
                    amoledCanvas = ExpressiveSurface.canvas
                    amoledPageCard = ExpressiveSurface.card
                    amoledPageMenu = ExpressiveSurface.menu
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(lightExpected, lightPageMenu)
        assertEquals(lightExpected, lightDialogMenu)
        assertEquals(darkExpectedPage, darkPageMenu)
        assertEquals(darkExpectedPage, darkSheetMenu)
        assertNotEquals(darkPageCard, darkPageMenu)
        assertEquals(darkExpectedDialog, darkDialogMenu)
        assertNotEquals(darkExpectedPage, darkDialogMenu)
        assertEquals(Color.Black, amoledCanvas)
        assertEquals(darkExpectedPage, amoledPageMenu)
        assertNotEquals(amoledPageCard, amoledPageMenu)
        assertEquals(Color.Transparent, selectableUnselected)
        assertEquals(Color.Transparent, selectableDisabled)
        assertEquals(expectedPrimaryContainer, selectableSelected)
        assertEquals(expectedOnPrimaryContainer, selectableSelectedText)
    }

    @Test
    fun darkSettingsDropdownSeparatesFromCardsAndUpdatesSelection() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        themePreferences.setColorMode(AppColorMode.SYSTEM)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = false) {
                    SettingsScreen(viewModel = viewModel.settings, onBack = {}, backupViewModel = viewModel.backup)
                }
            }

            val colorModeTitle = app.getString(R.string.settings_color_mode)
            val systemLabel = app.getString(R.string.color_mode_system)
            val darkLabel = app.getString(R.string.color_mode_dark)

            composeRule.onNodeWithText(colorModeTitle).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            composeRule.onNode(isPopup()).assertIsDisplayed()
            composeRule.onNode(hasText(systemLabel) and hasAnyAncestor(isPopup())).assertIsSelected()
            captureScreenRoboImage(
                filePath = "src/test/screenshots/expressive_dropdown_settings_dark_open.webp",
                roborazziOptions = screenshotOptions
            )

            composeRule.onNode(hasText(darkLabel) and hasAnyAncestor(isPopup())).performClick()
            composeRule.waitForIdle()
            composeRule.onNode(isPopup()).assertDoesNotExist()
            assertEquals(AppColorMode.DARK, themePreferences.colorMode.value)
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun darkDialogDropdownStepsAboveDialogSurfaceAndUpdatesDevice() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val devices = listOf(
            SerialDeviceOption(
                deviceName = "/dev/bus/usb/001/002",
                label = "CH340 USB Serial",
                vendorId = 0x1A86,
                productId = 0x7523,
                portCount = 1,
                granted = true,
                serialNumber = "A1",
                connectionId = "conn-1"
            ),
            SerialDeviceOption(
                deviceName = "/dev/bus/usb/001/003",
                label = "CP2102 IR Adapter",
                vendorId = 0x10C4,
                productId = 0xEA60,
                portCount = 1,
                granted = true,
                serialNumber = "B2",
                connectionId = "conn-2"
            )
        )
        val saved = SerialIrSettings(
            module = SerialIrModule.YS_IRTM,
            vendorId = 0x1A86,
            productId = 0x7523
        )

        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = false) {
                SerialIrSettingsForm(
                    saved = saved,
                    devices = devices,
                    onRequestPermission = {},
                    onSave = { _, _ -> Result.success(Unit) },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertIsDisplayed()

        val selectLabel = app.getString(R.string.control_keep_serial)
        composeRule.onNode(hasText(selectLabel) and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        composeRule.onNode(isPopup()).assertIsDisplayed()
        composeRule.onNode(hasText("CH340 USB Serial") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        composeRule.onNode(hasText("CP2102 IR Adapter") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        captureScreenRoboImage(
            filePath = "src/test/screenshots/expressive_dropdown_dialog_dark_open.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.onNode(hasText("CP2102 IR Adapter") and hasAnyAncestor(isPopup())).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertDoesNotExist()
        composeRule.onNode(hasText("CP2102 IR Adapter") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test
    fun motionHostsAutomaticallySilenceWindowClickSoundsWithoutCallerBoilerplate() {
        var alertOpen by mutableStateOf(false)
        var basicOpen by mutableStateOf(false)
        var popupOpen by mutableStateOf(false)
        var menuOpen by mutableStateOf(false)
        var alertView: View? = null
        var basicView: View? = null
        var popupHostView: View? = null
        var menuHostView: View? = null

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(contentAlignment = Alignment.Center) {
                        Button(onClick = { alertOpen = true }) { Text("OpenAlert") }
                        if (alertOpen) {
                            MotionAlertDialog(
                                onDismissRequest = { alertOpen = false },
                                title = { Text("Alert") },
                                text = {
                                    val view = LocalView.current
                                    SideEffect { alertView = view }
                                    Text("Body")
                                },
                                confirmButton = { Button(onClick = { alertOpen = false }) { Text("OK") } }
                            )
                        }
                        if (basicOpen) {
                            MotionBasicAlertDialog(onDismissRequest = { basicOpen = false }) {
                                val view = LocalView.current
                                SideEffect { basicView = view }
                                Text("Basic")
                            }
                        }
                        MotionPopup(value = if (popupOpen) "Popup" else null) {
                            val view = LocalView.current
                            SideEffect { popupHostView = view }
                            Text(it)
                        }
                        ExpressiveDropdownMenuPopup(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false }
                        ) {
                            val view = LocalView.current
                            SideEffect { menuHostView = view }
                            ExpressiveMenuItem(
                                onClick = { menuOpen = false },
                                text = { Text("Option") },
                                index = 0,
                                count = 1
                            )
                        }
                    }
                }
            }
        }

        composeRule.runOnIdle { alertOpen = true }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(alertView).isSoundEffectsEnabled)
        composeRule.runOnIdle { alertOpen = false; basicOpen = true }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(basicView).isSoundEffectsEnabled)
        composeRule.runOnIdle { basicOpen = false; popupOpen = true }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(popupHostView).isSoundEffectsEnabled)
        composeRule.runOnIdle { popupOpen = false; menuOpen = true }
        composeRule.waitForIdle()
        assertFalse(checkNotNull(menuHostView).isSoundEffectsEnabled)
    }

    @Test
    fun silenceWindowClickSoundsIsRefCountedAndOrderIndependent() {
        var hostMounted by mutableStateOf(true)
        var extraMounted by mutableStateOf(false)
        var targetView: View? = null
        composeRule.setContent {
            if (hostMounted) {
                targetView = LocalView.current
                SilenceWindowClickSounds()
            }
            if (extraMounted) {
                SilenceWindowClickSounds()
            }
        }

        composeRule.waitForIdle()
        val view = checkNotNull(targetView)
        assertFalse(view.isSoundEffectsEnabled)

        composeRule.runOnIdle { extraMounted = true }
        composeRule.waitForIdle()
        assertFalse(view.isSoundEffectsEnabled)

        // Disposing the original caller while another silence guard remains active keeps sound muted.
        composeRule.runOnIdle { hostMounted = false }
        composeRule.waitForIdle()
        assertFalse(view.isSoundEffectsEnabled)

        composeRule.runOnIdle { extraMounted = false }
        composeRule.waitForIdle()
        assertTrue(view.isSoundEffectsEnabled)
    }
}
