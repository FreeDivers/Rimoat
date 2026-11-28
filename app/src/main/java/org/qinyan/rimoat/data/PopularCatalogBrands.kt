package org.qinyan.rimoat.data

import org.qinyan.rimoat.data.db.IrBrand

/** Recommendation order uses the IDs in the bundled catalog, independently of translated names. */
internal fun popularCatalogBrands(categoryCode: String?, brands: List<IrBrand>): List<IrBrand> {
    val ids = when (categoryCode) {
        "tv" -> listOf(483, 58, 27, 59, 60, 49, 12, 54)
        "air" -> listOf(25, 40, 26, 46, 13, 42, 18, 48)
        "fan" -> listOf(40, 4, 25, 50, 63, 38)
        else -> listOf(483, 30, 59, 49, 58)
    }
    val byId = brands.associateBy { it.brandIdx }
    return ids.mapNotNull(byId::get) + brands.filter { it.isOther }.distinctBy { it.brandIdx }.sortedBy { it.brandIdx }
}
