package org.qinyan.rimoat.data.db

import java.util.Locale

data class IrCategory(
    val id: Int,
    val nameCn: String,
    val nameEn: String,
    val code: String
)

/** Deterministic classification distinguishing regional/cable broadcast operators from hardware manufacturers. */
@kotlinx.serialization.Serializable
enum class IrBrandKind {
    HARDWARE_MANUFACTURER,
    BROADCAST_OPERATOR
}

@kotlinx.serialization.Serializable
data class IrBrand(
    val brandIdx: Int,
    val nameCn: String,
    val nameEn: String,
    val pinyin: String,
    val remoteCount: Int,
    val nameTw: String = ""
) {
    val isOther: Boolean get() = isOtherCatalogBrand(brandIdx)
    val canonicalName: String get() = nameCn.ifBlank { nameEn }
    val brandKind: IrBrandKind get() = classifyCatalogBrandKind(brandIdx, nameCn, nameEn)
    val isBroadcastOperator: Boolean get() = brandKind == IrBrandKind.BROADCAST_OPERATOR
}

/** Stable catalog entries representing brands without a dedicated catalog name. */
fun isOtherCatalogBrand(brandIdx: Int): Boolean = brandIdx == 0 || brandIdx == 1745

private val HARDWARE_MANUFACTURER_EXCLUSION_IDS = setOf(
    58,    // Skyworth (创维)
    86,    // KINGVON (金网通)
    95,    // SVA (上广电)
    694,   // Bell & Howell
    842,   // Packard Bell
    1077,  // Qnap (威联通)
    1316,  // Blue Sky
    2040,  // BLUESKY
    12775  // Generic AC/box entry
)

/** Curated catalog brand IDs representing provincial/municipal broadcast, cable, satellite, or IPTV operators. */
private val BROADCAST_OPERATOR_BRAND_IDS = setOf(
    // Provincial, municipal, and regional Chinese STB entries
    98, 108, 109, 110, 112, 113, 115, 118, 123, 125, 126, 127, 128, 129, 130, 132,
    135, 136, 137, 139, 140, 141, 144, 145, 150, 151, 152, 168, 227, 241, 1839, 2000,
    // City and local Chinese cable entries
    274, 275, 388, 392, 1730, 1800, 1819, 12488, 12530, 12573, 12635,
    12658, 12659, 12660, 12661, 12662,
    // Chinese broadcast / cable / IPTV / telecom operators
    76, 79, 84, 485, 486, 487, 488, 489, 490, 491, 543, 546, 641, 642, 1543,
    1711, 1721, 1724, 1726, 1741, 1753, 1770, 1795, 1876, 1888, 2038,
    12504, 12508, 12509, 12518, 12519, 12521, 12524, 12529, 12532, 12538, 12541,
    12545, 12546, 12547, 12549, 12553, 12560, 12566, 12629, 12630, 12631, 12632,
    12633, 12644, 12646, 12653, 12679, 12688, 12703, 22790, 22791,
    // International cable, satellite, and telecom TV operators
    542, 562, 583, 689, 690, 693, 722, 729, 910, 1054, 1126, 1128, 1141, 1167,
    1176, 1333, 1365, 1383, 1507, 1516, 1529, 1534, 1563, 1575, 1983, 1987
)

private val REGIONAL_PROVINCE_NAMES_CN = setOf(
    "北京", "天津", "上海", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江",
    "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南",
    "广东", "海南", "四川", "贵州", "云南", "陕西", "甘肃", "青海", "台湾",
    "内蒙古", "广西", "西藏", "宁夏", "新疆", "香港", "澳门"
)

private val REGIONAL_PROVINCE_NAMES_EN = setOf(
    "beijing", "tianjin", "shanghai", "chongqing", "hebei", "shanxi", "liaoning", "jilin",
    "heilongjiang", "jiangsu", "zhejiang", "anhui", "fujian", "jiangxi", "shandong", "henan",
    "hubei", "hunan", "guangdong", "hainan", "sichuan", "guizhou", "yunnan", "shaanxi",
    "gansu", "qinghai", "taiwan", "neimenggu", "inner mongolia", "guangxi", "tibet", "xizang",
    "ningxia", "xinjiang", "hong kong", "macau", "macao"
)

