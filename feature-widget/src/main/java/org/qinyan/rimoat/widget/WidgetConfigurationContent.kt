package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.compose
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.recordItems
import org.qinyan.rimoat.ui.components.RecordedItem
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar
import org.qinyan.rimoat.ui.components.ExpressiveDockedActionBar
import org.qinyan.rimoat.ui.components.ExpressiveEmptyState
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas

private enum class WidgetConfigurationPageState {
    LOADING,
    ERROR,
    EMPTY,
    CONTENT
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalLayoutApi::class
)
@Composable
@androidx.annotation.VisibleForTesting
fun WidgetConfigurationContent(
    widgetId: Int,
    kind: WidgetKind,
    snapshot: WidgetSnapshot,
    currentDraft: WidgetConfiguration?,
    preview: WidgetPreview,
    saving: Boolean,
    error: UiText?,
    onChange: (WidgetConfiguration) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onAddRemote: () -> Unit
) {
    val context = LocalContext.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    var choosingRemote by rememberSaveable { mutableStateOf(false) }
    var chooseRemoteId by rememberSaveable { mutableStateOf("") }
    val wide = rememberWideLayout()
    val previewListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val configurationListState = androidx.compose.foundation.lazy.rememberLazyListState()
    fun change(value: WidgetConfiguration) = onChange(value)
    val pageState = when {
        !snapshot.loaded -> WidgetConfigurationPageState.LOADING
        snapshot.error != null && snapshot.profiles.isEmpty() -> WidgetConfigurationPageState.ERROR
        currentDraft == null -> WidgetConfigurationPageState.LOADING
        snapshot.profiles.isEmpty() -> WidgetConfigurationPageState.EMPTY
        else -> WidgetConfigurationPageState.CONTENT
    }
    val showActions = pageState == WidgetConfigurationPageState.CONTENT
    val title = when (kind) { WidgetKind.SINGLE -> stringResource(R.string.widget_single_name); WidgetKind.PANEL -> stringResource(R.string.widget_panel_name); WidgetKind.STATUS -> stringResource(R.string.widget_status_name) }
    val actions: @Composable RowScope.() -> Unit = {
        TextButton(
            onClick = onCancel,
            shapes = ButtonDefaults.shapes(),
            enabled = !saving,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Text(stringResource(R.string.widget_cancel))
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onSave, shapes = ButtonDefaults.shapes(),
            enabled = !saving && currentDraft?.shortcuts?.isNotEmpty() == true,
            modifier = if (wide) Modifier.heightIn(min = 48.dp) else Modifier.weight(1f).heightIn(min = 52.dp)) {
            Text(if (saving) stringResource(R.string.widget_saving) else stringResource(R.string.widget_done))
        }
    }
    ProvideExpressiveCanvas {
    Scaffold(
        containerColor = ExpressiveSurface.canvas,
        topBar = { ExpressiveCompactTopBar(title = title, navigationIcon = {
            ActionIconButton(stringResource(R.string.widget_cancel_config), onClick = onCancel, enabled = !saving) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
            }
        }, actions = { if (wide && showActions) actions() }) },
        bottomBar = {
            ExpandSection(visible = !wide && showActions) {
                ExpressiveDockedActionBar {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions
                    )
                }
            }
        }
    ) { padding ->
        val pageFadeSpec = AppMotion.current.slowEffectsSpec<Float>()
        StateFade(
            target = pageState,
            modifier = Modifier.fillMaxSize().padding(padding),
            enterSpec = pageFadeSpec,
            exitSpec = pageFadeSpec
        ) { state ->
            when (state) {
                WidgetConfigurationPageState.LOADING -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        ContainedLoadingIndicator()
                    }
                }
                WidgetConfigurationPageState.ERROR -> {
                    ExpressiveEmptyState(
                        message = snapshot.error?.asString() ?: stringResource(R.string.widget_config_read_failed),
                        icon = Icons.Rounded.ErrorOutline,
                        iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                        iconTint = MaterialTheme.colorScheme.onErrorContainer,
                        liveRegionPolite = true,
                        actions = {
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.widget_reload), textAlign = TextAlign.Center)
                            }
                        }
                    )
                }
                WidgetConfigurationPageState.EMPTY -> {
                    ExpressiveEmptyState(
                        message = stringResource(R.string.widget_no_remotes),
                        icon = Icons.Rounded.DevicesOther,
                        actions = {
                            Button(
                                onClick = onAddRemote,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.widget_add_remote), textAlign = TextAlign.Center)
                            }
                        }
                    )
                }
                WidgetConfigurationPageState.CONTENT -> {
                    val draft = currentDraft ?: return@StateFade
                    val content = recordItems {
                        item(key = "preview") { ConfigurationPreview(widgetId, preview, kind) }
                        item(key = "error") {
                            InlineNotice(error) { message ->
                                Text(
                                    text = message.asString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(bottom = 20.dp, start = 4.dp, end = 4.dp)
                                )
                            }
                        }
                        if (kind != WidgetKind.PANEL) {
                            item(key = "heading_remote") { ConfigurationHeading(R.string.widget_category_remote) }
                            item(key = "selected_remote") {
                                val profile = snapshot.profiles.firstOrNull { it.id == draft.remoteId }
                                val selectLabel = stringResource(R.string.widget_select_remote)
                                ExpressiveSegmentedListItem(
                                    index = 0,
                                    count = 1,
                                    onClick = { choosingRemote = true },
                                    enabled = !saving,
                                    onClickLabel = selectLabel,
                                    minHeight = 64.dp,
                                    headlineContent = { Text(profile?.name ?: selectLabel) },
                                    supportingContent = profile?.room?.takeIf(String::isNotBlank)?.let { { Text(it) } },
                                    leadingContent = { Icon(profile?.let { org.qinyan.rimoat.ui.components.getCategoryIcon(it) } ?: Icons.Rounded.SettingsRemote, null) },
                                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null) }
                                )
                            }
                        }
                        item(key = "heading_shortcuts") { ConfigurationHeading(R.string.widget_shortcuts) }
                        items(draft.shortcuts, key = { "shortcut:${it.remoteId}:${it.buttonId}:${it.timerMinutes ?: ""}" }) { shortcut ->
                            val index = draft.shortcuts.indexOf(shortcut)
                            val profile = snapshot.profiles.firstOrNull { it.id == shortcut.remoteId }
                            val command = WidgetCommands.resolveCommand(profile, snapshot.commands[shortcut.remoteId].orEmpty(), shortcut)
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val textMeasurer = rememberTextMeasurer()
                                val localeTags = LocalConfiguration.current.locales.toLanguageTags()
                                val removedLabel = stringResource(R.string.widget_button_removed)
                                val label = remember(command, profile, context, localeTags, removedLabel) {
                                    command?.displayLabel(profile, context) ?: removedLabel
                                }
                                val hint = remember(command, profile, context, localeTags) {
                                    command?.pickerHint(profile, context)
                                }
                                val supportingText = when {
                                    kind == WidgetKind.PANEL && !profile?.name.isNullOrBlank() && hint != null ->
                                        stringResource(R.string.widget_status_with_timer, profile!!.name, hint)
                                    kind == WidgetKind.PANEL -> profile?.name?.takeIf(String::isNotBlank)
                                    else -> hint
                                }
                                val density = LocalDensity.current
                                val style = MaterialTheme.typography.bodyLarge
                                val labelWidth = remember(label, style, textMeasurer, density) {
                                    with(density) { textMeasurer.measure(label, style).size.width.toDp() }
                                }
                                // Keep the label readable when large fonts and a narrow window meet.
                                val stacked = kind != WidgetKind.SINGLE && maxWidth < 240.dp + labelWidth
                                val controls: @Composable () -> Unit = {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (kind != WidgetKind.SINGLE) {
                                            ActionIconButton(stringResource(R.string.widget_move_up, label), enabled = index > 0 && !saving, onClick = {
                                                val next = draft.shortcuts.toMutableList(); java.util.Collections.swap(next, index, index - 1); change(draft.copy(shortcuts = next))
                                            }) { Icon(Icons.Rounded.ArrowUpward, contentDescription = null) }
                                            ActionIconButton(stringResource(R.string.widget_move_down, label), enabled = index < draft.shortcuts.lastIndex && !saving, onClick = {
                                                val next = draft.shortcuts.toMutableList(); java.util.Collections.swap(next, index, index + 1); change(draft.copy(shortcuts = next))
                                            }) { Icon(Icons.Rounded.ArrowDownward, contentDescription = null) }
                                            ActionIconButton(stringResource(R.string.widget_remove_button, label), enabled = !saving, onClick = { change(draft.copy(shortcuts = draft.shortcuts - shortcut)) }) { Icon(Icons.Rounded.Close, contentDescription = null) }
                                        } else ActionIconButton(stringResource(R.string.widget_change_button), enabled = !saving, onClick = { chooseRemoteId = draft.remoteId; choosing = true }) { Icon(Icons.Rounded.Edit, contentDescription = null) }
                                    }
                                }
                                if (!stacked) {
                                    ExpressiveSegmentedListItem(
                                        index = index,
                                        count = draft.shortcuts.size,
                                        minHeight = 64.dp,
                                        headlineContent = { Text(label) },
                                        supportingContent = supportingText?.let { text -> { Text(text) } },
                                        leadingContent = { Icon(command?.let { widgetCommandVector(profile, it, snapshot, context) } ?: Icons.Rounded.Edit, null) },
                                        trailingContent = controls
                                    )
                                } else {
                                    ExpressiveSegmentedSurface(index = index, count = draft.shortcuts.size) {
                                        Column {
                                            ListItem(
                                                modifier = Modifier.heightIn(min = 64.dp),
                                                headlineContent = { Text(label) },
                                                supportingContent = supportingText?.let { text -> { Text(text) } },
                                                leadingContent = { Icon(command?.let { widgetCommandVector(profile, it, snapshot, context) } ?: Icons.Rounded.Edit, null) },
                                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
                                            )
                                            Box(
                                                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                                                contentAlignment = Alignment.CenterEnd
                                            ) { controls() }
                                        }
                                    }
                                }
                            }
                        }
                        if (kind != WidgetKind.SINGLE || draft.shortcuts.isEmpty()) item(key = "add_shortcut") {
                            FilledTonalButton(
                                shapes = ButtonDefaults.shapes(),
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                onClick = { chooseRemoteId = if (kind == WidgetKind.PANEL) "" else draft.remoteId; choosing = true }
                            ) {
                                Icon(Icons.Rounded.Add, null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.widget_add_shortcut))
                            }
                        }
                        if (kind == WidgetKind.PANEL) item(key = "arrangement") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ConfigurationHeading(R.string.widget_button_layout)
                                FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val layoutToggleColors = expressiveToggleButtonColors()
                                    ToggleButton(checked = draft.arrangement == WidgetArrangement.GRID,
                                        enabled = !saving,
                                        colors = layoutToggleColors,
                                        onCheckedChange = { change(draft.copy(arrangement = WidgetArrangement.GRID)) },
                                        modifier = Modifier.heightIn(min = 48.dp).semantics {
                                            selected = draft.arrangement == WidgetArrangement.GRID; role = Role.RadioButton
                                        }) { Text(stringResource(R.string.widget_grid)) }
                                    ToggleButton(checked = draft.arrangement == WidgetArrangement.LIST,
                                        enabled = !saving,
                                        colors = layoutToggleColors,
                                        onCheckedChange = { change(draft.copy(arrangement = WidgetArrangement.LIST)) },
                                        modifier = Modifier.heightIn(min = 48.dp).semantics {
                                            selected = draft.arrangement == WidgetArrangement.LIST; role = Role.RadioButton
                                        }) { Text(stringResource(R.string.widget_list)) }
                                }
                            }
                        }
                    }
                    if (wide) TwoPaneLayout(Modifier.fillMaxSize().consumeWindowInsets(padding).imePadding(), primaryFraction = .45f,
                        primary = { LazyColumn(Modifier.fillMaxSize(), state = previewListState) {
                            configurationItems(content.filter { it.key == "preview" })
                        } },
                        secondary = { LazyColumn(Modifier.fillMaxSize(), state = configurationListState) {
                            configurationItems(content.filterNot { it.key == "preview" })
                        } })
                    else LazyColumn(Modifier.fillMaxSize(), state = configurationListState, contentPadding = PaddingValues(16.dp)) { configurationItems(content) }
                }
            }
        }
    }
    if (showActions) {
        WidgetShortcutPicker(choosingRemote, choosing, currentDraft, snapshot, kind, wide, chooseRemoteId,
            change = ::change, onChooseRemote = { chooseRemoteId = it },
            onDismissRemote = { choosingRemote = false }, onDismissShortcut = { choosing = false })
    }
    }
}

