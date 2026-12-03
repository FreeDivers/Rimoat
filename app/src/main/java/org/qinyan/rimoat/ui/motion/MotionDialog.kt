package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.components.LocalExpressiveDialogSurface

/** Let Android animate only window exit; entry runs in Compose from frame zero to avoid host flicker. */
@Composable
private fun DialogWindowMotion() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        if (window != null && window.attributes.windowAnimations != R.style.RimoatDialogAnimation) {
            window.setWindowAnimations(R.style.RimoatDialogAnimation)
        }
    }
}

@Composable
private fun Modifier.dialogMotion(animateSize: Boolean): Modifier {
    val motion = AppMotion.current
    val inspectionMode = LocalInspectionMode.current
    val transitionState = remember {
        MutableTransitionState(inspectionMode).apply { targetState = true }
    }
    val transition = rememberTransition(transitionState, label = "DialogEnter")
    val scale by transition.animateFloat(
        transitionSpec = { AppMotion.dialogEnterSpatialSpec() },
        label = "DialogEnterScale"
    ) { entered -> if (entered) 1f else 0.94f }
    val alpha by transition.animateFloat(
        transitionSpec = { motion.defaultEffectsSpec() },
        label = "DialogEnterAlpha"
    ) { entered -> if (entered) 1f else 0f }
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        }
        .then(if (animateSize) Modifier.animateLayoutChange() else Modifier)
}

@Composable
internal fun MotionAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    properties: DialogProperties = DialogProperties(),
    animateSize: Boolean = true,
    stableWindowHeight: Dp = Dp.Unspecified,
    icon: (@Composable () -> Unit)? = null
) {
    val centeredContent = if (stableWindowHeight == Dp.Unspecified) Modifier else {
        Modifier.centerDialogContent(stableWindowHeight, onDismissRequest.takeIf { properties.dismissOnClickOutside })
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            DialogWindowMotion()
            SoundEffectOnInteraction(enabled = false, content = confirmButton)
        },
        modifier = modifier.dialogMotion(animateSize).then(centeredContent),
        dismissButton = dismissButton?.let { content ->
            { SoundEffectOnInteraction(enabled = false, content = content) }
        },
        icon = icon?.let { content ->
            { SoundEffectOnInteraction(enabled = false, content = content) }
        },
        title = title?.let { content ->
            { SoundEffectOnInteraction(enabled = false, content = content) }
        },
        text = text?.let { content ->
            {
                CompositionLocalProvider(LocalExpressiveDialogSurface provides true) {
                    SoundEffectOnInteraction(enabled = false, content = content)
                }
            }
        },
        containerColor = containerColor,
        properties = properties
    )
}

/** Center the surface while keeping the window bounds stable during content animation. */
@Composable
private fun Modifier.centerDialogContent(height: Dp, onOutsideClick: (() -> Unit)?): Modifier {
    var surfaceHeight by remember { mutableIntStateOf(0) }
    val dismiss by rememberUpdatedState(onOutsideClick)
    return height(height)
        .pointerInput(Unit) {
            awaitEachGesture {
                fun isOutsideSurface(y: Float): Boolean {
                    val top = Alignment.CenterVertically.align(surfaceHeight, size.height)
                    return surfaceHeight > 0 && (y < top || y >= top + surfaceHeight)
                }
                val down = awaitFirstDown(requireUnconsumed = false)
                if (dismiss != null && isOutsideSurface(down.position.y)) {
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && isOutsideSurface(up.position.y)) {
                        up.consume()
                        dismiss?.invoke()
                    }
                }
            }
        }
        .wrapContentHeight(Alignment.CenterVertically)
        .onSizeChanged { surfaceHeight = it.height }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MotionBasicAlertDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
    animateSize: Boolean = true,
    content: @Composable () -> Unit
) {
    BasicAlertDialog(onDismissRequest, modifier.dialogMotion(animateSize), properties) {
        DialogWindowMotion()
        CompositionLocalProvider(LocalExpressiveDialogSurface provides true) {
            SoundEffectOnInteraction(enabled = false, content = content)
        }
    }
}