private val OPERATOR_NAME_MARKERS_CN = listOf(
    "广电", "廣電", "有线", "有線", "数字电视", "數位電視",
    "华数", "華數", "歌华", "歌華", "天威", "吉视传媒", "珠江数码",
    "中国电信", "中国联通", "中国移动", "中华电信", "寬頻"
)

private val OPERATOR_NAME_MARKERS_EN = listOf(
    "cable", "telecom", "digital tv", "catv", "bestv", "gehua", "wasu", "topway",
    "comcast", "xfinity", "directv", "dish network", "foxtel", "virgin media", "verizon fios"
)

/**
 * Deterministically classifies a catalog brand into [IrBrandKind.BROADCAST_OPERATOR] (regional or
 * cable/IPTV/telecom operators) or [IrBrandKind.HARDWARE_MANUFACTURER].
 */
fun classifyCatalogBrandKind(
    brandIdx: Int,
    nameCn: String = "",
    nameEn: String = ""
): IrBrandKind {
    if (isOtherCatalogBrand(brandIdx) || brandIdx in HARDWARE_MANUFACTURER_EXCLUSION_IDS) {
        return IrBrandKind.HARDWARE_MANUFACTURER
    }
    if (brandIdx in BROADCAST_OPERATOR_BRAND_IDS) {
        return IrBrandKind.BROADCAST_OPERATOR
    }
    val cn = nameCn.trim()
    val en = nameEn.trim().lowercase(Locale.ROOT)
    if (cn in REGIONAL_PROVINCE_NAMES_CN || en in REGIONAL_PROVINCE_NAMES_EN) {
        return IrBrandKind.BROADCAST_OPERATOR
    }
    if (OPERATOR_NAME_MARKERS_CN.any { it in cn } || OPERATOR_NAME_MARKERS_EN.any { it in en }) {
        return IrBrandKind.BROADCAST_OPERATOR
    }
    return IrBrandKind.HARDWARE_MANUFACTURER
}

fun isRegionalBroadcastOperatorBrand(brand: IrBrand): Boolean = brand.isBroadcastOperator

private val HAN_CHARACTER_REGEX = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF]")
private val LEGACY_PLACEHOLDER_MODEL_REGEX = Regex(
    "(?i)(?:_(?:型号|方案|专用方案|通用方案)\\d*$|通用.*方案\\d*$)"
)
private val PURE_BRAND_SERIAL_REGEX = Regex("^\\d*$")
private val EMBEDDED_MODEL_TOKEN_REGEX = Regex("[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*")
private val TIMING_OR_UNIT_TOKEN_REGEX = Regex(
    "(?i)^\\d+(?:\\.\\d+)?(?:ms|us|s|hz|khz|mhz|bit|bits|ch|w|v|a|mah|k)$"
)
private val STATE_SERIAL_TOKEN_REGEX = Regex("(?i)^(?:on|off)\\d+$")

private fun extractModelTokensFromHanDescriptor(
    candidate: String,
    trimmedBrandEn: String
): String? {
    val extracted = ArrayList<String>(4)
    val seenUpper = HashSet<String>(4)
    for (match in EMBEDDED_MODEL_TOKEN_REGEX.findAll(candidate)) {
        val token = match.value.trim('.', '_', '-')
        if (token.length < 3) continue
        if (TIMING_OR_UNIT_TOKEN_REGEX.matches(token) || STATE_SERIAL_TOKEN_REGEX.matches(token)) continue
        var hasLetter = false
        var hasDigit = false
        for (ch in token) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') hasLetter = true
            else if (ch in '0'..'9') hasDigit = true
        }
        val isLongPartNumber = !hasLetter && token.all { it in '0'..'9' } && token.length >= 6
        if (!(hasLetter && hasDigit) && !isLongPartNumber) continue
        if (trimmedBrandEn.isNotEmpty() && token.startsWith(trimmedBrandEn, ignoreCase = true)) {
            val tail = token.substring(trimmedBrandEn.length)
            if (PURE_BRAND_SERIAL_REGEX.matches(tail)) continue
        }
        if (seenUpper.add(token.uppercase(Locale.ROOT))) {
            extracted.add(token)
        }
    }
    return extracted.takeIf { it.isNotEmpty() }?.joinToString(" / ")
}

