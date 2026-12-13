@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.ButtonDefaults
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.ScreenRotationCondition
import org.qinyan.rimoat.data.ScreenRotationDirection
import org.qinyan.rimoat.data.ScreenRotationScope
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.isExternalIrActive
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

@Stable
data class ScreenRotationState(
    val isRotated: Boolean,
    val rotationDirection: ScreenRotationDirection,
    val onToggleRotation: () -> Unit
)

val LocalScreenRotationState = compositionLocalOf<ScreenRotationState?> { null }

internal data class RotationTargetReport(
    val isTarget: Boolean = false,
    val key: String = ""
)

internal val LocalScreenRotationTargetReporter = compositionLocalOf<((Any, RotationTargetReport?) -> Unit)?> { null }

/**
 * Self-reporting overload used by [org.qinyan.rimoat.AppNavHost]: screens that support orientation
 * rotation report their active target state through [StandaloneScreenRotationScope] while RESUMED,
 * so the navigation host never inspects screen ViewModels.
 */
@Composable
fun ScreenRotationHost(
    themePreferences: ThemePreferences,
    isExternalIrConnected: Boolean,
    deferPrompt: Boolean = false,
    onPromptVisibilityChanged: (Boolean) -> Unit = {},
    content: @Composable () -> Unit
) {
    val reports = remember { mutableStateMapOf<Any, RotationTargetReport>() }
    val reporter = remember(reports) {
        { token: Any, report: RotationTargetReport? ->
            if (report == null) {
                reports.remove(token)
            } else {
                reports[token] = report
            }
            Unit
        }
    }
    val activeReport = reports.values.lastOrNull { it.isTarget } ?: RotationTargetReport()
    CompositionLocalProvider(LocalScreenRotationTargetReporter provides reporter) {
        ScreenRotationHost(
            themePreferences = themePreferences,
            isTargetRotationScreen = activeReport.isTarget,
            targetScreenKey = activeReport.key,
            isExternalIrConnected = isExternalIrConnected,
            deferPrompt = deferPrompt,
            onPromptVisibilityChanged = onPromptVisibilityChanged,
            content = content
        )
    }
}

