package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.components.remoteButtonNumber

private val DIGIT_KEYS: List<ButtonKey> = listOf(
    ButtonKey.DIGIT_0,
    ButtonKey.DIGIT_1,
    ButtonKey.DIGIT_2,
    ButtonKey.DIGIT_3,
    ButtonKey.DIGIT_4,
    ButtonKey.DIGIT_5,
    ButtonKey.DIGIT_6,
    ButtonKey.DIGIT_7,
    ButtonKey.DIGIT_8,
    ButtonKey.DIGIT_9
)

internal fun RemoteProfile.favoriteChannelButtons(): Map<Int, RemoteButton> = buildMap {
    DIGIT_KEYS.forEachIndexed { digit, key ->
        val button = buttons.firstOrNull { it.hasSignal && it.key == key }
            ?: buttons.firstOrNull { it.hasSignal && remoteButtonNumber(it) == digit }
        if (button != null) put(digit, button)
    }
}
