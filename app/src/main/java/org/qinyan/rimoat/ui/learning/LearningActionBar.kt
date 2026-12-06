package org.qinyan.rimoat.ui.learning

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import org.qinyan.rimoat.ui.components.ExpressiveDockedActionBar
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

/** Keep both actions readable when translations or accessibility text need more space. */
@Composable
internal fun LearningActionBar(
    primaryLabel: String,
    secondaryLabel: String? = null,
    modifier: Modifier = Modifier,
    containerColor: Color = ExpressiveSurface.card,
    docked: Boolean = false,
    secondary: (@Composable (Modifier) -> Unit)? = null,
    primary: @Composable (Modifier) -> Unit
) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val (primaryWidth, secondaryWidth) = remember(primaryLabel, secondaryLabel, style, density, measurer) {
        measurer.measure(primaryLabel, style, softWrap = false).size.width to
            secondaryLabel?.let { measurer.measure(it, style, softWrap = false).size.width }
    }
    val minimumWidth = with(LocalDensity.current) {
        primaryWidth.toDp() + (secondaryWidth?.toDp()?.plus(64.dp) ?: 56.dp) + 64.dp
    }
    val body: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (secondary == null) {
                primary(Modifier.fillMaxWidth())
            } else if (maxWidth >= minimumWidth) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    secondary(Modifier)
                    Spacer(Modifier.width(Spacing.small))
                    primary(Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                    secondary(Modifier.fillMaxWidth())
                    primary(Modifier.fillMaxWidth())
                }
            }
        }
    }
    if (docked) {
        ExpressiveDockedActionBar(
            modifier = modifier,
            containerColor = containerColor,
            contentPadding = PaddingValues(horizontal = Spacing.page, vertical = Spacing.large),
            content = body
        )
    } else {
        val padding = if (containerColor == Color.Transparent) 0.dp else Spacing.medium
        Surface(
            modifier = modifier,
            shape = ExpressiveShapeTokens.Card24,
            color = containerColor
        ) {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(padding)) {
                body()
            }
        }
    }
}
