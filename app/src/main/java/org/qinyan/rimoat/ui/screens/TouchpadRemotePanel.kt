package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.ui.components.CenteredContent
import org.qinyan.rimoat.ui.components.LocalCompactRemoteButtons
import org.qinyan.rimoat.ui.components.RemoteControlSizes
import org.qinyan.rimoat.ui.components.RemoteFunctionGrid
import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.RemoteTouchpad
import org.qinyan.rimoat.ui.components.TouchpadKeys
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import kotlin.math.max

private val TouchpadMinHeight = 240.dp
private val TouchpadSectionGap = 16.dp

/**
 * Touchpad mode replaces the scrolling key list: portrait keeps the pad above two quick rows,
 * wide windows place the pad in the primary pane and the same quick rows beside it.
 */
@Composable
internal fun TouchpadRemotePanel(
    keys: TouchpadKeys,
    wide: Boolean,
    onSend: (RemoteButton) -> Unit,
    onRepeat: (RemoteButton) -> Unit,
    onUnavailable: (RemoteButton) -> Unit,
    modifier: Modifier = Modifier
) {
    val pad: @Composable (Modifier) -> Unit = { padModifier ->
        RemoteTouchpad(keys, onSend, onRepeat, onUnavailable, padModifier)
    }
    val hasQuickKeys = keys.navigation.isNotEmpty() || keys.volume.isNotEmpty()
    if (wide) {
        CompositionLocalProvider(LocalCompactRemoteButtons provides true) {
            if (hasQuickKeys) {
                TwoPaneLayout(modifier = modifier, primary = {
                    pad(Modifier.fillMaxSize().padding(vertical = 8.dp))
                }, secondary = {
                    Column(
                        Modifier.fillMaxSize().testTag("touchpad_quick_pane").verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        TouchpadQuickKeys(keys, onSend, onRepeat, onUnavailable)
                    }
                })
            } else {
                CenteredContent(modifier.fillMaxSize()) {
                    pad(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp))
                }
            }
        }
    } else {
        CompositionLocalProvider(LocalCompactRemoteButtons provides false) {
            CenteredContent(modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    val viewport = maxHeight
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Layout(content = {
                            pad(Modifier)
                            Box(Modifier.fillMaxWidth()) { TouchpadQuickKeys(keys, onSend, onRepeat, onUnavailable) }
                        }) { measurables, constraints ->
                            val width = constraints.maxWidth
                            val quick = measurables[1].measure(Constraints(minWidth = width, maxWidth = width))
                            val gap = if (quick.height > 0) TouchpadSectionGap.roundToPx() else 0
                            val padHeight = max(viewport.roundToPx() - quick.height - gap, TouchpadMinHeight.roundToPx())
                            val padPlaceable = measurables[0].measure(Constraints.fixed(width, padHeight))
                            layout(width, padHeight + gap + quick.height) {
                                padPlaceable.place(0, 0)
                                quick.place(0, padHeight + gap)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Only keys the remote actually has; power is intentionally absent to avoid blind power-offs. */
@Composable
private fun TouchpadQuickKeys(
    keys: TouchpadKeys,
    onSend: (RemoteButton) -> Unit,
    onRepeat: (RemoteButton) -> Unit,
    onUnavailable: (RemoteButton) -> Unit
) {
    if (keys.navigation.isEmpty() && keys.volume.isEmpty()) return
    RemoteKeyCard(modifier = Modifier.testTag("touchpad_quick_keys")) {
        Column(verticalArrangement = Arrangement.spacedBy(RemoteControlSizes.RowGap)) {
            if (keys.navigation.isNotEmpty()) {
                RemoteFunctionGrid(keys.navigation, onSend, null, false, onRepeat, onUnavailable = onUnavailable)
            }
            if (keys.navigation.isNotEmpty() && keys.volume.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            }
            if (keys.volume.isNotEmpty()) {
                RemoteFunctionGrid(keys.volume, onSend, null, false, onRepeat, onUnavailable = onUnavailable)
            }
        }
    }
}
