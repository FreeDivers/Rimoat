package org.qinyan.rimoat.ui.components

import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.i18n.localizedTimerTargetLabel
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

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
fun AcTimerBottomSheet(options: List<Int>, currentMinutes: Int, powerOn: Boolean,
    onDismiss: () -> Unit, onSend: (Int) -> Unit,
    nowMillis: () -> Long = System::currentTimeMillis) {
    if (options.size < 2) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    var selected by rememberSaveable(options, currentMinutes) {
        val target = currentMinutes.takeIf { it > 0 } ?: 60
        mutableIntStateOf(options.indices.minBy { abs(options[it] - target) })
    }
    val minutes = options[selected.coerceIn(options.indices)]
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val durationText = localizedTimerDurationLabel(minutes, context)
    var sending by remember { mutableStateOf(false) }
    val timeFormatter = rememberLocalizedDateTimeFormatter(includeDate = false)
    val now by produceState(nowMillis()) {
        while (true) { delay(60_000 - nowMillis() % 60_000); value = nowMillis() }
    }
    fun select(index: Int) { selected = index; HapticHelper.performSelection(context = context) }
    fun send(value: Int) {
        if (sending) return
        sending = true
        HapticHelper.performRemoteClick(context = context)
        onSend(value)
        scope.hideTimerSheet(hide = { sheet.hide() }, onDismiss = onDismiss)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = ExpressiveSurface.sheetContainer) {
    SilenceWindowClickSounds()
    SoundEffectOnInteraction(enabled = false) {
        val cardColor = if (ExpressiveSurface.isDark) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (powerOn) stringResource(R.string.control_timer_off) else stringResource(R.string.control_timer_on),
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cardColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                val targetLabel = localizedTimerTargetLabel(context, now, positiveMinutes, timeFormatter)
                                Text(
                                    if (powerOn) stringResource(R.string.control_expected_off, targetLabel)
                                    else stringResource(R.string.control_expected_on, targetLabel),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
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
            val presetShapes = ToggleButtonShapes(
                shape = CircleShape,
                pressedShape = RoundedCornerShape(14.dp),
                checkedShape = CircleShape
            )
            val presetColors = ToggleButtonDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                checkedContainerColor = MaterialTheme.colorScheme.primary,
                checkedContentColor = MaterialTheme.colorScheme.onPrimary
            )
            val presetScroll = rememberScrollState()
            val presetPadding = PaddingValues(
                horizontal = TimerPresetRigidHorizontalPadding,
                vertical = 8.dp
            )
            ButtonGroup(
                overflowIndicator = {},
                modifier = Modifier.fillMaxWidth().scrollEdgeFade(presetScroll)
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
                                shapes = presetShapes,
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

