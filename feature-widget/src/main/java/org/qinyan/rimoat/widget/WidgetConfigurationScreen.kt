package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.UiTextStateSaver
import org.qinyan.rimoat.i18n.toAppError
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
@androidx.annotation.VisibleForTesting
fun WidgetConfigurationScreen(widgets: WidgetRuntime, widgetId: Int, kind: WidgetKind,
                                      onCancel: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val snapshot by widgets.state.collectAsStateWithLifecycle()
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
        widgets.awaitReady()
        widgets.refreshEvaluationTime()
        if (draft == null) {
            val existing = widgets.store.configurations.value[widgetId]
            if (existing != null) {
                change(existing)
            } else {
                val currentSnapshot = widgets.state.value
                val validIds = currentSnapshot.profiles.mapTo(HashSet()) { it.id }
                val suggested = widgets.store.suggestedInitialConfiguration(kind, validIds)?.let { template ->
                    val resolvedShortcuts = template.shortcuts.filter { shortcut ->
                        val profile = currentSnapshot.profiles.firstOrNull { it.id == shortcut.remoteId }
                        WidgetCommands.resolveCommand(
                            profile = profile,
                            choices = currentSnapshot.commands[shortcut.remoteId].orEmpty(),
                            shortcut = shortcut
                        ) != null
                    }
                    if (resolvedShortcuts.isNotEmpty()) template.copy(shortcuts = resolvedShortcuts) else null
                }
                change(suggested ?: WidgetConfiguration(kind))
            }
        }
    }
    val currentDraft = draft
    val previewDraft = if (snapshot.loaded && snapshot.profiles.isNotEmpty()) currentDraft else null
    val preview = rememberConfigurationPreview(widgetId, previewDraft, snapshot)
    WidgetConfigurationContent(widgetId, kind, snapshot, currentDraft, preview, saving, error,
        onChange = ::change, onCancel = onCancel,
        onRetry = { scope.launch { widgets.retry() } },
        onAddRemote = { context.applicationContext.startActivity(remoteWidgetIntent(context, destination = "add").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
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
                            val latest = widgets.state.value
                            val profile = latest.profiles.firstOrNull { it.id == shortcut.remoteId }
                            val resolved = WidgetCommands.resolveCommand(
                                profile = profile,
                                choices = latest.commands[shortcut.remoteId].orEmpty(),
                                shortcut = shortcut
                            )
                            if (resolved == null) {
                                throw UiTextException(UiText.Resource(R.string.widget_selected_button_changed))
                            }
                        }
                        widgets.save(widgetId, currentDraft)
                        onSaved()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.toAppError(R.string.widget_save_failed).message }
                    finally { saving = false }
                }
            }
        })
}