/**
 * Extracts a clean, user-facing hardware or remote model identifier from [modelName],
 * filtering out legacy generated serial placeholders (e.g. `TCL_电视_型号57`, `宏碁_方案2`),
 * single-character control garbage, and non-model timing/pulse notes while preserving real
 * alphanumeric remote codes embedded in Chinese scheme descriptions (e.g. `RN02 / R51`,
 * `ARC470A / ARC466A`, `SG10A / WG114 / PG04`, `RAR_5E2_22B`).
 */
fun cleanCatalogModelName(
    modelName: String,
    brandCn: String = "",
    brandEn: String = ""
): String? {
    if (modelName.isBlank()) return null
    if (modelName.any { it.code < 0x20 || it.code == 0x7F || it == '\uFFFD' || it == '\u00B7' }) return null
    var candidate = modelName.trim()
    if (candidate.length < 2 || LEGACY_PLACEHOLDER_MODEL_REGEX.containsMatchIn(candidate)) return null
    val trimmedBrandCn = brandCn.trim()
    if (trimmedBrandCn.isNotEmpty() && candidate.startsWith("${trimmedBrandCn}_")) {
        candidate = candidate.substring(trimmedBrandCn.length + 1).trim()
    }
    val trimmedBrandEn = brandEn.trim()
    if (trimmedBrandEn.isNotEmpty() && candidate.startsWith("${trimmedBrandEn}_", ignoreCase = true)) {
        candidate = candidate.substring(trimmedBrandEn.length + 1).trim()
    }
    if (HAN_CHARACTER_REGEX.containsMatchIn(candidate)) {
        return extractModelTokensFromHanDescriptor(candidate, trimmedBrandEn)
    }
    if (candidate.length < 2 || candidate.none { it.isLetterOrDigit() }) return null
    if (candidate.all { it.isDigit() } && candidate.length <= 2) return null
    if (trimmedBrandEn.isNotEmpty() && candidate.startsWith(trimmedBrandEn, ignoreCase = true)) {
        val tail = candidate.substring(trimmedBrandEn.length)
        if (PURE_BRAND_SERIAL_REGEX.matches(tail)) return null
    }
    return candidate
}

data class IrRemoteModel(
    val remoteId: String,
    val categoryId: Int,
    val categoryName: String,
    val brandIdx: Int,
    val brandCn: String,
    val brandEn: String,
    val modelId: Int,
    val modelName: String,
    val keyCount: Int
) {
    val realModelName: String?
        get() = cleanCatalogModelName(modelName, brandCn, brandEn)

    fun toCatalogBrand(remoteCount: Int = 1): IrBrand = IrBrand(
        brandIdx = brandIdx,
        nameCn = brandCn,
        nameEn = brandEn,
        pinyin = "",
        remoteCount = remoteCount
    )

    fun resolvedApplianceType(): org.qinyan.rimoat.data.ApplianceType =
        org.qinyan.rimoat.data.ApplianceType.fromCatalogCategoryId(categoryId)
            ?: org.qinyan.rimoat.data.ApplianceType.fromSourceRemoteId(remoteId)
            ?: org.qinyan.rimoat.data.ApplianceType.CUSTOM
}

/** Candidate catalog remote or AC protocol matched offline from a captured raw IR signal. */
data class IrSignalMatchCandidate(
    val model: IrRemoteModel,
    val score: Float,
    val matchedKeyName: String,
    val matchedKeyType: Int,
    val acProtocolId: Int? = null
)

data class IrKeyDetail(
    val keyName: String,
    val keyType: Int,
    val carrierFreq: Int,
    val pulsesCsv: String,
    val sourceSlot: String? = null,
    val alternateFrequency: Int = 38000,
    val alternatePulses: String = ""
)
