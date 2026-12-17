package org.qinyan.rimoat.i18n

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

/** Pending UI copy retains resource identity; resolve it with the displaying screen's Context. */
sealed interface UiText {
    data class Resource(@StringRes val id: Int, val arguments: List<Any> = emptyList()) : UiText
    data class Plural(@PluralsRes val id: Int, val quantity: Int, val arguments: List<Any> = emptyList()) : UiText
    /** User input or an external error, never an already formatted application sentence. */
    data class Dynamic(val value: String) : UiText
    /** Source names stay intact while the presentation language can change. */
    data class CatalogBrand(
        val chinese: String,
        val english: String,
        val isOther: Boolean = false,
        val nameTw: String = ""
    ) : UiText
    /** Built-in or catalog button labels resolve against the displaying Context. */
    data class ButtonLabel(val button: org.qinyan.rimoat.data.RemoteButton) : UiText

    fun resolve(context: Context): String = when (this) {
        is Resource -> context.getString(id, *arguments.resolveArguments(context))
        is Plural -> context.resources.getQuantityString(id, quantity, *arguments.resolveArguments(context))
        is Dynamic -> value
        is CatalogBrand -> displayName(
            preferEnglish = catalogPrefersEnglish(context),
            otherBrandLabel = context.getString(org.qinyan.rimoat.i18n.R.string.screen_other_brand),
            preferTraditionalChinese = catalogPrefersTraditionalChinese(context)
        )
        is ButtonLabel -> localizedButtonLabel(button, context)
    }

    companion object {
        fun resource(@StringRes id: Int, vararg arguments: Any): UiText = Resource(id, arguments.toList())
        fun plural(@PluralsRes id: Int, quantity: Int, vararg arguments: Any): UiText =
            Plural(id, quantity, arguments.toList())
    }
}

private fun List<Any>.resolveArguments(context: Context): Array<Any> =
    map { if (it is UiText) it.resolve(context) else it }.toTypedArray()

/** Common contract for exceptions carrying a structured [UiText] and optional [ErrorAction]. */
interface UiTextCarryable {
    val uiText: UiText
    val action: ErrorAction?
}

/** Exception carrying a [UiText] so layers below ViewModel avoid pre-translating messages. */
class UiTextException(
    override val uiText: UiText,
    cause: Throwable? = null,
    override val action: ErrorAction? = null
) : IllegalStateException(cause), UiTextCarryable

/** Validation exception carrying a [UiText] while remaining an [IllegalArgumentException]. */
class UiTextArgumentException(
    override val uiText: UiText,
    cause: Throwable? = null,
    override val action: ErrorAction? = null
) : IllegalArgumentException(cause), UiTextCarryable

inline fun requireUiText(condition: Boolean, @StringRes resId: Int, vararg args: Any) {
    if (!condition) throw UiTextArgumentException(UiText.resource(resId, *args))
}

inline fun checkUiText(condition: Boolean, @StringRes resId: Int, vararg args: Any) {
    if (!condition) throw UiTextException(UiText.resource(resId, *args))
}

fun Throwable.uiTextDetail(@StringRes fallback: Int): UiText = when (this) {
    is UiTextCarryable -> uiText
    else -> UiText.Resource(fallback)
}

val UiTextStateSaver = Saver<UiText?, Int>(
    save = { (it as? UiText.Resource)?.takeIf { res -> res.arguments.isEmpty() }?.id ?: 0 },
    restore = { id -> id.takeIf { it != 0 }?.let { UiText.Resource(it) } }
)

@Composable
fun UiText.asString(): String {
    // Configuration is observable even when the current Context instance stays unchanged.
    LocalConfiguration.current
    return resolve(LocalContext.current)
}
