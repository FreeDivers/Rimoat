package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.AcPreset
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.visibleAcPresets
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

internal val AcPreset.labelRes: Int get() = when (this) {
    AcPreset.RESEND -> R.string.screen_resend
    AcPreset.COOL -> R.string.screen_cool_preset
    AcPreset.HEAT -> R.string.screen_heat_preset
}

internal val AcPreset.icon: ImageVector get() = when (this) {
    AcPreset.RESEND -> Icons.Rounded.Refresh
    AcPreset.COOL -> Icons.Rounded.AcUnit
    AcPreset.HEAT -> Icons.Rounded.WbSunny
}

@Composable
internal fun AcPresetCard(
    profile: RemoteProfile,
    transmitting: Boolean,
    onResend: () -> Unit,
    onPreset: (AcSettings) -> Unit,
    columns: Int? = null
) {
    val presets = profile.visibleAcPresets()
    if (presets.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = ExpressiveSurface.card) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(
            horizontal = RemoteControlSizes.CardHorizontalPadding,
            vertical = RemoteControlSizes.CardVerticalPadding
        )) {
            val count = (columns ?: extensionColumns(presets.map { stringResource(it.labelRes) }, maxWidth,
                labelHorizontalPadding = 44.dp, singleLine = true)).coerceIn(1, presets.size)
            Column(verticalArrangement = Arrangement.spacedBy(RemoteControlSizes.RowGap)) {
                presets.chunked(count).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(RemoteControlSizes.ColumnGap)) {
                        row.forEach { preset ->
                            val label = stringResource(preset.labelRes)
                            val accessibleLabel = if (preset == AcPreset.RESEND) stringResource(R.string.screen_resend_settings) else label
                            FilledTonalButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    preset.settings?.let(onPreset) ?: onResend()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = accessibleLabel },
                                enabled = !transmitting,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Icon(preset.icon, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            }
                        }
                        repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
