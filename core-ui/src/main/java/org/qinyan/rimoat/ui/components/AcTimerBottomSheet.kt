package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.AC_TIMER_MILLIS_PER_MINUTE
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerDraftPreview
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.previewAcTimerDraft
import org.qinyan.rimoat.i18n.localizedAcTimerSummary
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.i18n.localizedTimerEpochLabel
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Optional clock override provided by control screens and tests for deterministic timer display. */
val LocalTimerNowMillis = staticCompositionLocalOf<(() -> Long)?> { null }

fun defaultTimerNowMillis(): Long = System.currentTimeMillis()

internal fun timerPresets(options: List<Int>): List<Int> =
    listOf(30, 60, 120, 240, 480).filter { it in options }.take(4)

private val TimerPresetRigidHorizontalPadding = 6.dp
private val TimerPresetCompressibleHorizontalPadding = 10.dp
private val TimerPresetCompressionLimit = 6.dp

internal fun timerSliderOptions(options: List<Int>): List<Int> =
    if (options.size <= 49) options else options.filter { it % 30 == 0 }

internal fun CoroutineScope.hideTimerSheet(hide: suspend () -> Unit, onDismiss: () -> Unit) =
    launch { hide() }.also { job -> job.invokeOnCompletion { onDismiss() } }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimerDurationSlider(options: List<Int>, selected: Int, enabled: Boolean,
    onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val durationLabel = stringResource(R.string.control_timer_duration)
    val selectedDurationLabel = localizedTimerDurationLabel(options[selected], context)
    val stops = remember(options) { timerSliderOptions(options) }
    val selectedStop = stops.indices.minBy { abs(stops[it] - options[selected]) }
    key(stops) {
        val sliderState = rememberSliderState(
            value = selectedStop.toFloat(), steps = stops.size - 2,
            trackRange = 0f..stops.lastIndex.toFloat()
        )
        LaunchedEffect(selectedStop) {
            if (sliderState.value.roundToInt() != selectedStop) sliderState.value = selectedStop.toFloat()
        }
        Slider(state = sliderState, onValueChange = { value ->
            val next = options.indexOf(stops[value.roundToInt().coerceIn(stops.indices)])
            if (next != selected) {
                onSelect(next)
                // One tick per changed stop, capped by the shared 60ms selection throttle.
                HapticHelper.performSelection(context = context)
            }
        }, modifier = modifier.semantics {
            contentDescription = durationLabel; stateDescription = selectedDurationLabel
        }, enabled = enabled)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AcTimerBottomSheet(
    options: List<Int>,
    currentMinutes: Int,
    powerOn: Boolean,
    onDismiss: () -> Unit,
    onSend: (Int) -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis,
    committedSettings: AcSettings? = null,
    isDemonstrating: Boolean = false
) {
    if (options.size < 2) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val initialDraftTarget = rememberSaveable(
        options,
        currentMinutes,
        committedSettings?.timerSentAtEpochMs,
        committedSettings?.timerStateUncertain
    ) {
        when (committedSettings?.evaluateTimerRecord(nowMillis())) {
            is AcTimerRecordState.PastEstimatedTime,
            is AcTimerRecordState.Uncertain -> 60
            else -> currentMinutes.takeIf { it > 0 } ?: 60
        }
    }
    var selected by rememberSaveable(options, currentMinutes, initialDraftTarget) {
        mutableIntStateOf(options.indices.minBy { abs(options[it] - initialDraftTarget) })
    }
    val minutes = options[selected.coerceIn(options.indices)]
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val durationText = localizedTimerDurationLabel(minutes, context)
    var sending by remember { mutableStateOf(false) }
    val timeFormatter = rememberLocalizedDateTimeFormatter(includeDate = false)
    val dateTimeFormatter = rememberLocalizedDateTimeFormatter(includeDate = true)
    val now by produceState(nowMillis(), nowMillis) {
        while (true) {
            val current = nowMillis()
            value = current
            val remainder = Math.floorMod(current, AC_TIMER_MILLIS_PER_MINUTE)
            delay(AC_TIMER_MILLIS_PER_MINUTE - remainder)
        }
    }
    val recordState = committedSettings?.evaluateTimerRecord(now)
    val hasCommittedRecord = recordState != null && recordState !is AcTimerRecordState.None
    fun select(index: Int) { selected = index; HapticHelper.performSelection(context = context) }
    fun send(value: Int) {
        if (sending) return
        sending = true
        HapticHelper.performRemoteClick(context = context)
        onSend(value)
        scope.hideTimerSheet(hide = { sheet.hide() }, onDismiss = onDismiss)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = ExpressiveSurface.sheetContainer) {
    ProvideExpressiveSheetSurface {
    SilenceWindowClickSounds()
    SoundEffectOnInteraction(enabled = false) {
        val cardColor = ExpressiveSurface.sheetCard
        ExpressiveSheetHeader(
            title = if (powerOn) stringResource(R.string.control_timer_off) else stringResource(R.string.control_timer_on),
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).animateLayoutChange(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var lastVisibleRecord by remember {
                mutableStateOf(recordState.takeIf { it != null && it !is AcTimerRecordState.None })
            }
            if (recordState != null && recordState !is AcTimerRecordState.None) {
                lastVisibleRecord = recordState
            }
            ExpandSection(visible = hasCommittedRecord) {
                lastVisibleRecord?.let { visibleRecord ->
                    StateSwap(
                        target = visibleRecord,
                        contentKey = { it::class }
                    ) { shownRecord ->
                        CommittedTimerRecordCard(
                            recordState = shownRecord,
                            nowEpochMs = now,
                            isDemonstrating = isDemonstrating,
                            timeFormatter = timeFormatter,
                            dateTimeFormatter = dateTimeFormatter
                        )
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cardColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ExpandSection(visible = hasCommittedRecord, compact = true) {
                        Text(
                            text = stringResource(R.string.ac_timer_section_draft),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(durationText, style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.semantics {
                                stateDescription = durationText
                                liveRegion = LiveRegionMode.Polite
                            })
                        var lastPositiveMinutes by remember { mutableStateOf(minutes.takeIf { it > 0 }) }
                        if (minutes > 0) lastPositiveMinutes = minutes
                        ExpandSection(visible = minutes > 0) {
                            lastPositiveMinutes?.let { positiveMinutes ->
                                val preview = previewAcTimerDraft(positiveMinutes, powerOn, now)
                                if (preview is AcTimerDraftPreview.Scheduled) {
                                    val targetLabel = localizedTimerEpochLabel(
                                        context = context,
                                        nowEpochMs = preview.previewBaseEpochMs,
                                        targetEpochMs = preview.estimatedTriggerEpochMs,
                                        timeFormatter = timeFormatter,
                                        dateTimeFormatter = dateTimeFormatter
                                    )
                                    val previewRes = when {
                                        hasCommittedRecord && preview.direction == AcTimerDirection.TURN_OFF ->
                                            R.string.ac_timer_draft_expected_off
                                        hasCommittedRecord ->
                                            R.string.ac_timer_draft_expected_on
                                        preview.direction == AcTimerDirection.TURN_OFF ->
                                            R.string.control_expected_off
                                        else ->
                                            R.string.control_expected_on
                                    }
                                    Text(
                                        stringResource(previewRes, targetLabel),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TimerStepButton(stringResource(R.string.control_shorten_timer), { selected = (selected - 1).coerceAtLeast(0) }, enabled = selected > 0 && !sending) {
                            Icon(Icons.Rounded.Remove, contentDescription = null)
                        }
                        TimerDurationSlider(options, selected, !sending, { selected = it }, Modifier.weight(1f))
                        TimerStepButton(stringResource(R.string.control_extend_timer), { selected = (selected + 1).coerceAtMost(options.lastIndex) }, enabled = selected < options.lastIndex && !sending) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                        }
                    }
                }
            }
            }
            val presetColors = expressiveToggleButtonColors()
            val presetScroll = rememberScrollState()
            val presetPadding = PaddingValues(
                horizontal = TimerPresetRigidHorizontalPadding,
                vertical = 8.dp
            )
            ButtonGroup(
                overflowIndicator = {},
                modifier = Modifier.fillMaxWidth().scrollEdgeFade(presetScroll, fadeColor = ExpressiveSurface.sheetContainer)
                    .horizontalScroll(presetScroll).selectableGroup(),
                expandedRatio = 0.08f,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                timerPresets(options).forEach { preset ->
                    customItem(
                        buttonGroupContent = {
                            val checked = minutes == preset
                            val interactionSource = remember { MutableInteractionSource() }
                            val bringIntoView = remember { BringIntoViewRequester() }
                            LaunchedEffect(checked) {
                                if (checked) {
                                    withFrameNanos { }
                                    bringIntoView.bringIntoView()
                                }
                            }
                            ToggleButton(
                                checked = checked,
                                onCheckedChange = { select(options.indexOf(preset)) },
                                enabled = !sending,
                                interactionSource = interactionSource,
                                colors = presetColors,
                                contentPadding = presetPadding,
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .animateWidth(interactionSource, compressionLimit = TimerPresetCompressionLimit)
                                    .bringIntoViewRequester(bringIntoView).semantics {
                                        this.selected = checked
                                        role = Role.RadioButton
                                    }
                            ) {
                                CompressibleHorizontalSlot(TimerPresetCompressibleHorizontalPadding) {
                                    Text(
                                        localizedTimerDurationLabel(preset, context),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        },
                        menuContent = {}
                    )
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).animateLayoutChange()) {
            val disableLabel = stringResource(R.string.control_disable_timer)
            val confirmLabel = if (minutes == 0) disableLabel else stringResource(R.string.control_set_timer)
            val showDisable = 0 in options && minutes > 0
            val density = LocalDensity.current
            val textMeasurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge
            val widestLabel = with(density) {
                maxOf(textMeasurer.measure(confirmLabel, style).size.width,
                    if (showDisable) textMeasurer.measure(disableLabel, style).size.width else 0).toDp()
            }
            val stacked = showDisable && (widestLabel + 48.dp) * 2 + 12.dp > maxWidth
            val disableAction: @Composable (Modifier) -> Unit = { buttonModifier ->
                FilledTonalButton(
                    onClick = { send(0) },
                    enabled = !sending,
                    modifier = buttonModifier.heightIn(min = 52.dp),
                    shapes = ButtonDefaults.shapes()
                ) { Text(disableLabel) }
            }
            val confirmAction: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                    onClick = { send(minutes) },
                    modifier = buttonModifier.heightIn(min = 52.dp),
                    enabled = !sending,
                    shapes = ButtonDefaults.shapes()
                ) { Text(confirmLabel) }
            }
            if (stacked) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showDisable) disableAction(Modifier.fillMaxWidth())
                    confirmAction(Modifier.fillMaxWidth())
                }
            } else Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showDisable) disableAction(Modifier.weight(1f))
                confirmAction(Modifier.weight(1f))
            }
        }
    }
    }
    }
}

@Composable
private fun CommittedTimerRecordCard(
    recordState: AcTimerRecordState,
    nowEpochMs: Long,
    isDemonstrating: Boolean,
    timeFormatter: java.text.DateFormat,
    dateTimeFormatter: java.text.DateFormat
) {
    val context = LocalContext.current
    val summary = localizedAcTimerSummary(
        state = recordState,
        nowEpochMs = nowEpochMs,
        context = context,
        timeFormatter = timeFormatter,
        dateTimeFormatter = dateTimeFormatter
    ) ?: return
    val badgeContainerColor = when {
        isDemonstrating -> MaterialTheme.colorScheme.tertiaryContainer
        recordState is AcTimerRecordState.Uncertain -> MaterialTheme.colorScheme.errorContainer
        recordState is AcTimerRecordState.PastEstimatedTime -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeContentColor = when {
        isDemonstrating -> MaterialTheme.colorScheme.onTertiaryContainer
        recordState is AcTimerRecordState.Uncertain -> MaterialTheme.colorScheme.onErrorContainer
        recordState is AcTimerRecordState.PastEstimatedTime -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val badgeIcon = when {
        isDemonstrating -> Icons.Rounded.Science
        recordState is AcTimerRecordState.Uncertain -> Icons.AutoMirrored.Rounded.HelpOutline
        recordState is AcTimerRecordState.PastEstimatedTime -> Icons.Rounded.History
        else -> Icons.Rounded.Schedule
    }
    val sectionTitle = stringResource(
        when {
            isDemonstrating -> R.string.ac_timer_section_simulated
            recordState is AcTimerRecordState.PastEstimatedTime -> R.string.ac_timer_section_past
            recordState is AcTimerRecordState.Uncertain -> R.string.ac_timer_section_uncertain
            recordState is AcTimerRecordState.ActiveUnknownTimestamp -> R.string.ac_timer_section_saved
            else -> R.string.ac_timer_section_recorded
        }
    )
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ExpressiveSurface.sheetCard,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = badgeContainerColor,
                contentColor = badgeContentColor
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(badgeIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(
                        text = sectionTitle,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Text(
                text = summary.statusLine,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface
            )
            summary.detailLine?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            summary.cautionLine?.let { caution ->
                Text(
                    text = caution,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun TimerStepButton(label: String, onStep: () -> Unit, enabled: Boolean,
    content: @Composable () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val controller = rememberRemoteKeyController(interactionSource, enabled, learning = false,
        onClick = onStep, onRepeat = onStep)
    val pressed by interactionSource.collectIsPressedAsState()
    val repeatLabel = stringResource(R.string.control_repeat_action, label)
    HoldTooltip(label, pressed) {
        FilledTonalIconButton(onClick = controller.click, enabled = enabled, interactionSource = interactionSource,
            shapes = IconButtonDefaults.shapes(),
            modifier = controller.hapticModifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) {
                    onClick(action = controller.semanticsClick)
                    customActions = listOf(CustomAccessibilityAction(repeatLabel, controller.accessibleRepeat))
                } else disabled()
            }, content = content)
    }
}
