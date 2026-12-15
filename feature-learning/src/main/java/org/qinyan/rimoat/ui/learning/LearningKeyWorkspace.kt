package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R

import org.qinyan.rimoat.i18n.asString

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.components.*

/** One current key, one status region, and a separate fixed action dock. */
@Composable
internal fun LearningKeyWorkspace(
    page: CustomRemoteWizardUiState, learner: () -> LearningState, learnerType: LearnerType,
    available: Boolean, receiveConfirmed: Boolean, mock: Boolean,
    onMock: (Boolean) -> Unit, onSelect: (Int) -> Unit, onAdd: () -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
    receiverNeedsPermission: Boolean = false,
    onSelectReceiver: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    val primaryScroll = rememberScrollState()
    val secondaryScroll = rememberScrollState()
    val key = page.currentKey ?: return
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val motion = AppMotion.current
    val learnedProgress = animateFloatAsState(page.learnedCount.toFloat() / page.keyQueue.size.coerceAtLeast(1), motion.defaultEffectsSpec(), label = "LearnedProgress")
    val status: @Composable ColumnScope.() -> Unit = {
        Surface(
            shape = ExpressiveShapeTokens.Card24,
            color = ExpressiveSurface.card,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(Spacing.large)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        page.remoteName.ifBlank { page.selectedApplianceType.label() },
                        Modifier.weight(1f).padding(end = Spacing.medium),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(stringResource(R.string.screen_learned_position, page.learnedCount, page.keyQueue.size), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.height(Spacing.small))
                Box(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                    LinearWavyProgressIndicator(progress = { learnedProgress.value }, modifier = Modifier.fillMaxWidth(), waveSpeed = 0.dp)
                }
                Spacer(Modifier.height(Spacing.medium))
                HardwareStatusBanner(
                    learnerType, available, { onMock(true) }, receiveConfirmed = receiveConfirmed,
                    onDisableMockMode = if (mock) ({ onMock(false) }) else null, enabled = !page.isTestingTransmit,
                    receiverNeedsPermission = receiverNeedsPermission, onSelectReceiver = onSelectReceiver
                )
                HorizontalDivider(
                    modifier = Modifier.padding(top = Spacing.large),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
                Column(Modifier.fillMaxWidth().padding(top = Spacing.medium)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        StateFade(key.displayLabel(), Modifier.weight(1f)) {
                            Text(it, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        }
                        if (key.status == KeyLearnStatus.CAPTURED || key.status == KeyLearnStatus.LEARNED) {
                            ActionIconButton(stringResource(R.string.screen_rerecord), onRecord, enabled = available && !page.isTestingTransmit) {
                                Icon(Icons.Rounded.Replay, contentDescription = null)
                            }
                        } else Spacer(Modifier.size(48.dp))
                    }
                    Spacer(Modifier.height(Spacing.small))
                    StateSwap(key.status, crossfade = false, compact = true, enterSpec = motion.fastEffectsSpec()) { status ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.CenterStart) {
                            when (status) {
                                KeyLearnStatus.LEARNING -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.large)) {
                                    Text(
                                        if (learnerType == LearnerType.MOCK) stringResource(R.string.screen_simulated_receive) else stringResource(R.string.screen_press_original),
                                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    LearningReceiverCountdown(learner)
                                }
                                KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                                    Text(
                                        stringResource(when {
                                            key.needsRerecord -> R.string.learning_demo_preview
                                            status == KeyLearnStatus.LEARNED -> R.string.screen_learned
                                            else -> R.string.screen_signal_received
                                        }),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                    key.capturedSignal?.let { signal ->
                                        IrWaveformPreview(signal)
                                    }
                                }
                                else -> Text(
                                    if (status == KeyLearnStatus.SKIPPED) stringResource(R.string.screen_skipped) else stringResource(R.string.screen_awaiting_record),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                    InlineNotice(page.learningNotice) { notice ->
                        Text(notice.asString(), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    InlineNotice(page.errorMessage) { error ->
                        Text(
                            error.asString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
            }
        }
    }
    val labels = page.keyQueue.map { it.displayLabel() }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val labelWidth = remember(labels, labelStyle, density, textMeasurer) {
        labels.maxOfOrNull { textMeasurer.measure(it, labelStyle, softWrap = false).size.width } ?: 0
    }
    val minimumKeyWidth = with(density) { labelWidth.toDp() } + 80.dp
    val gridHeader: @Composable (Boolean) -> Unit = { withBottomPadding ->
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (withBottomPadding) Spacing.small else 0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeader(stringResource(R.string.screen_buttons), Modifier.weight(1f).padding(horizontal = 4.dp))
            ActionIconButton(stringResource(R.string.screen_add_button), onAdd) { Icon(Icons.Rounded.Add, contentDescription = null) }
        }
    }
    val keyGrid: @Composable ColumnScope.() -> Unit = {
        gridHeader(true)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (3 downTo 1).first { maxWidth >= minimumKeyWidth * it + 8.dp * (it - 1) || it == 1 }
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.small), modifier = Modifier.selectableGroup().padding(bottom = Spacing.medium)) {
            page.keyQueue.chunked(columns).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small), modifier = Modifier.fillMaxWidth()) {
                    row.forEachIndexed { columnIndex, item ->
                        val index = rowIndex * columns + columnIndex
                        LearningKeyTile(item, labels[index], page.currentIndex == index,
                            onSelect = { onSelect(index) }, modifier = Modifier.weight(1f))
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        }
    }
    val wide = rememberWideLayout()
    BoxWithConstraints(modifier) {
        val lazyKeys = page.keyQueue.size > 32
        val lazyGrid: @Composable (Modifier, Boolean) -> Unit = { gridModifier, withStatus ->
            BoxWithConstraints(gridModifier) {
                val cellWidth = maxOf(minimumKeyWidth, (maxWidth - 16.dp) / 3).coerceAtMost(maxWidth)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(cellWidth),
                    modifier = Modifier.fillMaxSize().testTag("learning_key_grid").selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    contentPadding = PaddingValues(bottom = Spacing.medium)
                ) {
                    if (withStatus) item(span = { GridItemSpan(maxLineSpan) }) {
                        Column { status(); Spacer(Modifier.height(Spacing.small)) }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) { gridHeader(false) }
                    itemsIndexed(page.keyQueue, key = { _, item -> item.id }) { index, item ->
                        LearningKeyTile(item, labels[index], page.currentIndex == index, { onSelect(index) })
                    }
                }
            }
        }
        if (wide) {
            TwoPaneLayout(Modifier.fillMaxSize(),
                primary = {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(primaryScroll).padding(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        status()
                        actions()
                    }
                },
                secondary = {
                    if (lazyKeys) lazyGrid(Modifier.fillMaxSize().padding(Spacing.small), false)
                    else Column(Modifier.fillMaxSize().verticalScroll(secondaryScroll).padding(Spacing.small)) { keyGrid() }
                })
        } else if (lazyKeys) {
            lazyGrid(Modifier.fillMaxSize().padding(horizontal = Spacing.large, vertical = Spacing.small), true)
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(primaryScroll).padding(horizontal = Spacing.large, vertical = Spacing.small)) {
                status()
                Spacer(Modifier.height(Spacing.large))
                keyGrid()
            }
        }
    }
}

@Composable
private fun LearningKeyTile(
    item: WizardKeyItem, label: String, current: Boolean, onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val motion = AppMotion.current
    val learned = item.status == KeyLearnStatus.LEARNED && !item.needsRerecord
    val container by animateColorAsState(
        when {
            current -> MaterialTheme.colorScheme.primary
            learned -> MaterialTheme.colorScheme.primaryContainer
            else -> ExpressiveSurface.card
        },
        motion.fastEffectsSpec(), label = "LearnedKeyColor")
    val content = when {
        current -> MaterialTheme.colorScheme.onPrimary
        learned -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val keyStateDescription = stringResource(if (item.needsRerecord) R.string.learning_demo_rerecord else when (item.status) {
        KeyLearnStatus.LEARNED -> R.string.screen_learned
        KeyLearnStatus.CAPTURED -> R.string.screen_awaiting_confirm
        KeyLearnStatus.LEARNING -> R.string.screen_receiving
        KeyLearnStatus.SKIPPED -> R.string.screen_skipped
        KeyLearnStatus.PENDING -> R.string.screen_unlearned
    })
    val interactionSource = remember { MutableInteractionSource() }
    val keyShape = rememberExpressiveShape(interactionSource, MaterialTheme.shapes.large, ExpressiveShapeTokens.KeyPressed22)
    Surface(
        shape = keyShape,
        color = container,
        contentColor = content,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(keyShape)
            .selectable(
                selected = current,
                interactionSource = interactionSource,
                indication = ripple(),
                role = Role.RadioButton
            ) {
                HapticHelper.performSelection(haptic, context)
                onSelect()
            }
            .semantics {
                stateDescription = keyStateDescription
            }
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.medium, vertical = Spacing.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (learned || item.needsRerecord) {
                Icon(if (item.needsRerecord) Icons.Rounded.Replay else Icons.Rounded.Check, null, Modifier.size(16.dp))
                Spacer(Modifier.width(Spacing.compact))
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LearningReceiverCountdown(learner: () -> LearningState) {
    val listening = learner() as? LearningState.Listening
    // Keep the last countdown during the handoff from listening to a received signal.
    var lastListening by remember { mutableStateOf<LearningState.Listening?>(null) }
    if (listening != null) lastListening = listening
    val shown = lastListening
    StateSwap(shown, contentKey = { it != null }, crossfade = false, compact = true) { value ->
        if (value != null) {
            IrListeningRipple(remainingSeconds = value.remainingSeconds, totalSeconds = value.totalSeconds)
        } else {
            val preparing = stringResource(R.string.learning_receiver_preparing)
            Box(Modifier.widthIn(min = 96.dp).heightIn(min = 96.dp)
                .semantics { contentDescription = preparing; liveRegion = LiveRegionMode.Polite }, contentAlignment = Alignment.Center) {
                ContainedLoadingIndicator(modifier = Modifier.size(56.dp).testTag("learning_receiver_preparing"))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LearningKeyActions(
    page: CustomRemoteWizardUiState, available: Boolean, onRecord: () -> Unit,
    onCancel: () -> Unit, onSkip: () -> Unit, onConfirm: () -> Unit, onTest: () -> Unit,
    inPane: Boolean = false
) {
    val key = page.currentKey ?: return
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val docked = !inPane
    ExpandSection(visible = available, modifier = Modifier.fillMaxWidth()) {
        StateSwap(
            key.status,
            crossfade = false,
            compact = true,
            contentAlignment = Alignment.BottomStart,
            enterSpec = AppMotion.current.fastEffectsSpec()
        ) { status ->
            when (status) {
                KeyLearnStatus.LEARNING -> LearningActionBar(
                    primaryLabel = stringResource(R.string.screen_cancel_receive),
                    docked = docked,
                    primary = { actionModifier ->
                        FilledTonalButton(
                            onClick = { HapticHelper.performSelection(haptic, context); onCancel() },
                            shapes = ButtonDefaults.shapes(), modifier = actionModifier.heightIn(min = 52.dp)
                        ) { Text(stringResource(R.string.screen_cancel_receive)) }
                    }
                )
                KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED -> LearningActionBar(
                    primaryLabel = stringResource(R.string.screen_confirm_continue),
                    secondaryLabel = stringResource(R.string.screen_test_transmit),
                    docked = docked,
                    secondary = { actionModifier ->
                        val testLabel = stringResource(R.string.screen_test_transmit)
                        val sendingLabel = stringResource(R.string.screen_sending)
                        FilledTonalButton(
                            onClick = onTest, shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp).testTag("learning_test_transmit_button"),
                            enabled = !page.isTestingTransmit
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.alpha(0f).clearAndSetSemantics {}
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(testLabel)
                                }
                                StateFade(page.isTestingTransmit) { testing ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (testing) ExpressiveButtonLoadingIndicator()
                                        else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(Spacing.small))
                                        Text(if (testing) sendingLabel else testLabel)
                                    }
                                }
                            }
                        }
                    },
                    primary = { actionModifier ->
                        Button(
                            onClick = { HapticHelper.performRemoteClick(haptic, context); onConfirm() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp),
                            enabled = !page.isTestingTransmit,
                            contentPadding = PaddingValues(horizontal = Spacing.medium, vertical = Spacing.medium)
                        ) { Text(stringResource(R.string.screen_confirm_continue), textAlign = TextAlign.Center) }
                    }
                )
                else -> LearningActionBar(
                    primaryLabel = stringResource(R.string.screen_record_signal),
                    secondaryLabel = stringResource(R.string.screen_skip),
                    docked = docked,
                    secondary = { actionModifier ->
                        TextButton(
                            onClick = { HapticHelper.performSelection(haptic, context); onSkip() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp)
                        ) { Text(stringResource(R.string.screen_skip)) }
                    },
                    primary = { actionModifier ->
                        Button(onRecord, shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp), enabled = available) {
                            Text(stringResource(R.string.screen_record_signal), textAlign = TextAlign.Center)
                        }
                    }
                )
            }
        }
    }
}
