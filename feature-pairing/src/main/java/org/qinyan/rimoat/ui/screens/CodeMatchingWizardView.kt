@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.ExpressiveDockedActionBar
import org.qinyan.rimoat.ui.components.isPowerKey

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.isAvailableForPairing

internal fun pairingKeys(state: AddRemoteUiState): List<RemoteButton> {
    val preview = state.allPreviewButtons
    val preferred = listOfNotNull(state.primaryTestKey, state.secondaryTestKey).map { test ->
        // Keep the original draft identity when the catalog only added display metadata.
        val actual = preview.firstOrNull { it.id == test.id }
        if (actual == null || test.copy(key = actual.key, catalogLabel = actual.catalogLabel) == actual) test else actual
    }
    return (preferred + preview).distinctBy { it.id }
}

internal fun recommendedPairingKeys(keys: List<RemoteButton>, ranked: List<String>): List<RemoteButton> {
    val available = keys.filter { it.isAvailableForPairing() }
    val byId = available.associateBy { it.id }
    return (ranked.mapNotNull(byId::get) + available.filter { it.label.toIntOrNull() == null } + available)
        .distinctBy { it.id }.take(6)
}

internal fun pairingKeyGroup(button: RemoteButton, context: Context): String = when {
    button.label.toIntOrNull() in 0..9 -> context.getString(R.string.screen_number_keys)
    button.isPowerKey() -> context.getString(R.string.screen_power_group)
    button.key in pairingNavigationKeys -> context.getString(R.string.screen_navigation_sources)
    button.key in pairingVolumeChannelKeys -> context.getString(R.string.screen_volume_channels)
    else -> context.getString(remoteFunctionGroup(button).labelRes)
}

private val pairingNavigationKeys = setOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT,
    ButtonKey.OK, ButtonKey.BACK, ButtonKey.HOME, ButtonKey.MENU, ButtonKey.SOURCE, ButtonKey.INFO)
private val pairingVolumeChannelKeys = setOf(ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE,
    ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN)