@Composable
fun ScreenRotationHost(
    themePreferences: ThemePreferences,
    isTargetRotationScreen: Boolean,
    targetScreenKey: String,
    isExternalIrConnected: Boolean,
    deferPrompt: Boolean = false,
    onPromptVisibilityChanged: (Boolean) -> Unit = {},
    content: @Composable () -> Unit
) {
    val rotationDirection by themePreferences.rotationDirection.collectAsStateWithLifecycle()
    val autoRotateScreen by themePreferences.autoRotateScreen.collectAsStateWithLifecycle()
    val rotationCondition by themePreferences.rotationCondition.collectAsStateWithLifecycle()
    val rotationScope by themePreferences.rotationScope.collectAsStateWithLifecycle()
    val suppressRotationPrompt by themePreferences.suppressRotationPrompt.collectAsStateWithLifecycle()

    var manualRotationOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var promptedSessionKey by rememberSaveable { mutableStateOf("") }
    var orientationApplied by rememberSaveable { mutableStateOf(false) }
    var previousOrientation by rememberSaveable { mutableStateOf<Int?>(null) }

    LaunchedEffect(isTargetRotationScreen) {
        if (!isTargetRotationScreen) {
            manualRotationOverride = null
            promptedSessionKey = ""
        }
    }

    LaunchedEffect(isExternalIrConnected) {
        if (!isExternalIrConnected) {
            promptedSessionKey = ""
        }
    }

    val activeManualOverride = if (isTargetRotationScreen) manualRotationOverride else null
    val inScope = when (rotationScope) {
        ScreenRotationScope.ALL_SCREENS -> true
        ScreenRotationScope.REMOTE_AND_MATCHING -> isTargetRotationScreen
    }
    val conditionMet = when (rotationCondition) {
        ScreenRotationCondition.ALWAYS -> true
        ScreenRotationCondition.EXTERNAL_ONLY -> isExternalIrConnected
    }
    val autoRotateQualified = autoRotateScreen && inScope && conditionMet
    val isScreenRotated = activeManualOverride ?: autoRotateQualified

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    fun applyRotation(act: Activity?, targetOrientation: Int) {
        if (act == null) return
        if (!orientationApplied) {
            previousOrientation = act.requestedOrientation
            orientationApplied = true
        }
        if (act.requestedOrientation != targetOrientation) {
            act.requestedOrientation = targetOrientation
        }
    }

    fun restoreOrientation(act: Activity?) {
        if (act == null || !orientationApplied) return
        val restoreTarget = previousOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        orientationApplied = false
        previousOrientation = null
        if (act.requestedOrientation != restoreTarget) {
            act.requestedOrientation = restoreTarget
        }
    }

    LaunchedEffect(activity, isScreenRotated, rotationDirection) {
        if (isScreenRotated) {
            applyRotation(activity, rotationDirection.activityOrientation)
        } else {
            restoreOrientation(activity)
        }
    }

    DisposableEffect(activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) restoreOrientation(activity)
        }
    }

    var rotationPromptActive by remember { mutableStateOf(false) }
    val currentPromptKey = if (isTargetRotationScreen && isExternalIrConnected) targetScreenKey else ""
    val shouldShowPrompt = isTargetRotationScreen &&
        isExternalIrConnected &&
        !autoRotateScreen &&
        !suppressRotationPrompt &&
        !isScreenRotated &&
        currentPromptKey.isNotEmpty() &&
        promptedSessionKey != currentPromptKey &&
        (!deferPrompt || rotationPromptActive)
    val showPrompt = shouldShowPrompt && isLifecycleResumed()

    LaunchedEffect(showPrompt) {
        rotationPromptActive = showPrompt
        onPromptVisibilityChanged(showPrompt)
    }

    val rotationState = remember(activity, isScreenRotated, rotationDirection, currentPromptKey) {
        ScreenRotationState(
            isRotated = isScreenRotated,
            rotationDirection = rotationDirection,
            onToggleRotation = {
                if (currentPromptKey.isNotEmpty()) {
                    promptedSessionKey = currentPromptKey
                }
                val nextRotated = !isScreenRotated
                manualRotationOverride = nextRotated
                if (nextRotated) {
                    applyRotation(activity, rotationDirection.activityOrientation)
                } else {
                    restoreOrientation(activity)
                }
            }
        )
    }

    CompositionLocalProvider(LocalScreenRotationState provides rotationState) {
        content()
        if (showPrompt) {
            key(currentPromptKey) {
                ScreenRotationPromptDialog(
                    rotationDirection = rotationDirection,
                    onConfirmRotate = { rememberChoice ->
                        if (rememberChoice) {
                            themePreferences.setAutoRotateScreen(true)
                        }
                        promptedSessionKey = currentPromptKey
                        manualRotationOverride = true
                        applyRotation(activity, rotationDirection.activityOrientation)
                    },
                    onDismissPrompt = { rememberChoice ->
                        if (rememberChoice) {
                            themePreferences.setSuppressRotationPrompt(true)
                        }
                        promptedSessionKey = currentPromptKey
                    }
                )
            }
        }
    }
}

/**
 * Ensures standalone screen compositions (e.g. in unit/Roborazzi tests without MainActivity)
 * still provide [LocalScreenRotationState] and external IR rotation prompts.
 */
