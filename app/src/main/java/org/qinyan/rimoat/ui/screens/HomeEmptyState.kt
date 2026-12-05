@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.theme.Spacing

@Composable
internal fun ExpressiveEmptyState(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.DevicesOther,
    liveRegionPolite: Boolean = false,
    actions: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(88.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Spacer(modifier = Modifier.height(Spacing.large))
        Text(
            text = message,
            modifier = if (liveRegionPolite) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (actions != null) {
            Spacer(modifier = Modifier.height(Spacing.large))
            actions()
        }
    }
}

@Composable
internal fun EmptyStateView(
    isSearch: Boolean,
    onResetSearch: () -> Unit,
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    hasSearchQuery: Boolean,
    actionsEnabled: Boolean,
    showAddAction: Boolean = true,
) {
    ExpressiveEmptyState(
        message = if (isSearch) {
            stringResource(if (hasSearchQuery) R.string.screen_search_empty else R.string.screen_filter_empty)
        } else {
            stringResource(R.string.screen_no_saved_remotes)
        },
        liveRegionPolite = isSearch,
        actions = when {
            isSearch -> {
                {
                    FilledTonalButton(
                        onClick = onResetSearch,
                        enabled = actionsEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(
                            stringResource(if (hasSearchQuery) R.string.screen_clear_search else R.string.screen_reset_filters),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            showAddAction -> {
                {
                    val matchLabel = stringResource(R.string.home_action_match_remote)
                    val learnLabel = stringResource(R.string.home_action_learn_remote)
                    val textMeasurer = rememberTextMeasurer()
                    val density = LocalDensity.current
                    val labelStyle = MaterialTheme.typography.labelLarge
                    val matchWidth = textMeasurer.measure(AnnotatedString(matchLabel), labelStyle, maxLines = 1).size.width
                    val learnWidth = textMeasurer.measure(AnnotatedString(learnLabel), labelStyle, maxLines = 1).size.width
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth().testTag("home_empty_actions"),
                        contentAlignment = Alignment.Center
                    ) {
                        val buttonHorizontalChrome = 48.dp
                        val spacing = Spacing.medium
                        val neededSideBySide = with(density) { (matchWidth + learnWidth).toDp() } +
                            buttonHorizontalChrome * 2 + spacing
                        if (neededSideBySide <= maxWidth) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = onMatchRemote,
                                    enabled = actionsEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("home_empty_match_button"),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(matchLabel, textAlign = TextAlign.Center)
                                }
                                FilledTonalButton(
                                    onClick = onLearnRemote,
                                    enabled = actionsEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("home_empty_learn_button"),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(learnLabel, textAlign = TextAlign.Center)
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(spacing)
                            ) {
                                Button(
                                    onClick = onMatchRemote,
                                    enabled = actionsEnabled,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home_empty_match_button"),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(matchLabel, textAlign = TextAlign.Center)
                                }
                                FilledTonalButton(
                                    onClick = onLearnRemote,
                                    enabled = actionsEnabled,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home_empty_learn_button"),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(learnLabel, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
            }
            else -> null
        }
    )
}
