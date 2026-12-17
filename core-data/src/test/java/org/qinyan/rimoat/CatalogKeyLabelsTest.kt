package org.qinyan.rimoat

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.CatalogFallbackLabel
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayName
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.localizedCatalogKeyLabel
import org.qinyan.rimoat.i18n.prefersEnglishCatalogBrand
import org.qinyan.rimoat.i18n.prefersTraditionalChineseCatalogBrand
import org.qinyan.rimoat.testing.PackagedStringResources

class CatalogKeyLabelsTest {
    @get:org.junit.Rule val strings = org.qinyan.rimoat.testing.AppStringsResourceRule()
    private fun button(type: Int, label: String) = org.qinyan.rimoat.data.LegacyRemoteMigration.normalizeKeys(
        org.qinyan.rimoat.data.RemoteProfile("catalog", "Remote", keySchemaVersion = org.qinyan.rimoat.data.LegacyRemoteMigration.KEY_SCHEMA_VERSION,
            buttons = listOf(RemoteButton("catalog-$type", label, sourceKeyType = type)))
    ).buttons.single()

    private fun withLanguage(languageTag: String, block: () -> Unit) {
        val previous = AppStrings.setResourceResolverForTests(PackagedStringResources(languageTag))
        try {
            block()
        } finally {
            AppStrings.setResourceResolverForTests(previous)
        }
    }

    @Test fun legacyDigitsAndDirectionAliasesKeepMeaning() {
        assertEquals("3", localizedCatalogKeyLabel(button(3, "数字键 3")))
        assertEquals("上", localizedCatalogKeyLabel(button(818, "上方")))
        assertEquals("快进", localizedCatalogKeyLabel(button(824, "前进")))
        assertEquals("菜单", localizedCatalogKeyLabel(button(822, "菜单键")))
    }

    @Test fun conflictingTypeIdsDoNotOverrideTheSourceMeaning() {
        // Catalog legacy IDs differ from official names for these entries.
        assertNull(localizedCatalogKeyLabel(button(875, "定时")))
        assertNull(localizedCatalogKeyLabel(button(902, "未知灯光")))
        assertNull(localizedCatalogKeyLabel(button(-97, "电视关机")))
        assertNull(localizedCatalogKeyLabel(button(-100, "卧室窗帘")))
    }

    @Test fun knownLegacyLabelsOverrideShiftedTypeMeanings() {
        // These are Home and Humidify despite current type 902/876 meaning Brightness/Timer.
        assertEquals("主页", localizedCatalogKeyLabel(button(902, "首页")))
        assertEquals("加湿", localizedCatalogKeyLabel(button(876, "加湿")))
    }

    @Test fun presetsKeepTheirModeAndTemperature() {
        assertEquals("开机 制冷 26°C", localizedCatalogKeyLabel(button(800, "开机_制冷_26度")))
        assertEquals("开机 制热 20°C", localizedCatalogKeyLabel(button(800, "开机_制热_20度")))
        assertNull(localizedCatalogKeyLabel(button(800, "开机_未知_20度")))
    }

    @Test fun userLabelsAreNotNormalizedWithoutCatalogProvenance() {
        assertNull(localizedCatalogKeyLabel(RemoteButton("custom", "菜单键")))
    }

