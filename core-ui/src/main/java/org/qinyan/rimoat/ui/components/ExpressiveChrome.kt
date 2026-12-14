@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButtonColors
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.Spacing

/**
 * Shared MD3 Expressive [androidx.compose.material3.ToggleButton] color palette.
 * Adapts the unchecked container to Canvas / Sheet / Dialog hosts while keeping selected
 * toggles consistent on `primary` / `onPrimary`.
 */
@Composable
fun expressiveToggleButtonColors(
    containerColor: Color? = null
): ToggleButtonColors {
    val colorScheme = MaterialTheme.colorScheme
    val inDialog = LocalExpressiveDialogSurface.current
    val inSheet = LocalExpressiveSheetSurface.current
    val resolvedContainer = containerColor ?: when {
        inDialog -> ExpressiveSurface.dialogCard
        inSheet -> colorScheme.surfaceContainerHigh
        else -> ExpressiveSurface.card
    }
    return ToggleButtonDefaults.colors(
        containerColor = resolvedContainer,
        contentColor = colorScheme.onSurface,
        checkedContainerColor = colorScheme.primary,
        checkedContentColor = colorScheme.onPrimary
    )
}

/** Shared high-contrast destructive primary button colors for irreversible dialog actions. */
@Composable
fun expressiveDestructiveButtonColors(): ButtonColors {
    val colorScheme = MaterialTheme.colorScheme
    return ButtonDefaults.buttonColors(
        containerColor = colorScheme.error,
        contentColor = colorScheme.onError
    )
}

/** Inline button busy indicator inheriting the button's active/disabled content color. */
@Composable
fun ExpressiveButtonLoadingIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
    color: Color = LocalContentColor.current
) {
    LoadingIndicator(
        modifier = modifier.size(size),
        color = color
    )
}

/** Standard portrait bottom action bar with top-rounded card surface and navigation bar inset. */
@Composable
fun ExpressiveDockedActionBar(
    modifier: Modifier = Modifier,
    containerColor: Color = ExpressiveSurface.card,
    contentPadding: PaddingValues = PaddingValues(horizontal = Spacing.page, vertical = Spacing.large),
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(
            topStart = ExpressiveShapeTokens.LargeContainerRadius,
            topEnd = ExpressiveShapeTokens.LargeContainerRadius
        ),
        color = containerColor
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(contentPadding)
        ) {
            content()
        }
    }
}

/** Standard modal bottom sheet header with `titleLarge`, heading semantics, and optional trailing action. */
@Composable
fun ExpressiveSheetHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = Spacing.page,
                end = if (trailingAction != null) Spacing.medium else Spacing.page,
                bottom = Spacing.small
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
            style = MaterialTheme.typography.titleLarge
        )
        trailingAction?.invoke()
    }
}
