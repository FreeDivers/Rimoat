package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

@Composable
internal fun RemoteKeyCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(modifier = modifier.fillMaxWidth(), shape = ExpressiveShapeTokens.FunctionCard,
        color = ExpressiveSurface.card) {
        Box(Modifier.padding(horizontal = RemoteControlSizes.CardHorizontalPadding,
            vertical = RemoteControlSizes.CardVerticalPadding)) { content() }
    }
}