    @Test fun catalogBrandResolvesTraditionalChineseAndFallbacks() {
        val philips = IrBrand(49, "飞利浦", "Philips", "feilipu", 10, nameTw = "飛利浦")
        val noTw = IrBrand(25, "格力", "Gree", "geli", 10, nameTw = "")
        val onlyEn = IrBrand(99, "", "Acme", "acme", 1, nameTw = "")
        val other = IrBrand(0, "其它", "Other", "qita", 1, nameTw = "其他")

        for (tag in listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO", "zh-Hant-TW")) {
            val locale = Locale.forLanguageTag(tag)
            assertFalse("$tag should not prefer English", locale.prefersEnglishCatalogBrand())
            assertTrue("$tag should prefer Traditional Chinese", locale.prefersTraditionalChineseCatalogBrand())
            assertEquals(tag, "飛利浦", philips.displayText.displayName(locale, "Other"))
            assertEquals(tag, "格力", noTw.displayText.displayName(locale, "Other"))
            assertEquals(tag, "Acme", onlyEn.displayText.displayName(locale, "Other"))
            assertEquals(tag, "Other", other.displayText.displayName(locale, "Other"))
        }

        for (tag in listOf("zh-CN", "zh-Hans", "zh")) {
            val locale = Locale.forLanguageTag(tag)
            assertFalse(locale.prefersEnglishCatalogBrand())
            assertFalse(locale.prefersTraditionalChineseCatalogBrand())
            assertEquals(tag, "飞利浦", philips.displayText.displayName(locale, "其它"))
            assertEquals(tag, "格力", noTw.displayText.displayName(locale, "其它"))
            assertEquals(tag, "Acme", onlyEn.displayText.displayName(locale, "其它"))
        }

        for (tag in listOf("en", "en-US", "ja", "ja-JP")) {
            val locale = Locale.forLanguageTag(tag)
            assertTrue(locale.prefersEnglishCatalogBrand())
            assertFalse(locale.prefersTraditionalChineseCatalogBrand())
            assertEquals(tag, "Philips", philips.displayText.displayName(locale, "Other"))
            assertEquals(tag, "Gree", noTw.displayText.displayName(locale, "Other"))
            assertEquals(tag, "Other", other.displayText.displayName(locale, "Other"))
        }

        // Default nameTw keeps backward compatibility with existing 2- and 3-arg CatalogBrand callers.
        assertEquals(UiText.CatalogBrand("飞利浦", "Philips"), UiText.CatalogBrand("飞利浦", "Philips", false, ""))
    }

