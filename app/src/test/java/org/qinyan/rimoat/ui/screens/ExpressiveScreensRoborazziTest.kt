package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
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
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ExpressiveScreensRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String) = screenshotDifferences.collectScreenshotDifference {
        compose.onRoot().captureRoboImage("src/test/screenshots/expressive_$name.webp", roborazziOptions = options)
    }

    @Test fun brandSelectionLightShowsPressBusyEmptyAndIndexFeedback() = exerciseBrands("light")

    @Test fun brandSelectionDarkShowsPressBusyEmptyAndIndexFeedback() = exerciseBrands("dark", dark = true)

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun brandSelectionAmoledFitsNarrowScreenAndDoubleFont() = exerciseBrands("amoled_large", dark = true, black = true, fontScale = 2f)

    @Test
    @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun brandSelectionDynamicFitsNarrowScreenAndDoubleFont() = exerciseBrands("dynamic_large", dynamic = true, fontScale = 2f)

    private fun exerciseBrands(name: String, dark: Boolean = false, black: Boolean = false,
                               dynamic: Boolean = false, fontScale: Float = 1f) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        val allBrands = listOf(IrBrand(10001, "Alpha", "Alpha", "alpha", 1),
            IrBrand(10002, "Middle", "Middle", "middle", 1), IrBrand(10003, "Zulu", "Zulu", "zulu", 1))
        var brands by mutableStateOf(allBrands)
        var query by mutableStateOf("")
        var loadingCodes by mutableStateOf(false)
        var searching by mutableStateOf(false)
        var clicks = 0
        var actualFontScale = 0f
        compose.setContent {
            actualFontScale = LocalDensity.current.fontScale
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        BrandSelectionView(brands, rememberLazyListState(), query, IrCategory(1, "TV", "TV", "tv"),
                            isLoading = searching || loadingCodes,
                            onSearchChange = { query = it },
                            onBrandClick = { clicks++; loadingCodes = true })
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(fontScale, actualFontScale, 0f)
        val alpha = compose.onNodeWithText("Alpha")
        val rail = compose.onNodeWithContentDescription(app.getString(R.string.screen_brand_index))
        capture("brands_${name}_before")
        alpha.performTouchInput { down(center) }
        // A scroll container defers its press indication until the platform tap timeout.
        compose.mainClock.advanceTimeBy(android.view.ViewConfiguration.getTapTimeout().toLong())
        compose.waitForIdle()
        assertEquals(0, clicks)
        capture("brands_${name}_pressed")
        alpha.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, clicks)
        assertTrue(loadingCodes)
        alpha.assertIsNotEnabled()
        rail.assertIsDisplayed().assertIsNotEnabled()
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertEquals(false, it(25f)) }
        compose.onNodeWithTag("brand_code_loading").assertDoesNotExist()
        alpha.performTouchInput { click() }
        assertEquals(1, clicks)
        capture("brands_${name}_busy")
        compose.runOnIdle { loadingCodes = false; searching = true; query = "a" }
        rail.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("brand_code_loading").assertDoesNotExist()
        compose.runOnIdle { searching = false; query = "" }
        rail.assertIsEnabled()
        rail.performTouchInput { down(androidx.compose.ui.geometry.Offset(center.x, 1f)) }
        compose.waitForIdle()
        val bubble = compose.onNodeWithTag("brand_index_bubble", useUnmergedTree = true)
        bubble.assertIsDisplayed().assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp)
        fun captureBubble(suffix: String) = screenshotDifferences.collectScreenshotDifference {
            bubble.captureRoboImage("src/test/screenshots/expressive_brands_${name}_bubble_$suffix.webp", roborazziOptions = options)
        }
        captureBubble("first")
        rail.performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(center.x, height - 1f)) }
        compose.waitForIdle()
        captureBubble("last")
        rail.performTouchInput { up() }
        compose.waitForIdle()
        bubble.assertDoesNotExist()
        compose.onNodeWithText("Zulu").assertIsDisplayed()
        capture("brands_${name}_after")
        rail.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rail.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.MoveHome) }
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.runOnIdle { brands = emptyList() }
        compose.onNodeWithText(app.getString(R.string.add_brand_empty_category)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_clear_search)).assertDoesNotExist()
        capture("brands_${name}_empty")
        compose.onNode(hasSetTextAction()).performTextInput("Missing")
        compose.onNodeWithText(app.getString(R.string.screen_no_brand_match, "Missing")).assertIsDisplayed()
        val clearSearch = compose.onNodeWithText(app.getString(R.string.screen_clear_search))
        clearSearch.assertIsDisplayed().assertIsEnabled()
        capture("brands_${name}_no_match")
        clearSearch.performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("", query)
        compose.onNodeWithText(app.getString(R.string.screen_clear_search)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.add_brand_empty_category)).assertIsDisplayed()
    }

    @Test
    fun remoteCardMorphKeepsItsNameAndOpensOnlyOnRelease() {
        AppStrings.initialize(app)
        var opened = 0
        val remote = RemoteProfile(id = "expressive_remote", name = "Living room television", category = DeviceCategory.TV)
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(16.dp)) {
                        RemoteCard(remote, onClick = { opened++ }, onToggleFavorite = {}, onDelete = {})
                    }
                }
            }
        }
        val card = compose.onNodeWithText(remote.name)
        capture("card_before")
        compose.mainClock.autoAdvance = false
        card.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(160)
        card.assertIsDisplayed()
        assertEquals(0, opened)
        capture("card_pressed")
        card.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingToolbarKeepsLargeTextActionReachableAndHonorsBusyState() {
        AppStrings.initialize(app)
        val model = IrRemoteModel("expressive_code", 1, "TV", 1, "Example", "Example", 1, "", 1)
        var page by mutableStateOf(AddRemoteUiState(remotes = listOf(model)))
        var saves = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            CodeMatchingActions(page, onMatched = { saves++ }, onConfirmTest = {})
                        }
                    }
                }
            }
        }
        val save = compose.onNodeWithText(app.getString(R.string.screen_use_code))
        save.performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, saves)
        capture("pairing_toolbar_large")
        compose.runOnIdle { page = page.copy(isSendingTest = true) }
        save.assertIsNotEnabled()
        capture("pairing_toolbar_busy")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingAnswersFitNarrowPaneAndCommitOnlyOnce() = exercisePairingAnswers(fontScale = 1f)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingAnswersKeepBothChoicesReachableWithLargeText() = exercisePairingAnswers(fontScale = 2f)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingAnswersStackWhenEqualWidthButtonsCannotFitLongerLabel() =
        exercisePairingAnswers(1f, name = "equal_width", width = 300.dp, canvas = true)

    @Test
    @Config(qualifiers = "en-w480dp-h640dp-port-mdpi")
    fun pairingAnswersStaySideBySideWhenBothLabelsFit() =
        exercisePairingAnswers(1f, name = "side_by_side", width = 440.dp, canvas = true)

    @Test
    @Config(qualifiers = "ja-w320dp-h568dp-mdpi")
    fun pairingAnswersFitJapaneseDarkLargeText() =
        exercisePairingAnswers(2f, name = "dark_ja_large", dark = true, canvas = true)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingAnswersFitAmoledLargeText() =
        exercisePairingAnswers(2f, name = "amoled_large", dark = true, black = true, canvas = true)

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-mdpi")
    fun pairingAnswersFitDynamicLargeText() =
        exercisePairingAnswers(2f, name = "dynamic_large", dynamic = true, canvas = true)

    private fun exercisePairingAnswers(fontScale: Float, name: String? = null,
        width: Dp? = null, dark: Boolean = false, black: Boolean = false,
        dynamic: Boolean = false, canvas: Boolean = false) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        val model = IrRemoteModel("expressive_code", 1, "TV", 1, "Example", "Example", 1, "", 1)
        val power = RemoteButton(id = "expressive_power", label = "Power", iconName = "power")
        var page by mutableStateOf(AddRemoteUiState(
            remotes = listOf(model), testedButton = power, canConfirmTest = true
        ))
        val answers = mutableListOf<Boolean>()
        val paneWidth = width ?: if (fontScale == 1f) 200.dp else 296.dp
        val prefix = "pairing_answers_" + (name ?: if (fontScale == 1f) "narrow" else "large")
        val noResponse = app.getString(R.string.screen_no_response)
        val responded = app.getString(R.string.screen_responded)
        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                val content: @androidx.compose.runtime.Composable () -> Unit = {
                    Surface(Modifier.fillMaxSize(), color = if (canvas) ExpressiveSurface.canvas else androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                        Box(contentAlignment = Alignment.TopCenter) {
                            Column(Modifier.width(paneWidth).verticalScroll(rememberScrollState())) {
                                CodeMatchingActions(page, onMatched = {}, onConfirmTest = { didRespond ->
                                    answers += didRespond
                                    page = page.copy(
                                        testedButton = null,
                                        canConfirmTest = false,
                                        verifiedFunctions = if (didRespond) setOf(power.id) else emptySet(),
                                        observations = mapOf(power.id to PairingObservation(
                                            pairingFingerprint(power),
                                            if (didRespond) PairingResult.VALID else PairingResult.INVALID,
                                            sent = true
                                        ))
                                    )
                                })
                            }
                        }
                    }
                }
                if (canvas) ProvideExpressiveCanvas(content) else content()
            }
        }
        val noResponseNode = compose.onNode(hasText(noResponse) and hasClickAction())
        val respondedNode = compose.onNode(hasText(responded) and hasClickAction())
        fun assertAnswerLayout() {
            compose.onNodeWithTag("pairing_answers_overflow").assertDoesNotExist()
            val noBounds = noResponseNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val yesBounds = respondedNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val groupBounds = compose.onNodeWithTag("pairing_answers_group")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val toolbarBounds = compose.onNodeWithTag("pairing_confirmation_toolbar")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val minimumTouchSize = with(compose.density) { 48.dp.toPx() }
            assertTrue("Both answer buttons keep full 48dp touch height",
                noBounds.height >= minimumTouchSize && yesBounds.height >= minimumTouchSize)
            assertTrue("The answer group contains both answer buttons",
                groupBounds.left <= noBounds.left && groupBounds.right >= noBounds.right &&
                    groupBounds.top <= noBounds.top && groupBounds.bottom >= noBounds.bottom &&
                    groupBounds.left <= yesBounds.left && groupBounds.right >= yesBounds.right &&
                    groupBounds.top <= yesBounds.top && groupBounds.bottom >= yesBounds.bottom)
            assertTrue("Answer buttons do not overlap each other",
                noBounds.right <= yesBounds.left || yesBounds.right <= noBounds.left ||
                    noBounds.bottom <= yesBounds.top || yesBounds.bottom <= noBounds.top)
            assertTrue("The confirmation toolbar remains below the answer group",
                groupBounds.bottom < toolbarBounds.top)
            for (label in listOf(noResponse, responded)) {
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNode(hasText(label) and hasClickAction()).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                    it(layouts)
                }
                assertEquals("Answer labels stay on one line", 1, layouts.single().lineCount)
            }
            if (name == "equal_width") assertTrue(noBounds.bottom <= yesBounds.top)
            if (name == "side_by_side") {
                assertEquals(noBounds.top, yesBounds.top, 0f)
                assertEquals(noBounds.width, yesBounds.width, 1f)
                assertTrue(noBounds.right < yesBounds.left)
            }
        }
        assertAnswerLayout()
        capture("${prefix}_before")
        noResponseNode.performTouchInput { click() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(listOf(false), answers)
            assertEquals(null, page.testedButton)
            assertEquals(PairingResult.INVALID, page.observations.getValue(power.id).result)
            assertEquals(0, page.verifiedCount)
            assertTrue(page.verifiedFunctions.isEmpty())
        }
        compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power")).assertDoesNotExist()
        compose.onNodeWithTag("pairing_answers_group").assertDoesNotExist()
        compose.runOnIdle {
            page = page.copy(testedButton = power, canConfirmTest = true, verifiedFunctions = emptySet(), observations = emptyMap())
        }
        compose.waitForIdle()
        assertAnswerLayout()
        respondedNode.performTouchInput { click() }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(listOf(false, true), answers)
            assertEquals(null, page.testedButton)
            assertEquals(PairingResult.VALID, page.observations.getValue(power.id).result)
            assertEquals(1, page.verifiedCount)
            assertEquals(setOf(power.id), page.verifiedFunctions)
        }
        compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power")).assertDoesNotExist()
        compose.onNodeWithTag("pairing_answers_group").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_use_code)).assertIsDisplayed()
        capture("${prefix}_after")

        compose.runOnIdle {
            page = page.copy(testedButton = power, canConfirmTest = true, verifiedFunctions = emptySet(), observations = emptyMap())
        }
        compose.waitForIdle()
        compose.runOnIdle { page = page.copy(canConfirmTest = false, isSendingTest = true) }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power")).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_use_code)).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(false, true), answers) }
        compose.runOnIdle { page = page.copy(remotes = listOf(model.copy(remoteId = "other_code")), isSendingTest = false, testedButton = null) }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_response_question, "Power")).assertDoesNotExist()
    }
}