@Composable
fun StandaloneScreenRotationScope(
    isTargetRotationScreen: Boolean,
    targetScreenKey: String,
    transmitterManager: IrTransmitterManager? = null,
    learnerManager: IrLearnerManager? = null,
    content: @Composable () -> Unit
) {
    val reporter = LocalScreenRotationTargetReporter.current
    if (reporter != null) {
        val token = remember { Any() }
        val resumed = isLifecycleResumed()
        DisposableEffect(reporter, token, resumed, isTargetRotationScreen, targetScreenKey) {
            if (resumed && isTargetRotationScreen) {
                reporter(token, RotationTargetReport(isTarget = true, key = targetScreenKey))
            } else {
                reporter(token, null)
            }
            onDispose { reporter(token, null) }
        }
        content()
        return
    }
    if (LocalScreenRotationState.current != null) {
        content()
        return
    }
    val context = LocalContext.current
    val themePreferences = remember(context) {
        (context.applicationContext as? IrRemoteApplication)?.themePreferences
            ?: ThemePreferences(context)
    }
    val fallbackTypeFlow = remember { MutableStateFlow(TransmitterType.NONE) }
    val fallbackBoolFlow = remember { MutableStateFlow(false) }
    val fallbackLearnerTypeFlow = remember { MutableStateFlow(LearnerType.NONE) }

    val transmitterType by (transmitterManager?.transmitterType ?: fallbackTypeFlow).collectAsStateWithLifecycle()
    val isTransmitterReady by (transmitterManager?.isReady ?: fallbackBoolFlow).collectAsStateWithLifecycle()
    val isTransmitterMock by (transmitterManager?.forceMockMode ?: fallbackBoolFlow).collectAsStateWithLifecycle()

    val learnerType by (learnerManager?.learnerType ?: fallbackLearnerTypeFlow).collectAsStateWithLifecycle()
    val isLearnerAvailable by (learnerManager?.isAvailable ?: fallbackBoolFlow).collectAsStateWithLifecycle()
    val isLearnerMock by (learnerManager?.forceMockMode ?: fallbackBoolFlow).collectAsStateWithLifecycle()

    val isExternalConnected = isExternalIrActive(
        transmitterType = transmitterType,
        isTransmitterReady = isTransmitterReady,
        isTransmitterForceMock = isTransmitterMock,
        learnerType = learnerType,
        isLearnerAvailable = isLearnerAvailable,
        isLearnerForceMock = isLearnerMock
    )

    ScreenRotationHost(
        themePreferences = themePreferences,
        isTargetRotationScreen = isTargetRotationScreen,
        targetScreenKey = targetScreenKey,
        isExternalIrConnected = isExternalConnected,
        content = content
    )
}

@Composable
fun ScreenRotationIconButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val rotationState = LocalScreenRotationState.current ?: return
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val isRotated = rotationState.isRotated
    val label = stringResource(
        if (isRotated) R.string.screen_restore_orientation else R.string.screen_rotate_screen
    )
    val stateLabel = stringResource(if (isRotated) R.string.control_toggle_on else R.string.control_toggle_off)
    ActionTooltip(label) {
        FilledTonalIconToggleButton(
            checked = isRotated,
            onCheckedChange = {
                HapticHelper.performSelection(haptic, context)
                rotationState.onToggleRotation()
            },
            modifier = modifier.semantics { stateDescription = stateLabel },
            enabled = enabled,
            shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Icon(ScreenRotationIcon, contentDescription = label)
        }
    }
}


internal fun ScreenRotationDirection.labelRes(): Int = when (this) {
    ScreenRotationDirection.REVERSE_PORTRAIT -> R.string.rotation_direction_reverse_portrait
    ScreenRotationDirection.SENSOR_PORTRAIT -> R.string.rotation_direction_sensor_portrait
    ScreenRotationDirection.LANDSCAPE -> R.string.rotation_direction_landscape
    ScreenRotationDirection.REVERSE_LANDSCAPE -> R.string.rotation_direction_reverse_landscape
}

