package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.glance.*
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.SquareIconButton
import androidx.glance.layout.*
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.ui.components.controlAppearance

@Composable
@androidx.annotation.VisibleForTesting
fun MoreControls(remoteId: String = "", nested: Boolean = false) {
    val controlSurface = if (nested) LocalWidgetSurfaces.current.nestedControl else LocalWidgetSurfaces.current.container
    CircleIconButton(widgetImage(Icons.Rounded.MoreHoriz), LocalContext.current.getString(R.string.widget_more_controls),
        actionStartActivity(remoteWidgetIntent(LocalContext.current, remoteId,
            if (remoteId.isBlank()) "list" else "remote")),
        modifier = GlanceModifier.size(WidgetLayoutSpec.MinimumTouchSize),
        backgroundColor = controlSurface, contentColor = GlanceTheme.colors.onSurface)
}

@Composable
internal fun KeyRow(id: Int, shortcuts: List<WidgetShortcut>, state: WidgetSnapshot, busy: Boolean,
                   modifier: GlanceModifier = GlanceModifier) {
    Row(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalAlignment = Alignment.CenterVertically) {
        shortcuts.forEachIndexed { index, shortcut ->
            if (index > 0) Spacer(GlanceModifier.width(WidgetLayoutSpec.KeyGap))
            ShortcutIcon(id, shortcut, state, busy)
        }
    }
}

private fun shortcutAction(shortcut: WidgetShortcut): Action {
    val minutes = shortcut.timerMinutes
    val params = if (minutes != null) {
        actionParametersOf(
            SendWidgetCommand.remoteKey to shortcut.remoteId,
            SendWidgetCommand.buttonKey to shortcut.buttonId,
            SendWidgetCommand.timerMinutesKey to minutes
        )
    } else {
        actionParametersOf(
            SendWidgetCommand.remoteKey to shortcut.remoteId,
            SendWidgetCommand.buttonKey to shortcut.buttonId
        )
    }
    return actionRunCallback<SendWidgetCommand>(params)
}

@Composable
internal fun ShortcutIcon(id: Int, shortcut: WidgetShortcut, state: WidgetSnapshot, busy: Boolean,
                         primary: Boolean = false, size: androidx.compose.ui.unit.Dp = WidgetLayoutSpec.MinimumTouchSize,
                         nested: Boolean = false) {
    val context = LocalContext.current
    val profile = state.profiles.firstOrNull { it.id == shortcut.remoteId }
    val availableCommands = state.commands[shortcut.remoteId].orEmpty()
    val command = WidgetCommands.resolveCommand(profile, availableCommands, shortcut)
    val enabled = !busy && widgetCommandEnabled(shortcut, profile, state)
    val controlSurface = if (nested) LocalWidgetSurfaces.current.nestedControl else LocalWidgetSurfaces.current.container
    if (command == null || profile == null) {
        SquareIconButton(widgetImage(Icons.Rounded.Edit), LocalContext.current.getString(R.string.widget_reselect_button),
            actionStartActivity(configurationIntent(LocalContext.current, id)),
            modifier = GlanceModifier.size(size),
            backgroundColor = GlanceTheme.colors.errorContainer, contentColor = GlanceTheme.colors.onErrorContainer)
    } else {
        val nowEpochMs = widgetEvaluationNowMillis(state)
        val settings = if (profile.isWidgetDynamicAc) widgetAcSettings(profile, state) else null
        val intent = WidgetCommands.resolveExecutionIntent(shortcut, profile, availableCommands, settings)
        val acAction = widgetAcAction(profile, command)
        val learnedButton = profile.buttons.firstOrNull { it.id == command.id }?.isLearned == true
        val isDynamicTimer = profile.isWidgetDynamicAc && acAction == AcAction.TIMER && !learnedButton
        val appearance = if (profile.isWidgetDynamicAc && acAction != null && !learnedButton && settings != null)
            settings.controlAppearance(acAction, context, nowEpochMs = nowEpochMs) else null
        val timerPresentation = if (isDynamicTimer)
            widgetAcTimerPresentation(profile, state, context, compact = true) else null
        val power = command.isPower(profile)
        val active = if (isDynamicTimer) {
            val recordState = widgetAcTimerRecordState(profile, state)
            val presetMinutes = command.timerMinutes
            recordState.hasKnownActiveTimer && (presetMinutes == null || recordState.recordedDurationMinutes == presetMinutes)
        } else {
            appearance?.active == true
        }
        val failure = LocalWidgetFeedback.current?.takeIf { it.error && it.shortcut == shortcut }
        val stateLabel = if (isDynamicTimer) {
            if (command.timerMinutes != null) {
                timerPresentation?.accessibleDescription
            } else {
                timerPresentation?.accessibleDescription ?: context.getString(R.string.widget_off)
            }
        } else appearance?.state
        val failureDescription = failure?.let {
            if (it.persistenceOnly) it.text.resolve(context)
            else context.getString(R.string.widget_failure_retry, it.text.resolve(context))
        }
        val description = widgetShortcutDescription(context, profile, command.displayLabel(profile, context), stateLabel,
            failureDescription)
        val clickAction = when (intent) {
            is WidgetShortcutIntent.OpenTimerConfig -> actionStartActivity(
                remoteWidgetIntent(context, intent.remoteId, destination = "timer")
            )
            else -> shortcutAction(shortcut)
        }
        WidgetActionIcon(widgetImage(if (failure != null) Icons.Rounded.ErrorOutline else widgetCommandVector(profile, command, state, context)),
            description,
            clickAction, enabled = enabled,
            primary = primary || power, size = size,
            backgroundColor = when { !enabled -> controlSurface; failure != null -> GlanceTheme.colors.errorContainer; primary || power -> GlanceTheme.colors.primary; active -> GlanceTheme.colors.primaryContainer; else -> controlSurface },
            contentColor = when { !enabled -> GlanceTheme.colors.outline; failure != null -> GlanceTheme.colors.onErrorContainer; primary || power -> GlanceTheme.colors.onPrimary; active -> GlanceTheme.colors.onPrimaryContainer; else -> GlanceTheme.colors.onSurface })
    }
}

@Composable
private fun WidgetActionIcon(image: ImageProvider, description: String, onClick: Action, enabled: Boolean,
                             primary: Boolean, size: androidx.compose.ui.unit.Dp,
                             backgroundColor: androidx.glance.unit.ColorProvider,
                             contentColor: androidx.glance.unit.ColorProvider) {
    if (primary) SquareIconButton(image, description, onClick, GlanceModifier.size(size), enabled,
        backgroundColor = backgroundColor, contentColor = contentColor)
    else CircleIconButton(image, description, onClick, GlanceModifier.size(size), enabled,
        backgroundColor = backgroundColor, contentColor = contentColor)
}
