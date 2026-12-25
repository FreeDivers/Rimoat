package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import org.qinyan.rimoat.design.R
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

@Composable
fun defaultDialogWindowHeight(): Dp =
    (LocalConfiguration.current.screenHeightDp.dp * 0.9f).coerceAtMost(660.dp)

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
private fun Modifier.dialogEnterMotion(): Modifier {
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
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
        this.alpha = alpha
    }
}

private class DialogSurfaceDimensions {
    var width: Int = 0
    var height: Int = 0

    fun isOutsideVertically(offset: Offset, containerSize: IntSize): Boolean {
        if (height <= 0 || containerSize.height <= 0) return false
        val top = Alignment.CenterVertically.align(height, containerSize.height)
        return offset.y < top || offset.y >= top + height
    }
}

/**
 * Keep the native Dialog window height invariant across internal expansions and collapses so
 * `ViewRootImpl` never triggers per-frame `WindowManager.relayout()` or surface reallocations,
 * while centering the dialog surface vertically inside Compose without Snapshot writes per frame.
 */
@Composable
private fun Modifier.stabilizeDialogWindow(
    stableWindowHeight: Dp,
    decorFitsSystemWindows: Boolean,
    onOutsideClick: (() -> Unit)?
): Modifier {
    if (stableWindowHeight == Dp.Unspecified) {
        return Modifier
    }
    val surfaceDims = remember { DialogSurfaceDimensions() }
    val dismiss by rememberUpdatedState(onOutsideClick)
    val fixedHeight = if (decorFitsSystemWindows) {
        Modifier.height(stableWindowHeight)
    } else {
        Modifier.fillMaxHeight()
    }
    return this
        .then(fixedHeight)
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (dismiss != null && surfaceDims.isOutsideVertically(down.position, size)) {
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && surfaceDims.isOutsideVertically(up.position, size)) {
                        up.consume()
                        dismiss?.invoke()
                    }
                }
            }
        }
        .wrapContentHeight(Alignment.CenterVertically)
        .onSizeChanged {
            surfaceDims.width = it.width
            surfaceDims.height = it.height
        }
}

@Composable
fun MotionAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    properties: DialogProperties = DialogProperties(),
    animateSize: Boolean = false,
    stableWindowHeight: Dp = defaultDialogWindowHeight(),
    icon: (@Composable () -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation
) {
    val outsideClick = onDismissRequest.takeIf { properties.dismissOnClickOutside }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            DialogWindowMotion()
            SilenceWindowClickSounds()
            SoundEffectOnInteraction(enabled = false, content = confirmButton)
        },
        modifier = modifier
            .dialogEnterMotion()
            .stabilizeDialogWindow(
                stableWindowHeight = stableWindowHeight,
                decorFitsSystemWindows = properties.decorFitsSystemWindows,
                onOutsideClick = outsideClick
            ),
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
                    SoundEffectOnInteraction(enabled = false) {
                        if (animateSize) {
                            Box(Modifier.animateLayoutChange()) { content() }
                        } else {
                            content()
                        }
                    }
                }
            }
        },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = properties
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MotionBasicAlertDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
    animateSize: Boolean = false,
    stableWindowHeight: Dp = defaultDialogWindowHeight(),
    content: @Composable () -> Unit
) {
    val outsideClick = onDismissRequest.takeIf { properties.dismissOnClickOutside }
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier
            .dialogEnterMotion()
            .stabilizeDialogWindow(
                stableWindowHeight = stableWindowHeight,
                decorFitsSystemWindows = properties.decorFitsSystemWindows,
                onOutsideClick = outsideClick
            )
            .then(if (animateSize) Modifier.animateLayoutChange() else Modifier),
        properties = properties
    ) {
        DialogWindowMotion()
        SilenceWindowClickSounds()
        CompositionLocalProvider(LocalExpressiveDialogSurface provides true) {
            SoundEffectOnInteraction(enabled = false, content = content)
        }
    }
}

@Composable
fun MotionFullScreenDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(
        usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false
    ),
    content: @Composable () -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = properties
    ) {
        SilenceWindowClickSounds()
        SoundEffectOnInteraction(enabled = false, content = content)
    }
}
