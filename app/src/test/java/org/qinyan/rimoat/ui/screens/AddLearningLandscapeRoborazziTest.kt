package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.learning.*
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingObservation
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.pairingFingerprint
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w640dp-h360dp-land-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class AddLearningLandscapeRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
    private val category = IrCategory(1, "电视", "TV", "tv")
    private val model = IrRemoteModel("code_one", 1, "TV", 1, "示例", "Example", 1, "", 2)
    private val power = RemoteButton("power", "Power", key = ButtonKey.POWER,
        iconName = "power", rawPattern = listOf(9000, 4500, 560))

    @After fun resetFontScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun show(
        fontScale: Float = 1f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable () -> Unit
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        var actualFontScale = 0f
        compose.setContent {
            actualFontScale = LocalDensity.current.fontScale
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    Surface(Modifier.fillMaxSize()) { content() }
                }
            }
        }
        assertEquals(fontScale, app.resources.configuration.fontScale, 0.01f)
        compose.waitForIdle()
        assertEquals(fontScale, actualFontScale, 0.01f)
    }
    private fun capture(name: String) {
        val root = compose.onRoot()
        screenshotDifferences.collectScreenshotDifference {
            root.captureRoboImage("src/test/screenshots/landscape_flow_$name.webp", roborazziOptions = options)
        }
    }
    private fun panes() {
        val left = compose.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
        val right = compose.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
        assertTrue(left.right < right.left)
        assertEquals(left.top, right.top, 1f)
    }

    @Test fun pairingGroupsFollowStableKeysInsteadOfVisibleLabels() {
        assertEquals(app.getString(R.string.screen_navigation_sources),
            pairingKeyGroup(RemoteButton("navigation", "Personal label", key = org.qinyan.rimoat.data.ButtonKey.UP), app))
        assertEquals(app.getString(R.string.screen_volume_channels),
            pairingKeyGroup(RemoteButton("volume", "Personal label", key = org.qinyan.rimoat.data.ButtonKey.VOLUME_UP), app))
        assertEquals(app.getString(R.string.screen_power_group),
            pairingKeyGroup(RemoteButton("switch", "Personal label", key = org.qinyan.rimoat.data.ButtonKey.POWER), app))
        val cases = mapOf(
            R.string.screen_power_group to listOf(ButtonKey.POWER, ButtonKey.POWER_ON, ButtonKey.POWER_OFF, ButtonKey.SECOND_POWER),
            R.string.screen_navigation_sources to listOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT,
                ButtonKey.OK, ButtonKey.BACK, ButtonKey.HOME, ButtonKey.MENU, ButtonKey.SOURCE, ButtonKey.INFO),
            R.string.screen_volume_channels to listOf(ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE,
                ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN)
        )
        cases.forEach { (group, keys) -> keys.forEach { key ->
            listOf("Personal button", "Power", "スイッチ").forEach { label ->
                assertEquals(app.getString(group), pairingKeyGroup(RemoteButton("custom", label, key = key), app))
            }
        } }
        assertEquals(app.getString(R.string.control_other_group),
            pairingKeyGroup(RemoteButton("custom", "Power"), app))
    }

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-port-mdpi")
    fun addAndSaveFitLightNarrowLargeText() = exerciseAddAndSave("light_large")

    @Test
    @Config(qualifiers = "ja-w320dp-h568dp-port-mdpi")
    fun addAndSaveFitDarkJapaneseNarrowLargeText() = exerciseAddAndSave("dark_ja_large", dark = true)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-port-mdpi")
    fun addAndSaveFitAmoledNarrowLargeText() = exerciseAddAndSave("amoled_large", dark = true, black = true)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-port-mdpi")
    fun addAndSaveFitDynamicNarrowLargeText() = exerciseAddAndSave("dynamic_large", dynamic = true)

    private fun exerciseAddAndSave(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var state by mutableStateOf(AddRemoteUiState(remotes = listOf(model)))
        var saves = 0
        var selections = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        if (state.selectedCategory == null) {
                            CategorySelectionView(listOf(category, IrCategory(2, "Air", "Air conditioner", "air")), false,
                                { selections++; state = state.copy(selectedCategory = it) })
                        } else {
                            ConfirmRemoteView(state, { state = state.copy(customRemoteName = it) }, { saves++ })
                        }
                    }
                }
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        capture("add_${name}_category")
        compose.onAllNodesWithText(app.getString(R.string.screen_learn_physical)).assertCountEquals(0)
        compose.onNodeWithText(category.displayName(app)).performScrollTo().performClick()
        assertEquals(1, selections)
        val save = compose.onNodeWithText(app.getString(R.string.screen_save))
        save.performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
        val field = compose.onNode(hasSetTextAction()).performScrollTo()
        field.performTextInput("Living room television")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        field.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount > 1)
        capture("add_${name}_save")
        field.performImeAction()
        compose.waitForIdle()
        assertEquals(0, saves)
        assertEquals("Living room television", state.customRemoteName)
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
        compose.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        assertEquals(0, saves)
        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
        assertEquals(1, saves)
        compose.runOnIdle { state = state.copy(isSaving = true) }
        compose.onNodeWithText(app.getString(R.string.screen_saving)).performScrollTo().assertIsNotEnabled().performClick()
        assertEquals(1, saves)
    }

    @Test fun pairingPreviewUsesExpressiveCanvas() {
        compose.setContent { CodeMatchingLandscapePreview() }
        compose.onNodeWithText(app.getString(R.string.screen_responded)).assertIsDisplayed()
        capture("preview_pairing")
    }

    @Test fun savePreviewUsesExpressiveCanvas() {
        compose.setContent { SaveRemoteLandscapePreview() }
        compose.onNodeWithText("Living room").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
        capture("preview_save")
    }

    @Test fun learningPreviewUsesExpressiveCanvas() {
        compose.setContent { LearningSetupPreview() }
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performScrollTo().assertIsDisplayed()
        capture("preview_learning_setup")
    }

    @Test fun categoriesRenderOnlyApplianceGridWithoutEmbeddedLearningEntry() {
        var clicks = 0
        var selected: IrCategory? = null
        show { CategorySelectionView(listOf(category, IrCategory(2, "空调", "Air conditioner", "air")), false,
            { selected = it; clicks++ }) }
        compose.onNodeWithTag("two_pane_primary").assertDoesNotExist()
        compose.onAllNodesWithText(app.getString(R.string.screen_learn_physical)).assertCountEquals(0)
        compose.onNodeWithText(category.displayName(app)).assertIsDisplayed()
        capture("categories_before")
        compose.onNodeWithText(category.displayName(app)).performClick()
        assertEquals(category, selected)
        assertEquals(1, clicks)
        capture("categories_after")
    }

    @Test fun brandsSearchAndAlphabetIndexReachFirstMiddleAndLastGroup() {
        val brands = listOf(
            IrBrand(1, "阿尔法", "Alpha", "alpha", 1), IrBrand(2, "中间", "Middle", "middle", 1),
            IrBrand(3, "末尾", "Zulu", "zulu", 1), IrBrand(483, "小米", "Xiaomi", "xiaomi", 1))
        var query by mutableStateOf("")
        var selected: IrBrand? = null
        show {
            BrandSelectionView(brands.filter { it.nameEn.contains(query, true) }, rememberLazyListState(), query,
                category, false, { query = it }, { selected = it })
        }
        panes()
        capture("brands_before")
        val rail = compose.onNodeWithContentDescription(app.getString(R.string.screen_brand_index))
        listOf(0f to "Alpha", 12f to "Middle", 25f to "Zulu").forEach { (index, label) ->
            rail.performSemanticsAction(SemanticsActions.SetProgress) { it(index) }
            compose.waitForIdle()
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        compose.onNode(hasSetTextAction()).performTextInput("Missing")
        compose.onNode(
            hasText(app.getString(R.string.screen_no_brand_match, "Missing")) and
                hasAnyAncestor(hasTestTag("two_pane_secondary"))
        ).assertIsDisplayed()
        val clearSearch = compose.onNode(
            hasText(app.getString(R.string.screen_clear_search)) and
                hasAnyAncestor(hasTestTag("two_pane_secondary"))
        ).assertIsDisplayed().assertIsEnabled()
        capture("brands_no_match")
        clearSearch.performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("", query)
        compose.onNode(hasText("Alpha") and hasAnyAncestor(hasTestTag("two_pane_secondary"))).assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("Zulu")
        compose.onNode(hasText("Zulu") and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            .assertIsDisplayed().performClick()
        assertEquals("Zulu", selected?.nameEn)
        capture("brands_after")
    }

    @Test fun pairingKeepsTestAndConfirmationInSeparatePanes() {
        var sends = 0
        var confirms = 0
        var saves = 0
        var state by mutableStateOf(AddRemoteUiState(remotes = listOf(model), primaryTestKey = power,
            allPreviewButtons = listOf(power)))
        show {
            CodeMatchingWizardView(state, onTestKey = {
                sends++; state = state.copy(testedButton = it, canConfirmTest = true)
            }, onNextModel = {}, onPrevModel = {}, onMatched = { saves++ }, onConfirmTest = {
                assertTrue(it)
                confirms++
                state = state.copy(testedButton = null, canConfirmTest = false, verifiedFunctions = setOf(power.id),
                    observations = mapOf(power.id to PairingObservation(
                        pairingFingerprint(power), PairingResult.VALID, sent = true)))
            })
        }
        panes()
        compose.onNode(hasContentDescription("Power") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.pairing_result_untested)
        )).assertIsDisplayed()
        capture("pairing_before")
        compose.onNodeWithContentDescription("Power").performClick()
        val question = compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power"))
        question.assertIsDisplayed()
        assertTrue(question.fetchSemanticsNode().boundsInRoot.left > compose.onRoot().fetchSemanticsNode().boundsInRoot.width / 2)
        capture("pairing_feedback")
        val response = app.getString(R.string.screen_responded)
        if (compose.onAllNodesWithText(response).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("pairing_answers_overflow").performScrollTo().performClick()
        }
        compose.onNodeWithText(response).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(null, state.testedButton)
        assertEquals(false, state.canConfirmTest)
        assertEquals(1, state.verifiedCount)
        assertEquals(setOf(power.id), state.verifiedFunctions)
        assertEquals(PairingResult.VALID, state.observations.getValue(power.id).result)
        question.assertDoesNotExist()
        compose.onNodeWithTag("pairing_answers_group").assertDoesNotExist()
        compose.onNode(hasContentDescription("Power") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.pairing_result_valid)
        )).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_use_code)).performScrollTo().performClick()
        assertEquals(1, sends); assertEquals(1, confirms); assertEquals(1, saves)
        capture("pairing_after")
    }

    @Test fun pairingRendersInRtlLayoutWithMirroredPanes() {
        var sends = 0
        var confirms = 0
        var state by mutableStateOf(
            AddRemoteUiState(
                remotes = listOf(model),
                primaryTestKey = power,
                allPreviewButtons = listOf(power)
            )
        )
        show(layoutDirection = LayoutDirection.Rtl) {
            CodeMatchingWizardView(
                state,
                onTestKey = {
                    sends++
                    state = state.copy(testedButton = it, canConfirmTest = true)
                },
                onNextModel = {},
                onPrevModel = {},
                onMatched = {},
                onConfirmTest = {
                    confirms++
                    state = state.copy(
                        testedButton = null,
                        canConfirmTest = false,
                        verifiedFunctions = setOf(power.id),
                        observations = mapOf(
                            power.id to PairingObservation(
                                pairingFingerprint(power), PairingResult.VALID, sent = true
                            )
                        )
                    )
                }
            )
        }
        val primary = compose.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
        val secondary = compose.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
        assertTrue("Primary pane moves to the right side in RTL", primary.left >= secondary.right - 1f)
        compose.onNodeWithContentDescription("Power").performClick()
        val question = compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power"))
        question.assertIsDisplayed()
        val questionLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        question.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(questionLayouts) }
        assertEquals(
            "LTR English prompt keeps trailing question mark at the end in RTL layouts",
            androidx.compose.ui.text.style.ResolvedTextDirection.Ltr,
            questionLayouts.single().getParagraphDirection(0)
        )
        assertTrue(
            "Feedback prompt appears on the left side in RTL",
            question.fetchSemanticsNode().boundsInRoot.left < compose.onRoot().fetchSemanticsNode().boundsInRoot.width / 2f
        )
        capture("pairing_rtl")
        val response = app.getString(R.string.screen_responded)
        if (compose.onAllNodesWithText(response).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("pairing_answers_overflow").performScrollTo().performClick()
        }
        compose.onNodeWithText(response).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, sends)
        assertEquals(1, confirms)
    }

    @Test fun pairingBadgesReflectValidInvalidAndUntestedAccessibilityStates() {
        val mute = RemoteButton("mute", "Mute", key = ButtonKey.MUTE, iconName = "mute", rawPattern = listOf(9000, 4500, 560))
        val powerOn = RemoteButton("power_on", "Power On", key = ButtonKey.POWER_ON, iconName = "power", rawPattern = listOf(9000, 4500, 560))
        val state = AddRemoteUiState(
            remotes = listOf(model),
            primaryTestKey = power,
            secondaryTestKey = mute,
            allPreviewButtons = listOf(power, mute, powerOn),
            verifiedFunctions = setOf(power.id),
            observations = mapOf(
                power.id to PairingObservation(pairingFingerprint(power), PairingResult.VALID, sent = true),
                mute.id to PairingObservation(pairingFingerprint(mute), PairingResult.INVALID, sent = true)
            )
        )
        show {
            CodeMatchingWizardView(state, onTestKey = {}, onNextModel = {}, onPrevModel = {}, onMatched = {})
        }
        compose.onNode(hasContentDescription("Power On") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.pairing_result_untested)
        )).assertIsDisplayed()
        compose.onNodeWithContentDescription("Power").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mute").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.pairing_result_valid)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.pairing_result_invalid)).assertDoesNotExist()

        compose.onNodeWithTag("pairing_switch_key_button").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Power") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.pairing_result_valid)
        )).assertIsDisplayed()
        capture("pairing_state_badges")

        compose.onNodeWithTag("pairing_switch_key_button").performClick()
        compose.waitForIdle()
        compose.onNode(hasContentDescription("Mute") and SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.pairing_result_invalid)
        )).assertIsDisplayed()
    }

    @Test fun pairingButtonsMaintainUniformSizeAndAlignmentWithPowerKeys() {
        val mute = RemoteButton("mute", "Mute", key = ButtonKey.MUTE, iconName = "mute", rawPattern = listOf(9000, 4500, 560))
        val powerOn = RemoteButton("power_on", "Power On", key = ButtonKey.POWER_ON, iconName = "power", rawPattern = listOf(9000, 4500, 560))
        val state = AddRemoteUiState(
            remotes = listOf(model),
            primaryTestKey = power,
            secondaryTestKey = mute,
            allPreviewButtons = listOf(power, mute, powerOn)
        )
        show {
            CodeMatchingWizardView(state, onTestKey = {}, onNextModel = {}, onPrevModel = {}, onMatched = {})
        }
        capture("pairing_uniform_buttons")
        val powerBounds = compose.onNodeWithContentDescription("Power").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(powerBounds.width, powerBounds.height, 1f)

        compose.onNodeWithTag("pairing_switch_key_button").performClick()
        compose.waitForIdle()
        val muteBounds = compose.onNodeWithContentDescription("Mute").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(powerBounds.width, muteBounds.width, 1f)
        assertEquals(powerBounds.height, muteBounds.height, 1f)
        assertEquals(powerBounds.top, muteBounds.top, 1f)

        compose.onNodeWithTag("pairing_switch_key_button").performClick()
        compose.waitForIdle()
        val powerOnBounds = compose.onNodeWithContentDescription("Power On").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(powerBounds.width, powerOnBounds.width, 1f)
        assertEquals(powerBounds.height, powerOnBounds.height, 1f)
        assertEquals(powerBounds.top, powerOnBounds.top, 1f)
    }

    @Test
    @Config(qualifiers = "en-w480dp-h320dp-land-mdpi")
    fun savingNameRemainsReachableAtDoubleFontSize() {
        var state by mutableStateOf(AddRemoteUiState(selectedCategory = category, remotes = listOf(model)))
        var saves = 0
        show(2f) { ConfirmRemoteView(state, { state = state.copy(customRemoteName = it) }, { saves++ }) }
        compose.onNodeWithTag("two_pane_primary").assertDoesNotExist()
        compose.onNodeWithTag("two_pane_secondary").assertDoesNotExist()
        capture("save_large_before")
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Living room television")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNode(hasSetTextAction()).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.single().lineCount > 1)
        compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().assertIsDisplayed().performClick()
        assertEquals("Living room television", state.customRemoteName)
        assertEquals(1, saves)
        capture("save_large_after")
    }

    @Test fun learningSetupKeepsTypesBesideEditableDraft() {
        var page by mutableStateOf(CustomRemoteWizardUiState())
        var starts = 0
        show {
            LearningSetupContent(page, {
                page = page.copy(category = it.category, applianceType = it)
                starts++
            })
        }
        compose.onNodeWithTag("two_pane_primary").assertDoesNotExist()
        capture("learning_setup_before")
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performScrollTo().performClick()
        assertEquals(org.qinyan.rimoat.data.ApplianceType.TV, page.selectedApplianceType); assertEquals(1, starts)
        capture("learning_setup_after")
    }

    @Test fun learningSelectionChangesWorkspaceWithoutScrollingKeyList() {
        var page by mutableStateOf(CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "Living room",
            keyQueue = listOf(WizardKeyItem("power", "Power"), WizardKeyItem("mute", "Mute"))))
        var records = 0
        val record = {
            records++
            page = page.copy(keyQueue = page.keyQueue.mapIndexed { index, key ->
                if (index == page.currentIndex) key.copy(status = KeyLearnStatus.LEARNING) else key })
        }
        show {
            LearningKeyWorkspace(page, { LearningState.Idle }, LearnerType.MOCK, true, false, true, {},
                { page = page.copy(currentIndex = it) }, {}, record, Modifier.fillMaxSize(), actions = {
                    LearningKeyActions(page, true, record, {}, {}, {}, {}, inPane = true)
                })
        }
        panes()
        capture("learning_keys_before")
        compose.onNodeWithText("Mute").performClick()
        assertEquals(1, page.currentIndex)
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).performScrollTo().performClick()
        assertEquals(1, records)
        assertEquals(KeyLearnStatus.LEARNING, page.currentKey?.status)
        compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Power").assertIsDisplayed()
        capture("learning_keys_after")
    }

    @Test fun learningReviewKeepsSaveBesideLearnedButtons() {
        var saves = 0
        val signal = IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560))
        var page by mutableStateOf(CustomRemoteWizardUiState(step = WizardStep.REVIEW, remoteName = "",
            keyQueue = listOf(WizardKeyItem("power", "Power", key = ButtonKey.POWER,
                status = KeyLearnStatus.LEARNED, capturedSignal = signal))))
        show {
            LearningReviewContent(
                page = page,
                onContinue = {},
                onSave = {
                    if (page.remoteName.isBlank()) {
                        page = page.copy(errorMessage = org.qinyan.rimoat.i18n.UiText.Resource(R.string.screen_enter_name))
                    } else {
                        saves++
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onNameChange = { page = page.copy(remoteName = it, errorMessage = null) },
                onBrandChange = { page = page.copy(brand = it) }
            )
        }
        panes()
        capture("learning_review_before")
        val learnedHeader = compose.onNodeWithText(app.getString(R.string.screen_learned_count, 1))
            .assertIsDisplayed().fetchSemanticsNode()
        val powerNode = compose.onNodeWithText("Power").assertIsDisplayed().fetchSemanticsNode()
        assertTrue(learnedHeader.boundsInRoot.bottom <= powerNode.boundsInRoot.top + 4f)
        compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("Study remote")
        val save = compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().assertIsDisplayed()
        save.performClick()
        assertEquals("Study remote", page.remoteName)
        assertEquals(1, saves)
        capture("learning_review_after")
    }
}
