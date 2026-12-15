@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.RemoteEmptyState

import org.qinyan.rimoat.ui.components.isPowerKey

import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.remoteButtonNumber
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.components.RemoteFunctionGrid
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.components.DpadController
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.RemoteButtonView

/**
 * Fan Appliance Layout: Power -> Speed -> Oscillation -> Timer -> Mode
 */
internal fun LazyListScope.fanRemoteItems(
    profile: RemoteProfile,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)? = null,
    isLearningMode: Boolean = false,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    morePage: Boolean = false,
    inlineExtensions: Boolean = false,
    onUnavailable: ((RemoteButton) -> Unit)? = null,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("fan_functions") {
            RemoteFunctionGroups(
                remoteExtraButtons(profile), onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                buttonContent = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSendButton,
                        onLearnButton = onLearnButton,
                        isLearningMode = isLearningMode,
                        onRepeatButton = onRepeatButton,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton
                    )
                },
                preserveOrder = profile.panelLayout.order.isNotEmpty(),
                onUnavailable = onUnavailable
            )
        }
        return
    }

    val powerBtn = profile.buttons.firstOrNull { it.isPowerKey() }
    val otherButtons = profile.buttons.filter { it != powerBtn }

    remoteItem("fan_power") {
        if (powerBtn != null) {
            RemoteKeyCard {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ControlPanelStandaloneButton(
                        profile = profile,
                        button = powerBtn,
                        iconName = "power",
                        onSendButton = onSendButton,
                        onUnavailable = onUnavailable,
                        onRepeatButton = onRepeatButton,
                        onLearnButton = onLearnButton,
                        onInspectInvalidButton = onInspectInvalidButton,
                        isLearningMode = isLearningMode,
                        variant = RemoteButtonVariant.POWER,
                        diameter = 72.dp
                    )
                }
            }
            if (otherButtons.isNotEmpty()) Spacer(modifier = Modifier.height(Spacing.large))
        }
    }

    remoteItem("fan_functions") {
        val visibleButtons = if (inlineExtensions) otherButtons else otherButtons.take(org.qinyan.rimoat.ui.components.MAIN_PANEL_KEY_COUNT)
        if (visibleButtons.isNotEmpty()) RemoteKeyCard {
            RemoteFunctionGrid(
                visibleButtons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                buttonContent = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSendButton,
                        onLearnButton = onLearnButton,
                        isLearningMode = isLearningMode,
                        onRepeatButton = onRepeatButton,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton
                    )
                },
                onUnavailable = onUnavailable
            )
        }
    }

}

/**
 * Generic Grid Remote Layout for Audio, Projector, and Custom Profiles
 */
