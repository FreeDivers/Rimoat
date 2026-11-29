package org.qinyan.rimoat.i18n

import android.content.Context
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand

/** The caller supplies the catalog row for the stable brand ID; user-entered brands remain literal. */
fun RemoteProfile.localizedBrand(catalogBrand: IrBrand?, context: Context): String {
    if (brandIdx == null || catalogBrand?.brandIdx != brandIdx) return brand
    if (brand !in setOf(catalogBrand.nameCn, catalogBrand.nameEn)) return brand
    return catalogBrand.displayText.resolve(context)
}

/** Avoid repeating a catalog brand already present in the user-owned title in either catalog language. */
fun RemoteProfile.cardBrandLabel(catalogBrand: IrBrand?, context: Context): String? {
    val aliases = if (brandIdx == catalogBrand?.brandIdx && catalogBrand != null &&
        brand in setOf(catalogBrand.nameCn, catalogBrand.nameEn)) {
        listOf(catalogBrand.nameCn, catalogBrand.nameEn)
    } else listOf(brand)
    return localizedBrand(catalogBrand, context).takeIf { label ->
        label.isNotBlank() && aliases.filter(String::isNotBlank).none { name.contains(it, ignoreCase = true) }
    }
}

val IrBrand.displayText: UiText.CatalogBrand get() = UiText.CatalogBrand(nameCn, nameEn, isOther)

internal fun catalogPrefersEnglish(context: Context): Boolean =
    context.resources.configuration.locales[0].language != "zh"

internal fun UiText.CatalogBrand.displayName(preferEnglish: Boolean, otherBrandLabel: String): String = when {
    isOther -> otherBrandLabel
    preferEnglish -> english.ifBlank { chinese }
    else -> chinese.ifBlank { english }
}
