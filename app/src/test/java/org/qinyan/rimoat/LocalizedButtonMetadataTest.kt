package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedBrand
import org.qinyan.rimoat.ui.components.icon
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.localizedLabel
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.widget.WidgetCommands
import org.qinyan.rimoat.widget.displayLabel
import org.qinyan.rimoat.widget.isPower
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class LocalizedButtonMetadataTest {
    private fun normalizedCatalogButton(button: RemoteButton) = LegacyRemoteMigration.normalizeKeys(
        RemoteProfile("catalog", "Remote", keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION, buttons = listOf(button))
    ).buttons.single()

    private fun localizedCatalogKeyLabel(button: RemoteButton): String? =
        org.qinyan.rimoat.i18n.localizedCatalogKeyLabel(normalizedCatalogButton(button))

    @org.junit.Before fun initializeResources() {
        org.qinyan.rimoat.i18n.AppStrings.initialize(RuntimeEnvironment.getApplication())
    }

    @Test fun migratedCatalogKeysTranslateEvenWhenTheLegacyTypeDiffers() {
        val source = RemoteButton("legacy-timer", "定时", sourceKeyType = 875)
        val migrated = LegacyRemoteMigration.normalizeKeys(RemoteProfile("legacy", "Remote", buttons = listOf(source)))
            .buttons.single()
        assertEquals(source.label, migrated.label)
        assertEquals(ButtonKey.TIMER, migrated.key)
        val app = RuntimeEnvironment.getApplication()
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            assertEquals(context.getString(R.string.control_timer), localizedButtonLabel(migrated, context))
            assertEquals("Custom timer", localizedButtonLabel(source.copy(label = "Custom timer"), context))
        }
    }

    @Test fun catalogFallbackMetadataResolvesAcrossLanguagesAndAcSources() {
        val app = RuntimeEnvironment.getApplication()
        val chinese = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags("zh-CN"))
        })
        val legacyLabels = mapOf(
            CatalogFallbackLabel.CLEAR to "清除", CatalogFallbackLabel.OFF to "关",
            CatalogFallbackLabel.ON to "开", CatalogFallbackLabel.DISABLED to "关闭",
            CatalogFallbackLabel.CANCEL to "取消", CatalogFallbackLabel.DISPLAY to "显示",
            CatalogFallbackLabel.SOUND to "声音", CatalogFallbackLabel.TELEVISION to "电视",
            CatalogFallbackLabel.CUSTOM to "自定义", CatalogFallbackLabel.TIMER_OFF to "定时关机",
            CatalogFallbackLabel.SAVE to "保存", CatalogFallbackLabel.TEMPERATURE_DOWN to "降温",
            CatalogFallbackLabel.ENABLED to "开启", CatalogFallbackLabel.AUDIO to "音响",
            CatalogFallbackLabel.PICTURE to "画面", CatalogFallbackLabel.TOGGLE to "开关",
            CatalogFallbackLabel.IMAGE to "图像", CatalogFallbackLabel.REPEAT to "重复",
            CatalogFallbackLabel.GUIDE to "导视", CatalogFallbackLabel.OPTIONS to "选项",
            CatalogFallbackLabel.ANGLE to "角度", CatalogFallbackLabel.TV_POWER to "电视电源",
            CatalogFallbackLabel.JUMP to "跳转", CatalogFallbackLabel.USB to "U盘",
            CatalogFallbackLabel.PAGE_UP to "上页", CatalogFallbackLabel.PAGE_DOWN to "下页",
            CatalogFallbackLabel.WIDE to "宽屏", CatalogFallbackLabel.TOOLS to "工具",
            CatalogFallbackLabel.THEATER to "影院", CatalogFallbackLabel.SCENE to "场景",
            CatalogFallbackLabel.PROGRAM to "编程", CatalogFallbackLabel.ON_DEMAND to "点播",
            CatalogFallbackLabel.MUSIC to "音乐", CatalogFallbackLabel.LIVE to "直播",
            CatalogFallbackLabel.GAME to "游戏", CatalogFallbackLabel.SEARCH to "搜索",
            CatalogFallbackLabel.AB_REPEAT to "A一B", CatalogFallbackLabel.DELETE to "删除",
            CatalogFallbackLabel.STEP_BACK to "后退", CatalogFallbackLabel.ASPECT_RATIO to "比例",
            CatalogFallbackLabel.SEEK to "定位", CatalogFallbackLabel.MOVIE to "电影",
            CatalogFallbackLabel.SELECT to "选择", CatalogFallbackLabel.NEWS to "资讯",
            CatalogFallbackLabel.ANALOG to "模拟", CatalogFallbackLabel.APPS to "应用",
            CatalogFallbackLabel.AV_MODE to "视听模式", CatalogFallbackLabel.PICTURE_MODE to "图像模式",
            CatalogFallbackLabel.TV_VOLUME_UP to "电视音+", CatalogFallbackLabel.TV_VOLUME_DOWN to "电视音-",
            CatalogFallbackLabel.EDIT to "编辑", CatalogFallbackLabel.INPUT to "输入",
            CatalogFallbackLabel.SOUND_MODE to "声音模式", CatalogFallbackLabel.AV_SWITCH to "AV切换",
            CatalogFallbackLabel.TV_POWER_OFF to "电视关机", CatalogFallbackLabel.INQUIRY to "咨询",
            CatalogFallbackLabel.SEEK_KEYBOARD to "定位/软键盘", CatalogFallbackLabel.DLNA_CONFIRM to "dlna确认",
            CatalogFallbackLabel.COPY to "复制", CatalogFallbackLabel.ALL to "全部",
            CatalogFallbackLabel.SURROUND to "环绕声", CatalogFallbackLabel.CHANNEL_LIST to "频道列表",
            CatalogFallbackLabel.DISPLAY_MODE to "显示模式", CatalogFallbackLabel.DISC to "光盘",
            CatalogFallbackLabel.SOUND_SWITCH to "声音切换", CatalogFallbackLabel.MAIN_MENU to "主菜单",
            CatalogFallbackLabel.PROGRAM_UP to "节目+", CatalogFallbackLabel.SLEEP_TIMER to "睡眠定时",
            CatalogFallbackLabel.PROGRAM_DOWN to "节目-", CatalogFallbackLabel.SCREEN to "屏幕",
            CatalogFallbackLabel.SCREEN_MODE to "屏显模式", CatalogFallbackLabel.SYNC_MENU to "同步菜单",
            CatalogFallbackLabel.CATEGORY_SELECT to "类别选择", CatalogFallbackLabel.EPG to "电子节目指南",
            CatalogFallbackLabel.SCREEN_RATIO to "屏幕比例", CatalogFallbackLabel.AUDIO_SWITCH to "声道切换",
            CatalogFallbackLabel.SUBTITLE_SETTINGS to "字幕设定", CatalogFallbackLabel.PROGRAM_GUIDE to "节目指南",
            CatalogFallbackLabel.USER_GUIDE to "操作指南", CatalogFallbackLabel.APP_STORE to "应用中心",
            CatalogFallbackLabel.PHOTO_FRAME to "相框模式", CatalogFallbackLabel.DIGITAL_ANALOG to "数字/模拟",
            CatalogFallbackLabel.ANALOG_DIGITAL to "模拟/数字", CatalogFallbackLabel.RELATED_SEARCH to "相关搜索",
            CatalogFallbackLabel.SOUND_EFFECT to "声音效果", CatalogFallbackLabel.POWER_STANDBY to "电源/待机",
            CatalogFallbackLabel.PICTURE_IN_PICTURE to "画中画", CatalogFallbackLabel.NICAM to "丽音",
            CatalogFallbackLabel.VISUAL to "影像", CatalogFallbackLabel.BLU_RAY to "蓝光",
            CatalogFallbackLabel.MEDIA to "媒体", CatalogFallbackLabel.AUDIO_TRACK to "音频",
            CatalogFallbackLabel.SHUFFLE to "随机", CatalogFallbackLabel.STILL to "静像",
            CatalogFallbackLabel.STEP to "单步", CatalogFallbackLabel.CUSTOM_CIRCLE to "自定义圆形",
            CatalogFallbackLabel.TIME_SEARCH to "选时", CatalogFallbackLabel.MEMORY to "记忆",
            CatalogFallbackLabel.EXECUTE to "执行", CatalogFallbackLabel.DOWNLOAD to "下载",
            CatalogFallbackLabel.NETWORK to "网络", CatalogFallbackLabel.EQUALIZER to "均衡",
            CatalogFallbackLabel.SHUFFLE_PLAY to "随机播放", CatalogFallbackLabel.SUBTITLE_COPY to "字幕/转录",
            CatalogFallbackLabel.SATELLITE to "卫星", CatalogFallbackLabel.BOOKMARK to "书签",
            CatalogFallbackLabel.CUSTOM_OVAL to "自定义椭圆", CatalogFallbackLabel.ZOOM to "缩放",
            CatalogFallbackLabel.ENTER to "进入", CatalogFallbackLabel.TONE to "调音",
            CatalogFallbackLabel.RADIO to "收音机", CatalogFallbackLabel.FM to "调频",
            CatalogFallbackLabel.EJECT to "弹出", CatalogFallbackLabel.TUNER to "调谐",
            CatalogFallbackLabel.SOUNDTRACK to "音轨", CatalogFallbackLabel.INPUT_METHOD to "输入法",
            CatalogFallbackLabel.FUNCTION to "功能", CatalogFallbackLabel.ALTERNATE to "交替",
            CatalogFallbackLabel.TIME to "时间", CatalogFallbackLabel.INTERACTIVE to "互动",
            CatalogFallbackLabel.SYMBOL to "符号", CatalogFallbackLabel.SCREEN_OFF to "熄屏",
            CatalogFallbackLabel.TEMP_CONTROL to "温控", CatalogFallbackLabel.SCHEDULE_TIMER to "定时预约",
            CatalogFallbackLabel.NIGHT_LIGHT to "夜灯", CatalogFallbackLabel.ALPHA_NUMERIC to "字母/数字",
            CatalogFallbackLabel.SLOW to "放慢", CatalogFallbackLabel.BROADCAST to "广播",
            CatalogFallbackLabel.PREVIEW to "预览", CatalogFallbackLabel.HELP to "帮助",
            CatalogFallbackLabel.BLANK to "空白", CatalogFallbackLabel.AUDIO_STANDARD to "伴音制式",
            CatalogFallbackLabel.VIDEO_STANDARD to "视频制式", CatalogFallbackLabel.RECALL to "召回",
            CatalogFallbackLabel.SPACE to "空格", CatalogFallbackLabel.PROGRAM_ITEM to "节目",
            CatalogFallbackLabel.TV_RADIO to "电视/广播", CatalogFallbackLabel.CUSTOM_SQUARE to "自定义方形",
            CatalogFallbackLabel.MARK to "标记", CatalogFallbackLabel.MAIL to "邮件",
            CatalogFallbackLabel.PHOTO to "照片", CatalogFallbackLabel.DESKTOP to "桌面",
            CatalogFallbackLabel.ADD to "添加", CatalogFallbackLabel.SOFT_KEYBOARD to "软键盘",
            CatalogFallbackLabel.SETUP to "设定", CatalogFallbackLabel.SEARCH_NEXT to "搜索+",
            CatalogFallbackLabel.SEARCH_PREV to "搜索-", CatalogFallbackLabel.LIST to "列表",
            CatalogFallbackLabel.BROWSE to "浏览", CatalogFallbackLabel.CALENDAR to "日历",
            CatalogFallbackLabel.PREV_TRACK to "上一轨", CatalogFallbackLabel.NEXT_TRACK to "下一轨",
            CatalogFallbackLabel.STEREO to "立体声", CatalogFallbackLabel.STANDBY to "待机"
        )
        val catalogButtons = CatalogFallbackLabel.entries.map { label ->
            val original = RemoteButton("catalog-${label.name}", legacyLabels.getValue(label), sourceKeyType = 875)
            original to normalizedCatalogButton(original)
        }
        val acButton = normalizedCatalogButton(RemoteButton("ac_function_timer", chinese.getString(R.string.control_timer_off)))
        val actionButton = normalizedCatalogButton(RemoteButton("ac-volume", chinese.getString(R.string.control_volume_up), acAction = AcAction.MODE))
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            for ((index, pair) in catalogButtons.withIndex()) {
                val (original, migrated) = pair
                val label = CatalogFallbackLabel.entries[index]
                assertEquals(original.label, migrated.label)
                assertEquals(context.getString(label.labelRes), localizedButtonLabel(migrated, context))
            }
            assertEquals(context.getString(R.string.control_timer_off), localizedButtonLabel(acButton, context))
            assertEquals(context.getString(R.string.control_volume_up), localizedButtonLabel(actionButton, context))
            val learned = normalizedCatalogButton(actionButton.copy(isLearned = true))
            assertEquals(actionButton.label, localizedButtonLabel(learned, context))
        }
    }

    @Test fun builtinDisplayIdentityRemainsIndependentOfTheCommandKey() {
        val app = RuntimeEnvironment.getApplication()
        val button = RemoteButton("explicit", "User name", builtinLabel = ButtonKey.POWER.name, key = ButtonKey.MENU)
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            assertEquals(context.getString(R.string.control_power), localizedButtonLabel(button, context))
            assertEquals(ButtonKey.MENU, button.key)
            assertEquals("User name", button.label)
        }
    }

    @Test fun migratedLegacyBuiltinDisplayPreservesItsSourceAndAcWording() {
        val sources = listOf(
            RemoteButton("legacy-power", "User name", builtinLabel = "电源", key = ButtonKey.MENU) to R.string.control_power,
            RemoteButton("legacy-ac-power", "User name", builtinLabel = "电源", key = ButtonKey.MENU, acAction = AcAction.POWER_ON) to R.string.control_power,
            RemoteButton("legacy-confirm", "User name", builtinLabel = "确认", key = ButtonKey.MENU) to R.string.control_confirm,
            RemoteButton("legacy-toggle", "User name", builtinLabel = "开关", key = ButtonKey.MENU) to R.string.control_toggle,
            RemoteButton("stable-ac-power", "User name", builtinLabel = ButtonKey.POWER.name, key = ButtonKey.MENU, acAction = AcAction.POWER_ON) to R.string.control_toggle
        )
        val app = RuntimeEnvironment.getApplication()
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            for ((source, resource) in sources) {
                val migrated = normalizedCatalogButton(source)
                assertEquals(source.label, migrated.label)
                assertEquals(source.builtinLabel, migrated.builtinLabel)
                assertEquals(source.key, migrated.key)
                assertEquals(context.getString(resource), localizedButtonLabel(migrated, context))
            }
            val unknown = normalizedCatalogButton(RemoteButton("unknown-builtin", "User name", builtinLabel = "Legacy custom", key = ButtonKey.MENU))
            assertEquals("Legacy custom", localizedButtonLabel(unknown, context))
        }
    }

    @Test fun widgetPowerUsesStableKeysAndPreservesUserLabels() {
        val app = RuntimeEnvironment.getApplication()
        val signal = listOf(9000, 4500, 560)
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja", "en")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            for (source in listOf(R.string.control_power, R.string.control_toggle, R.string.control_power_on, R.string.control_power_off)) {
                val name = context.getString(source)
                for (label in listOf(name, " ${name.uppercase(java.util.Locale.ROOT)} ")) {
                    val button = RemoteButton("custom", label, rawPattern = signal)
                    val profile = RemoteProfile("remote", "My remote", updatedAt = 1L, buttons = listOf(
                        RemoteButton("input", "Input", rawPattern = signal), button))
                    val original = Json.encodeToString(RemoteProfile.serializer(), profile)
                    val command = WidgetCommands.choices(profile).last()
                    assertFalse("$tag: $label", command.isPower(profile, context))
                    assertEquals("input", WidgetCommands.default(profile, context = context)?.buttonId)
                    assertEquals(label, command.displayLabel(profile, context))
                    assertEquals(original, Json.encodeToString(RemoteProfile.serializer(), profile))
                    val keyed = profile.copy(buttons = listOf(profile.buttons.first(), button.copy(key = ButtonKey.POWER)))
                    val keyedCommand = WidgetCommands.choices(keyed).last()
                    assertTrue("$tag: $label", keyedCommand.isPower(keyed, context))
                    assertEquals(button.id, WidgetCommands.default(keyed, context = context)?.buttonId)
                    assertEquals(label, keyedCommand.displayLabel(keyed, context))
                    val unrelated = profile.copy(buttons = listOf(button.copy(label = "$name settings")))
                    assertFalse(WidgetCommands.choices(unrelated).single().isPower(unrelated, context))
                }
            }
            val catalog = LegacyRemoteMigration.normalizeKeys(RemoteProfile("catalog", "Remote", buttons = listOf(
                RemoteButton("catalog", "电源键", sourceKeyType = 800, rawPattern = signal)
            ))).buttons.single()
            val profile = RemoteProfile("catalog_remote", "My remote", buttons = listOf(catalog))
            val command = WidgetCommands.choices(profile).single()
            assertTrue(command.isPower(profile, context))
            assertEquals(context.getString(R.string.control_power), command.displayLabel(profile, context))
        }
    }

    @Test fun catalogAliasNormalizationRequiresSourceMetadataAndPreservesUnknownLabels() {
        assertNull(localizedCatalogKeyLabel(RemoteButton("user", "电源键")))
        assertNull(localizedCatalogKeyLabel(RemoteButton("wrong-type", "前进", sourceKeyType = 825)))
        assertNull(localizedCatalogKeyLabel(RemoteButton("unknown", "My 前进_日本語", sourceKeyType = 824)))
        assertEquals("My 前进_日本語", localizedButtonLabel(RemoteButton("unknown", "My 前进_日本語", sourceKeyType = 824)))
        assertEquals("5", localizedCatalogKeyLabel(RemoteButton("numeric", "数字键 5", sourceKeyType = 5)))
        assertNull(localizedCatalogKeyLabel(RemoteButton("wrong-digit", "数字键 6", sourceKeyType = 5)))
        val alias = RemoteButton("catalog", "前进", sourceKeyType = 824, sourceSlot = "fast_forward")
        val learned = alias.withLearnedSignal(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        assertEquals("快进", localizedCatalogKeyLabel(learned))
        assertEquals(alias.label, learned.label)
        assertEquals(alias.sourceKeyType, learned.sourceKeyType)
        assertEquals(alias.sourceSlot, learned.sourceSlot)
    }

    @Test fun oldAndUserLabelsStayLiteralWhileDefaultMetadataSurvivesLearningAndJson() {
        val old = Json.decodeFromString<RemoteProfile>("""{"id":"old","name":"My remote","buttons":[{"id":"custom","label":"自定义_日本語"}]}""")
        val user = old.buttons.single()
        assertNull(user.builtinLabel)
        assertEquals(user.label, localizedButtonLabel(user))
        assertEquals("电源", localizedButtonLabel(RemoteButton("user-named-power", "电源", iconName = "power")))
        val defaults = CustomRemoteWizardViewModel.generateDefaultQueue(DeviceCategory.TV)
        assertTrue(defaults.all { it.builtinLabel == it.label })
        val source = RemoteButton("catalog", "音量+", sourceKeyType = 809, sourceSlot = "volume_up", builtinLabel = "音量+")
        val learned = source.withLearnedSignal(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        assertTrue(learned.isLearned)
        assertEquals(source.sourceKeyType, learned.sourceKeyType)
        assertEquals(source.sourceSlot, learned.sourceSlot)
        assertEquals(source.builtinLabel, learned.builtinLabel)
        val profile = old.copy(buttons = listOf(user, learned), updatedAt = 1_700_000_000_000L)
        val decoded = Json.decodeFromString<RemoteProfile>(Json.encodeToString(RemoteProfile.serializer(), profile))
        assertEquals(profile, decoded)
        assertNull(decoded.buttons.first().builtinLabel)
        assertEquals("音量+", decoded.buttons.last().builtinLabel)
    }

    @Test fun learnedPowerMetadataSurvivesJsonAndOverridesItsDisplayName() {
        val button = RemoteButton("builtin", "My custom name", builtinLabel = "电源")
            .withLearnedSignal(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        val profile = RemoteProfile("remote", "My remote", buttons = listOf(
            button.copy(id = "input", builtinLabel = "信源"), button))
        val restored = LegacyRemoteMigration.normalizeKeys(Json.decodeFromString<RemoteProfile>(Json.encodeToString(RemoteProfile.serializer(), profile)))
        assertEquals(button.id, WidgetCommands.default(restored)?.buttonId)
        assertEquals(button.label, restored.buttons.last().label)
        assertEquals(button.rawPattern, restored.buttons.last().rawPattern)
        assertEquals(ButtonKey.POWER, restored.buttons.last().key)
    }

    @Test fun stableKeyAndAcResourcesResolveInEverySupportedLanguageWithoutMutatingProfiles() {
        val app = RuntimeEnvironment.getApplication()
        val button = normalizedCatalogButton(RemoteButton("renamed", "My volume", builtinLabel = "音量+", key = ButtonKey.VOLUME_UP))
        val profile = RemoteProfile(
            "stable",
            "Stable",
            buttons = listOf(button),
            keySchemaVersion = 1,
            brandIdx = 42,
            brand = "品牌",
            updatedAt = 1_700_000_000_000L
        )
        val original = Json.encodeToString(RemoteProfile.serializer(), profile)
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            for (key in ButtonKey.entries) assertTrue("$tag: $key", context.getString(key.labelRes).isNotBlank())
            for (mode in AcMode.entries) assertEquals(localizedLabel(mode, context), context.getString(mode.labelRes))
            for (speed in AcFanSpeed.entries) assertEquals(localizedLabel(speed, context), context.getString(speed.labelRes))
            for (direction in AcWindDirection.entries) assertEquals(localizedLabel(direction, context), context.getString(direction.labelRes))
            for (display in AcTemperatureDisplay.entries) assertEquals(localizedLabel(display, context), context.getString(display.labelRes))
            for (action in AcAction.entries) assertEquals(localizedLabel(action, context), context.getString(action.labelRes))
            val brand = org.qinyan.rimoat.data.db.IrBrand(42, "品牌", "Brand", "b", 1)
            assertEquals(if (tag.startsWith("zh")) "品牌" else "Brand", profile.localizedBrand(brand, context))
            assertEquals("User brand", profile.copy(brand = "User brand").localizedBrand(brand, context))
            assertEquals("品牌", profile.copy(brandIdx = null).localizedBrand(brand, context))
        }
        val learned = button.withLearnedSignal(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560)))
        assertEquals(button.key, learned.key)
        assertEquals(button.label, learned.label)
        assertEquals(button.builtinLabel, learned.builtinLabel)
        assertEquals(original, Json.encodeToString(RemoteProfile.serializer(), profile))
        assertNotNull(ButtonKey.VOLUME_UP.icon)
        assertNull(ButtonKey.DIGIT_0.icon)
        assertNull(ButtonKey.OK.icon)
    }

    @Test fun traditionalChineseCatalogBrandsResolveAndLoadFromSqlite() = kotlinx.coroutines.runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val dbFile = app.getDatabasePath("catalog_v1.db")
        dbFile.parentFile!!.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("CREATE TABLE categories (id INTEGER, name_cn TEXT, name_en TEXT, code TEXT)")
            db.execSQL("INSERT INTO categories VALUES (1, '电视', 'TV', 'tv')")
            db.execSQL("CREATE TABLE brands (brand_idx INTEGER, name_cn TEXT, name_en TEXT, name_tw TEXT, pinyin TEXT)")
            db.execSQL("CREATE TABLE remotes (remote_id TEXT, category_id INTEGER, brand_idx INTEGER, brand_cn TEXT, brand_en TEXT)")
            db.execSQL("INSERT INTO brands VALUES (49, '飞利浦', 'Philips', '飛利浦', 'feilipu')")
            db.execSQL("INSERT INTO brands VALUES (25, '格力', 'Gree', '', 'geli')")
            db.execSQL("INSERT INTO remotes VALUES ('R_tv_49', 1, 49, '飞利浦', 'Philips')")
            db.execSQL("INSERT INTO remotes VALUES ('R_tv_25', 1, 25, '格力', 'Gree')")
        }
        app.getSharedPreferences("ir_db_meta", android.content.Context.MODE_PRIVATE).edit()
            .putInt("installed_db_version", CatalogUpgrade.VERSION).commit()

        val repoWithTw = org.qinyan.rimoat.data.db.IrDatabaseRepository(app)
        val byId = repoWithTw.getBrandsById(setOf(49, 25))
        assertEquals("飛利浦", byId[49]?.nameTw)
        assertEquals("", byId[25]?.nameTw)
        assertEquals("飛利浦", repoWithTw.getBrandsForCategory(1).first { it.brandIdx == 49 }.nameTw)
        assertEquals("飛利浦", repoWithTw.searchBrands("Philips").first { it.brandIdx == 49 }.nameTw)
        assertEquals("飛利浦", repoWithTw.getPopularBrands(limit = 50).first { it.brandIdx == 49 }.nameTw)

        val philips = byId.getValue(49)
        val gree = byId.getValue(25)
        val profile = RemoteProfile("p1", "Living room TV", brand = "飞利浦", brandIdx = 49)
        val twSavedProfile = RemoteProfile("p2", "Living room TV", brand = "飛利浦", brandIdx = 49)
        val greeProfile = RemoteProfile("p3", "Bedroom AC", brand = "格力", brandIdx = 25)
        for ((tag, expectedPhilips, expectedGree) in listOf(
            Triple("zh-Hant", "飛利浦", "格力"),
            Triple("zh-TW", "飛利浦", "格力"),
            Triple("zh-HK", "飛利浦", "格力"),
            Triple("zh-CN", "飞利浦", "格力"),
            Triple("en", "Philips", "Gree"),
            Triple("ja", "Philips", "Gree")
        )) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
            assertEquals(tag, expectedPhilips, profile.localizedBrand(philips, context))
            assertEquals(tag, expectedPhilips, twSavedProfile.localizedBrand(philips, context))
            assertEquals(tag, expectedGree, greeProfile.localizedBrand(gree, context))
            assertEquals(tag, "Custom Brand", profile.copy(brand = "Custom Brand").localizedBrand(philips, context))
        }
    }

    @Test fun catalogBrandQueriesFallbackWhenNameTwColumnIsAbsent() = kotlinx.coroutines.runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val dbFile = app.getDatabasePath("catalog_v1.db")
        dbFile.parentFile!!.mkdirs()
        if (dbFile.exists()) dbFile.delete()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("CREATE TABLE brands (brand_idx INTEGER, name_cn TEXT, name_en TEXT, pinyin TEXT)")
            db.execSQL("CREATE TABLE remotes (remote_id TEXT, category_id INTEGER, brand_idx INTEGER, brand_cn TEXT, brand_en TEXT)")
            db.execSQL("INSERT INTO brands VALUES (49, '飞利浦', 'Philips', 'feilipu')")
            db.execSQL("INSERT INTO remotes VALUES ('R_tv_49', 1, 49, '飞利浦', 'Philips')")
        }
        app.getSharedPreferences("ir_db_meta", android.content.Context.MODE_PRIVATE).edit()
            .putInt("installed_db_version", CatalogUpgrade.VERSION).commit()

        val repoWithoutTw = org.qinyan.rimoat.data.db.IrDatabaseRepository(app)
        assertEquals("", repoWithoutTw.getBrandsById(setOf(49))[49]?.nameTw)
        assertEquals("", repoWithoutTw.getBrandsForCategory(1).single().nameTw)
        assertEquals("", repoWithoutTw.searchBrands("Philips").single().nameTw)
        assertEquals("", repoWithoutTw.getPopularBrands(limit = 50).single().nameTw)
    }

}
