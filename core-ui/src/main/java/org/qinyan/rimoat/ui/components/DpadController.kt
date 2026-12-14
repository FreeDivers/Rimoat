package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun DpadController(
    onUp: () -> Unit, onDown: () -> Unit, onLeft: () -> Unit, onRight: () -> Unit, onOk: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 216.dp,
    isLearningMode: Boolean = false,
    onLearn: ((DpadDirection) -> Unit)? = null,
    availableKeys: Set<DpadDirection> = DpadDirection.entries.toSet(),
    onRepeat: ((DpadDirection) -> Unit)? = null,
    onUnavailable: ((DpadDirection) -> Unit)? = null,
    visibleKeys: Set<DpadDirection> = DpadDirection.entries.toSet()
) {
    EnsureSilentInteraction {
    ProvideStandardMotionScheme {
    val innerRingColor = if (ExpressiveSurface.isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    Surface(
        modifier = modifier.size(size.coerceAtLeast(208.dp)).semantics { isTraversalGroup = true },
        shape = CircleShape,
        color = ExpressiveSurface.card
    ) {
        Box(
            Modifier
                .padding(6.dp)
                .fillMaxSize()
                .background(innerRingColor, CircleShape)
                .padding(2.dp),
            contentAlignment = Alignment.Center
        ) {
            listOf(
                Triple(DpadDirection.UP, Alignment.TopCenter, onUp),
                Triple(DpadDirection.DOWN, Alignment.BottomCenter, onDown),
                Triple(DpadDirection.LEFT, androidx.compose.ui.AbsoluteAlignment.CenterLeft, onLeft),
                Triple(DpadDirection.RIGHT, androidx.compose.ui.AbsoluteAlignment.CenterRight, onRight),
                Triple(DpadDirection.OK, Alignment.Center, onOk)
            ).filter { it.first in visibleKeys }.forEach { (direction, alignment, send) ->
                DpadKey(
                    direction = direction,
                    onClick = send,
                    onRepeat = onRepeat?.let { { it(direction) } },
                    enabled = direction in availableKeys || (isLearningMode && onLearn != null),
                    isLearningMode = isLearningMode,
                    onLearn = { onLearn?.invoke(direction) },
                    onUnavailable = onUnavailable?.let { explain -> { explain(direction) } },
                    traversalOrder = when (direction) {
                        DpadDirection.UP -> 0f
                        DpadDirection.LEFT -> 1f
                        DpadDirection.OK -> 2f
                        DpadDirection.RIGHT -> 3f
                        DpadDirection.DOWN -> 4f
                    },
                    modifier = Modifier.align(alignment)
                )
            }
        }
    }
    }
    }
}

@Composable
private fun DpadKey(
    direction: DpadDirection,
    onClick: () -> Unit,
    onRepeat: (() -> Unit)?,
    enabled: Boolean,
    isLearningMode: Boolean,
    onLearn: () -> Unit,
    onUnavailable: (() -> Unit)?,
    traversalOrder: Float,
    modifier: Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressProgress = remoteKeyPressProgress(pressed && enabled)
    val pressShape = rememberInterpolatedShape(
        CircleShape,
        if (direction == DpadDirection.OK) ExpressiveShapeTokens.Tile20 else ExpressiveShapeTokens.KeyPressed40,
        pressProgress
    )
    val controller = rememberRemoteKeyController(
        interactionSource, enabled, isLearningMode,
        onClick = if (isLearningMode) onLearn else onClick,
        onRepeat = onRepeat, onUnavailable = onUnavailable
    )
    val acceptsClick = enabled || onUnavailable != null
    val click = controller.click
    val label = stringResource(direction.labelRes)
    val spokenLabel = if (isLearningMode) stringResource(R.string.control_learn, label) else label
    val unavailableActionLabel = stringResource(R.string.control_unavailable_action, spokenLabel)
    val showReasonLabel = stringResource(R.string.control_show_reason)
    val repeatActionLabel = stringResource(R.string.control_repeat_action, spokenLabel)
    val keyModifier = Modifier.then(controller.hapticModifier).size(if (direction == DpadDirection.OK) 64.dp else 56.dp)
        .remoteKeyPressScale(pressProgress)
        .clearAndSetSemantics {
            role = Role.Button
            if (!enabled && onUnavailable == null) disabled()
            contentDescription = spokenLabel
            traversalIndex = traversalOrder
            if (enabled) onClick(action = controller.semanticsClick)
            if (!enabled && onUnavailable != null) {
                onClick(unavailableActionLabel, controller.diagnose)
                customActions = listOf(CustomAccessibilityAction(showReasonLabel, controller.showReason))
            }
            if (enabled && !isLearningMode && onRepeat != null) {
                customActions = listOf(CustomAccessibilityAction(repeatActionLabel, controller.accessibleRepeat))
            }
        }
    Box(modifier) {
        if (direction == DpadDirection.OK) {
            val okLabel = stringResource(R.string.control_ok)
            val content: @Composable () -> Unit = {
                Text(
                    text = okLabel,
                    style = MaterialTheme.typography.titleMedium.copy(lineHeight = TextUnit.Unspecified),
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 16.sp, stepSize = 1.sp),
                    modifier = Modifier.padding(horizontal = 4.dp).clearAndSetSemantics {}
                )
            }
            if (isLearningMode) OutlinedButton(
                onClick = click, enabled = acceptsClick, modifier = keyModifier,
                shape = pressShape, contentPadding = PaddingValues(0.dp), interactionSource = interactionSource
            ) { content() }
            else Button(
                colors = if (enabled) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                    contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)),
                onClick = click, enabled = acceptsClick, modifier = keyModifier,
                shape = pressShape, contentPadding = PaddingValues(0.dp), interactionSource = interactionSource
            ) { content() }
        } else {
            HoldTooltip(spokenLabel, pressed) {
                val content: @Composable () -> Unit = {
                    Icon(requireNotNull(direction.key.icon), contentDescription = null, modifier = Modifier.size(28.dp))
                }
                if (isLearningMode) OutlinedIconButton(
                    onClick = click, enabled = acceptsClick, modifier = keyModifier,
                    interactionSource = interactionSource, shape = pressShape, content = content
                )
                else IconButton(onClick = click, enabled = acceptsClick, modifier = keyModifier, interactionSource = interactionSource, shape = pressShape,
                    colors = if (enabled) IconButtonDefaults.iconButtonColors() else IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)), content = content)
            }
        }
    }
}
