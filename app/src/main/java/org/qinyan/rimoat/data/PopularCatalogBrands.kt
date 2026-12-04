package org.qinyan.rimoat.data

import org.qinyan.rimoat.data.db.IrBrand

internal val popularTvBrandIds = listOf(483, 58, 27, 59, 60, 49, 12, 54)
internal val popularAcBrandIds = listOf(25, 40, 26, 46, 13, 42, 18, 48)
internal val popularFanBrandIds = listOf(40, 4, 25, 50, 63, 38)
internal val popularDefaultBrandIds = listOf(483, 30, 59, 49, 58)

/** Deduplicated union of popular catalog brand IDs across categories for home brand discovery. */
internal val allPopularCatalogBrandIds: List<Int> =
    (popularTvBrandIds + popularAcBrandIds + popularFanBrandIds + popularDefaultBrandIds).distinct()

/** Recommendation order uses the IDs in the bundled catalog, independently of translated names. */
internal fun popularCatalogBrands(categoryCode: String?, brands: List<IrBrand>): List<IrBrand> {
    val ids = when (categoryCode) {
        "tv" -> popularTvBrandIds
        "air" -> popularAcBrandIds
        "fan" -> popularFanBrandIds
        else -> popularDefaultBrandIds
    }
    val byId = brands.associateBy { it.brandIdx }
    return ids.mapNotNull(byId::get) + brands.filter { it.isOther }.distinctBy { it.brandIdx }.sortedBy { it.brandIdx }
}
