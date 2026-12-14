@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.interaction.MutableInteractionSource
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import org.qinyan.rimoat.ui.components.contentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.TrashViewModel
import java.util.Date
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(viewModel: TrashViewModel, onBack: () -> Unit) {
    val motion = org.qinyan.rimoat.ui.motion.AppMotion.current
    val fadeSpec = motion.slowEffectsSpec<Float>()
    val trash by viewModel.trash.collectAsStateWithLifecycle()
    val error by viewModel.errorMessage.collectAsStateWithLifecycle()
    val displayedError = error?.asString()
    val busy by viewModel.trashBusy.collectAsStateWithLifecycle()
    var deleteEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    var emptying by rememberSaveable { mutableStateOf(false) }
    var selectedEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    val wide = rememberWideLayout()
    val listState = rememberLazyListState()
    val entries = trash.orEmpty()
    val selectedEntry = entries.firstOrNull { it.entryId == selectedEntryId } ?: entries.getOrNull(selectedIndex.coerceAtMost((entries.size - 1).coerceAtLeast(0)))
    LaunchedEffect(entries) { selectedEntryId = selectedEntry?.entryId }
    val active = isLifecycleResumed()
    val snackbar = remember { SnackbarHostState() }
    val date = rememberLocalizedDateTimeFormatter(includeDate = true)
    LaunchedEffect(active) { if (active) viewModel.loadTrash() }
    LaunchedEffect(active, error, displayedError) { if (active && displayedError != null) { snackbar.showSnackbar(displayedError, duration = SnackbarDuration.Long); viewModel.clearError() } }
    val scrollBehavior = rememberContentTopAppBarScrollBehavior(listState, enabled = !wide && entries.isNotEmpty())

    ProvideExpressiveCanvas {
    Scaffold(
        modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
        containerColor = ExpressiveSurface.canvas,
        topBar = {
            ExpressivePageTopBar(
                title = stringResource(R.string.screen_trash),
                wide = wide,
                scrollBehavior = scrollBehavior,
                actions = {
                    TextButton(onClick = { emptying = true }, enabled = !busy && entries.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.trash_action_empty)) }
                },
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.screen_back), onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.screen_back))
                    }
                }
            )
        },
        snackbarHost = { AppSnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
        val list: @Composable () -> Unit = {
        LazyColumn(
            if (wide) Modifier.fillMaxSize() else Modifier.contentWidth().fillMaxHeight(),
            state = listState,
            contentPadding = if (wide) PaddingValues(0.dp) else PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
        ) {
            itemsIndexed(entries, key = { _, entry -> entry.entryId }) { index, entry ->
                val interactionSource = remember { MutableInteractionSource() }
                val isSelected = wide && entry.entryId == selectedEntry?.entryId
                val color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card
                val contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                val supportingColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                ExpressiveSegmentedSurface(
                    index = index,
                    count = entries.size,
                    interactionSource = interactionSource,
                    containerColor = color,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem(fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec())
                ) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val inlineActions = maxWidth >= 360.dp && LocalDensity.current.fontScale < 1.5f
                        val actions: @Composable () -> Unit = {
                            TrashEntryActions(entry.profile.name, !busy,
                                onRestore = { viewModel.restoreDeleted(entry.profile.id, entry.entryId) },
                                onDelete = { deleteEntryId = entry.entryId })
                        }
                        Column {
                            ListItem(
                                modifier = Modifier.heightIn(min = 64.dp).then(
                                    if (wide) {
                                        Modifier.selectable(selected = isSelected, role = Role.Tab, interactionSource = interactionSource, indication = ripple()) {
                                            selectedEntryId = entry.entryId
                                            selectedIndex = entries.indexOf(entry)
                                        }
                                    } else {
                                        Modifier
                                    }
                                ),
                                headlineContent = { Text(entry.profile.name) },
                                supportingContent = { Text(date.format(Date(entry.deletedAt))) },
                                leadingContent = {
                                    CategoryIconBadge(icon = getCategoryIcon(entry.profile), size = 40.dp)
                                },
                                trailingContent = if (!wide && inlineActions) actions else null,
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                    headlineColor = contentColor,
                                    supportingColor = supportingColor
                                )
                            )
                            if (!wide && !inlineActions) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                                    horizontalArrangement = Arrangement.End) { actions() }
                            }
                        }
                    }
                }
            }
        }
        }
        if (wide) TwoPaneLayout(Modifier.fillMaxSize(), primaryFraction = .4f, primaryMaxWidth = 320.dp,
            primary = list, secondary = {
                StateFade(
                    target = selectedEntry,
                    modifier = Modifier.fillMaxSize(),
                    contentKey = { it?.entryId },
                    enterSpec = fadeSpec,
                    exitSpec = fadeSpec
                ) { entry ->
                    if (entry != null) {
                        val detailScroll = rememberScrollState()
                        Column(Modifier.fillMaxSize().verticalScroll(detailScroll)) {
                            Surface(
                                shape = ExpressiveShapeTokens.Card24,
                                color = ExpressiveSurface.card,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Surface(
                                            shape = MaterialTheme.shapes.medium,
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(getCategoryIcon(entry.profile), null)
                                            }
                                        }
                                        Text(entry.profile.name, style = MaterialTheme.typography.headlineSmall)
                                    }
                                    if (entry.profile.brand.isNotBlank()) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Rounded.Label, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(entry.profile.brand, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    if (entry.profile.room.isNotBlank()) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Rounded.MeetingRoom, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(entry.profile.room, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(date.format(Date(entry.deletedAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    val restoreDescription = stringResource(R.string.screen_restore_name, entry.profile.name)
                                    val deleteDescription = stringResource(R.string.screen_delete_name, entry.profile.name)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        FilledTonalButton(
                                            onClick = { viewModel.restoreDeleted(entry.profile.id, entry.entryId) },
                                            enabled = !busy,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier.semantics { contentDescription = restoreDescription }
                                        ) {
                                            Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.trash_action_restore))
                                        }
                                        TextButton(
                                            onClick = { deleteEntryId = entry.entryId },
                                            enabled = !busy,
                                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier.semantics { contentDescription = deleteDescription }
                                        ) {
                                            Icon(Icons.Rounded.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.screen_delete_forever))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }) else list()
        val status = when {
            trash == null -> R.string.screen_loading
            trash.orEmpty().isEmpty() -> R.string.screen_trash_empty
            else -> null
        }
        StateFade(status, Modifier.align(Alignment.Center), enterSpec = fadeSpec, exitSpec = fadeSpec) { message ->
            when (message) {
                R.string.screen_loading -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    ContainedLoadingIndicator()
                    Text(
                        stringResource(message),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
                R.string.screen_trash_empty -> ExpressiveEmptyState(
                    message = stringResource(message),
                    icon = Icons.Rounded.DeleteOutline
                )
            }
        }
        }
    }
    }
    if (active && emptying) MotionAlertDialog(
        onDismissRequest = { if (!busy) emptying = false },
        title = { Text(stringResource(R.string.trash_empty_title)) },
        text = { Text(stringResource(R.string.trash_empty_message), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Button(
                onClick = { viewModel.emptyTrash { emptying = false } },
                enabled = !busy && entries.isNotEmpty(),
                colors = expressiveDestructiveButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(if (busy) R.string.screen_deleting else R.string.trash_action_empty))
            }
        },
        dismissButton = {
            TextButton(
                onClick = { emptying = false },
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.screen_cancel)) }
        }
    )
    if (active) trash?.firstOrNull { it.entryId == deleteEntryId }?.let { entry ->
        MotionAlertDialog(onDismissRequest = { if (!busy) deleteEntryId = null },
            title = { Text(stringResource(R.string.screen_delete_forever_question)) },
            text = { Text(stringResource(R.string.screen_delete_irreversible, entry.profile.name), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                Button(
                    onClick = { viewModel.permanentlyDelete(entry.entryId) { deleteEntryId = null } },
                    enabled = !busy,
                    colors = expressiveDestructiveButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) { Text(if (busy) stringResource(R.string.screen_deleting) else stringResource(R.string.screen_delete_forever)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteEntryId = null },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.screen_cancel)) }
            })
    }
}

@Composable
private fun TrashEntryActions(name: String, enabled: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionIconButton(stringResource(R.string.screen_restore_name, name), onRestore, enabled = enabled) {
            Icon(Icons.Rounded.Restore, stringResource(R.string.screen_restore_name, name))
        }
        ActionIconButton(stringResource(R.string.screen_delete_name, name), onDelete, enabled = enabled) {
            Icon(Icons.Rounded.DeleteForever, stringResource(R.string.screen_delete_name, name),
                tint = if (enabled) MaterialTheme.colorScheme.error else LocalContentColor.current)
        }
    }
}
