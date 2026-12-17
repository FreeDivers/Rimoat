package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable

/** Presentation and panel extensions. Signal data and default button order are never rewritten. */
@Serializable
data class RemotePanelLayout(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val comboBindings: ComboRemoteBindings? = null,
    val favoriteChannels: List<FavoriteChannelMacro> = emptyList()
) {
    fun rank(id: String): Int = order.indexOf(id).takeIf { it >= 0 } ?: Int.MAX_VALUE
}
