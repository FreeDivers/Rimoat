package org.qinyan.rimoat.i18n

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting

/** Resource access for models and event handlers which do not have a Compose scope. */
object AppStrings {
    @Volatile private var application: Context? = null
    @Volatile private var cachedContext: LocalizedContext? = null
    @Volatile private var testResolver: ResourceResolver? = null

    private data class LocalizedContext(val languageTags: String, val contexts: Map<String, Context>) {
        val context: Context get() = contexts.getValue(languageTags)
    }

    @VisibleForTesting
    interface ResourceResolver {
        fun get(id: Int, vararg args: Any): String
        fun quantity(id: Int, quantity: Int, vararg args: Any): String
    }

    @Synchronized
    fun initialize(context: Context) {
        application = context.applicationContext
        testResolver = null
        cachedContext = null
    }

    @Synchronized
    fun invalidate() {
        cachedContext = null
    }

    @VisibleForTesting
    fun setResourceResolverForTests(resolver: ResourceResolver?): ResourceResolver? {
        val previous = testResolver
        testResolver = resolver
        return previous
    }

    internal fun resourceContextOrNull(): Context? =
        if (application == null) null else resourceContext()

    @VisibleForTesting
    fun resourceContext(): Context {
        cachedContext?.let { return it.context }
        return synchronized(this) {
            cachedContext?.context ?: AppLanguage.wrap(checkNotNull(application) {
                "AppStrings is not initialized"
            }).also { context ->
                val languageTags = context.resources.configuration.locales.toLanguageTags()
                cachedContext = LocalizedContext(languageTags, mapOf(languageTags to context))
            }
        }
    }

    fun get(@StringRes id: Int, vararg args: Any): String =
        testResolver?.get(id, *args) ?: resourceContext().getString(id, *args)

    fun quantity(@PluralsRes id: Int, quantity: Int, vararg args: Any): String =
        testResolver?.quantity(id, quantity, *args)
            ?: resourceContext().resources.getQuantityString(id, quantity, *args)

    fun resolve(text: UiText): String = when (text) {
        is UiText.Resource -> get(
            text.id,
            *text.arguments.map { if (it is UiText) resolve(it) else it }.toTypedArray()
        )
        is UiText.Plural -> quantity(
            text.id,
            text.quantity,
            *text.arguments.map { if (it is UiText) resolve(it) else it }.toTypedArray()
        )
        is UiText.Dynamic -> text.value
        is UiText.CatalogBrand -> text.resolve(resourceContext())
        is UiText.ButtonLabel -> localizedButtonLabel(text.button, resourceContextOrNull())
    }
}
