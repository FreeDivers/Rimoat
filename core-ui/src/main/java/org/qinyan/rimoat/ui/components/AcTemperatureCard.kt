package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import org.qinyan.rimoat.ui.theme.RemotePowerColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AcTemperatureCard(
    temperature: Int,
    powerOn: Boolean,
    isDemonstrating: Boolean,
    canIncrease: Boolean,
    canDecrease: Boolean,
    canTogglePower: Boolean,
    isLearningMode: Boolean,
    onIncrease: () -> Unit,
    onDecrease: () -> Unit,
    onTogglePower: () -> Unit,
    statusSummary: String? = null,
    unavailableDescriptions: Map<AcAction, String> = emptyMap(),
    onUnavailable: ((AcAction) -> Unit)? = null,
    statusLabels: List<String> = emptyList(),
    isTransmitting: Boolean = false,
    isPendingConfirmation: Boolean = false
) {
    EnsureSilentInteraction {
    ProvideStandardMotionScheme {
    val motion = AppMotion.current
    val powerInteraction = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val powerHaptic = org.qinyan.rimoat.ui.rememberPressHaptic(powerInteraction, canTogglePower, isLearningMode)
    val powerShape = rememberExpressiveShape(powerInteraction, CircleShape, ExpressiveShapeTokens.KeyPressed40)
    val powerLabel = if (isLearningMode) stringResource(R.string.control_learn_power) else stringResource(if (powerOn) R.string.control_power_off else R.string.control_power_on)
    val powerStateLabel = stringResource(if (powerOn) R.string.control_set_on else R.string.control_set_off)
    val decreaseLabel = stringResource(R.string.control_temp_down)
    val increaseLabel = stringResource(R.string.control_temp_up)
    val powerAction = if (powerOn) AcAction.POWER_OFF else AcAction.POWER_ON
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val showPendingConfirmation = isPendingConfirmation && !isDemonstrating
    val settingLabel = stringResource(
        when {
            isDemonstrating -> R.string.control_simulation_setting
            showPendingConfirmation -> R.string.ac_recovery_status_pending_confirmation
            else -> R.string.control_target_temp
        }
    )
    val titleStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
    val digitsStyle = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum")
    val unitStyle = MaterialTheme.typography.headlineSmall
    val unitLabel = stringResource(R.string.control_temperature_unit_celsius)
    val titleWidth = remember(settingLabel, titleStyle, density, measurer) {
        with(density) { measurer.measure(settingLabel, titleStyle, maxLines = 1).size.width.toDp() } + 24.dp
    }
    val temperatureText = temperature.toString()
    val readoutWidth = remember(temperatureText, unitLabel, digitsStyle, unitStyle, density, measurer) {
        with(density) {
            (measurer.measure(temperatureText, digitsStyle, maxLines = 1).size.width +
                measurer.measure(unitLabel, unitStyle, maxLines = 1).size.width).toDp()
        } + 4.dp
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = ExpressiveSurface.card
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val horizontalPadding = if (maxWidth < readoutWidth + 40.dp) 8.dp else 20.dp
        val innerWidth = (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            run {
                val iconTitle = titleWidth + 72.dp + 8.dp > innerWidth
                val title: @Composable () -> Unit = {
                    Surface(
                        modifier = Modifier.clearAndSetSemantics { contentDescription = settingLabel },
                        shape = CircleShape,
                        color = when {
                            isDemonstrating -> MaterialTheme.colorScheme.tertiaryContainer
                            showPendingConfirmation -> MaterialTheme.colorScheme.errorContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = when {
                            isDemonstrating -> MaterialTheme.colorScheme.onTertiaryContainer
                            showPendingConfirmation -> MaterialTheme.colorScheme.onErrorContainer
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    ) {
                        if (iconTitle) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            val badgeIcon = when {
                                isDemonstrating -> Icons.Rounded.Science
                                showPendingConfirmation -> Icons.AutoMirrored.Rounded.HelpOutline
                                else -> Icons.Rounded.Thermostat
                            }
                            Icon(badgeIcon,
                                contentDescription = null, modifier = Modifier.size(24.dp))
                        } else Text(
                            text = settingLabel,
                            style = titleStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                val power: @Composable () -> Unit = {
                UnavailableAcControl(canTogglePower, powerLabel, unavailableDescriptions[powerAction],
                    onUnavailable?.let { { it(powerAction) } }, checked = powerOn.takeUnless { isLearningMode }) {
                ActionTooltip(powerLabel) {
                FilledIconToggleButton(
                    checked = powerOn,
                    interactionSource = powerInteraction,
                    shape = powerShape,
                    modifier = Modifier.then(powerHaptic.modifier).size(72.dp).clearAndSetSemantics {
                        contentDescription = powerLabel
                        if (canTogglePower) onClick { powerHaptic(); onTogglePower(); true } else disabled()
                        if (!isLearningMode) {
                            toggleableState = ToggleableState(powerOn)
                            stateDescription = powerStateLabel
                        }
                        role = if (isLearningMode) Role.Button else Role.Switch
                    },
                    enabled = canTogglePower,
                    colors = IconButtonDefaults.filledIconToggleButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.error,
                        checkedContainerColor = RemotePowerColors.container,
                        checkedContentColor = RemotePowerColors.content),
                    onCheckedChange = { powerHaptic(); onTogglePower() }
                ) {
                    Icon(Icons.Rounded.PowerSettingsNew,
                        contentDescription = null, modifier = Modifier.size(28.dp))
                }
                }
                }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { title() }
                    power()
                }
            }
            run {
                val stacked = innerWidth < readoutWidth + 56.dp * 2 + 8.dp * 2
                val decrease: @Composable () -> Unit = {
                    RemoteIconButton(decreaseLabel, Icons.Rounded.Remove, onDecrease, enabled = canDecrease,
                        isLearningMode = isLearningMode, onLearn = onDecrease, throttleRepeat = isTransmitting, subdued = !powerOn,
                        onRepeat = { if (canDecrease) onDecrease() },
                        onUnavailable = onUnavailable?.let { { it(AcAction.TEMP_DOWN) } },
                        unavailableDescription = unavailableDescriptions[AcAction.TEMP_DOWN])
                }
                val increase: @Composable () -> Unit = {
                    RemoteIconButton(increaseLabel, Icons.Rounded.Add, onIncrease, enabled = canIncrease,
                        isLearningMode = isLearningMode, onLearn = onIncrease, throttleRepeat = isTransmitting, subdued = !powerOn,
                        onRepeat = { if (canIncrease) onIncrease() },
                        onUnavailable = onUnavailable?.let { { it(AcAction.TEMP_UP) } },
                        unavailableDescription = unavailableDescriptions[AcAction.TEMP_UP])
                }
                val temperatureDescription = statusSummary ?: stringResource(R.string.control_temperature_description, settingLabel, temperature)
                val readout: @Composable () -> Unit = {
                    AnimatedContent(
                        targetState = temperature,
                        transitionSpec = { fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                        label = "Temperature",
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = temperatureDescription
                            liveRegion = LiveRegionMode.Polite
                        }
                    ) { value ->
                        val digits: @Composable RowScope.() -> Unit = {
                            Text(value.toString(), style = digitsStyle, maxLines = 1, softWrap = false,
                                modifier = Modifier.alignByBaseline(),
                                color = if (powerOn && !showPendingConfirmation) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val unit: @Composable RowScope.() -> Unit = {
                            Text(unitLabel, style = unitStyle, maxLines = 1, softWrap = false,
                                modifier = Modifier.alignByBaseline().padding(start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row { digits(); unit() }
                    }
                }
                if (stacked) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) { decrease(); increase() }
                    Spacer(Modifier.height(16.dp))
                    readout()
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    decrease(); readout(); increase()
                }
            }
            var lastStatusLabels by remember { mutableStateOf(statusLabels) }
            if (statusLabels.isNotEmpty()) lastStatusLabels = statusLabels
            val shownStatusLabels = if (statusLabels.isNotEmpty()) statusLabels else lastStatusLabels
            ExpandSection(visible = statusLabels.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        shownStatusLabels.forEach { chipLabel ->
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(chipLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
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
}

/** Disabled controls keep their appearance and expose one diagnostic node, never a send action. */
@Composable
private fun UnavailableAcControl(
    enabled: Boolean,
    label: String,
    reason: String?,
    onUnavailable: (() -> Unit)?,
    checked: Boolean? = null,
    content: @Composable () -> Unit
) {
    if (enabled || onUnavailable == null) {
        content()
        return
    }
    val interactionSource = remember(label, reason) { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val controller = rememberRemoteKeyController(interactionSource, enabled = false, learning = false,
        onClick = {}, onUnavailable = onUnavailable)
    val unavailableActionLabel = stringResource(R.string.control_unavailable_action, label)
    val reasonActionLabel = stringResource(R.string.control_show_reason)
    val reasonDescription = reason ?: stringResource(R.string.control_reason_unknown)
    Box(Modifier.clearAndSetSemantics {
        contentDescription = label
        role = if (checked == null) Role.Button else Role.Switch
        checked?.let { toggleableState = ToggleableState(it) }
        stateDescription = reasonDescription
        onClick(unavailableActionLabel, controller.diagnose)
        customActions = listOf(CustomAccessibilityAction(reasonActionLabel, controller.showReason))
    }, contentAlignment = Alignment.Center) {
        content()
        // Disabled Material buttons consume pointer input. A sibling above the disabled
        // visual receives taps without enabling its transmission callback or adding a focus target.
        Box(Modifier.matchParentSize().clip(CircleShape).clickable(interactionSource = interactionSource, indication = androidx.compose.foundation.LocalIndication.current, onClick = controller.click))
    }
}
