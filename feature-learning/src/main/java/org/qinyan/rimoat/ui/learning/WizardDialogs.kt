package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.defaultLearningLabelRes
import org.qinyan.rimoat.i18n.labelRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

/** Default queue labels are translated for display; custom key names remain untouched. */
@Composable
internal fun WizardKeyItem.displayLabel(): String {
    return if (builtinLabel != null && key != null) stringResource(defaultLearningLabelRes(key, acAction)) else label
}

internal fun CustomRemoteWizardUiState.suggestedAcAction(context: android.content.Context): AcAction? {
    val item = currentKey ?: return null
    if (category != DeviceCategory.AC || item.builtinLabel != null || item.acAction != null) return null
    return CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.AC).firstOrNull { candidate ->
        val action = candidate.acAction ?: return@firstOrNull false
        val key = candidate.key ?: return@firstOrNull false
        val matches = item.label.equals(context.getString(defaultLearningLabelRes(key, action)), ignoreCase = true) ||
            item.label.equals(context.getString(action.labelRes), ignoreCase = true) ||
            (key == ButtonKey.TEMPERATURE_UP && item.label == "+") ||
            (key == ButtonKey.TEMPERATURE_DOWN && item.label in setOf("-", "−"))
        matches && keyQueue.none {
            it.id != item.id && it.acAction == action && (it.capturedSignal != null || it.builtinLabel == null)
        }
    }?.acAction
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ChangeLearningTypeDialog(
    type: ApplianceType,
    errorMessage: UiText?,
    onKeep: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionBasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(Spacing.extraLarge).testTag("wizard_change_type_dialog"),
                verticalArrangement = Arrangement.spacedBy(Spacing.large)
            ) {
                Text(stringResource(R.string.wizard_change_type_title, type.label()),
                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.wizard_change_type_message), style = MaterialTheme.typography.bodyMedium)
                errorMessage?.let {
                    Text(it.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                Button(onClick = { HapticHelper.performSelection(haptic, context); onKeep() },
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.wizard_change_type_keep), textAlign = TextAlign.Center)
                }
                FilledTonalButton(onClick = { HapticHelper.performSelection(haptic, context); onReset() },
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.wizard_change_type_reset), textAlign = TextAlign.Center)
                }
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AssignLearningActionDialog(
    action: AcAction,
    onAssign: () -> Unit,
    onKeepCustom: () -> Unit,
    onDismiss: () -> Unit
) {
    MotionAlertDialog(
        modifier = Modifier.testTag("wizard_assign_ac_key_dialog"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wizard_assign_ac_key_title, stringResource(action.labelRes)),
            modifier = Modifier.semantics { heading() }) },
        text = { Text(stringResource(R.string.wizard_assign_ac_key_message),
            modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Button(onClick = onAssign, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.wizard_assign_ac_key_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onKeepCustom, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.wizard_assign_ac_key_keep_custom))
            }
        }
    )
}

@Composable
internal fun LeaveLearningDraftDialog(
    onConfirmDiscard: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.screen_leave_learning_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.screen_leave_learning_message),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            Button(
                shapes = ButtonDefaults.shapes(),
                colors = expressiveDestructiveButtonColors(),
                onClick = {
                    HapticHelper.performRemoteClick(haptic, context)
                    onConfirmDiscard()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.screen_discard_and_switch))
            }
        },
        dismissButton = {
            TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = {
                    HapticHelper.performSelection(haptic, context)
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.screen_continue_learning))
            }
        }
    )
}