@Composable
fun CodeMatchingWizardView(
    state: AddRemoteUiState,
    onTestKey: (RemoteButton) -> Unit,
    onNextModel: () -> Unit,
    onPrevModel: () -> Unit,
    onMatched: () -> Unit,
    onConfirmTest: (Boolean) -> Unit = {},
    showActions: Boolean = true
) {
    val context = LocalContext.current
    val busy = state.isSendingTest || state.isLoading
    val prevCodeLabel = stringResource(R.string.screen_previous_code)
    val nextCodeLabel = stringResource(R.string.screen_next_code)
    val wide = rememberWideLayout()
    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    val navigation: @Composable () -> Unit = {
        Surface(
            shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
            color = ExpressiveSurface.card,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (wide) 0.dp else Spacing.large, vertical = Spacing.small)
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.small, vertical = Spacing.small), verticalAlignment = Alignment.CenterVertically) {
                ActionIconButton(prevCodeLabel, onPrevModel, enabled = !busy && state.currentRemoteIndex > 0) {
                    Icon(Icons.AutoMirrored.Rounded.NavigateBefore, contentDescription = null)
                }
                Text(
                    stringResource(R.string.screen_code_position, state.currentRemoteIndex + 1, state.remotes.size),
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                ActionIconButton(nextCodeLabel, onNextModel, enabled = !busy && state.currentRemoteIndex < state.remotes.lastIndex) {
                    Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = null)
                }
            }
        }
    }
    val keysContent: @Composable () -> Unit = {
        MotionContent(
            targetState = state,
            contentKey = { it.currentRemote?.remoteId ?: "empty" },
            isBack = { from, to -> to.currentRemoteIndex < from.currentRemoteIndex },
            discardSavedStateOnExit = { true },
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val pageBusy = page.isSendingTest || page.isLoading
            val keys = remember(page.primaryTestKey, page.secondaryTestKey, page.allPreviewButtons) { pairingKeys(page) }
            val orderedIds = page.distinguishingKeys.toList()
            val recommended = remember(keys, orderedIds) {
                recommendedPairingKeys(keys, orderedIds)
            }
            val measurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge
            val density = LocalDensity.current
            val locales = LocalConfiguration.current.locales.toLanguageTags()
            val minimumWidth = remember(keys, style, density, locales, context, measurer) {
                with(density) {
                    (keys.maxOfOrNull { measurer.measure(localizedButtonLabel(it, context), style, softWrap = false).size.width } ?: 0).toDp()
                }.plus(Spacing.large).coerceAtLeast(80.dp)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = (((maxWidth - Spacing.extraLarge) + Spacing.medium) / (minimumWidth + Spacing.medium)).toInt().coerceIn(1, 3)
            RemoteControlPages(recommended.isNotEmpty() && keys.size > recommended.size, labels = listOf(stringResource(R.string.screen_test_keys), stringResource(R.string.screen_all_keys)),
                selectedPage = selectedPage, onPageSelected = { selectedPage = it }) { all ->
                val groups = if (all || recommended.isEmpty()) keys.groupBy { pairingKeyGroup(it, context) } else linkedMapOf("" to recommended)
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        horizontal = if (wide) 0.dp else Spacing.large,
                        vertical = Spacing.medium
                    ),
                    verticalArrangement = Arrangement.spacedBy(Spacing.large)
                ) {
                    groups.entries.forEach { (name, buttons) ->
                        item(key = "group_$name") {
                            Surface(
                                shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
                                color = ExpressiveSurface.card,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(Spacing.large),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                                ) {
                                    if (name.isNotBlank()) {
                                        SectionHeader(name)
                                    }
                                    buttons.chunked(columns).forEach { row ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                                            row.forEach { button ->
                                                val motion = AppMotion.current
                                                val observation = page.observations[button.id]
                                                val result = observation?.result
                                                val isPending = page.testedButton?.id == button.id &&
                                                    (page.isSendingTest || page.canConfirmTest)
                                                val isValid = result == PairingResult.VALID && !isPending
                                                val isInvalid = result == PairingResult.INVALID && !isPending
                                                val statusLabel = stringResource(when (result) {
                                                    PairingResult.VALID -> R.string.pairing_result_valid
                                                    PairingResult.INVALID -> R.string.pairing_result_invalid
                                                    else -> R.string.pairing_result_untested
                                                })
                                                val showBadge = isValid || isInvalid
                                                var lastBadgeResult by remember {
                                                    mutableStateOf(result.takeIf { it == PairingResult.VALID || it == PairingResult.INVALID })
                                                }
                                                if (showBadge) lastBadgeResult = result
                                                RemoteButtonView(
                                                    localizedButtonLabel(button, context),
                                                    button.iconName,
                                                    { onTestKey(button) },
                                                    Modifier.weight(1f),
                                                    enabled = !pageBusy && button.isAvailableForPairing(),
                                                    currentState = statusLabel,
                                                    active = isPending,
                                                    isToggle = false,
                                                    variant = RemoteButtonVariant.STANDARD,
                                                    diameter = RemoteControlSizes.RegularDiameter,
                                                    buttonId = button.id,
                                                    builtinLabel = button.builtinLabel,
                                                    buttonKey = button.key,
                                                    containerColor = if (isValid) MaterialTheme.colorScheme.primaryContainer else null,
                                                    contentColor = if (isValid) MaterialTheme.colorScheme.onPrimaryContainer else null,
                                                    badge = {
                                                        androidx.compose.animation.AnimatedVisibility(
                                                            visible = showBadge,
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .clearAndSetSemantics { },
                                                            enter = scaleIn(
                                                                animationSpec = motion.fastSpatialSpec(),
                                                                initialScale = 0.6f
                                                            ) + fadeIn(motion.fastEffectsSpec()),
                                                            exit = scaleOut(
                                                                animationSpec = AppMotion.compactLayoutSpatialSpec(),
                                                                targetScale = 0.6f
                                                            ) + fadeOut(motion.fastEffectsSpec())
                                                        ) {
                                                            val shownResult = if (showBadge) result else lastBadgeResult
                                                            if (shownResult == PairingResult.VALID || shownResult == PairingResult.INVALID) {
                                                                val badgeValid = shownResult == PairingResult.VALID
                                                                Box(
                                                                    modifier = Modifier
                                                                        .size(20.dp)
                                                                        .background(ExpressiveSurface.card, CircleShape)
                                                                        .padding(2.dp)
                                                                        .background(
                                                                            if (badgeValid) MaterialTheme.colorScheme.primary
                                                                            else MaterialTheme.colorScheme.error,
                                                                            CircleShape
                                                                        ),
                                                                    contentAlignment = Alignment.Center
                                                                ) {
                                                                    Icon(
                                                                        imageVector = if (badgeValid) Icons.Rounded.Check else Icons.Rounded.Close,
                                                                        contentDescription = null,
                                                                        tint = if (badgeValid) MaterialTheme.colorScheme.onPrimary
                                                                        else MaterialTheme.colorScheme.onError,
                                                                        modifier = Modifier.size(12.dp)
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                )
                                            }
                                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
            }
    }
    if (wide) {
        TwoPaneLayout(
            modifier = Modifier.fillMaxSize(),
            primary = keysContent,
            secondary = {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    navigation()
                    if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
                }
            }
        )
    } else {
        Column(Modifier.fillMaxSize()) {
            navigation()
            Box(Modifier.weight(1f).fillMaxWidth()) { keysContent() }
            if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
        }
    }
}

@Composable
fun CodeMatchingActions(state: AddRemoteUiState, onMatched: () -> Unit, onConfirmTest: (Boolean) -> Unit) {
    val wide = rememberWideLayout()
    val motion = AppMotion.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val noResponse = stringResource(R.string.screen_no_response)
    val responded = stringResource(R.string.screen_responded)
    val busy = state.isSendingTest || state.isLoading
    val currentQuestion = if (state.canConfirmTest) {
        state.testedButton?.let { localizedButtonLabel(it, context) }
    } else null
    var lastQuestion by remember { mutableStateOf<String?>(null) }
    if (currentQuestion != null) lastQuestion = currentQuestion
    val visible = currentQuestion != null
    val actionContent: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            AnimatedVisibility(
                visible = visible,
                modifier = Modifier.fillMaxWidth(),
                enter = expandVertically(AppMotion.layoutSpatialSpec(), expandFrom = Alignment.Bottom) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(AppMotion.layoutSpatialSpec(), shrinkTowards = Alignment.Bottom) + fadeOut(motion.fastEffectsSpec())
            ) {
                lastQuestion?.let { question ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                        Text(
                            stringResource(R.string.screen_response_question, question),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        val canAnswer = state.canConfirmTest && !busy && state.testedButton != null
                        val measurer = rememberTextMeasurer()
                        val labelStyle = MaterialTheme.typography.labelLarge
                        val density = LocalDensity.current
                        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
                        val contentPadding = ButtonDefaults.ContentPadding
                        val sideBySideWidth = remember(noResponse, responded, labelStyle, density, layoutDirection, measurer, contentPadding) {
                            val labelWidth = with(density) {
                                maxOf(
                                    measurer.measure(noResponse, labelStyle, softWrap = false).size.width,
                                    measurer.measure(responded, labelStyle, softWrap = false).size.width
                                ).toDp()
                            }
                            (labelWidth + contentPadding.calculateLeftPadding(layoutDirection) +
                                contentPadding.calculateRightPadding(layoutDirection)) * 2 + Spacing.medium
                        }
                        BoxWithConstraints(
                            Modifier.fillMaxWidth().testTag("pairing_answers_group")
                        ) {
                            val answerNo = {
                                HapticHelper.performSelection(haptic, context)
                                onConfirmTest(false)
                            }
                            val answerYes = {
                                HapticHelper.performSelection(haptic, context)
                                onConfirmTest(true)
                            }
                            if (maxWidth >= sideBySideWidth) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                                ) {
                                    TextButton(
                                        onClick = answerNo,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(noResponse, textAlign = TextAlign.Center) }
                                    FilledTonalButton(
                                        onClick = answerYes,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(responded, textAlign = TextAlign.Center) }
                                }
                            } else {
                                Column(
                                    Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    TextButton(
                                        onClick = answerNo,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(noResponse, textAlign = TextAlign.Center) }
                                    FilledTonalButton(
                                        onClick = answerYes,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(responded, textAlign = TextAlign.Center) }
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().testTag("pairing_confirmation_toolbar")) {
                Button(
                    onClick = onMatched,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    enabled = state.currentRemote != null && !busy,
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.screen_use_code)) }
            }
        }
    }
    if (wide) {
        Surface(
            shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
            color = ExpressiveSurface.card
        ) {
            Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.page, vertical = Spacing.large)) {
                actionContent()
            }
        }
    } else {
        ExpressiveDockedActionBar {
            actionContent()
        }
    }
}
