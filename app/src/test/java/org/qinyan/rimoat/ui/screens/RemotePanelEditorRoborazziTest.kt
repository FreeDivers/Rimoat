package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelStore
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.buttonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.components.icon
import org.qinyan.rimoat.ui.components.resolveButtonIcon
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RemotePanelEditorRoborazziTest {
    @get:Rule val screenshotDifferences = org.junit.rules.ErrorCollector()

    @get:Rule
    val composeRule = createComposeRule()

    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))

    private fun key(id: String, label: String, icon: String? = null, semanticKey: ButtonKey? = null) =
        RemoteButton(id, label, iconName = icon, key = semanticKey, rawPattern = listOf(9000, 4500, 560))

    private val profile = RemoteProfile(
        id = "panel_editor_fan", name = "风扇", category = DeviceCategory.FAN,
        buttons = listOf(
            key("power", "电源", "power", ButtonKey.POWER), key("speed", "风速", "speed", ButtonKey.FAN_SPEED),
            key("swing", "摇头", "oscillation", ButtonKey.OSCILLATION), key("timer", "定时", "timer", ButtonKey.TIMER),
            key("mode", "模式", "mode", ButtonKey.MODE), key("natural", "自然风", "nature", ButtonKey.WIND_TYPE),
            key("light", "灯光", semanticKey = ButtonKey.LIGHT), key("sleep", "睡眠", semanticKey = ButtonKey.SLEEP)
        )
    )

    @Test
    fun tilesMirrorPanelGridAndSupportHideAndDragReorder() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val saved = mutableStateOf<RemotePanelLayout?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(profile, emptySet(), onSave = { saved.value = it }, onBack = {})
            }
        }
        fun tile(label: String) = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, label))

        tile("风速").assertIsOn()
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_before.webp", roborazziOptions = options)

        tile("定时").performClick()
        composeRule.waitForIdle()
        tile("定时").assertIsOff()
        assertTrue("key:timer" in saved.value!!.hidden)

        // Long-press the first key and drop it on the first slot of the next row.
        val from = tile("风速").fetchSemanticsNode().boundsInRoot.center
        val to = tile("模式").fetchSemanticsNode().boundsInRoot.center
        val steps = 12
        val delta = (to - from) / steps.toFloat()
        tile("风速").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(steps) { moveBy(delta); advanceEventTime(16) }
            up()
        }
        composeRule.waitForIdle()
        assertEquals(listOf("key:swing", "key:timer", "key:mode", "key:speed"), saved.value!!.order.take(4))
        assertTrue("key:timer" in saved.value!!.hidden)
        tile("风速").assertIsOn()
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_after.webp", roborazziOptions = options)
    }

    @Test
    fun sameFrameDragAndReleasePersistsLatestOrder() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val saved = mutableStateOf<RemotePanelLayout?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(profile, emptySet(), onSave = { saved.value = it }, onBack = {})
            }
        }
        fun tile(label: String) = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, label))
        val from = tile("风速").fetchSemanticsNode().boundsInRoot.center
        val to = tile("模式").fetchSemanticsNode().boundsInRoot.center
        tile("风速").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(to - from)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(listOf("key:swing", "key:timer", "key:mode", "key:speed"), saved.value?.order?.take(4))
    }

    @Test
    fun twoSameFrameMovesAndReleaseUseLatestGroupOrder() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val saved = mutableStateOf<RemotePanelLayout?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(profile, emptySet(), onSave = { saved.value = it }, onBack = {})
            }
        }
        fun tile(label: String) = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, label))
        val from = tile("风速").fetchSemanticsNode().boundsInRoot.center
        val mid = tile("摇头").fetchSemanticsNode().boundsInRoot.center
        val to = tile("定时").fetchSemanticsNode().boundsInRoot.center
        tile("风速").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(mid - from)
            moveBy(to - mid)
            up()
        }
        composeRule.waitForIdle()
        assertEquals(listOf("key:swing", "key:timer", "key:speed", "key:mode"), saved.value?.order?.take(4))
    }

    @Test
    fun panelSaveFailureShowsInEditorAndReturningDoesNotClearErrorOrRepeatMarkUsed() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("panel-save-error-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir(): File = dir
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repository: RemoteRepository? = null
        try {
            val clock = AtomicLong(1_000_000L)
            val repo = RemoteRepository(context, scope).also {
                it.clockForTest = { clock.getAndAdd(1_000L) }
                repository = it
            }
            runBlocking {
                repo.awaitLoaded()
                repo.saveRemote(profile)
            }
            val vm = RemoteControlViewModel(profile.id, repository = repo, initialProfile = profile)
                .also { store.put("control", it) }

            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            composeRule.waitUntil(5_000) {
                runBlocking { repo.getRemote(profile.id)?.lastUsedAt ?: 0L } > 0L
            }
            val firstUsedAt = runBlocking { repo.getRemote(profile.id)!!.lastUsedAt }

            repo.beforeWriteForTest = { throw IOException("Simulated storage error") }

            composeRule.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.control_edit_panel)).performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasContentDescription(app.getString(R.string.panel_show_control, "定时")))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, "定时")).performClick()

            val expectedErrorPrefix = app.getString(R.string.msg_remote_save_failed, "").substringBefore("%1\$s").trim()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(expectedErrorPrefix, substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNode(hasText(expectedErrorPrefix, substring = true)).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, "定时")).assertIsOn()
            composeRule.onNodeWithText(app.getString(R.string.screen_retry)).assertIsDisplayed()

            // Return immediately after another failing edit so any pending error must survive the transition.
            composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, "睡眠")).performClick()
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasContentDescription(app.getString(R.string.control_more_options)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(hasText(expectedErrorPrefix, substring = true))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(firstUsedAt, runBlocking { repo.getRemote(profile.id)!!.lastUsedAt })
            composeRule.onNode(hasText(expectedErrorPrefix, substring = true)).assertIsDisplayed()
        } finally {
            repository?.beforeWriteForTest = null
            repository?.clockForTest = null
            composeRule.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
            repository?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedVisibilityAndOrderRollBackThenRetryCommitsTheFailedLayout() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val committed = mutableStateOf(profile)
        val error = mutableStateOf<AppError?>(null)
        var attempted = profile.panelLayout
        var fail = false
        var retries = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(committed.value, emptySet(), onSave = {
                    attempted = it
                    if (fail) error.value = AppError.Resource(UiText.Resource(R.string.msg_storage_unavailable), ErrorAction.Retry)
                    else committed.value = committed.value.copy(panelLayout = it)
                }, onBack = {}, saveAppError = error.value, onDismissSaveError = { error.value = null }, onRetrySave = {
                    retries++
                    committed.value = committed.value.copy(panelLayout = attempted)
                })
            }
        }
        fun tile(label: String) = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, label))
        tile("定时").performClick()
        tile("定时").assertIsOff()
        composeRule.runOnIdle { fail = true }
        tile("睡眠").performClick()
        tile("睡眠").assertIsOn()
        tile("定时").assertIsOff()
        composeRule.onNodeWithText(app.getString(R.string.screen_retry)).performClick()
        tile("睡眠").assertIsOff()
        assertEquals(1, retries)

        val originalSpeed = tile("风速").fetchSemanticsNode().boundsInRoot
        val actions = tile("风速").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        composeRule.runOnIdle {
            assertTrue(actions.single { it.label == app.getString(R.string.panel_move_after, "风速") }.action())
        }
        composeRule.waitForIdle()
        assertEquals(originalSpeed, tile("风速").fetchSemanticsNode().boundsInRoot)
        composeRule.onNodeWithText(app.getString(R.string.screen_retry)).performClick()
        composeRule.waitForIdle()
        assertEquals(2, retries)
        assertTrue(tile("摇头").fetchSemanticsNode().boundsInRoot.left < tile("风速").fetchSemanticsNode().boundsInRoot.left)
        assertEquals(attempted, committed.value.panelLayout)
    }

    @Test
    fun externalLayoutUpdatesSyncWithoutInterruptingAnActiveDrag() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val committed = mutableStateOf(profile)
        val saves = mutableListOf<RemotePanelLayout>()
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(committed.value, emptySet(), onSave = { saves += it }, onBack = {})
            }
        }
        fun tile(label: String) = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, label))
        val external = RemotePanelLayout(hidden = setOf("key:timer"), order = listOf("key:swing", "key:speed"))
        composeRule.runOnIdle { committed.value = profile.copy(panelLayout = external) }
        tile("定时").assertIsOff()
        assertTrue(tile("摇头").fetchSemanticsNode().boundsInRoot.left < tile("风速").fetchSemanticsNode().boundsInRoot.left)
        composeRule.mainClock.autoAdvance = false
        tile("风速").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(Offset(1f, 0f))
        }
        composeRule.runOnIdle { committed.value = profile.copy(panelLayout = external.copy(hidden = setOf("key:sleep"))) }
        composeRule.mainClock.advanceTimeByFrame()
        tile("定时").assertIsOff()
        tile("睡眠").assertIsOn()
        tile("风速").performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        tile("定时").assertIsOn()
        tile("睡眠").assertIsOff()
        assertTrue(saves.isEmpty())
    }

    @Test
    @Config(qualifiers = "en-rUS-w900dp-h600dp-mdpi")
    fun fanPreviewIgnoresPressesInLightTheme() = exerciseReadOnlyPreview("fan_light", DeviceCategory.FAN)

    @Test
    @Config(qualifiers = "zh-rCN-w900dp-h600dp-mdpi")
    fun acPreviewIgnoresPressesInDarkTheme() = exerciseReadOnlyPreview("ac_dark", DeviceCategory.AC, dark = true)

    @Test
    @Config(qualifiers = "b+zh+Hant-w900dp-h600dp-mdpi")
    fun tvPreviewIgnoresPressesInAmoledTheme() = exerciseReadOnlyPreview("tv_amoled", DeviceCategory.TV, dark = true, pureBlack = true)

    @Test
    @Config(qualifiers = "ja-w900dp-h600dp-mdpi")
    fun genericPreviewIgnoresPressesInDynamicTheme() = exerciseReadOnlyPreview("generic_dynamic", DeviceCategory.CUSTOM, dynamic = true)

    private fun exerciseReadOnlyPreview(name: String, category: DeviceCategory, dark: Boolean = false,
        pureBlack: Boolean = false, dynamic: Boolean = false) {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val previewProfile = if (category == DeviceCategory.AC) profile.copy(category = category, acProtocolId = 27,
            buttons = emptyList()) else profile.copy(category = category)
        val saves = mutableListOf<RemotePanelLayout>()
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = pureBlack) {
                RemotePanelEditor(previewProfile, AcAction.entries.toSet(), onSave = { saves += it }, onBack = {})
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.panel_preview_title)).assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        composeRule.onAllNodes(hasAnyAncestor(hasTestTag("panel_editor_preview")) and hasClickAction())
            .assertCountEquals(0)
        val preview = composeRule.onNodeWithTag("panel_editor_preview", useUnmergedTree = true)
        val buttons = composeRule.onAllNodes(hasAnyAncestor(hasTestTag("panel_editor_preview")) and hasClickAction(),
            useUnmergedTree = true).fetchSemanticsNodes().filter { it.boundsInRoot.height > 0f }
        assertTrue(buttons.isNotEmpty())
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_preview_${name}_before.webp", options)
        val bounds = preview.fetchSemanticsNode().boundsInRoot
        buttons.filter { bounds.contains(it.boundsInRoot.center) }.forEach { button ->
            val position = button.boundsInRoot.center - bounds.topLeft
            preview.performTouchInput { click(position); longClick(position) }
        }
        composeRule.waitForIdle()
        assertTrue(saves.isEmpty())
        composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.IsPopup, Unit)).assertCountEquals(0)
        composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.IsDialog, Unit)).assertCountEquals(0)
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_preview_${name}_after.webp", options)
        if (category == DeviceCategory.AC) {
            preview.performTouchInput { swipeUp() }
            composeRule.waitForIdle()
            val range = preview.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue("Read-only preview must still scroll", range.value() > 0f)
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h891dp-mdpi")
    fun longEnglishLabelsUseTwoColumnsAtDoubleFontScale() = exerciseLongLabels("en", false, 2)

    @Test
    @Config(qualifiers = "ja-w320dp-h891dp-mdpi")
    fun longJapaneseLabelsUseTwoColumnsAtDoubleFontScale() = exerciseLongLabels("ja", true, 2)

    private fun exerciseLongLabels(name: String, dark: Boolean, columns: Int) {
        val original = RuntimeEnvironment.getApplication().resources.configuration.fontScale
        RuntimeEnvironment.setFontScale(2f)
        try {
            val app = RuntimeEnvironment.getApplication()
            AppStrings.initialize(app)
            val actions = listOf(AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION)
            val buttons = actions.map { key(it.name, app.getString(it.labelRes), semanticKey = it.buttonKey) }
            val saved = mutableListOf<RemotePanelLayout>()
            composeRule.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    RemotePanelEditor(profile.copy(category = DeviceCategory.CUSTOM, buttons = buttons), emptySet(),
                        onSave = { saved += it }, onBack = {})
                }
            }
            val nodes = buttons.map { composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, it.label)) }
            val first = nodes[0].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val second = nodes[1].assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals((280f - (columns - 1) * 8f) / columns, first.width, 1f)
            if (columns == 1) assertTrue(second.top >= first.bottom)
            else assertEquals(first.top, second.top, 1f)
            composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_long_${name}_before.webp", options)
            nodes[0].performClick().assertIsOff()
            nodes[1].assertIsOn()
            assertEquals(setOf("key:${buttons[0].id}"), saved.single().hidden)
            composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_long_${name}_after.webp", options)
        } finally {
            RuntimeEnvironment.setFontScale(original)
        }
    }

    @Test
    fun functionGroupHeadersShareHeadingSemanticsForMergedAndSingleCards() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val buttons = listOf(ButtonKey.PLAY, ButtonKey.PAUSE, ButtonKey.STOP, ButtonKey.LIGHT, ButtonKey.SLEEP)
            .map { key(it.name, app.getString(it.labelRes), semanticKey = it) }
        val sends = mutableListOf<RemoteButton>()
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteFunctionGroups(buttons, onSend = { sends += it }, onLearn = null, learning = false)
            }
        }
        listOf(R.string.control_play, R.string.control_display_group, R.string.control_mode_group).forEach {
            composeRule.onNodeWithText(app.getString(it)).assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit))
        }
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_function_headers_before.webp", options)
        composeRule.onNodeWithContentDescription(buttons.first().label).performClick()
        assertEquals(listOf(buttons.first()), sends)
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_function_headers_after.webp", options)
    }

    @Test
    fun renamedGenericDirectionKeysAndNumericKeysAreExcludedFromEditor() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val customProfile = RemoteProfile(
            id = "panel_editor_custom_dpad", name = "投影仪", category = DeviceCategory.PROJECTOR,
            buttons = listOf(
                key("up", "向上"), key("nav_down", "Down"),
                key("custom_left", "左移").copy(builtinLabel = "左"),
                key("right", "Right"), key("remote_enter", "Confirm"),
                key("tv_num_1", "频道一"), key("mute", "静音")
            )
        )
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(customProfile, emptySet(), onSave = {}, onBack = {})
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, "静音")).assertIsDisplayed()
        listOf("向上", "Down", "左移", "Right", "Confirm", "频道一").forEach { label ->
            assertTrue(
                "$label should stay fixed and not appear in editor",
                composeRule.onAllNodes(hasContentDescription(app.getString(R.string.panel_show_control, label)))
                    .fetchSemanticsNodes().isEmpty()
            )
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h891dp-mdpi")
    fun englishNarrowEditorKeepsSemanticAndCustomKeysReachable() =
        exerciseSemanticKeys("en_light", dark = false)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun chineseNarrowEditorKeepsSemanticAndCustomKeysReachable() =
        exerciseSemanticKeys("zh_dark", dark = true)

    @Test
    @Config(qualifiers = "b+zh+Hant-w320dp-h891dp-mdpi")
    fun traditionalChineseNarrowEditorKeepsSemanticAndCustomKeysReachable() =
        exerciseSemanticKeys("zh_hant_amoled", dark = true, pureBlack = true)

    @Test
    @Config(qualifiers = "ja-w320dp-h891dp-mdpi")
    fun japaneseNarrowEditorKeepsSemanticAndCustomKeysReachable() =
        exerciseSemanticKeys("ja_dynamic", dark = false, dynamic = true)

    private fun exerciseSemanticKeys(name: String, dark: Boolean, pureBlack: Boolean = false, dynamic: Boolean = false) {
        val originalFontScale = RuntimeEnvironment.getApplication().resources.configuration.fontScale
        RuntimeEnvironment.setFontScale(2f)
        try {
            val app = RuntimeEnvironment.getApplication()
            assertEquals(2f, app.resources.configuration.fontScale, 0f)
            assertEquals(320, app.resources.configuration.screenWidthDp)
            AppStrings.initialize(app)
            val source = key("learned_input", app.getString(R.string.control_source), semanticKey = ButtonKey.SOURCE)
            val custom = key("scene", "Scene")
            assertSame(ButtonKey.SOURCE.icon, resolveButtonIcon(source))
            assertNull(resolveButtonIcon(custom))
            val customProfile = RemoteProfile("semantic_editor", "Remote", category = DeviceCategory.CUSTOM,
                buttons = listOf(source, custom))
            val saved = mutableStateOf<RemotePanelLayout?>(null)
            composeRule.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = pureBlack) {
                    RemotePanelEditor(customProfile, emptySet(), onSave = { saved.value = it }, onBack = {})
                }
            }
            fun tile(button: RemoteButton) = composeRule.onNodeWithContentDescription(
                app.getString(R.string.panel_show_control, button.label))
            for (button in customProfile.buttons) {
                val node = tile(button).assertIsDisplayed().assertIsOn()
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue(bounds.width >= 48f && bounds.height >= 48f)
                assertTrue(bounds.left >= 0f && bounds.right <= 320f)
            }
            composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_semantic_${name}_before.webp",
                roborazziOptions = options)
            tile(custom).performClick()
            composeRule.waitForIdle()
            tile(custom).assertIsOff().assertIsDisplayed()
            tile(source).assertIsOn().assertIsDisplayed()
            assertEquals(setOf("key:scene"), saved.value?.hidden)
            assertEquals(listOf(source, custom), customProfile.buttons)
            composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_semantic_${name}_after.webp",
                roborazziOptions = options)
            composeRule.onNodeWithText(app.getString(R.string.panel_restore_default)).performScrollTo().performClick()
            composeRule.onNodeWithText(app.getString(R.string.common_cancel)).assertIsDisplayed()
            composeRule.onNode(isDialog()).captureScreenshot("src/test/screenshots/panel_editor_reset_${name}_before.webp", options)
            composeRule.onNodeWithText(app.getString(R.string.common_cancel)).performTouchInput { click() }
            tile(custom).performScrollTo().assertIsOff()
            assertEquals(setOf("key:scene"), saved.value?.hidden)
            composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_reset_${name}_after.webp", options)
        } finally {
            RuntimeEnvironment.setFontScale(originalFontScale)
        }
    }


    @Test
    fun tileMenuButtonProvides48dpTouchTargetAndAnchorsDropdown() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val saved = mutableStateOf<RemotePanelLayout?>(null)
        val learnedId = mutableStateOf<String?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemotePanelEditor(
                    profile = profile,
                    available = emptySet(),
                    onSave = { saved.value = it },
                    onBack = {},
                    onLearnButton = { learnedId.value = it.id },
                    onRenameButton = { _, _ -> },
                    onDeleteButton = {}
                )
            }
        }
        composeRule.waitForIdle()
        val menuTag = "panel_tile_menu_speed"
        val menuNode = composeRule.onNodeWithTag(menuTag).assertIsDisplayed()
        val menuSemantics = menuNode.fetchSemanticsNode()
        val menuBounds = menuSemantics.boundsInRoot
        assertTrue(
            "Tile menu touch target must be >= 48dp, was ${menuBounds.width}x${menuBounds.height}",
            menuBounds.width >= 48f && menuBounds.height >= 48f
        )
        assertEquals(Role.Button, menuSemantics.config[SemanticsProperties.Role])
        val expectedLabel = app.getString(R.string.panel_editor_tile_options, "风速")
        assertEquals(listOf(expectedLabel), menuSemantics.config[SemanticsProperties.ContentDescription])
        assertEquals(expectedLabel, menuSemantics.config[SemanticsActions.OnClick].label)

        // Tapping the tile center still toggles visibility rather than opening the menu.
        val speedTile = composeRule.onNodeWithContentDescription(app.getString(R.string.panel_show_control, "风速"))
        speedTile.assertIsOn()
        composeRule.onRoot().captureScreenshot("src/test/screenshots/panel_editor_tile_menu_before.webp", roborazziOptions = options)
        speedTile.performClick()
        composeRule.waitForIdle()
        speedTile.assertIsOff()
        assertTrue("key:speed" in saved.value!!.hidden)
        composeRule.onNodeWithTag("panel_tile_action_rename_speed").assertDoesNotExist()

        // Re-enable, then tap the expanded corner area outside the 28dp pill to confirm full 48dp hit target.
        speedTile.performClick()
        composeRule.waitForIdle()
        speedTile.assertIsOn()
        val expandedHitOffset = Offset(menuBounds.width - 4f, menuBounds.height - 4f)
        menuNode.performTouchInput { click(expandedHitOffset) }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("panel_tile_action_rename_speed")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("panel_tile_action_learn_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("panel_tile_action_rename_speed").assertIsDisplayed()
        composeRule.onNodeWithTag("panel_tile_action_delete_speed").assertIsDisplayed()
        composeRule.onNode(isPopup()).assertIsDisplayed()
        composeRule.waitForIdle()
        screenshotDifferences.checkSucceeds {
            captureScreenRoboImage(
                filePath = "src/test/screenshots/panel_editor_tile_menu_open.webp",
                roborazziOptions = options
            )
        }
        composeRule.onNodeWithTag("panel_tile_action_learn_speed").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isPopup()).assertDoesNotExist()
        assertEquals("speed", learnedId.value)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.captureScreenshot(
        path: String, roborazziOptions: RoborazziOptions
    ) {
        screenshotDifferences.checkSucceeds {
            captureRoboImage(path, roborazziOptions = roborazziOptions)
        }
    }
}
