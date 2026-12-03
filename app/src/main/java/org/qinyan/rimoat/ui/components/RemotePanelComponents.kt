@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing

@Composable
internal fun RemoteKeyCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier = modifier.fillMaxWidth(), shape = ExpressiveShapeTokens.FunctionCard,
        color = ExpressiveSurface.card) {
        Box(Modifier.padding(horizontal = RemoteControlSizes.CardHorizontalPadding,
            vertical = RemoteControlSizes.CardVerticalPadding)) { content() }
    }
}

@Composable
internal fun NumpadToggle(checked: Boolean, modifier: Modifier = Modifier, onCheckedChange: (Boolean) -> Unit) {
    val label = stringResource(if (checked) R.string.screen_collapse_numbers else R.string.screen_expand_numbers)
    val rotation by animateFloatAsState(
        targetValue = if (checked) 180f else 0f,
        animationSpec = AppMotion.compactExpandSpatialSpec(),
        label = "NumpadToggleArrow"
    )
    ToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = ToggleButtonShapes(
            shape = CircleShape,
            pressedShape = RoundedCornerShape(14.dp),
            checkedShape = CircleShape
        ),
        colors = ToggleButtonDefaults.colors(
            containerColor = ExpressiveSurface.card,
            contentColor = MaterialTheme.colorScheme.onSurface,
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = label }
    ) {
        Icon(Icons.Rounded.Dialpad, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = rotation }
        )
    }
}

@Composable
internal fun RemoteEmptyState(
    onStartLearning: () -> Unit,
    onEdit: () -> Unit,
    isLearningMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxWidth().padding(Spacing.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(88.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.DevicesOther,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(40.dp)
                )
            }
        }
        Text(
            stringResource(R.string.screen_no_buttons),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            stringResource(R.string.screen_learn_custom_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = onStartLearning,
            enabled = !isLearningMode,
            modifier = Modifier.widthIn(min = 200.dp).heightIn(min = 48.dp),
            shapes = ButtonDefaults.shapes()
        ) {
            Text(stringResource(R.string.screen_start_learning))
        }
        FilledTonalButton(
            onClick = onEdit,
            modifier = Modifier.widthIn(min = 200.dp).heightIn(min = 48.dp),
            shapes = ButtonDefaults.shapes()
        ) {
            Text(stringResource(R.string.control_edit_panel))
        }
    }
}
