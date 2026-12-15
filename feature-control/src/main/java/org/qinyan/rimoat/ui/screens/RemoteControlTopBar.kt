@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import org.qinyan.rimoat.ui.components.ActionTooltip
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ScreenRotationMenuItem
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemoteControlTopBar(
    remote: RemoteProfile?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    hasTouchpad: Boolean,
    isTouchpadActive: Boolean,
    isLearningMode: Boolean,
    onTouchpadChange: (Boolean) -> Unit,
    onLearningChange: (Boolean) -> Unit,
    menuExpanded: Boolean,
    onMenuChange: (Boolean) -> Unit,
    onInspectMatchResults: (() -> Unit)? = null,
    onCalibrateAc: (() -> Unit)? = null,
    hardwareStatus: @Composable () -> Unit
) {
    ExpressiveCompactTopBar(
        title = remote?.name ?: stringResource(R.string.screen_remote),
        navigationIcon = {
            ActionIconButton(stringResource(R.string.screen_back), onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.screen_back))
            }
        },
        actions = {
            if (hasTouchpad) {
                val touchpadLabel = stringResource(
                    if (isTouchpadActive) R.string.control_leave_touchpad else R.string.control_enter_touchpad
                )
                val touchpadState = stringResource(
                    if (isTouchpadActive) R.string.control_toggle_on else R.string.control_toggle_off
                )
                ActionTooltip(touchpadLabel) {
                    FilledTonalIconToggleButton(
                        checked = isTouchpadActive,
                        onCheckedChange = onTouchpadChange,
                        modifier = Modifier.semantics { stateDescription = touchpadState },
                        shapes = IconButtonDefaults.toggleableShapes(),
                        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    ) {
                        Icon(Icons.Rounded.TouchApp, contentDescription = touchpadLabel)
                    }
                }
                Spacer(Modifier.width(4.dp))
            }
            val learningLabel = stringResource(
                if (isLearningMode) R.string.screen_leave_learning else R.string.control_enter_learning
            )
            val learningState = stringResource(if (isLearningMode) R.string.control_toggle_on else R.string.control_toggle_off)
            ActionTooltip(learningLabel) {
                FilledTonalIconToggleButton(
                    checked = isLearningMode,
                    onCheckedChange = onLearningChange,
                    modifier = Modifier.semantics { stateDescription = learningState },
                    shapes = IconButtonDefaults.toggleableShapes(),
                    colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                ) {
                    Icon(if (isLearningMode) Icons.Rounded.Done else Icons.Rounded.School,
                        contentDescription = learningLabel)
                }
            }
            Spacer(Modifier.width(4.dp))
            hardwareStatus()
            Spacer(Modifier.width(4.dp))
            Box {
                ActionIconButton(stringResource(R.string.control_more_options), onClick = { onMenuChange(true) }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = null)
                }
                ExpressiveDropdownMenu(expanded = menuExpanded,
                    onDismissRequest = { onMenuChange(false) }) {
                    val itemCount = 2 +
                        (if (onCalibrateAc != null) 1 else 0) +
                        (if (onInspectMatchResults != null) 1 else 0)
                    var itemIndex = 0
                    ExpressiveMenuItem(
                        onClick = { onMenuChange(false); onEdit() },
                        text = { Text(stringResource(R.string.control_edit_panel)) },
                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        index = itemIndex++,
                        count = itemCount
                    )
                    if (onCalibrateAc != null) {
                        ExpressiveMenuItem(
                            onClick = { onMenuChange(false); onCalibrateAc() },
                            text = { Text(stringResource(R.string.ac_source_menu_calibrate)) },
                            leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                            index = itemIndex++,
                            count = itemCount
                        )
                    }
                    if (onInspectMatchResults != null) {
                        ExpressiveMenuItem(
                            onClick = { onMenuChange(false); onInspectMatchResults() },
                            text = { Text(stringResource(R.string.match_control_menu_status)) },
                            leadingIcon = { Icon(Icons.Rounded.FactCheck, contentDescription = null) },
                            index = itemIndex++,
                            count = itemCount
                        )
                    }
                    ScreenRotationMenuItem(
                        onDismiss = { onMenuChange(false) },
                        index = itemIndex,
                        count = itemCount
                    )
                }
            }
        }
    )
}
