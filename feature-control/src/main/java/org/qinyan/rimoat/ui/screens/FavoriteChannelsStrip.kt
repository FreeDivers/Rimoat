@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)

package org.qinyan.rimoat.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.FadeVisibility
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.ActiveChannelMacroState

data class FavoriteChannelPanelState(
    val channels: List<FavoriteChannelMacro> = emptyList(),
    val activeMacro: ActiveChannelMacroState? = null,
    val availableDigits: Set<Int> = emptySet(),
    val onTriggerMacro: (FavoriteChannelMacro) -> Unit = {},
    val onCancelMacro: () -> Unit = {},
    val onAddChannel: () -> Unit = {},
    val onEditChannel: (FavoriteChannelMacro) -> Unit = {}
)

/**
 * Compact Favorite Channels auto-burst strip placed beside/above the number pad on TV,
 * Set-Top Box, and IPTV panels that have numeric IR keys.
 */
@Composable
internal fun FavoriteChannelsCard(
    state: FavoriteChannelPanelState,
    modifier: Modifier = Modifier
) {
    if (state.availableDigits.isEmpty()) return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val canAddMore = state.channels.size < FavoriteChannelMacro.MAX_MACROS_PER_REMOTE

    EnsureSilentInteraction {
        Surface(
            shape = ExpressiveShapeTokens.Card24,
            color = ExpressiveSurface.card,
            modifier = modifier
                .fillMaxWidth()
                .testTag("favorite_channels_card")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateLayoutChange()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SectionHeader(
                        text = stringResource(R.string.control_fav_channels_title),
                        modifier = Modifier.weight(1f)
                    )
                    if (canAddMore) {
                        ActionIconButton(
                            label = stringResource(R.string.control_fav_channels_add),
                            onClick = state.onAddChannel,
                            modifier = Modifier.testTag("fav_channel_add_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (state.channels.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.channels.forEach { macro ->
                            key(macro.id) {
                                val active = state.activeMacro?.takeIf { it.macroId == macro.id }
                                FavoriteChannelChip(
                                    macro = macro,
                                    active = active,
                                    onClick = {
                                        if (active != null) {
                                            HapticHelper.performSelection(haptic, context)
                                            state.onCancelMacro()
                                        } else {
                                            HapticHelper.performRemoteClick(haptic, context)
                                            state.onTriggerMacro(macro)
                                        }
                                    },
                                    onEdit = {
                                        HapticHelper.performSelection(haptic, context)
                                        state.onEditChannel(macro)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoriteChannelChip(
    macro: FavoriteChannelMacro,
    active: ActiveChannelMacroState?,
    onClick: () -> Unit,
    onEdit: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberExpressiveShape(
        interactionSource = interactionSource,
        restingShape = RoundedCornerShape(16.dp),
        pressedShape = RoundedCornerShape(22.dp)
    )
    val colors = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (active != null) colors.primaryContainer else colors.surfaceContainerHigh,
        animationSpec = AppMotion.current.fastEffectsSpec(),
        label = "FavoriteChannelColor"
    )
    val progress = active?.let {
        stringResource(R.string.control_fav_channel_sending, it.name, it.digits, it.currentDigitIndex + 1, it.totalDigits)
    }
    val chipDescription = stringResource(R.string.control_fav_channel_chip_cd, macro.name, macro.digits)
    val editActionLabel = stringResource(R.string.control_fav_channel_edit_action, macro.name)

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = if (active != null) colors.onPrimaryContainer else colors.onSurface,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                role = Role.Button,
                onClickLabel = if (active != null) stringResource(R.string.control_fav_channel_stop) else null,
                onClick = onClick,
                onLongClick = onEdit
            )
            .testTag("fav_channel_chip_${macro.id}")
            .semantics {
                role = Role.Button
                contentDescription = chipDescription
                if (progress != null) {
                    stateDescription = progress
                    liveRegion = LiveRegionMode.Polite
                }
                customActions = listOf(
                    CustomAccessibilityAction(editActionLabel) {
                        onEdit()
                        true
                    }
                )
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = macro.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            // Keep the number as the size anchor so tuning never reflows the channel row.
            Box(Modifier.clip(CircleShape).background(colors.surfaceContainerHighest)) {
                Text(
                    text = macro.digits,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
                FadeVisibility(
                    visible = active != null,
                    modifier = Modifier.matchParentSize(),
                    enterSpec = AppMotion.current.fastEffectsSpec()
                ) {
                    Box(Modifier.fillMaxSize().background(colors.primary), contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            tint = colors.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Preview(widthDp = 320, locale = "zh")
@Preview(widthDp = 600, uiMode = Configuration.UI_MODE_NIGHT_YES, fontScale = 2f)
@Composable
private fun FavoriteChannelsPreview() {
    IrRemoteTheme {
        ProvideExpressiveCanvas {
            val empty = FavoriteChannelPanelState(availableDigits = (0..9).toSet())
            val news = FavoriteChannelMacro("news", stringResource(R.string.catalog_key_news), "101")
            val music = FavoriteChannelMacro("music", stringResource(R.string.catalog_key_music), "8")
            Column(
                modifier = Modifier.background(ExpressiveSurface.canvas).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                FavoriteChannelsCard(empty)
                FavoriteChannelsCard(
                    empty.copy(
                        channels = listOf(news, music),
                        activeMacro = ActiveChannelMacroState(news.id, news.name, news.digits)
                    )
                )
            }
        }
    }
}

@Composable
internal fun FavoriteChannelEditorDialog(
    initial: FavoriteChannelMacro?,
    availableDigits: Set<Int>,
    onSave: (FavoriteChannelMacro) -> Unit,
    onDelete: ((String) -> Unit)?,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var digits by rememberSaveable(initial?.id) { mutableStateOf(initial?.digits.orEmpty()) }
    var stepDelayMs by rememberSaveable(initial?.id) {
        mutableIntStateOf(initial?.stepDelayMs ?: FavoriteChannelMacro.DEFAULT_STEP_DELAY_MS)
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    val nameEmptyMessage = stringResource(R.string.control_fav_channel_error_name_empty)
    val digitsInvalidMessage = stringResource(R.string.control_fav_channel_error_digits_invalid)
    val context = LocalContext.current

    fun validateAndSave() {
        val trimmedName = name.trim()
        val trimmedDigits = digits.trim()
        if (trimmedName.isEmpty()) {
            validationError = nameEmptyMessage
            return
        }
        if (!FavoriteChannelMacro.isValidDigits(trimmedDigits)) {
            validationError = digitsInvalidMessage
            return
        }
        val missingDigit = trimmedDigits.firstOrNull { (it - '0') !in availableDigits }
        if (missingDigit != null) {
            validationError = context.getString(
                R.string.control_fav_channel_error_missing_digit,
                missingDigit.toString()
            )
            return
        }
        onSave(
            FavoriteChannelMacro(
                id = initial?.id.orEmpty(),
                name = trimmedName,
                digits = trimmedDigits,
                stepDelayMs = stepDelayMs
            )
        )
    }

    MotionAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.9f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.control_fav_channel_dialog_add_title
                    else R.string.control_fav_channel_dialog_edit_title
                )
            )
        },
        text = {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                ExpressiveTextField(
                    value = name,
                    onValueChange = { updated ->
                        name = updated.take(FavoriteChannelMacro.MAX_NAME_LENGTH)
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.control_fav_channel_name_label)) },
                    placeholder = { Text(stringResource(R.string.control_fav_channel_name_placeholder)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fav_channel_name_input")
                )

                ExpressiveTextField(
                    value = digits,
                    onValueChange = { updated ->
                        digits = updated.filter { it in '0'..'9' }.take(FavoriteChannelMacro.MAX_DIGITS)
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.control_fav_channel_digits_label)) },
                    placeholder = { Text(stringResource(R.string.control_fav_channel_digits_placeholder)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("fav_channel_digits_input")
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    Text(
                        text = stringResource(R.string.control_fav_channel_interval_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        IntervalPresetToggle(
                            label = stringResource(
                                R.string.control_fav_channel_interval_fast,
                                FavoriteChannelMacro.FAST_STEP_DELAY_MS
                            ),
                            checked = stepDelayMs == FavoriteChannelMacro.FAST_STEP_DELAY_MS,
                            onCheckedChange = { stepDelayMs = FavoriteChannelMacro.FAST_STEP_DELAY_MS },
                            testTag = "fav_channel_delay_fast"
                        )
                        IntervalPresetToggle(
                            label = stringResource(
                                R.string.control_fav_channel_interval_standard,
                                FavoriteChannelMacro.DEFAULT_STEP_DELAY_MS
                            ),
                            checked = stepDelayMs == FavoriteChannelMacro.DEFAULT_STEP_DELAY_MS,
                            onCheckedChange = { stepDelayMs = FavoriteChannelMacro.DEFAULT_STEP_DELAY_MS },
                            testTag = "fav_channel_delay_standard"
                        )
                        IntervalPresetToggle(
                            label = stringResource(
                                R.string.control_fav_channel_interval_slow,
                                FavoriteChannelMacro.SLOW_STEP_DELAY_MS
                            ),
                            checked = stepDelayMs == FavoriteChannelMacro.SLOW_STEP_DELAY_MS,
                            onCheckedChange = { stepDelayMs = FavoriteChannelMacro.SLOW_STEP_DELAY_MS },
                            testTag = "fav_channel_delay_slow"
                        )
                    }
                }

                InlineNotice(validationError) { errorText ->
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("fav_channel_validation_error")
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                if (initial != null && onDelete != null) {
                    Button(
                        onClick = { onDelete(initial.id) },
                        colors = expressiveDestructiveButtonColors(),
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("fav_channel_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(Spacing.small))
                        Text(stringResource(R.string.control_fav_channel_delete))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = ::validateAndSave,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("fav_channel_save_button")
            ) {
                Text(stringResource(R.string.control_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("fav_channel_cancel_button")
            ) {
                Text(stringResource(R.string.control_cancel))
            }
        }
    )
}

@Composable
private fun IntervalPresetToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    ToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = expressiveToggleButtonColors(),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}
