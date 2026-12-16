@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.resolveButtonIcon
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

private data class ButtonActionEntry(
    val testTag: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val icon: ImageVector,
    val onClick: () -> Unit
)

/** Compact MD3E bottom sheet opened by long-pressing any static button in normal control mode. */
@Composable
internal fun StaticButtonActionSheet(
    button: RemoteButton,
    sheetState: SheetState,
    onDismiss: () -> Unit,
    onCatalogRepair: (() -> Unit)?,
    onIrLearn: (() -> Unit)?,
    onRename: (() -> Unit)?
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val label = localizedButtonLabel(button, context)
    val colorKeyVisual = semanticColorKeyVisual(button.key)
    val icon = colorKeyVisual?.icon ?: resolveButtonIcon(button) ?: Icons.Rounded.RadioButtonUnchecked
    val actions = buildList {
        if (onCatalogRepair != null) {
            add(
                ButtonActionEntry(
                    testTag = "button_action_catalog_repair",
                    titleRes = R.string.button_action_catalog_repair,
                    subtitleRes = R.string.button_action_catalog_repair_sub,
                    icon = Icons.Rounded.AutoFixHigh,
                    onClick = onCatalogRepair
                )
            )
        }
        if (onIrLearn != null) {
            add(
                ButtonActionEntry(
                    testTag = "button_action_ir_learn",
                    titleRes = R.string.button_action_ir_learn,
                    subtitleRes = R.string.button_action_ir_learn_sub,
                    icon = Icons.Rounded.School,
                    onClick = onIrLearn
                )
            )
        }
        if (onRename != null) {
            add(
                ButtonActionEntry(
                    testTag = "button_action_rename",
                    titleRes = R.string.button_action_rename,
                    subtitleRes = R.string.button_action_rename_sub,
                    icon = Icons.Rounded.Edit,
                    onClick = onRename
                )
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ExpressiveSurface.sheetContainer
    ) {
        ProvideExpressiveSheetSurface {
            SilenceWindowClickSounds()
            SoundEffectOnInteraction(enabled = false) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = Spacing.page)
                        .padding(bottom = Spacing.large)
                        .testTag("static_button_action_sheet"),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colorKeyVisual?.containerColor ?: MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = colorKeyVisual?.contentColor ?: MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!button.hasSignal) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Info,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.button_action_status_no_signal),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                    ) {
                        actions.forEachIndexed { index, entry ->
                            ExpressiveSegmentedListItem(
                                index = index,
                                count = actions.size,
                                containerColor = ExpressiveSurface.sheetCard,
                                onClick = {
                                    HapticHelper.performSelection(haptic, context)
                                    entry.onClick()
                                },
                                modifier = Modifier.testTag(entry.testTag),
                                leadingContent = {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = entry.icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                },
                                headlineContent = {
                                    Text(
                                        text = stringResource(entry.titleRes),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = stringResource(entry.subtitleRes),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                trailingContent = {
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Curated semantic presets for creating custom buttons with recognizable icons and catalog identity. */
internal val CUSTOM_BUTTON_PRESET_KEYS: List<ButtonKey> = listOf(
    ButtonKey.POWER,
    ButtonKey.SOURCE,
    ButtonKey.MUTE,
    ButtonKey.PLAY_PAUSE,
    ButtonKey.MENU,
    ButtonKey.HOME,
    ButtonKey.BACK,
    ButtonKey.INFO,
    ButtonKey.LIGHT,
    ButtonKey.BRIGHTNESS,
    ButtonKey.MODE,
    ButtonKey.FAN_SPEED,
    ButtonKey.SWING,
    ButtonKey.TIMER,
    ButtonKey.SLEEP,
    ButtonKey.FOCUS_PLUS,
    ButtonKey.FOCUS_MINUS,
    ButtonKey.ZOOM_IN,
    ButtonKey.ZOOM_OUT,
    ButtonKey.EJECT,
    ButtonKey.SETTINGS,
    ButtonKey.LOCK,
    ButtonKey.ECO,
    ButtonKey.CLEAN,
    ButtonKey.RED,
    ButtonKey.GREEN,
    ButtonKey.YELLOW,
    ButtonKey.BLUE
)

/** Dialog for renaming an existing button without altering its stable semantic key or signal. */
@Composable
internal fun RenameButtonDialog(
    initialLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by rememberSaveable(initialLabel) { mutableStateOf(initialLabel) }
    var showEmptyError by rememberSaveable { mutableStateOf(false) }

    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.panel_editor_rename_title)) },
        text = {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                ExpressiveTextField(
                    value = name,
                    onValueChange = { next ->
                        name = next.take(RemoteControlViewModel.MAX_BUTTON_LABEL_LENGTH)
                        if (showEmptyError && next.isNotBlank()) showEmptyError = false
                    },
                    label = { Text(stringResource(R.string.panel_editor_button_name_label)) },
                    placeholder = { Text(stringResource(R.string.panel_editor_button_name_placeholder)) },
                    isError = showEmptyError,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_button_input")
                )
                InlineNotice(if (showEmptyError) R.string.panel_editor_button_name_empty else null) { errorRes ->
                    Text(
                        text = stringResource(errorRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isEmpty()) {
                        showEmptyError = true
                    } else {
                        onConfirm(trimmed)
                    }
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("rename_button_confirm")
            ) {
                Text(stringResource(R.string.screen_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

/** Dialog for creating a new custom static button with optional semantic function & icon preset. */
@Composable
internal fun AddCustomButtonDialog(
    onConfirm: (label: String, semanticKey: ButtonKey?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    var selectedKeyName by rememberSaveable { mutableStateOf<String?>(null) }
    var lastAutoFilledLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var showEmptyError by rememberSaveable { mutableStateOf(false) }
    val selectedKey = remember(selectedKeyName) {
        selectedKeyName?.let { value -> ButtonKey.entries.firstOrNull { it.name == value } }
    }

    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.panel_editor_add_dialog_title)) },
        text = {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("add_custom_button_dialog"),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                ExpressiveTextField(
                    value = name,
                    onValueChange = { next ->
                        name = next.take(RemoteControlViewModel.MAX_BUTTON_LABEL_LENGTH)
                        if (showEmptyError && next.isNotBlank()) showEmptyError = false
                    },
                    label = { Text(stringResource(R.string.panel_editor_button_name_label)) },
                    placeholder = { Text(stringResource(R.string.panel_editor_button_name_placeholder)) },
                    isError = showEmptyError,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_button_name_input")
                )
                InlineNotice(if (showEmptyError) R.string.panel_editor_button_name_empty else null) { errorRes ->
                    Text(
                        text = stringResource(errorRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                SectionHeader(text = stringResource(R.string.panel_editor_pick_icon_section))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    ToggleButton(
                        checked = selectedKey == null,
                        onCheckedChange = {
                            selectedKeyName = null
                        },
                        colors = expressiveToggleButtonColors(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_button_preset_none")
                    ) {
                        Text(
                            text = stringResource(R.string.panel_editor_icon_text_only),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    CUSTOM_BUTTON_PRESET_KEYS.forEach { key ->
                        val presetLabel = stringResource(key.labelRes)
                        val colorVisual = semanticColorKeyVisual(key)
                        val presetIcon = colorVisual?.icon ?: resolveButtonIcon(key, null)
                        ToggleButton(
                            checked = selectedKey == key,
                            onCheckedChange = {
                                selectedKeyName = key.name
                                val defaultText = context.getString(key.labelRes)
                                if (name.isBlank() || name == lastAutoFilledLabel) {
                                    name = defaultText
                                    lastAutoFilledLabel = defaultText
                                    showEmptyError = false
                                }
                            },
                            colors = expressiveToggleButtonColors(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("add_button_preset_${key.name}")
                        ) {
                            if (presetIcon != null) {
                                Icon(
                                    imageVector = presetIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(Spacing.compact))
                            }
                            Text(
                                text = presetLabel,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isEmpty()) {
                        showEmptyError = true
                    } else {
                        onConfirm(trimmed, selectedKey)
                    }
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("add_button_confirm")
            ) {
                Text(stringResource(R.string.screen_add))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

/** Destructive confirmation dialog for deleting a static button in panel editor. */
@Composable
internal fun DeleteButtonConfirmDialog(
    buttonLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.panel_editor_delete_title)) },
        text = {
            SilenceWindowClickSounds()
            Text(stringResource(R.string.panel_editor_delete_confirm, buttonLabel))
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = expressiveDestructiveButtonColors(),
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("delete_button_confirm")
            ) {
                Text(stringResource(R.string.panel_editor_delete_action))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
