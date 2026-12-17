package org.qinyan.rimoat

import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState
import org.qinyan.rimoat.ui.learning.KeyLearnStatus
import org.qinyan.rimoat.ui.learning.WizardKeyItem
import org.qinyan.rimoat.ui.learning.WizardStep
import org.qinyan.rimoat.ui.motion.backPreview
import org.qinyan.rimoat.ui.motion.motionKey
import org.qinyan.rimoat.ui.motion.motionOrder
import org.qinyan.rimoat.ui.motion.pageOffset
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState

class MotionNavigationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun rotationCollectionIgnoresSearchLoadingAndTestFeedbackButTracksStepAndBrand() = runBlocking {
        val initial = AddRemoteUiState()
        val brand = IrBrand(12, "品牌", "Brand", "brand", 1)
        val matching = initial.copy(step = AddRemoteStep.WIZARD, selectedBrand = brand)
        val states = flowOf(
            initial,
            initial.copy(brandSearchQuery = "query", isLoading = true),
            initial.copy(isSendingTest = true, customRemoteName = "Living room"),
            matching,
            matching.copy(isSendingTest = true, canConfirmTest = true),
            matching.copy(selectedBrand = brand.copy(nameEn = "Renamed brand")),
            matching.copy(selectedBrand = brand.copy(brandIdx = 24)),
            matching.copy(step = AddRemoteStep.CONFIRM),
            initial
        ).rotationStates().toList()
        assertEquals(listOf(
            AddRemoteRotationState(AddRemoteStep.CATEGORY, null),
            AddRemoteRotationState(AddRemoteStep.WIZARD, 12),
            AddRemoteRotationState(AddRemoteStep.WIZARD, 24),
            AddRemoteRotationState(AddRemoteStep.CONFIRM, 12),
            AddRemoteRotationState(AddRemoteStep.CATEGORY, null)
        ), states)
    }

    @Test fun rootBackStackNeverPopsRemoteListAndReturnsFromChildFlows() {
        val stack = mutableListOf<NavKey>(AppScreen.RemoteList)
        assertNull(AppBackStackOperations.pop(stack))
        assertEquals(listOf(AppScreen.RemoteList), stack)

        val wizard = AppScreen.CustomRemoteWizard(sessionId = "test")
        AppBackStackOperations.push(stack, wizard)
        assertEquals(listOf(AppScreen.RemoteList, wizard), stack)
        assertEquals(wizard, AppBackStackOperations.pop(stack))
        assertEquals(listOf(AppScreen.RemoteList), stack)

        val add = AppScreen.AddRemote(sessionId = "add-1")
        AppBackStackOperations.push(stack, add)
        assertEquals(add, AppBackStackOperations.pop(stack))
        assertEquals(listOf(AppScreen.RemoteList), stack)

        val control = AppScreen.RemoteControl("tv")
        AppBackStackOperations.push(stack, control)
        assertEquals(control, AppBackStackOperations.pop(stack))
        assertEquals(listOf(AppScreen.RemoteList), stack)
    }

    @Test fun differentWizardSessionsAddSessionsAndRemotesHaveIndependentNavContentKeys() {
        assertNotEquals(
            AppScreen.CustomRemoteWizard(sessionId = "a").navContentKey(),
            AppScreen.CustomRemoteWizard(sessionId = "b").navContentKey()
        )
        assertNotEquals(
            AppScreen.AddRemote(sessionId = "a").navContentKey(),
            AppScreen.AddRemote(sessionId = "b").navContentKey()
        )
        assertNotEquals(
            AppScreen.RemoteControl("a").navContentKey(),
            AppScreen.RemoteControl("b").navContentKey()
        )
    }

    @Test fun multiEntryRoomsRouteUnwindsToActualCaller() {
        val viaSettings = mutableListOf<NavKey>(AppScreen.RemoteList)
        AppBackStackOperations.push(viaSettings, AppScreen.Settings)
        AppBackStackOperations.push(viaSettings, AppScreen.Rooms)
        AppBackStackOperations.pop(viaSettings)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.Settings), viaSettings)

        val viaHomeSearch = mutableListOf<NavKey>(AppScreen.RemoteList)
        AppBackStackOperations.push(viaHomeSearch, AppScreen.Rooms)
        AppBackStackOperations.pop(viaHomeSearch)
        assertEquals(listOf(AppScreen.RemoteList), viaHomeSearch)
    }

    @Test fun settingsChainAndExternalReplacementMaintainCleanBackStack() {
        val stack = mutableListOf<NavKey>(AppScreen.RemoteList)
        AppBackStackOperations.push(stack, AppScreen.Settings)
        AppBackStackOperations.push(stack, AppScreen.About)
        AppBackStackOperations.push(stack, AppScreen.OpenSourceLicenses)
        assertEquals(
            listOf(AppScreen.RemoteList, AppScreen.Settings, AppScreen.About, AppScreen.OpenSourceLicenses),
            stack
        )

        AppBackStackOperations.replaceWithExternalDestination(stack, AppScreen.RemoteControl("ac-1"))
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.RemoteControl("ac-1")), stack)

        AppBackStackOperations.returnToRoot(stack)
        assertEquals(listOf(AppScreen.RemoteList), stack)
    }

    @Test fun serializableRoutesRoundTripWithInitialBrandArguments() {
        val brand = IrBrand(59, "索尼", "Sony", "suoni", 158)
        val routes: List<AppScreen> = listOf(
            AppScreen.RemoteList,
            AppScreen.Rooms,
            AppScreen.Trash,
            AppScreen.Settings,
            AppScreen.LauncherShortcuts,
            AppScreen.About,
            AppScreen.OpenSourceLicenses,
            AppScreen.RemoteControl("living-tv"),
            AppScreen.EditRemoteBrand("living-tv"),
            AppScreen.AddRemote(sessionId = "add-brand", initialBrand = brand),
            AppScreen.CustomRemoteWizard(
                category = DeviceCategory.TV,
                sessionId = "sess-brand",
                initialBrand = brand
            ),
            AppScreen.CustomRemoteWizard(
                category = DeviceCategory.CUSTOM,
                sessionId = "sess-plain"
            )
        )
        routes.forEach { route ->
            val encoded = json.encodeToString(AppScreen.serializer(), route)
            val decoded = json.decodeFromString(AppScreen.serializer(), encoded)
            assertEquals(route, decoded)
        }
    }

    @Test fun matchingPreviewPreservesQueryAndMovesBackExactlyOneStep() {
        for (step in AddRemoteStep.entries.drop(1)) {
            val state = AddRemoteUiState(step = step, brandSearchQuery = "格力", customRemoteName = "客厅")
            val preview = requireNotNull(state.backPreview())
            assertEquals(step.ordinal - 1, preview.step.ordinal)
            assertEquals("格力", preview.brandSearchQuery)
            assertEquals("客厅", preview.customRemoteName)
            assertEquals(step, state.step)
        }
        assertNull(AddRemoteUiState().backPreview())
    }

    @Test fun inFlightSaveOrTransmissionCannotPreviewAnUnreachableDestination() {
        assertNull(AddRemoteUiState(step = AddRemoteStep.CONFIRM, isSaving = true).backPreview())
        assertNull(AddRemoteUiState(step = AddRemoteStep.WIZARD, isSendingTest = true).backPreview())
        assertNull(AddRemoteUiState(step = AddRemoteStep.WIZARD, isAutoSweeping = true).backPreview())
        assertNull(CustomRemoteWizardUiState(step = WizardStep.REVIEW, isSaving = true).backPreview())
        assertNull(CustomRemoteWizardUiState(step = WizardStep.LEARNING, isRestoring = true).backPreview())
    }

    @Test fun learningKeysShareOnePageAndBackPreviewsSetupWithoutChangingCapturedData() {
        val queue = listOf(WizardKeyItem(label = "电源", status = KeyLearnStatus.LEARNED), WizardKeyItem(label = "音量"))
        val current = CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "客厅", keyQueue = queue, currentIndex = 1)
        assertEquals(current.motionKey, current.copy(currentIndex = 0).motionKey)
        val preview = requireNotNull(current.backPreview())
        assertEquals(WizardStep.SETUP, preview.step)
        assertSame(queue, preview.keyQueue)
        assertEquals(1, current.currentIndex)
        assertNull(preview.backPreview())
    }

    @Test fun reviewBackPreviewsTheActualLastLearningIndex() {
        val review = CustomRemoteWizardUiState(step = WizardStep.REVIEW,
            keyQueue = List(4) { WizardKeyItem(label = "$it") }, currentIndex = 2)
        val preview = requireNotNull(review.backPreview())
        assertEquals(WizardStep.LEARNING, preview.step)
        assertEquals(2, preview.currentIndex)
        assertTrue(preview.motionOrder < review.motionOrder)
    }

    @Test fun forwardAndBackHaveContinuousMirroredEndpoints() {
        for (direction in listOf(1f, -1f)) {
            assertEquals(0f, pageOffset(0f, true, false, direction), 0f)
            assertEquals(0f, pageOffset(1f, false, false, direction), 0f)
            for (p in listOf(0f, .25f, .5f, .75f, 1f)) {
                assertEquals(pageOffset(p, true, true, direction),
                    pageOffset(1f - p, false, false, direction), .00001f)
                assertEquals(pageOffset(p, false, true, direction),
                    pageOffset(1f - p, true, false, direction), .00001f)
            }
        }
    }

    @Test fun rightEdgeFollowsTheFingerToTheLeftAndCancelRestoresOrigin() {
        assertTrue(pageOffset(.4f, true, true, -1f) < 0f)
        assertTrue(pageOffset(.4f, false, true, -1f) > 0f)
        assertEquals(0f, pageOffset(0f, true, true, -1f), 0f)
        assertEquals(0f, pageOffset(0f, true, true, 1f), 0f)
    }

    @Test fun slideOffsetPreservesSpringMotionPastTheEndpoints() {
        for (direction in listOf(1f, -1f)) {
            assertTrue(direction * pageOffset(1.0001f, false, false, direction) < 0f)
            assertTrue(direction * pageOffset(-0.0001f, true, true, direction) < 0f)
        }
    }
}