internal fun LazyListScope.genericRemoteItems(
    profile: RemoteProfile,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)? = null,
    isLearningMode: Boolean = false,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    morePage: Boolean = false,
    inlineExtensions: Boolean = false,
    onUnavailable: ((RemoteButton) -> Unit)? = null,
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("generic_functions") {
            RemoteFunctionGroups(
                remoteExtraButtons(profile), onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                buttonContent = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSendButton,
                        onLearnButton = onLearnButton,
                        isLearningMode = isLearningMode,
                        onRepeatButton = onRepeatButton,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton
                    )
                },
                preserveOrder = profile.panelLayout.order.isNotEmpty(),
                onUnavailable = onUnavailable
            )
        }
        return
    }

    if (profile.buttons.isEmpty()) {
        remoteItem("empty_buttons") {
            RemoteEmptyState(onStartLearning, onEdit, isLearningMode)
        }
        return
    }
    val powerBtn = profile.buttons.firstOrNull { it.isPowerKey() }
    val directions = org.qinyan.rimoat.ui.components.genericDirectionButtons(profile.buttons)
    val directionButtons = directions.values.toList()
    val useDpad = directions.keys.containsAll(org.qinyan.rimoat.ui.components.DpadDirection.cardinal)
    val otherButtons = profile.buttons.filter { it != powerBtn && (!useDpad || it !in directionButtons) }

    remoteItem("generic_header") {
        // Top power if available
        if (powerBtn != null) {
            RemoteKeyCard {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ControlPanelStandaloneButton(
                        profile = profile,
                        button = powerBtn,
                        iconName = "power",
                        onSendButton = onSendButton,
                        onUnavailable = onUnavailable,
                        onRepeatButton = onRepeatButton,
                        onLearnButton = onLearnButton,
                        onInspectInvalidButton = onInspectInvalidButton,
                        isLearningMode = isLearningMode,
                        variant = RemoteButtonVariant.POWER,
                        diameter = 72.dp
                    )
                }
            }
            if (useDpad || otherButtons.isNotEmpty()) Spacer(modifier = Modifier.height(Spacing.large))
        }

        // D-Pad if direction buttons exist
        if (useDpad) {
            val up = directions[org.qinyan.rimoat.ui.components.DpadDirection.UP]
            val down = directions[org.qinyan.rimoat.ui.components.DpadDirection.DOWN]
            val left = directions[org.qinyan.rimoat.ui.components.DpadDirection.LEFT]
            val right = directions[org.qinyan.rimoat.ui.components.DpadDirection.RIGHT]
            val ok = directions[org.qinyan.rimoat.ui.components.DpadDirection.OK]
            val dpadPlaceholders = org.qinyan.rimoat.ui.components.DpadDirection.entries.associateWith { direction ->
                directions[direction] ?: direction.placeholderButton(stringResource(direction.labelRes))
            }

            DpadController(
                onUnavailable = onUnavailable?.let { explain -> { direction ->
                    explain(dpadPlaceholders.getValue(direction))
                } },
                onRepeat = { direction -> directions[direction]?.let { onRepeatButton?.invoke(it) } },
                onUp = { up?.let { onSendButton(it) } },
                onDown = { down?.let { onSendButton(it) } },
                onLeft = { left?.let { onSendButton(it) } },
                onRight = { right?.let { onSendButton(it) } },
                onOk = { ok?.let { onSendButton(it) } },
                isLearningMode = isLearningMode,
                availableKeys = directions.filterValues { it.hasSignal }.keys,
                onLearn = onLearnButton?.let { learn -> { direction ->
                    learn(dpadPlaceholders.getValue(direction))
                } }
            )
            Spacer(modifier = Modifier.height(Spacing.large))
        }
    }

    remoteItem("generic_functions") {
        val numbers = otherButtons.filter { remoteButtonNumber(it) != null }.sortedBy { remoteButtonNumber(it)?.let { n -> if (n == 0) 10 else n } }
        val functions = otherButtons - numbers.toSet()
        if (numbers.isNotEmpty()) {
            RemoteKeyCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        stringResource(R.string.screen_number_keys),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    GenericNumberPad(profile, numbers, onSendButton, onLearnButton, isLearningMode, onRepeatButton, onUnavailable, onInspectInvalidButton)
                }
            }
            if (functions.isNotEmpty()) Spacer(Modifier.height(Spacing.large))
        }
        val visibleFunctions = if (inlineExtensions) functions else functions.take(org.qinyan.rimoat.ui.components.MAIN_PANEL_KEY_COUNT)
        if (visibleFunctions.isNotEmpty()) {
            RemoteKeyCard {
                val renderButton: @Composable androidx.compose.foundation.layout.RowScope.(RemoteButton) -> Unit = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSendButton,
                        onLearnButton = onLearnButton,
                        isLearningMode = isLearningMode,
                        onRepeatButton = onRepeatButton,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton
                    )
                }
                if (numbers.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionHeader(
                            stringResource(R.string.panel_group_controls),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        RemoteFunctionGrid(visibleFunctions, onSendButton, onLearnButton, isLearningMode, onRepeatButton, buttonContent = renderButton, onUnavailable = onUnavailable)
                    }
                } else {
                    RemoteFunctionGrid(visibleFunctions, onSendButton, onLearnButton, isLearningMode, onRepeatButton, buttonContent = renderButton, onUnavailable = onUnavailable)
                }
            }
        }
    }
}

@Composable
private fun GenericNumberPad(
    profile: RemoteProfile,
    numbers: List<RemoteButton>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth.value + 16f) / 72f).toInt().coerceIn(1, 3)
        val trailingZero = columns == 3 && numbers.size == 10 && remoteButtonNumber(numbers.last()) == 0
        val rows: List<List<RemoteButton?>> = if (trailingZero) {
            numbers.dropLast(1).chunked(3).map { it } + listOf(listOf(null, numbers.last(), null))
        } else {
            numbers.chunked(columns)
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.small),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                    row.forEach { button ->
                        if (button == null) {
                            Spacer(Modifier.width(56.dp))
                        } else {
                            ControlPanelStandaloneButton(
                                profile = profile,
                                button = button,
                                onSendButton = onSendButton,
                                onRepeatButton = onRepeatButton,
                                onUnavailable = onUnavailable,
                                onLearnButton = onLearnButton,
                                onInspectInvalidButton = onInspectInvalidButton,
                                isLearningMode = isLearningMode,
                                modifier = Modifier.width(56.dp),
                                diameter = 56.dp
                            )
                        }
                    }
                }
            }
        }
    }
}