@Composable
private fun ConfigurationHeading(@androidx.annotation.StringRes label: Int) {
    SectionHeader(
        text = stringResource(label),
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

private fun LazyListScope.configurationItems(entries: List<RecordedItem>) {
    entries.forEachIndexed { index, entry ->
        val keyStr = entry.key?.toString()
        val nextKeyStr = entries.getOrNull(index + 1)?.key?.toString()
        val isShortcut = keyStr?.startsWith("shortcut:") == true
        val nextIsShortcut = nextKeyStr?.startsWith("shortcut:") == true
        val isHeading = keyStr?.startsWith("heading_") == true
        val bottomPadding = when {
            index == entries.lastIndex -> 0.dp
            keyStr == "error" -> 0.dp
            isShortcut && nextIsShortcut -> 2.dp
            isHeading -> 8.dp
            isShortcut && nextKeyStr == "add_shortcut" -> 12.dp
            else -> 20.dp
        }
        item(entry.key, entry.contentType) {
            val scope = this
            val motion = AppMotion.current
            val itemModifier = if (isShortcut) {
                Modifier.animateItem(
                    fadeInSpec = motion.defaultEffectsSpec(),
                    placementSpec = motion.defaultSpatialSpec(),
                    fadeOutSpec = motion.fastEffectsSpec()
                )
            } else {
                Modifier
            }
            Column(itemModifier.padding(bottom = bottomPadding)) {
                entry.content(scope)
            }
        }
    }
}

@Preview(widthDp = 640, heightDp = 360, showBackground = true)
@Preview(widthDp = 480, heightDp = 320, fontScale = 2f, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WidgetConfigurationLandscapePreview() {
    val label = stringResource(R.string.widget_power)
    val name = stringResource(R.string.widget_category_remote)
    val profile = remember(label, name) {
        RemoteProfile("preview_remote", name, buttons = listOf(
            org.qinyan.rimoat.data.RemoteButton("power", label, iconName = "power", rawPattern = listOf(9000, 4500, 560))))
    }
    var configuration by remember { mutableStateOf(WidgetConfiguration(WidgetKind.PANEL,
        shortcuts = listOf(WidgetShortcut(profile.id, "power")))) }
    val snapshot = WidgetSnapshot(loaded = true, profiles = listOf(profile),
        commands = mapOf(profile.id to WidgetCommands.choices(profile)))
    IrRemoteTheme {
        WidgetConfigurationContent(-1, WidgetKind.PANEL, snapshot, configuration,
            WidgetPreview(DpSize(240.dp, 160.dp), null), false, null,
            onChange = { configuration = it }, onCancel = {}, onSave = {}, onRetry = {}, onAddRemote = {})
    }
}
