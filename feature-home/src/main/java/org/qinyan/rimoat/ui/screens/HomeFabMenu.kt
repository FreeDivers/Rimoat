@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.FadeVisibility
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.unit.IntSize

// ToggleFloatingActionButton (56dp) sits inside FloatingActionButtonMenu which adds 16dp bottom padding;
// adding 4dp aligns its vertical center (20 + 28 = 48dp) with the 64dp floating toolbar (16 + 32 = 48dp).
private val HomeFabMenuExtraBottomPadding = 4.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoxScope.HomeFabMenu(
    trulyEmpty: Boolean,
    emptyStateSnapKey: Int,
    fabMenuExpanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSizeChange: (IntSize) -> Unit,
    onAddRemoteClick: () -> Unit,
    onLearnRemoteClick: () -> Unit,
    learningHardwareReady: Boolean = true,
    learningUnavailableShortHint: UiText? = null
) {
    val motion = AppMotion.current
    val addRemoteLabel = stringResource(R.string.screen_add_remote)
    val expandedLabel = stringResource(R.string.screen_expanded)
    val collapsedLabel = stringResource(R.string.screen_collapsed)
    val closeLabel = stringResource(R.string.screen_close)
    FadeVisibility(visible = !trulyEmpty && fabMenuExpanded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .testTag("home_fab_menu_scrim")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = closeLabel
                ) {
                    onExpandedChange(false)
                }
        )
    }

    Box(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = HomeFabMenuExtraBottomPadding)
    ) {
        key(emptyStateSnapKey) {
            AnimatedVisibility(
                visible = !trulyEmpty,
                enter = scaleIn(motion.defaultSpatialSpec(), initialScale = 0.85f) +
                    fadeIn(motion.defaultEffectsSpec()),
                exit = scaleOut(AppMotion.compactLayoutSpatialSpec(), targetScale = 0.85f) +
                    fadeOut(motion.fastEffectsSpec())
            ) {
                FloatingActionButtonMenu(
                    expanded = fabMenuExpanded,
                    modifier = Modifier.testTag("home_fab_menu"),
                    button = {
                        ToggleFloatingActionButton(
                            checked = fabMenuExpanded,
                            onCheckedChange = { onExpandedChange(it) },
                            containerColor = ToggleFloatingActionButtonDefaults.containerColor(
                                initialColor = MaterialTheme.colorScheme.primary,
                                finalColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier
                                .onSizeChanged(onSizeChange)
                                .testTag("home_fab_toggle")
                                .semantics {
                                    contentDescription = addRemoteLabel
                                    stateDescription = if (fabMenuExpanded) expandedLabel else collapsedLabel
                                }
                        ) {
                            val iconVector by remember {
                                derivedStateOf {
                                    if (checkedProgress > 0.5f) Icons.Rounded.Close else Icons.Rounded.Add
                                }
                            }
                            Icon(
                                painter = rememberVectorPainter(iconVector),
                                contentDescription = null,
                                modifier = Modifier.animateIcon(
                                    checkedProgress = { checkedProgress },
                                    color = ToggleFloatingActionButtonDefaults.iconColor(
                                        initialColor = MaterialTheme.colorScheme.onPrimary,
                                        finalColor = MaterialTheme.colorScheme.onPrimary
                                    )
                                )
                            )
                        }
                    }
                ) {
                    FloatingActionButtonMenuItem(
                        onClick = {
                            onExpandedChange(false)
                            onAddRemoteClick()
                        },
                        text = { Text(stringResource(R.string.home_action_match_remote)) },
                        icon = { Icon(Icons.Rounded.SettingsRemote, contentDescription = null) },
                        containerColor = if (learningHardwareReady) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = if (learningHardwareReady) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        },
                        modifier = Modifier.testTag("home_fab_match_remote")
                    )
                    if (learningHardwareReady) {
                        FloatingActionButtonMenuItem(
                            onClick = {
                                onExpandedChange(false)
                                onLearnRemoteClick()
                            },
                            text = { Text(stringResource(R.string.home_action_learn_remote)) },
                            icon = { Icon(Icons.Rounded.Sensors, contentDescription = null) },
                            modifier = Modifier.testTag("home_fab_learn_remote")
                        )
                    } else {
                        val hintText = learningUnavailableShortHint?.asString()
                            ?: stringResource(R.string.home_learn_requires_receiver_short)
                        val disabledContainer = if (ExpressiveSurface.isDark) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        }
                        val disabledLabelColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                        val disabledHintColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                        Surface(
                            onClick = {},
                            enabled = false,
                            shape = RoundedCornerShape(28.dp),
                            color = disabledContainer,
                            contentColor = disabledLabelColor,
                            shadowElevation = 2.dp,
                            modifier = Modifier
                                .heightIn(min = 56.dp)
                                .widthIn(max = 280.dp)
                                .testTag("home_fab_learn_remote")
                                .semantics(mergeDescendants = true) {
                                    disabled()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SensorsOff,
                                    contentDescription = null,
                                    tint = disabledLabelColor,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.home_action_learn_remote),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = disabledLabelColor
                                    )
                                    Text(
                                        text = hintText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = disabledHintColor,
                                        modifier = Modifier.testTag("home_fab_learn_hardware_hint")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
