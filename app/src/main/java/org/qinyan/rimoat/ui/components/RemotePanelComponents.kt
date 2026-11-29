@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.KeyboardHide
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

@Composable
internal fun RemoteKeyCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier = modifier.fillMaxWidth(), shape = ExpressiveShapeTokens.FunctionCard,
        color = ExpressiveSurface.card) {
        Box(Modifier.padding(horizontal = RemoteControlSizes.CardHorizontalPadding,
            vertical = RemoteControlSizes.CardVerticalPadding)) { content() }
    }
}

@Composable
internal fun NumpadToggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val label = stringResource(if (checked) R.string.screen_collapse_numbers else R.string.screen_expand_numbers)
    ActionTooltip(label) {
        FilledTonalIconToggleButton(
            checked = checked, onCheckedChange = onCheckedChange,
            modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                containerColor = ExpressiveSurface.card,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Icon(if (checked) Icons.Rounded.KeyboardHide else Icons.Rounded.Dialpad, contentDescription = label)
        }
    }
}
