package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.StateFade

/** A missing semantic icon is a text key, including multi-word custom names. */
@Composable
fun RemoteKeyGlyph(label: String, icon: ImageVector?, diameter: Dp = 64.dp, modifier: Modifier = Modifier) {
    val isHeroKey = diameter >= 80.dp
    if (icon != null) {
        val iconSize = if (isHeroKey) 36.dp else 28.dp
        val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
        StateFade(icon, modifier.size(iconSize), enterSpec = fadeSpec, exitSpec = fadeSpec) {
            Icon(it, contentDescription = null, modifier = Modifier.size(iconSize))
        }
    } else if (label.length == 1 || label == "OK") {
        val textStyle = if (isHeroKey) {
            MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.SemiBold,
                textDirection = TextDirection.ContentOrLtr
            )
        } else {
            MaterialTheme.typography.titleMedium.copy(
                textDirection = TextDirection.ContentOrLtr
            )
        }
        Text(
            label,
            style = textStyle,
            maxLines = 2,
            modifier = modifier.clearAndSetSemantics {}
        )
    } else {
        val baseStyle = if (isHeroKey) {
            MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.SemiBold,
                lineHeight = TextUnit.Unspecified,
                textDirection = TextDirection.ContentOrLtr
            )
        } else {
            MaterialTheme.typography.titleMedium.copy(
                lineHeight = TextUnit.Unspecified,
                textDirection = TextDirection.ContentOrLtr
            )
        }
        val maxFont = (diameter.value / 4f).coerceIn(16f, if (isHeroKey) 22f else 18f).sp
        Text(
            text = label,
            modifier = modifier.padding(horizontal = if (isHeroKey) 8.dp else 4.dp).clearAndSetSemantics {},
            style = baseStyle,
            autoSize = TextAutoSize.StepBased(
                minFontSize = 12.sp,
                maxFontSize = maxFont,
                stepSize = 1.sp
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}