@Composable
internal fun ScreenRotationMenuItem(
    onDismiss: () -> Unit,
    index: Int = 1,
    count: Int = 2
) {
    val rotation = LocalScreenRotationState.current ?: return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val value = stringResource(if (!rotation.isRotated) R.string.control_auto else rotation.rotationDirection.labelRes())
    ExpressiveMenuItem(
        onClick = {
            onDismiss()
            HapticHelper.performSelection(haptic, context)
            rotation.onToggleRotation()
        },
        text = { Text(stringResource(R.string.control_rotation_state, value)) },
        leadingIcon = { Icon(ScreenRotationIcon, contentDescription = null) },
        index = index,
        count = count
    )
}

@Composable
fun ScreenRotationPromptDialog(
    rotationDirection: ScreenRotationDirection = ScreenRotationDirection.REVERSE_PORTRAIT,
    onConfirmRotate: (rememberChoice: Boolean) -> Unit,
    onDismissPrompt: (rememberChoice: Boolean) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var rememberChoice by rememberSaveable { mutableStateOf(false) }
    val directionLabel = stringResource(rotationDirection.labelRes())

    MotionAlertDialog(
        onDismissRequest = { onDismissPrompt(false) },
        icon = { Icon(ScreenRotationIcon, contentDescription = null) },
        title = {
            SilenceWindowClickSounds()
            Text(
                text = stringResource(R.string.rotation_prompt_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.rotation_prompt_message, directionLabel),
                    style = MaterialTheme.typography.bodyMedium
                )
                ExpressiveCheckboxRow(
                    title = stringResource(R.string.rotation_prompt_remember),
                    checked = rememberChoice,
                    onCheckedChange = { rememberChoice = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    HapticHelper.performRemoteClick(haptic, context)
                    onConfirmRotate(rememberChoice)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.rotation_prompt_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    HapticHelper.performSelection(haptic, context)
                    onDismissPrompt(rememberChoice)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.rotation_prompt_cancel))
            }
        }
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal val ScreenRotationIcon: ImageVector by lazy {
    buildPhoneRotationIcon(name = "ScreenRotation", phoneAngle = -45f)
}

internal val AutoRotateScreenIcon: ImageVector by lazy {
    buildPhoneRotationIcon(name = "AutoRotateScreen", phoneAngle = 0f)
}

private fun buildPhoneRotationIcon(name: String, phoneAngle: Float): ImageVector {
    val fillBrush = SolidColor(Color.Black)
    return ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        group(rotate = phoneAngle, pivotX = 12f, pivotY = 12f) {
            path(
                fill = fillBrush,
                pathFillType = PathFillType.EvenOdd
            ) {
                addRoundedRect(left = 8.2f, top = 5.7f, right = 15.8f, bottom = 18.3f, radius = 1.6f)
                addRoundedRect(left = 9.9f, top = 7.5f, right = 14.1f, bottom = 16.5f, radius = 0.5f)
            }
        }
        path(
            stroke = fillBrush,
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(14.46f, 2.82f)
            arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.85f, 8.55f)
        }
        path(fill = fillBrush) {
            moveTo(21.35f, 10.65f)
            lineTo(18.45f, 8.35f)
            lineTo(22.25f, 7.25f)
            close()
        }
        path(
            stroke = fillBrush,
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9.54f, 21.18f)
            arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 3.15f, 15.45f)
        }
        path(fill = fillBrush) {
            moveTo(2.65f, 13.35f)
            lineTo(5.55f, 15.65f)
            lineTo(1.75f, 16.75f)
            close()
        }
    }.build()
}

private fun PathBuilder.addRoundedRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float
) {
    moveTo(left + radius, top)
    lineTo(right - radius, top)
    quadTo(right, top, right, top + radius)
    lineTo(right, bottom - radius)
    quadTo(right, bottom, right - radius, bottom)
    lineTo(left + radius, bottom)
    quadTo(left, bottom, left, bottom - radius)
    lineTo(left, top + radius)
    quadTo(left, top, left + radius, top)
    close()
}