    @Test fun highFrequencyCatalogButtonsLocalizeAcrossAllFourLanguages() {
        val cases = listOf(
            Triple(-98, "图像", mapOf("en" to "Picture", "zh-CN" to "图像", "zh-Hant" to "圖像", "ja" to "画質")),
            Triple(-91, "重复", mapOf("en" to "Repeat", "zh-CN" to "重复", "zh-Hant" to "重複", "ja" to "リピート")),
            Triple(-99, "导视", mapOf("en" to "Guide", "zh-CN" to "导视", "zh-Hant" to "導覽", "ja" to "番組表")),
            Triple(-99, "选项", mapOf("en" to "Options", "zh-CN" to "选项", "zh-Hant" to "選項", "ja" to "オプション")),
            Triple(-99, "角度", mapOf("en" to "Angle", "zh-CN" to "角度", "zh-Hant" to "視角", "ja" to "アングル")),
            Triple(-99, "电视电源", mapOf("en" to "TV power", "zh-CN" to "电视电源", "zh-Hant" to "電視電源", "ja" to "テレビ電源")),
            Triple(-100, "跳转", mapOf("en" to "Jump", "zh-CN" to "跳转", "zh-Hant" to "跳轉", "ja" to "ジャンプ")),
            Triple(-97, "U盘", mapOf("en" to "USB", "zh-CN" to "U盘", "zh-Hant" to "隨身碟", "ja" to "USB")),
            Triple(-92, "上页", mapOf("en" to "Page up", "zh-CN" to "上页", "zh-Hant" to "上一頁", "ja" to "前ページ")),
            Triple(-95, "下页", mapOf("en" to "Page down", "zh-CN" to "下页", "zh-Hant" to "下一頁", "ja" to "次ページ")),
            Triple(-94, "宽屏", mapOf("en" to "Wide", "zh-CN" to "宽屏", "zh-Hant" to "寬螢幕", "ja" to "ワイド")),
            Triple(-100, "工具", mapOf("en" to "Tools", "zh-CN" to "工具", "zh-Hant" to "工具", "ja" to "ツール")),
            Triple(-93, "影院", mapOf("en" to "Theater", "zh-CN" to "影院", "zh-Hant" to "劇院", "ja" to "シアター")),
            Triple(-100, "场景", mapOf("en" to "Scene", "zh-CN" to "场景", "zh-Hant" to "場景", "ja" to "シーン")),
            Triple(-97, "编程", mapOf("en" to "Program", "zh-CN" to "编程", "zh-Hant" to "編程", "ja" to "プログラム")),
            Triple(-99, "点播", mapOf("en" to "On demand", "zh-CN" to "点播", "zh-Hant" to "隨選視訊", "ja" to "オンデマンド")),
            Triple(-99, "音乐", mapOf("en" to "Music", "zh-CN" to "音乐", "zh-Hant" to "音樂", "ja" to "音楽")),
            Triple(-100, "直播", mapOf("en" to "Live", "zh-CN" to "直播", "zh-Hant" to "直播", "ja" to "ライブ")),
            Triple(-99, "游戏", mapOf("en" to "Game", "zh-CN" to "游戏", "zh-Hant" to "遊戲", "ja" to "ゲーム")),
            Triple(-100, "搜索", mapOf("en" to "Search", "zh-CN" to "搜索", "zh-Hant" to "搜尋", "ja" to "検索")),
            Triple(-99, "查找", mapOf("en" to "Search", "zh-CN" to "搜索", "zh-Hant" to "搜尋", "ja" to "検索")),
            Triple(-94, "A一B", mapOf("en" to "A-B repeat", "zh-CN" to "A-B 重复", "zh-Hant" to "A-B 重複", "ja" to "A-Bリピート")),
            Triple(-98, "重复A/B", mapOf("en" to "A-B repeat", "zh-CN" to "A-B 重复", "zh-Hant" to "A-B 重複", "ja" to "A-Bリピート")),
            Triple(-97, "电视关机", mapOf("en" to "TV power off", "zh-CN" to "电视关机", "zh-Hant" to "電視關機", "ja" to "テレビ電源オフ")),
            Triple(-98, "晝中晝", mapOf("en" to "Picture in picture", "zh-CN" to "画中画", "zh-Hant" to "畫中畫", "ja" to "二画面")),
            Triple(-98, "Audio麗音", mapOf("en" to "Dual audio", "zh-CN" to "丽音", "zh-Hant" to "麗音", "ja" to "二か国語")),
            Triple(-99, "熄屏", mapOf("en" to "Screen off", "zh-CN" to "熄屏", "zh-Hant" to "關閉螢幕", "ja" to "消灯")),
            Triple(-99, "温控", mapOf("en" to "Temp control", "zh-CN" to "温控", "zh-Hant" to "溫控", "ja" to "温度制御")),
            Triple(-97, "夜灯", mapOf("en" to "Night light", "zh-CN" to "夜灯", "zh-Hant" to "夜燈", "ja" to "ナイトライト")),
            Triple(-100, "空白", mapOf("en" to "Blank", "zh-CN" to "空白", "zh-Hant" to "空白", "ja" to "ブランク"))
        )

        val normalized = cases.map { (type, source, expected) -> Triple(source, button(type, source), expected) }
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            withLanguage(tag) {
                for ((source, btn, expectedByLang) in normalized) {
                    assertEquals("Source label must stay untouched", source, btn.label)
                    assertEquals("$tag: $source", expectedByLang.getValue(tag), localizedButtonLabel(btn))
                }
                val hanRegex = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF]")
                for (fallback in CatalogFallbackLabel.entries) {
                    val resolved = AppStrings.get(fallback.labelRes)
                    assertTrue("$tag: $fallback must not be blank", resolved.isNotBlank())
                    if (tag == "en") {
                        assertFalse("English fallback $fallback contained Han: $resolved", hanRegex.containsMatchIn(resolved))
                    }
                }
            }
        }
    }
}
