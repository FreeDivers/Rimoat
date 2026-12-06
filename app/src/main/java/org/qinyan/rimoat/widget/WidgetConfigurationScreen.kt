package org.qinyan.rimoat.widget

import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.UiTextStateSaver
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.toAppError
import androidx.compose.ui.res.stringResource
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.compose
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.recordItems
import org.qinyan.rimoat.ui.components.RecordedItem
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun WidgetConfigurationScreen(app: IrRemoteApplication, widgetId: Int, kind: WidgetKind,
                                      onCancel: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val snapshot by app.widgets.state.collectAsStateWithLifecycle()
    // Serialize only for state saving, not on every selection or reordering click.
    var draft by rememberSaveable(stateSaver = Saver<WidgetConfiguration?, String>(
        save = { it?.let { value -> Json.encodeToString(value) }.orEmpty() },
        restore = { it.takeIf(String::isNotBlank)?.let { value -> Json.decodeFromString<WidgetConfiguration>(value) } }
    )) { mutableStateOf<WidgetConfiguration?>(null) }
    fun change(value: WidgetConfiguration) { draft = value }
    var error by rememberSaveable(stateSaver = UiTextStateSaver) { mutableStateOf<UiText?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(widgetId) {
        app.widgets.awaitReady()
        if (draft == null) change(app.widgets.store.configurations.value[widgetId] ?: WidgetConfiguration(kind))
    }
    val currentDraft = draft
    val previewDraft = if (snapshot.loaded && snapshot.profiles.isNotEmpty()) currentDraft else null
    val preview = rememberConfigurationPreview(widgetId, previewDraft, snapshot)
    WidgetConfigurationContent(widgetId, kind, snapshot, currentDraft, preview, saving, error,
        onChange = ::change, onCancel = onCancel,
        onRetry = { scope.launch { app.widgets.retry() } },
        onAddRemote = { app.startActivity(remoteWidgetIntent(app, destination = "add").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
        onSave = {
            if (!saving && currentDraft != null) {
                saving = true; error = null
                scope.launch {
                    try {
                        currentDraft.validate()
                        if (currentDraft.shortcuts.isEmpty()) {
                            throw UiTextException(UiText.Resource(R.string.widget_select_shortcut))
                        }
                        currentDraft.shortcuts.forEach { shortcut ->
                            if (app.widgets.state.value.commands[shortcut.remoteId].orEmpty().none { it.id == shortcut.buttonId }) {
                                throw UiTextException(UiText.Resource(R.string.widget_selected_button_changed))
                            }
                        }
                        app.widgets.save(widgetId, currentDraft)
                        onSaved()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.toAppError(R.string.widget_save_failed).message }
                    finally { saving = false }
                }
            }
        })
}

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
internal fun WidgetConfigurationContent(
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
        TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes(), enabled = !saving) {
            Text(stringResource(R.string.widget_cancel))
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onSave, shapes = ButtonDefaults.shapes(),
            enabled = !saving && currentDraft?.shortcuts?.isNotEmpty() == true,
            modifier = (if (wide) Modifier else Modifier.weight(1f)).heightIn(min = 48.dp)) {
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
                Surface(
                    color = ExpressiveSurface.card,
                    shape = RoundedCornerShape(
                        topStart = ExpressiveShapeTokens.LargeContainerRadius,
                        topEnd = ExpressiveShapeTokens.LargeContainerRadius
                    )
                ) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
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
                        LoadingIndicator(modifier = Modifier.size(48.dp))
                    }
                }
                WidgetConfigurationPageState.ERROR -> {
                    WidgetConfigurationStatusPage(
                        icon = Icons.Rounded.ErrorOutline,
                        iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                        iconTint = MaterialTheme.colorScheme.onErrorContainer,
                        title = snapshot.error?.asString() ?: stringResource(R.string.widget_config_read_failed),
                        actionLabel = stringResource(R.string.widget_reload),
                        onAction = onRetry,
                        isError = true
                    )
                }
                WidgetConfigurationPageState.EMPTY -> {
                    WidgetConfigurationStatusPage(
                        icon = Icons.Rounded.DevicesOther,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                        title = stringResource(R.string.widget_no_remotes),
                        actionLabel = stringResource(R.string.widget_add_remote),
                        onAction = onAddRemote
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
                                val interaction = remember { MutableInteractionSource() }
                                ExpressiveSegmentedSurface(index = 0, count = 1, interactionSource = interaction) {
                                    ListItem(headlineContent = { Text(profile?.name ?: stringResource(R.string.widget_select_remote)) },
                                        supportingContent = profile?.room?.takeIf(String::isNotBlank)?.let { { Text(it) } },
                                        leadingContent = { Icon(profile?.let { org.qinyan.rimoat.ui.components.getCategoryIcon(it) } ?: Icons.Rounded.SettingsRemote, null) },
                                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                        modifier = Modifier.clickable(interactionSource = interaction, indication = ripple(),
                                            enabled = !saving, role = Role.Button, onClickLabel = selectLabel) { choosingRemote = true })
                                }
                            }
                        }
                        item(key = "heading_shortcuts") { ConfigurationHeading(R.string.widget_shortcuts) }
                        items(draft.shortcuts, key = { "shortcut:${it.remoteId}:${it.buttonId}" }) { shortcut ->
                            val index = draft.shortcuts.indexOf(shortcut)
                            val profile = snapshot.profiles.firstOrNull { it.id == shortcut.remoteId }
                            val command = snapshot.commands[shortcut.remoteId].orEmpty().firstOrNull { it.id == shortcut.buttonId }
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val textMeasurer = rememberTextMeasurer()
                                val localeTags = LocalConfiguration.current.locales.toLanguageTags()
                                val removedLabel = stringResource(R.string.widget_button_removed)
                                val label = remember(command, profile, context, localeTags, removedLabel) {
                                    command?.displayLabel(profile, context) ?: removedLabel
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
                                ExpressiveSegmentedSurface(index = index, count = draft.shortcuts.size) {
                                    Column {
                                        ListItem(
                                            headlineContent = { Text(label) },
                                            supportingContent = if (kind == WidgetKind.PANEL) ({ Text(profile?.name.orEmpty()) }) else null,
                                            leadingContent = { Icon(command?.let { widgetCommandVector(profile, it, snapshot, context) } ?: Icons.Rounded.Edit, null) },
                                            trailingContent = if (stacked) null else controls,
                                            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
                                        )
                                        if (stacked) Box(
                                            Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                                            contentAlignment = Alignment.CenterEnd
                                        ) { controls() }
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WidgetConfigurationStatusPage(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconContainerColor: androidx.compose.ui.graphics.Color,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    isError: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = iconContainerColor,
            modifier = Modifier.size(88.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = iconTint
                )
            }
        }
        Spacer(modifier = Modifier.height(Spacing.large))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = if (isError) {
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            } else {
                Modifier
            }
        )
        Spacer(modifier = Modifier.height(Spacing.large))
        Button(
            onClick = onAction,
            modifier = Modifier.heightIn(min = 48.dp),
            shapes = ButtonDefaults.shapes()
        ) {
            Text(actionLabel, textAlign = TextAlign.Center)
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

/**
 * Responsive Glance renders layout buckets, then the Launcher measures that
 * RemoteViews tree using the actual allocation. Keep those two sizes separate so the editor
 * preview uses the app's canonical canvas when launcher allocations
 * include space outside the widget's content view.
 */
internal data class WidgetPreview(
    val displaySize: DpSize,
    val views: android.widget.RemoteViews?,
    val failed: Boolean = false,
    val onRetry: () -> Unit = {}
)

private val previewExecutor by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

@OptIn(androidx.glance.ExperimentalGlanceApi::class)
@Composable
private fun rememberConfigurationPreview(widgetId: Int, configuration: WidgetConfiguration?, snapshot: WidgetSnapshot): WidgetPreview {
    val sourceContext = LocalContext.current
    val device = LocalConfiguration.current
    val context = remember(sourceContext, android.content.res.Configuration(device)) {
        WidgetPreviewComposer.previewContext(sourceContext)
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WidgetPreviewComposer.cleanStaleLayouts(context) }
    }
    val availableSize = remember(widgetId, device.orientation, device.densityDpi) {
        widgetPreviewSize(context, widgetId, device.orientation)
    }
    val selected = remember(configuration, snapshot) { configuration?.let { value ->
        val ids = (value.shortcuts.map { it.remoteId } + value.remoteId).filter(String::isNotBlank).toSet()
        snapshot.copy(
            profiles = if (ids.isEmpty()) snapshot.profiles.take(1) else snapshot.profiles.filter { it.id in ids },
            configurations = mapOf(-1 to value),
            commands = snapshot.commands.filterKeys { it in ids },
            records = snapshot.records.filterKeys { it in ids }
        )
    } }
    val previewKey = remember(configuration, selected, availableSize, device.uiMode, device.fontScale,
        device.densityDpi, device.locales.toLanguageTags()) {
        configurationPreviewKey(configuration, selected, availableSize, device)
    }
    var views by remember { mutableStateOf(WidgetPreviewComposer.cached(previewKey)) }
    var failed by remember { mutableStateOf(false) }
    var retryToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(previewKey, retryToken) {
        if (configuration == null || selected == null) return@LaunchedEffect
        failed = false
        views = WidgetPreviewComposer.cached(previewKey)
        if (views != null) return@LaunchedEffect
        val started = android.os.SystemClock.elapsedRealtime()
        // The composition itself runs in an application-lifetime scope; leaving this page or
        // changing the draft only stops waiting for it, never interrupts Glance mid-write.
        val deferred = WidgetPreviewComposer.request(previewKey) {
            composeConfigurationPreview(context, configuration, selected, availableSize)
        }
        try {
            views = kotlinx.coroutines.withTimeout(PREVIEW_TIMEOUT_MS) { deferred.await() }
            android.util.Log.d("RimoatWidget", "Preview composed in " +
                "${android.os.SystemClock.elapsedRealtime() - started}ms at $availableSize")
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            android.util.Log.e("RimoatWidget", "Configuration preview timed out after ${PREVIEW_TIMEOUT_MS}ms", e)
            failed = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.e("RimoatWidget", "Configuration preview failed", e)
            failed = true
        }
    }
    val onRetry: () -> Unit = remember(previewKey) {
        {
            WidgetPreviewComposer.clearInFlight(previewKey)
            retryToken += 1
        }
    }
    return WidgetPreview(availableSize, views, failed, onRetry)
}

private const val PREVIEW_TIMEOUT_MS = 10_000L

/** Encode versions and display inputs without reducing content to a collision-prone hash. */
internal fun configurationPreviewKey(
    configuration: WidgetConfiguration?, snapshot: WidgetSnapshot?, size: DpSize,
    device: android.content.res.Configuration
): String = Json.encodeToString(listOf(
    size.width.value.toString(), size.height.value.toString(), device.uiMode.toString(),
    device.fontScale.toString(), device.densityDpi.toString(), device.locales.toLanguageTags(),
    Json.encodeToString(configuration),
    Json.encodeToString(snapshot?.profiles?.map { listOf(it.id, it.updatedAt.toString()) }),
    Json.encodeToString(snapshot?.commands?.mapValues { (_, commands) -> commands.map { it.id } }),
    // Receipts have a timestamp rather than a revision counter. Include their small state
    // payload as well so two operations in the same millisecond cannot share a stale preview.
    Json.encodeToString(snapshot?.records),
    snapshot?.loaded.toString(), snapshot?.simulated.toString(), snapshot?.dynamicColor.toString(),
    snapshot?.colorMode.toString(), snapshot?.fontScale.toString(), snapshot?.isRtl.toString(),
    snapshot?.localeTags.orEmpty(), snapshot?.sending.toString(), (snapshot?.error != null).toString()
))

@Suppress("DEPRECATION")
internal fun widgetPreviewSize(context: android.content.Context, id: Int, orientation: Int): DpSize {
    val manager = AppWidgetManager.getInstance(context)
    val options = manager.getAppWidgetOptions(id)
    val info = manager.getAppWidgetInfo(id)
    val portrait = orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    // Provider dimensions are resolved pixels; options are already dp. Before the
    // launcher supplies options, use the provider's requested initial dimensions.
    val density = context.resources.displayMetrics.density
    val minSize = info?.let { DpSize((it.minWidth / density).dp, (it.minHeight / density).dp) }
    val defaultWidth = (minSize?.width?.value ?: 160f).coerceAtLeast(128f)
    val defaultHeight = (minSize?.height?.value ?: 144f).coerceAtLeast(64f)
    val width = options.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
        .takeIf { it > 0 }?.toFloat() ?: defaultWidth
    val height = options.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
        .takeIf { it > 0 }?.toFloat() ?: defaultHeight
    val sizes = if (android.os.Build.VERSION.SDK_INT >= 31)
        options.getParcelableArrayList<android.util.SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty() else emptyList()
    val optionsSize = sizes.filter { it.width > 0 && it.height > 0 }.minByOrNull {
        kotlin.math.abs(it.width - width) + kotlin.math.abs(it.height - height)
    }?.let { DpSize(it.width.dp, it.height.dp) } ?: DpSize(width.dp, height.dp)
    return previewCanvasSize(optionsSize)
}

private enum class PreviewDisplayState { LOADING, READY, UNAVAILABLE }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConfigurationPreview(widgetId: Int, preview: WidgetPreview, kind: WidgetKind = WidgetKind.PANEL) {
    val context = LocalContext.current
    var retryAttempt by remember(widgetId) { mutableIntStateOf(0) }
    val providerInfo = remember(context, widgetId, retryAttempt) {
        AppWidgetManager.getInstance(context).getAppWidgetInfo(widgetId)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        SectionHeader(
            text = stringResource(R.string.widget_preview),
            modifier = Modifier.align(Alignment.Start).padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = if (ExpressiveSurface.isDark) {
                MaterialTheme.colorScheme.surfaceContainerLowest
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                val scale = (maxWidth / preview.displaySize.width).coerceAtMost(1f)
                val unavailable = preview.failed || providerInfo == null
                val displayState = when {
                    preview.views != null && !preview.failed && providerInfo != null -> PreviewDisplayState.READY
                    unavailable -> PreviewDisplayState.UNAVAILABLE
                    else -> PreviewDisplayState.LOADING
                }
                StateSwap(displayState, modifier = Modifier.fillMaxWidth()) { state ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when (state) {
                            PreviewDisplayState.READY -> {
                                val views = preview.views
                                if (views != null && providerInfo != null) {
                                    Box(
                                        Modifier.size(preview.displaySize.width * scale, preview.displaySize.height * scale),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AndroidView(factory = { createConfigurationPreviewHost(it, widgetId, providerInfo) },
                                            modifier = Modifier.requiredSize(preview.displaySize.width, preview.displaySize.height).graphicsLayer {
                                                scaleX = scale; scaleY = scale
                                            }, update = { host ->
                                                if (host.tag !== views) {
                                                    host.tag = views
                                                    host.updateAppWidget(views)
                                                }
                                            })
                                    }
                                }
                            }
                            PreviewDisplayState.UNAVAILABLE -> {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(painterResource(when (kind) {
                                        WidgetKind.SINGLE -> R.drawable.widget_preview_single
                                        WidgetKind.PANEL -> R.drawable.widget_preview_panel
                                        WidgetKind.STATUS -> R.drawable.widget_preview_status
                                    }), contentDescription = null,
                                        modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().height(144.dp))
                                    Text(
                                        stringResource(R.string.widget_preview_unavailable),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                    TextButton(
                                        onClick = { retryAttempt++; preview.onRetry() },
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.screen_retry))
                                    }
                                }
                            }
                            PreviewDisplayState.LOADING -> {
                                Box(
                                    Modifier.size(preview.displaySize.width * scale, preview.displaySize.height * scale),
                                    contentAlignment = Alignment.Center
                                ) {
                                    LoadingIndicator(Modifier.size(40.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun createConfigurationPreviewHost(
    context: android.content.Context,
    widgetId: Int,
    providerInfo: android.appwidget.AppWidgetProviderInfo,
    executor: java.util.concurrent.Executor = previewExecutor
): android.appwidget.AppWidgetHostView = object : android.appwidget.AppWidgetHostView(
    WidgetPreviewComposer.previewContext(context)
) {
    init {
        viewTreeObserver.addOnScrollChangedListener { makePreviewOnly(this) }
        viewTreeObserver.addOnPreDrawListener {
            makePreviewOnly(this)
            true
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        makePreviewOnly(this)
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        // Collection rows can be rebound without laying out the host again.
        makePreviewOnly(this)
        super.dispatchDraw(canvas)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        makePreviewOnly(this)
        if (event.actionMasked != android.view.MotionEvent.ACTION_UP) return super.dispatchTouchEvent(event)
        val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
        return try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
    }

    // Allow preview lists to scroll without launching activities or sending commands.
    private fun makePreviewOnly(view: android.view.View) {
        if (view is android.widget.AdapterView<*>) {
            view.onItemClickListener = null
            view.onItemLongClickListener = null
        } else {
            if (view.hasOnClickListeners()) view.setOnClickListener(null)
            if (view.isClickable) view.isClickable = false
        }
        if (view.isLongClickable) {
            view.setOnLongClickListener(null)
            view.isLongClickable = false
        }
        if (view.isSoundEffectsEnabled) view.isSoundEffectsEnabled = false
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) makePreviewOnly(view.getChildAt(index))
        }
    }
}.apply {
    setAppWidget(widgetId, providerInfo)
    setPadding(0, 0, 0, 0)
    if (android.os.Build.VERSION.SDK_INT >= 26) setExecutor(executor)
    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
}

@OptIn(androidx.glance.ExperimentalGlanceApi::class, androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi::class)
internal suspend fun composeConfigurationPreview(
    context: android.content.Context,
    configuration: WidgetConfiguration,
    snapshot: WidgetSnapshot,
    availableSize: DpSize
): android.widget.RemoteViews {
    // Compose the same Glance content without starting a widget session. Sessions run a
    // WorkManager-style worker and write layout bookkeeping to a DataStore; a preview that is
    // closed or recomposed while that write is in flight can leave the store busy, and every
    // later preview then waits forever. GlanceRemoteViews renders the identical composables
    // (LocalSize = the canvas below) into one RemoteViews with no persistent state.
    val content: @androidx.compose.runtime.Composable () -> Unit = {
        WidgetColorTheme(snapshot) {
            RemoteWidgetContent(configuration.kind, -1,
                snapshot.copy(configurations = mapOf(-1 to configuration)), null)
        }
    }
    val options = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, availableSize.width.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, availableSize.width.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, availableSize.height.value.toInt())
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, availableSize.height.value.toInt())
    }
    return androidx.glance.appwidget.GlanceRemoteViews().compose(
        context = context,
        size = availableSize,
        appWidgetOptions = options,
        content = content
    ).remoteViews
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
