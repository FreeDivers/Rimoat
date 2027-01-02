package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.components.DpadDirection
import org.qinyan.rimoat.ui.components.groupedApplianceButtons
import org.qinyan.rimoat.ui.components.lightApplianceButtons
import org.qinyan.rimoat.ui.components.mediaApplianceButtons
import org.qinyan.rimoat.ui.components.projectorApplianceButtons
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.components.tvStandardButtons
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class PartialDpadProjectorRoborazziTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val screenshotErrors = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun initStrings() {
        AppStrings.initialize(app)
    }

    private fun signalButton(
        id: String,
        label: String,
        key: ButtonKey? = null,
        sourceKeyType: Int? = null,
        pulse: Int = 560,
        hasSignal: Boolean = true
    ) = RemoteButton(
        id = id,
        label = label,
        builtinLabel = key?.name,
        key = key,
        sourceKeyType = sourceKeyType,
        rawPattern = if (hasSignal) listOf(9000, 4500, pulse, 560) else emptyList()
    )

    private fun compatProjectorProfile(includeUpWithoutSignal: Boolean = false): RemoteProfile {
        val base = buildList {
            for (d in 0..9) add(signalButton("num_$d", "$d", sourceKeyType = d, pulse = 500 + d))
            add(signalButton("power", "电源", ButtonKey.POWER, sourceKeyType = 800, pulse = 800))
            add(signalButton("source", "信源", ButtonKey.SOURCE, sourceKeyType = 801, pulse = 801))
            add(signalButton("mute", "静音", ButtonKey.MUTE, sourceKeyType = 804, pulse = 804))
            add(signalButton("ch_up", "频道+", ButtonKey.CHANNEL_UP, sourceKeyType = 807, pulse = 807))
            add(signalButton("ch_down", "频道-", ButtonKey.CHANNEL_DOWN, sourceKeyType = 808, pulse = 808))
            add(signalButton("vol_up", "音量+", ButtonKey.VOLUME_UP, sourceKeyType = 809, pulse = 809))
            add(signalButton("vol_down", "音量-", ButtonKey.VOLUME_DOWN, sourceKeyType = 810, pulse = 810))
            add(signalButton("ok", "OK", ButtonKey.OK, sourceKeyType = 817, pulse = 817))
            if (includeUpWithoutSignal) {
                add(signalButton("up", "上", ButtonKey.UP, sourceKeyType = 818, hasSignal = false))
            }
            add(signalButton("left", "左", ButtonKey.LEFT, sourceKeyType = 820, pulse = 820))
            add(signalButton("right", "右", ButtonKey.RIGHT, sourceKeyType = 821, pulse = 821))
            add(signalButton("osd", "屏显", ButtonKey.OSD, sourceKeyType = 843, pulse = 843))
            add(signalButton("timer", "定时", ButtonKey.TIMER, sourceKeyType = 876, pulse = 876))
            add(signalButton("picture", "图像", sourceKeyType = -100, pulse = 900))
            add(signalButton("freeze", "静止", sourceKeyType = -99, pulse = 901))
        }
        return RemoteProfile(
            id = "R_compat_pjt_0_1",
            name = "兼容投影仪",
            category = DeviceCategory.PROJECTOR,
            applianceType = ApplianceType.PROJECTOR,
            sourceRemoteId = "R_compat_pjt_0_1",
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = base
        )
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotErrors.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun assertPartitionExact(profile: RemoteProfile, usedIds: Set<String>) {
        val extras = remoteExtraButtons(profile).map { it.id }
        val allIds = profile.buttons.map { it.id }
        assertTrue("usedIds and extras must be disjoint", usedIds.intersect(extras.toSet()).isEmpty())
        assertEquals("every button must appear exactly once", allIds.toSet(), usedIds + extras.toSet())
        assertEquals("no duplicate buttons in extras", extras.size, extras.toSet().size)
    }

    @Test
    fun legacySourceAliasesNormalizeWithoutMutatingLabelsOrUserKeys() {
        val spellings = listOf("Tv/Av", "tv/av", "Input Select", "input select")
        val catalogButtons = spellings.mapIndexed { index, text ->
            RemoteButton("alias_$index", text, sourceKeyType = 2003, rawPattern = listOf(9000, 4500, 560))
        }
        val userButton = RemoteButton("user_tv_av", "Tv/Av", rawPattern = listOf(9000, 4500, 560))
        val wrongType = RemoteButton("wrong_type", "Tv/Av", sourceKeyType = 824, rawPattern = listOf(9000, 4500, 560))
        val migrated = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "alias_test",
                name = "Alias test",
                category = DeviceCategory.AUDIO,
                applianceType = ApplianceType.DVD,
                buttons = catalogButtons + userButton + wrongType
            )
        )
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            val expectedSource = context.getString(R.string.control_source)
            catalogButtons.indices.forEach { index ->
                val actual = migrated.buttons[index]
                assertEquals(ButtonKey.SOURCE, actual.key)
                assertEquals(ButtonKey.SOURCE, actual.catalogLabel?.key)
                assertEquals(spellings[index], actual.label)
                assertEquals(listOf(9000, 4500, 560), actual.rawPattern)
                assertEquals(expectedSource, localizedButtonLabel(actual, context))
            }
            val actualUser = migrated.buttons[catalogButtons.size]
            assertNull(actualUser.key)
            assertNull(actualUser.catalogLabel)
            assertEquals("Tv/Av", localizedButtonLabel(actualUser, context))
            val actualWrongType = migrated.buttons.last()
            assertNull(actualWrongType.key)
            assertNull(actualWrongType.catalogLabel)
            assertEquals("Tv/Av", localizedButtonLabel(actualWrongType, context))
        }
        val renamed = LegacyRemoteMigration.normalizeCatalogLabel(migrated.buttons.first().copy(label = "HDMI Box"))
        assertEquals("HDMI Box", renamed.label)
        assertNull(renamed.catalogLabel)
    }

    @Test
    fun standardSource801TakesPrecedenceOver2003AliasWhenBothExist() {
        val raw = listOf(
            RemoteButton("alias_first", "Input Select", sourceKeyType = 2003, rawPattern = listOf(9000, 4500, 100)),
            RemoteButton("alias_lower", "input select", sourceKeyType = 2003, rawPattern = listOf(9000, 4500, 150)),
            RemoteButton("std_source", "信源", sourceKeyType = 801, rawPattern = listOf(9000, 4500, 200)),
            RemoteButton("power", "电源", sourceKeyType = 800, rawPattern = listOf(9000, 4500, 300))
        )
        val dvd = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile("dvd_both", "DVD", category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD, buttons = raw)
        )
        val aliasFirst = dvd.buttons.first { it.id == "alias_first" }
        val aliasLower = dvd.buttons.first { it.id == "alias_lower" }
        val stdSource = dvd.buttons.first { it.id == "std_source" }
        assertNull(aliasFirst.key)
        assertNull(aliasFirst.catalogLabel)
        assertNull(aliasLower.key)
        assertNull(aliasLower.catalogLabel)
        assertEquals(ButtonKey.SOURCE, stdSource.key)
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            assertEquals("Input Select", localizedButtonLabel(aliasFirst, context))
            assertEquals("input select", localizedButtonLabel(aliasLower, context))
            assertEquals(context.getString(R.string.control_source), localizedButtonLabel(stdSource, context))
        }

        // Pre-populated catalogLabel from single-button parseButton is also cleared when sibling 801 exists.
        val preLabeled = LegacyRemoteMigration.normalizeKeys(
            dvd.copy(
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
                buttons = dvd.buttons.map { btn ->
                    if (btn.id == "alias_first") LegacyRemoteMigration.normalizeCatalogLabel(btn) else btn
                }
            )
        )
        assertNull(preLabeled.buttons.first { it.id == "alias_first" }.catalogLabel)

        val media = mediaApplianceButtons(dvd)
        assertTrue(media.header.any { it.id == "std_source" })
        assertFalse(media.header.any { it.id == "alias_first" })
        assertPartitionExact(dvd, media.usedIds)
        assertTrue(remoteExtraButtons(dvd).any { it.id == "alias_first" })
        assertTrue(remoteExtraButtons(dvd).any { it.id == "alias_lower" })

        val pjtProfile = dvd.copy(category = DeviceCategory.PROJECTOR, applianceType = ApplianceType.PROJECTOR)
        val pjt = projectorApplianceButtons(pjtProfile)
        assertTrue(pjt.header.any { it.id == "std_source" })
        assertPartitionExact(pjtProfile, pjt.usedIds)

        val tvProfile = dvd.copy(category = DeviceCategory.TV, applianceType = ApplianceType.TV)
        assertEquals("std_source", tvStandardButtons(tvProfile).source?.id)
    }

    @Test
    fun partialDpadThresholdIsConsistentAcrossAllFourAppliancePartitions() {
        val pjtCompat = compatProjectorProfile()
        val pjt = projectorApplianceButtons(pjtCompat)
        assertTrue(pjt.hasDpad)
        assertFalse(pjt.hasFullDpad)
        assertEquals(setOf(DpadDirection.LEFT, DpadDirection.RIGHT, DpadDirection.OK), pjt.dpad.keys)
        assertPartitionExact(pjtCompat, pjt.usedIds)

        val mediaProfile = RemoteProfile(
            id = "media_partial",
            name = "DVD",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.DVD,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = listOf(
                signalButton("power", "电源", ButtonKey.POWER),
                signalButton("up", "上", ButtonKey.UP),
                signalButton("down", "下", ButtonKey.DOWN),
                signalButton("play", "播放", ButtonKey.PLAY)
            )
        )
        val media = mediaApplianceButtons(mediaProfile)
        assertTrue(media.hasDpad)
        assertFalse(media.hasFullDpad)
        assertEquals(setOf(DpadDirection.UP, DpadDirection.DOWN), media.dpad.keys)
        assertPartitionExact(mediaProfile, media.usedIds)

        val lightProfile = RemoteProfile(
            id = "light_partial",
            name = "Light",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.LIGHT,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = listOf(
                signalButton("power", "电源", ButtonKey.POWER),
                signalButton("up", "上", ButtonKey.UP),
                signalButton("left", "左", ButtonKey.LEFT),
                signalButton("right", "右", ButtonKey.RIGHT),
                signalButton("ok", "OK", ButtonKey.OK)
            )
        )
        val light = lightApplianceButtons(lightProfile)
        assertTrue(light.hasDpad)
        assertFalse(light.hasFullDpad)
        assertEquals(setOf(DpadDirection.UP, DpadDirection.LEFT, DpadDirection.RIGHT, DpadDirection.OK), light.dpad.keys)
        assertPartitionExact(lightProfile, light.usedIds)

        val vacuumProfile = RemoteProfile(
            id = "vacuum_partial",
            name = "Vacuum",
            category = DeviceCategory.CUSTOM,
            applianceType = ApplianceType.ROBOT_VACUUM,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = listOf(
                signalButton("power", "电源", ButtonKey.POWER),
                signalButton("left", "左", ButtonKey.LEFT),
                signalButton("right", "右", ButtonKey.RIGHT),
                signalButton("auto", "自动", ButtonKey.AUTO)
            )
        )
        val grouped = groupedApplianceButtons(vacuumProfile)
        assertTrue(grouped.hasDpad)
        assertFalse(grouped.hasFullDpad)
        assertEquals(setOf(DpadDirection.LEFT, DpadDirection.RIGHT), grouped.dpad.keys)
        assertPartitionExact(vacuumProfile, grouped.usedIds)

        val singleDirProfile = RemoteProfile(
            id = "pjt_one_dir",
            name = "OneDir",
            category = DeviceCategory.PROJECTOR,
            applianceType = ApplianceType.PROJECTOR,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = listOf(
                signalButton("power", "电源", ButtonKey.POWER),
                signalButton("left", "左", ButtonKey.LEFT),
                signalButton("ok", "OK", ButtonKey.OK)
            )
        )
        val singleDir = projectorApplianceButtons(singleDirProfile)
        assertFalse(singleDir.hasDpad)
        assertFalse(singleDir.hasFullDpad)
        assertTrue(singleDir.dpad.isEmpty())
        assertTrue(singleDir.fallbackMain.any { it.id == "left" })
        assertTrue(singleDir.fallbackMain.any { it.id == "ok" })
        assertPartitionExact(singleDirProfile, singleDir.usedIds)
    }

    @Test
    fun portraitPartialDpadSendsAvailableDirectionsAndReportsMissingOnes() {
        val sent = mutableListOf<IrSignal>()
        val profile = compatProjectorProfile(includeUpWithoutSignal = true)
        val vm = RemoteControlViewModel(
            remoteId = profile.id,
            initialProfile = profile,
            onTransmitSignal = { sent += it }
        )
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteControlScreen(viewModel = vm, onBack = {})
            }
        }
        compose.waitForIdle()

        val leftLabel = app.getString(R.string.control_left)
        val rightLabel = app.getString(R.string.control_right)
        val okLabel = app.getString(R.string.control_ok)
        val upLabel = app.getString(R.string.control_up)
        val downLabel = app.getString(R.string.control_down)
        val showReasonLabel = app.getString(R.string.control_show_reason)

        compose.onNodeWithContentDescription(leftLabel).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(rightLabel).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(okLabel).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf(820, 821, 817), sent.map { (it as IrSignal.Raw).patternMicros[2] })

        val upNode = compose.onNodeWithContentDescription(upLabel).assertIsDisplayed()
        val downNode = compose.onNodeWithContentDescription(downLabel).assertIsDisplayed()
        val upCustomActions = upNode.fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty()
        assertTrue("missing-signal UP must expose show-reason action", upCustomActions.any { it.label == showReasonLabel })
        val downCustomActions = downNode.fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty()
        assertTrue("missing DOWN must expose show-reason action", downCustomActions.any { it.label == showReasonLabel })

        compose.runOnIdle { upCustomActions.first { it.label == showReasonLabel }.action() }
        repeat(3) { downNode.performClick() }
        compose.waitForIdle()
        assertEquals("Unavailable directions must not transmit IR", 3, sent.size)

        capture("partial_dpad_projector_portrait")
    }

    @Test
    fun portraitPartialDpadLearningModeExposesMissingDirectionPlaceholders() {
        val profile = compatProjectorProfile()
        val themePrefs = ThemePreferences(app)
        val previousSuppressRotation = themePrefs.suppressRotationPrompt.value
        themePrefs.setSuppressRotationPrompt(true)
        val learner = IrLearnerManager(app)
        val store = androidx.lifecycle.ViewModelStore()
        try {
            val vm = RemoteControlViewModel(
                remoteId = profile.id,
                learnerManager = learner,
                initialProfile = profile
            ).also { store.put("pjt_learning_vm", it) }
            vm.setLearningMode(true)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()
            learner.attachTestReceiver(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
            compose.waitUntil(5_000) { learner.isAvailable.value }
            compose.waitForIdle()

            val learnUp = app.getString(R.string.control_learn, app.getString(R.string.control_up))
            val learnDown = app.getString(R.string.control_learn, app.getString(R.string.control_down))
            val learnLeft = app.getString(R.string.control_learn, app.getString(R.string.control_left))
            val learnRight = app.getString(R.string.control_learn, app.getString(R.string.control_right))
            val learnOk = app.getString(R.string.control_learn, app.getString(R.string.control_ok))

            compose.onNodeWithContentDescription(learnUp).performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithContentDescription(learnDown).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithContentDescription(learnLeft).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithContentDescription(learnRight).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithContentDescription(learnOk).assertIsDisplayed().assertIsEnabled()

            capture("partial_dpad_projector_portrait_learning")

            compose.onNodeWithContentDescription(learnUp).performClick()
            compose.waitUntil(5_000) { vm.learningDialogButton.value != null }
            assertEquals("direction_up", vm.learningDialogButton.value?.id)
            assertEquals(ButtonKey.UP, vm.learningDialogButton.value?.key)
        } finally {
            themePrefs.setSuppressRotationPrompt(previousSuppressRotation)
            learner.unregisterReceiver()
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapePartialDpadRendersSymmetricallyAndReportsUnavailableDirections() {
        val sent = mutableListOf<String>()
        val unavailable = mutableListOf<String>()
        val profile = compatProjectorProfile()
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                var page by rememberSaveable { mutableStateOf(0) }
                var numbers by rememberSaveable { mutableStateOf(false) }
                Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                    LandscapeRemotePanel(
                        profile = profile,
                        acState = AcSettings(),
                        isDemonstrating = false,
                        availableAcActions = AcAction.entries.toSet(),
                        unavailableReasons = emptyMap(),
                        isLearningMode = false,
                        isTransmitting = false,
                        selectedPage = page,
                        onPageSelected = { page = it },
                        showNumberPad = numbers,
                        onNumberPadChange = { numbers = it },
                        onSendButton = { sent += it.id },
                        onLearnButton = {},
                        onRepeatButton = {},
                        onUnavailable = { button, _ -> unavailable += button.id },
                        onTogglePower = {},
                        onTempUp = {},
                        onTempDown = {},
                        onCycleMode = {},
                        onCycleWind = {},
                        onAction = { _, _ -> },
                        onLoadChoices = { emptyList() },
                        onSelectChoice = {},
                        onResend = {},
                        onPreset = {},
                        transmitterType = TransmitterType.BUILT_IN
                    )
                }
            }
        }

        val leftLabel = app.getString(R.string.control_left)
        val rightLabel = app.getString(R.string.control_right)
        val okLabel = app.getString(R.string.control_ok)
        val upLabel = app.getString(R.string.control_up)
        val downLabel = app.getString(R.string.control_down)
        val showReasonLabel = app.getString(R.string.control_show_reason)

        compose.onNodeWithContentDescription(leftLabel).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(rightLabel).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(okLabel).assertIsDisplayed().performClick()
        assertEquals(listOf("left", "right", "ok"), sent)

        val upNode = compose.onNodeWithContentDescription(upLabel).assertIsDisplayed()
        val downNode = compose.onNodeWithContentDescription(downLabel).assertIsDisplayed()
        val upCustomActions = upNode.fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty()
        assertTrue("missing UP must expose show-reason action", upCustomActions.any { it.label == showReasonLabel })
        val downCustomActions = downNode.fetchSemanticsNode().config
            .getOrElseNullable(SemanticsActions.CustomActions) { null }.orEmpty()
        repeat(3) { upNode.performClick() }
        compose.runOnIdle { downCustomActions.first { it.label == showReasonLabel }.action() }
        assertEquals(listOf("left", "right", "ok"), sent)
        assertEquals(listOf("direction_up", "direction_down"), unavailable)

        capture("partial_dpad_projector_landscape")
    }
}
