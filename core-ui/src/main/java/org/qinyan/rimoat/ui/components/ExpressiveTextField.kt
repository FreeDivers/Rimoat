package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

/** True inside modal dialogs so tonal fields pick a container with crisp contrast against dialog surfaces. */
internal val LocalExpressiveDialogSurface = compositionLocalOf { false }

/**
 * MD3 Expressive tonal color palette for [ExpressiveTextField].
 * Uses [TextFieldDefaults.tonalColors] (transparent bottom indicators) while adapting the container
 * surface to form cards vs modal dialogs in both light, dark, and AMOLED themes.
 */
@Composable
fun expressiveTextFieldColors(): TextFieldColors {
    val colorScheme = MaterialTheme.colorScheme
    val isDark = ExpressiveSurface.isDark
    val inDialog = LocalExpressiveDialogSurface.current
    val unfocusedContainer = if (inDialog) {
        ExpressiveSurface.dialogCard
    } else {
        colorScheme.surfaceContainerHigh
    }
    val focusedContainer = lerp(
        unfocusedContainer,
        colorScheme.primaryContainer,
        if (isDark) 0.35f else 0.30f
    )
    return TextFieldDefaults.tonalColors().copy(
        focusedContainerColor = focusedContainer,
        unfocusedContainerColor = unfocusedContainer,
        disabledContainerColor = unfocusedContainer.copy(alpha = 0.38f),
        focusedLabelColor = colorScheme.primary,
        focusedLeadingIconColor = colorScheme.primary,
        errorContainerColor = colorScheme.errorContainer,
        errorTextColor = colorScheme.onErrorContainer,
        errorLabelColor = colorScheme.onErrorContainer,
        errorSupportingTextColor = colorScheme.error
    )
}

/**
 * Reserves the focused single-line height (including CJK glyph metrics) so switching focus
 * between tonal fields never shifts sibling components vertically.
 */
@Composable
private fun rememberStableTextFieldMinHeight(
    hasLabel: Boolean,
    textStyle: TextStyle
): Dp {
    if (!hasLabel) return TextFieldDefaults.MinHeight
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val bodySmall = MaterialTheme.typography.bodySmall
    val bodyLarge = MaterialTheme.typography.bodyLarge
    val effectiveTextStyle = bodyLarge.merge(textStyle)
    val sample = stringResource(R.string.screen_remote_name)
    return remember(density, measurer, bodySmall, effectiveTextStyle, sample) {
        val labelPx = measurer.measure(sample, bodySmall, softWrap = false).size.height
        val inputPx = measurer.measure(sample, effectiveTextStyle, softWrap = false).size.height
        with(density) {
            maxOf(TextFieldDefaults.MinHeight, 16.dp + labelPx.toDp() + inputPx.toDp())
        }
    }
}

/**
 * Shared MD3 Expressive text field used across forms and modal dialogs.
 * Uses [TextFieldDefaults.roundedShape], interior floating labels, and borderless tonal containers.
 */
@Composable
fun ExpressiveTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = TextFieldDefaults.roundedShape,
    colors: TextFieldColors = expressiveTextFieldColors()
) {
    val stableMinHeight = rememberStableTextFieldMinHeight(hasLabel = label != null, textStyle = textStyle)
    MaterialTheme(motionScheme = AppMotion.textFieldMotionScheme()) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.defaultMinSize(minHeight = stableMinHeight),
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            prefix = prefix,
            suffix = suffix,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            interactionSource = interactionSource ?: remember { MutableInteractionSource() },
            shape = shape,
            colors = colors
        )
    }
}

/**
 * [TextFieldValue] overload of [ExpressiveTextField] for inline editors that control cursor selection.
 */
@Composable
fun ExpressiveTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = TextFieldDefaults.roundedShape,
    colors: TextFieldColors = expressiveTextFieldColors()
) {
    val stableMinHeight = rememberStableTextFieldMinHeight(hasLabel = label != null, textStyle = textStyle)
    MaterialTheme(motionScheme = AppMotion.textFieldMotionScheme()) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.defaultMinSize(minHeight = stableMinHeight),
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
            prefix = prefix,
            suffix = suffix,
            supportingText = supportingText,
            isError = isError,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            interactionSource = interactionSource ?: remember { MutableInteractionSource() },
            shape = shape,
            colors = colors
        )
    }
}
