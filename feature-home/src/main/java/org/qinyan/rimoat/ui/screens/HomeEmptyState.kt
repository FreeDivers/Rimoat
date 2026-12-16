@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.components.ExpressiveEmptyState
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing

private val HomeEmptyMaxContentWidth = 440.dp

@Composable
internal fun EmptyStateView(
    isSearch: Boolean,
    onResetSearch: () -> Unit,
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    hasSearchQuery: Boolean,
    actionsEnabled: Boolean,
    showAddAction: Boolean = true,
    learningHardwareReady: Boolean = true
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
                    HomePrimaryDualActions(
                        onMatchRemote = onMatchRemote,
                        onLearnRemote = onLearnRemote,
                        actionsEnabled = actionsEnabled,
                        learningHardwareReady = learningHardwareReady,
                        modifier = Modifier.widthIn(max = HomeEmptyMaxContentWidth)
                    )
                }
            }
            else -> null
        }
    )
}

@Composable
@androidx.annotation.VisibleForTesting
fun HomeFirstUseEmptyState(
    hardwareState: HomeHardwareState,
    wide: Boolean,
    actionsEnabled: Boolean,
    transferBusy: Boolean,
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    onRestoreBackup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val learningHardwareReady = hardwareState.receive.isLearningHardwareReady
    val badgeSize = if (wide) 72.dp else 88.dp
    val verticalPadding = if (wide) Spacing.medium else Spacing.large
    val sectionSpacing = if (wide) Spacing.medium else Spacing.large
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.large, vertical = verticalPadding)
            .semantics { isTraversalGroup = true }
            .testTag("home_first_use_empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HomeEmptyHeroHeader(
            badgeSize = badgeSize,
            modifier = Modifier.semantics {
                isTraversalGroup = true
                traversalIndex = 0f
            }
        )
        Spacer(Modifier.height(sectionSpacing))
        HomeFirstUseEntryActions(
            onMatchRemote = onMatchRemote,
            onLearnRemote = onLearnRemote,
            onRestoreBackup = onRestoreBackup,
            actionsEnabled = actionsEnabled,
            transferBusy = transferBusy,
            learningHardwareReady = learningHardwareReady,
            modifier = Modifier
                .widthIn(max = HomeEmptyMaxContentWidth)
                .semantics {
                    isTraversalGroup = true
                    traversalIndex = 1f
                }
        )
    }
}

@Composable
internal fun HomeLoadErrorState(
    error: AppError,
    actionsEnabled: Boolean,
    transferBusy: Boolean,
    onRetry: () -> Unit,
    onRestoreBackup: () -> Unit,
    modifier: Modifier = Modifier
) {
    ExpressiveEmptyState(
        message = stringResource(R.string.home_load_failed_title),
        icon = Icons.Rounded.WarningAmber,
        iconContainerColor = MaterialTheme.colorScheme.errorContainer,
        iconTint = MaterialTheme.colorScheme.onErrorContainer,
        liveRegionPolite = true,
        modifier = modifier.testTag("home_load_error_state"),
        actions = {
            Column(
                modifier = Modifier.widthIn(max = HomeEmptyMaxContentWidth).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                Text(
                    text = error.message.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(Spacing.compact))
                Button(
                    onClick = onRetry,
                    enabled = actionsEnabled,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("home_load_error_retry_button"),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_retry), textAlign = TextAlign.Center)
                }
                TextButton(
                    onClick = onRestoreBackup,
                    enabled = actionsEnabled && !transferBusy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("home_load_error_restore_backup_button"),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FileDownload,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize)
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(
                        stringResource(R.string.home_empty_action_restore_backup),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    )
}

@Composable
private fun HomeEmptyHeroHeader(
    badgeSize: Dp,
    modifier: Modifier = Modifier
) {
    val iconSize = if (badgeSize <= 72.dp) 34.dp else 40.dp
    val titleSpacing = if (badgeSize <= 72.dp) Spacing.medium else Spacing.large
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(badgeSize)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.DevicesOther,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Spacer(Modifier.height(titleSpacing))
        Text(
            text = stringResource(R.string.screen_no_saved_remotes),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
    }
}

@Composable
private fun HomeFirstUseEntryActions(
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    onRestoreBackup: () -> Unit,
    actionsEnabled: Boolean,
    transferBusy: Boolean,
    learningHardwareReady: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        HomePrimaryDualActions(
            onMatchRemote = onMatchRemote,
            onLearnRemote = onLearnRemote,
            actionsEnabled = actionsEnabled,
            learningHardwareReady = learningHardwareReady,
            modifier = Modifier.fillMaxWidth()
        )
        TextButton(
            onClick = onRestoreBackup,
            enabled = actionsEnabled && !transferBusy,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("home_empty_restore_backup_button"),
            shapes = ButtonDefaults.shapes(),
            contentPadding = PaddingValues(horizontal = Spacing.page, vertical = Spacing.small)
        ) {
            Icon(
                imageVector = Icons.Rounded.FileDownload,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(
                text = stringResource(R.string.home_empty_action_restore_backup),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun HomePrimaryDualActions(
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    actionsEnabled: Boolean,
    learningHardwareReady: Boolean = true,
    modifier: Modifier = Modifier
) {
    val matchLabel = stringResource(R.string.home_action_match_remote)
    val learnLabel = stringResource(R.string.home_action_learn_remote)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.labelLarge
    val matchWidth = textMeasurer.measure(AnnotatedString(matchLabel), labelStyle, maxLines = 1).size.width
    val learnWidth = textMeasurer.measure(AnnotatedString(learnLabel), labelStyle, maxLines = 1).size.width
    StateSwap(
        target = learningHardwareReady,
        compact = true,
        modifier = modifier.fillMaxWidth().testTag("home_empty_actions")
    ) { receiverReady ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val buttonHorizontalChrome = 48.dp
            val disabledIconExtra = if (receiverReady) 0.dp else ButtonDefaults.IconSize + ButtonDefaults.IconSpacing
            val spacing = Spacing.medium
            val neededSideBySide = with(density) { (matchWidth + learnWidth).toDp() } +
                buttonHorizontalChrome * 2 + disabledIconExtra + spacing
            val learnButtonContent: @Composable () -> Unit = {
                if (!receiverReady) {
                    Icon(
                        imageVector = Icons.Rounded.SensorsOff,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize)
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                }
                Text(learnLabel, textAlign = TextAlign.Center)
            }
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
                        enabled = actionsEnabled && receiverReady,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("home_empty_learn_button"),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        learnButtonContent()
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
                        enabled = actionsEnabled && receiverReady,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("home_empty_learn_button"),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        learnButtonContent()
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Preview(showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HomeFirstUseEmptyStatePreview() {
    IrRemoteTheme(dynamicColor = false) {
        ProvideExpressiveCanvas {
            Surface(color = ExpressiveSurface.canvas) {
                HomeFirstUseEmptyState(
                    hardwareState = HomeHardwareState(
                        transmit = HomeTransmitCapability.Ready(TransmitterType.BUILT_IN),
                        receive = HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
                    ),
                    wide = false,
                    actionsEnabled = true,
                    transferBusy = false,
                    onMatchRemote = {},
                    onLearnRemote = {},
                    onRestoreBackup = {}
                )
            }
        }
    }
}
