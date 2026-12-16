package org.qinyan.rimoat.data

import android.icu.text.Transliterator
import android.os.Build

/** Normalize Hiragana (U+3041..U+3096) to Katakana (U+30A1..U+30F6) for Japanese search matching. */
@androidx.annotation.VisibleForTesting
fun normalizeHiraganaToKatakana(text: String): String {
    var changed = false
    val chars = CharArray(text.length) { i ->
        val c = text[i]
        if (c in '\u3041'..'\u3096') {
            changed = true
            (c.code + 0x60).toChar()
        } else {
            c
        }
    }
    return if (changed) String(chars) else text
}

private val traditionalToSimplifiedTransliterator: Transliterator? by lazy {
    if (Build.VERSION.SDK_INT >= 29) {
        runCatching { Transliterator.getInstance("Traditional-Simplified") }.getOrNull()
    } else {
        null
    }
}

/** Convert Traditional Chinese characters to Simplified Chinese on Android 10+ when available. */
internal fun traditionalToSimplified(text: String): String {
    if (text.isEmpty() || text.all { it.code < 128 }) return text
    return runCatching {
        traditionalToSimplifiedTransliterator?.transliterate(text) ?: text
    }.getOrDefault(text)
}

/** Expand a user search query into normalized variants (original, simplified Chinese, Katakana). */
fun expandSearchQueries(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val variants = LinkedHashSet<String>(3)
    variants.add(trimmed)
    val simplified = traditionalToSimplified(trimmed)
    if (simplified.isNotBlank()) variants.add(simplified)
    val katakana = normalizeHiraganaToKatakana(trimmed)
    if (katakana.isNotBlank()) variants.add(katakana)
    return variants.toList()
}

fun matchesAnyQuery(text: String?, queries: List<String>): Boolean {
    if (text.isNullOrEmpty() || queries.isEmpty()) return false
    val normalizedText = normalizeHiraganaToKatakana(text)
    val simplifiedText = traditionalToSimplified(text)
    return queries.any { q ->
        text.contains(q, ignoreCase = true) ||
            normalizedText.contains(q, ignoreCase = true) ||
            simplifiedText.contains(q, ignoreCase = true)
    }
}

/**
 * Lightweight Japanese-market search aliases (Katakana and Japanese Kanji) keyed by catalog brand_idx.
 * Covers major TV, AC, fan, audio, and projector brands used in Japan without modifying catalog_v1.db.
 */
internal val JAPANESE_BRAND_ALIASES: Map<Int, List<String>> = mapOf(
    59 to listOf("ソニー"),
    48 to listOf("パナソニック", "松下"),
    481 to listOf("ナショナル", "パナソニック"),
    56 to listOf("シャープ"),
    61 to listOf("東芝", "トウシバ"),
    42 to listOf("三菱", "ミツビシ"),
    164 to listOf("三菱電機", "ミツビシデンキ", "霧ヶ峰"),
    104 to listOf("三菱重工", "ミツビシジュウコウ", "ビーバー"),
    18 to listOf("ダイキン"),
    28 to listOf("日立", "ヒタチ", "白くまくん"),
    24 to listOf("富士通", "フジツウ", "ノクリア"),
    55 to listOf("三洋", "サンヨー"),
    50 to listOf("パイオニア"),
    33 to listOf("ビクター", "ジェイブイシー"),
    676 to listOf("ビクター"),
    306 to listOf("ヤマハ"),
    426 to listOf("デノン", "デンオン"),
    495 to listOf("オンキヨー", "オンキョー"),
    159 to listOf("ケンウッド"),
    579 to listOf("フナイ", "船井"),
    695 to listOf("オリオン"),
    22 to listOf("エプソン"),
    44 to listOf("エヌイーシー"),
    538 to listOf("ボーズ"),
    12479 to listOf("ダイソン"),
    49 to listOf("フィリップス"),
    37 to listOf("エルジー"),
    54 to listOf("サムスン"),
    27 to listOf("ハイセンス"),
    26 to listOf("ハイアール"),
    60 to listOf("ティーシーエル"),
    483 to listOf("シャオミ"),
    40 to listOf("マイディア"),
    25 to listOf("グリー"),
    8 to listOf("ベンキュー"),
    30 to listOf("ファーウェイ")
)

/** Return catalog brand IDs whose Japanese alias matches the normalized query. */
fun matchingJapaneseBrandIds(rawQuery: String): Set<Int> {
    val trimmed = rawQuery.trim()
    if (trimmed.isEmpty()) return emptySet()
    val katakana = normalizeHiraganaToKatakana(trimmed)
    return buildSet {
        for ((brandIdx, aliases) in JAPANESE_BRAND_ALIASES) {
            if (aliases.any { alias ->
                    alias.contains(trimmed, ignoreCase = true) ||
                        alias.contains(katakana, ignoreCase = true)
                }
            ) {
                add(brandIdx)
            }
        }
    }
}
