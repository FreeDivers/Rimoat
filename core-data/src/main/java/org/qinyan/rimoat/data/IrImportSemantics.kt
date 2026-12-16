package org.qinyan.rimoat.data

import java.util.Locale

/**
 * Resolves standard external IR button names (Flipper `.ir`, LIRC `.conf`, Pronto Hex) to stable
 * [ButtonKey] identities and infers a recommended [ApplianceType] from file/remote names and keys.
 */
object IrImportSemantics {
    private val SEPARATOR_REGEX = Regex("[\\s_\\-./:]+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val NAME_TOKEN_REGEX = Regex("[^a-z0-9]+")

    private val SNAKE_ALIASES: Map<String, ButtonKey> = mapOf(
        "power" to ButtonKey.POWER,
        "pwr" to ButtonKey.POWER,
        "power_key" to ButtonKey.POWER,
        "power_toggle" to ButtonKey.POWER,
        "standby" to ButtonKey.POWER,
        "power_on" to ButtonKey.POWER_ON,
        "pwr_on" to ButtonKey.POWER_ON,
        "turn_on" to ButtonKey.POWER_ON,
        "power_off" to ButtonKey.POWER_OFF,
        "pwr_off" to ButtonKey.POWER_OFF,
        "turn_off" to ButtonKey.POWER_OFF,
        "power2" to ButtonKey.SECOND_POWER,
        "power_2" to ButtonKey.SECOND_POWER,
        "vol_up" to ButtonKey.VOLUME_UP,
        "vol_plus" to ButtonKey.VOLUME_UP,
        "volume_up" to ButtonKey.VOLUME_UP,
        "volume_plus" to ButtonKey.VOLUME_UP,
        "vol_inc" to ButtonKey.VOLUME_UP,
        "vol_dn" to ButtonKey.VOLUME_DOWN,
        "vol_down" to ButtonKey.VOLUME_DOWN,
        "vol_minus" to ButtonKey.VOLUME_DOWN,
        "volume_down" to ButtonKey.VOLUME_DOWN,
        "volume_dn" to ButtonKey.VOLUME_DOWN,
        "volume_minus" to ButtonKey.VOLUME_DOWN,
        "vol_dec" to ButtonKey.VOLUME_DOWN,
        "mute" to ButtonKey.MUTE,
        "vol_mute" to ButtonKey.MUTE,
        "audio_mute" to ButtonKey.MUTE,
        "ch_next" to ButtonKey.CHANNEL_UP,
        "ch_up" to ButtonKey.CHANNEL_UP,
        "ch_plus" to ButtonKey.CHANNEL_UP,
        "channel_next" to ButtonKey.CHANNEL_UP,
        "channel_up" to ButtonKey.CHANNEL_UP,
        "channel_plus" to ButtonKey.CHANNEL_UP,
        "prog_up" to ButtonKey.CHANNEL_UP,
        "pg_up" to ButtonKey.CHANNEL_UP,
        "page_up" to ButtonKey.CHANNEL_UP,
        "ch_prev" to ButtonKey.CHANNEL_DOWN,
        "ch_dn" to ButtonKey.CHANNEL_DOWN,
        "ch_down" to ButtonKey.CHANNEL_DOWN,
        "ch_minus" to ButtonKey.CHANNEL_DOWN,
        "channel_prev" to ButtonKey.CHANNEL_DOWN,
        "channel_down" to ButtonKey.CHANNEL_DOWN,
        "channel_dn" to ButtonKey.CHANNEL_DOWN,
        "channel_minus" to ButtonKey.CHANNEL_DOWN,
        "prog_down" to ButtonKey.CHANNEL_DOWN,
        "pg_down" to ButtonKey.CHANNEL_DOWN,
        "page_down" to ButtonKey.CHANNEL_DOWN,
        "up" to ButtonKey.UP,
        "nav_up" to ButtonKey.UP,
        "dir_up" to ButtonKey.UP,
        "arrow_up" to ButtonKey.UP,
        "cursor_up" to ButtonKey.UP,
        "down" to ButtonKey.DOWN,
        "dn" to ButtonKey.DOWN,
        "nav_down" to ButtonKey.DOWN,
        "dir_down" to ButtonKey.DOWN,
        "arrow_down" to ButtonKey.DOWN,
        "cursor_down" to ButtonKey.DOWN,
        "left" to ButtonKey.LEFT,
        "nav_left" to ButtonKey.LEFT,
        "dir_left" to ButtonKey.LEFT,
        "arrow_left" to ButtonKey.LEFT,
        "cursor_left" to ButtonKey.LEFT,
        "right" to ButtonKey.RIGHT,
        "nav_right" to ButtonKey.RIGHT,
        "dir_right" to ButtonKey.RIGHT,
        "arrow_right" to ButtonKey.RIGHT,
        "cursor_right" to ButtonKey.RIGHT,
        "ok" to ButtonKey.OK,
        "enter" to ButtonKey.OK,
        "select" to ButtonKey.OK,
        "confirm" to ButtonKey.OK,
        "center" to ButtonKey.OK,
        "back" to ButtonKey.BACK,
        "return" to ButtonKey.BACK,
        "go_back" to ButtonKey.BACK,
        "home" to ButtonKey.HOME,
        "homepage" to ButtonKey.HOME,
        "smart" to ButtonKey.HOME,
        "menu" to ButtonKey.MENU,
        "main_menu" to ButtonKey.MENU,
        "top_menu" to ButtonKey.TOP_MENU,
        "popup_menu" to ButtonKey.POPUP_MENU,
        "source" to ButtonKey.SOURCE,
        "input" to ButtonKey.SOURCE,
        "input_source" to ButtonKey.SOURCE,
        "av" to ButtonKey.SOURCE,
        "av_input" to ButtonKey.SOURCE,
        "switchvideomode" to ButtonKey.SOURCE,
        "info" to ButtonKey.INFO,
        "exit" to ButtonKey.EXIT,
        "quit" to ButtonKey.EXIT,
        "recall" to ButtonKey.RECALL,
        "prev_ch" to ButtonKey.RECALL,
        "last" to ButtonKey.RECALL,
        "last_ch" to ButtonKey.RECALL,
        "play" to ButtonKey.PLAY,
        "pause" to ButtonKey.PAUSE,
        "play_pause" to ButtonKey.PLAY_PAUSE,
        "playpause" to ButtonKey.PLAY_PAUSE,
        "stop" to ButtonKey.STOP,
        "fast_forward" to ButtonKey.FAST_FORWARD,
        "fastforward" to ButtonKey.FAST_FORWARD,
        "ff" to ButtonKey.FAST_FORWARD,
        "fwd" to ButtonKey.FAST_FORWARD,
        "ffwd" to ButtonKey.FAST_FORWARD,
        "rewind" to ButtonKey.REWIND,
        "rew" to ButtonKey.REWIND,
        "fb" to ButtonKey.REWIND,
        "next" to ButtonKey.NEXT,
        "next_track" to ButtonKey.NEXT,
        "skip_next" to ButtonKey.NEXT,
        "nextsong" to ButtonKey.NEXT,
        "prev" to ButtonKey.PREVIOUS,
        "previous" to ButtonKey.PREVIOUS,
        "prev_track" to ButtonKey.PREVIOUS,
        "skip_prev" to ButtonKey.PREVIOUS,
        "previoussong" to ButtonKey.PREVIOUS,
        "record" to ButtonKey.RECORD,
        "rec" to ButtonKey.RECORD,
        "eject" to ButtonKey.EJECT,
        "ejectcd" to ButtonKey.EJECT,
        "ejectclosecd" to ButtonKey.EJECT,
        "open_close" to ButtonKey.EJECT,
        "focus_plus" to ButtonKey.FOCUS_PLUS,
        "focus_up" to ButtonKey.FOCUS_PLUS,
        "focus_in" to ButtonKey.FOCUS_PLUS,
        "focus_minus" to ButtonKey.FOCUS_MINUS,
        "focus_down" to ButtonKey.FOCUS_MINUS,
        "focus_dn" to ButtonKey.FOCUS_MINUS,
        "focus_out" to ButtonKey.FOCUS_MINUS,
        "zoom_in" to ButtonKey.ZOOM_IN,
        "zoom_plus" to ButtonKey.ZOOM_IN,
        "zoom_up" to ButtonKey.ZOOM_IN,
        "zoom_out" to ButtonKey.ZOOM_OUT,
        "zoom_minus" to ButtonKey.ZOOM_OUT,
        "zoom_down" to ButtonKey.ZOOM_OUT,
        "temp_up" to ButtonKey.TEMPERATURE_UP,
        "temp_plus" to ButtonKey.TEMPERATURE_UP,
        "temperature_up" to ButtonKey.TEMPERATURE_UP,
        "temperature_plus" to ButtonKey.TEMPERATURE_UP,
        "temp_down" to ButtonKey.TEMPERATURE_DOWN,
        "temp_dn" to ButtonKey.TEMPERATURE_DOWN,
        "temp_minus" to ButtonKey.TEMPERATURE_DOWN,
        "temperature_down" to ButtonKey.TEMPERATURE_DOWN,
        "temperature_minus" to ButtonKey.TEMPERATURE_DOWN,
        "fan_speed" to ButtonKey.FAN_SPEED,
        "speed" to ButtonKey.FAN_SPEED,
        "wind_speed" to ButtonKey.FAN_SPEED,
        "fan" to ButtonKey.FAN_SPEED,
        "airflow" to ButtonKey.AIRFLOW,
        "swing" to ButtonKey.SWING,
        "h_swing" to ButtonKey.HORIZONTAL_SWING,
        "horizontal_swing" to ButtonKey.HORIZONTAL_SWING,
        "v_swing" to ButtonKey.VERTICAL_SWING,
        "vertical_swing" to ButtonKey.VERTICAL_SWING,
        "oscillate" to ButtonKey.OSCILLATION,
        "oscillation" to ButtonKey.OSCILLATION,
        "osc" to ButtonKey.OSCILLATION,
        "wind_type" to ButtonKey.WIND_TYPE,
        "wind_mode" to ButtonKey.WIND_TYPE,
        "wind_direction" to ButtonKey.WIND_DIRECTION,
        "timer" to ButtonKey.TIMER,
        "time" to ButtonKey.TIMER,
        "mode" to ButtonKey.MODE,
        "light" to ButtonKey.LIGHT,
        "lamp" to ButtonKey.LIGHT,
        "led" to ButtonKey.LIGHT,
        "lights_toggle" to ButtonKey.LIGHT,
        "brightness" to ButtonKey.BRIGHTNESS,
        "bright" to ButtonKey.BRIGHTNESS,
        "sleep" to ButtonKey.SLEEP,
        "turbo" to ButtonKey.TURBO,
        "boost" to ButtonKey.TURBO,
        "eco" to ButtonKey.ECO,
        "ion" to ButtonKey.ION,
        "ionizer" to ButtonKey.ION,
        "anion" to ButtonKey.ION,
        "dry" to ButtonKey.DRY,
        "humidify" to ButtonKey.HUMIDIFY,
        "clean" to ButtonKey.CLEAN,
        "auto" to ButtonKey.AUTO,
        "lock" to ButtonKey.LOCK,
        "shutter" to ButtonKey.SHUTTER,
        "shoot" to ButtonKey.SHUTTER,
        "capture" to ButtonKey.SHUTTER,
        "subtitles" to ButtonKey.SUBTITLES,
        "subtitle" to ButtonKey.SUBTITLES,
        "sub" to ButtonKey.SUBTITLES,
        "audio" to ButtonKey.AUDIO_CHANNEL,
        "audio_channel" to ButtonKey.AUDIO_CHANNEL,
        "language" to ButtonKey.LANGUAGE,
        "osd" to ButtonKey.OSD,
        "title" to ButtonKey.TITLE,
        "freeze" to ButtonKey.FREEZE,
        "reset" to ButtonKey.RESET,
        "pip" to ButtonKey.PICTURE_IN_PICTURE,
        "picture_in_picture" to ButtonKey.PICTURE_IN_PICTURE,
        "settings" to ButtonKey.SETTINGS,
        "setup" to ButtonKey.SETTINGS,
        "config" to ButtonKey.SETTINGS,
        "favorite" to ButtonKey.FAVORITE,
        "favorites" to ButtonKey.FAVORITE,
        "fav" to ButtonKey.FAVORITE,
        "red" to ButtonKey.RED,
        "green" to ButtonKey.GREEN,
        "yellow" to ButtonKey.YELLOW,
        "blue" to ButtonKey.BLUE,
        "orange" to ButtonKey.ORANGE,
        "cyan" to ButtonKey.CYAN,
        "purple" to ButtonKey.PURPLE,
        "0" to ButtonKey.DIGIT_0,
        "1" to ButtonKey.DIGIT_1,
        "2" to ButtonKey.DIGIT_2,
        "3" to ButtonKey.DIGIT_3,
        "4" to ButtonKey.DIGIT_4,
        "5" to ButtonKey.DIGIT_5,
        "6" to ButtonKey.DIGIT_6,
        "7" to ButtonKey.DIGIT_7,
        "8" to ButtonKey.DIGIT_8,
        "9" to ButtonKey.DIGIT_9,
        "num_0" to ButtonKey.DIGIT_0,
        "num_1" to ButtonKey.DIGIT_1,
        "num_2" to ButtonKey.DIGIT_2,
        "num_3" to ButtonKey.DIGIT_3,
        "num_4" to ButtonKey.DIGIT_4,
        "num_5" to ButtonKey.DIGIT_5,
        "num_6" to ButtonKey.DIGIT_6,
        "num_7" to ButtonKey.DIGIT_7,
        "num_8" to ButtonKey.DIGIT_8,
        "num_9" to ButtonKey.DIGIT_9,
        "numeric_0" to ButtonKey.DIGIT_0,
        "numeric_1" to ButtonKey.DIGIT_1,
        "numeric_2" to ButtonKey.DIGIT_2,
        "numeric_3" to ButtonKey.DIGIT_3,
        "numeric_4" to ButtonKey.DIGIT_4,
        "numeric_5" to ButtonKey.DIGIT_5,
        "numeric_6" to ButtonKey.DIGIT_6,
        "numeric_7" to ButtonKey.DIGIT_7,
        "numeric_8" to ButtonKey.DIGIT_8,
        "numeric_9" to ButtonKey.DIGIT_9,
        "digit_0" to ButtonKey.DIGIT_0,
        "digit_1" to ButtonKey.DIGIT_1,
        "digit_2" to ButtonKey.DIGIT_2,
        "digit_3" to ButtonKey.DIGIT_3,
        "digit_4" to ButtonKey.DIGIT_4,
        "digit_5" to ButtonKey.DIGIT_5,
        "digit_6" to ButtonKey.DIGIT_6,
        "digit_7" to ButtonKey.DIGIT_7,
        "digit_8" to ButtonKey.DIGIT_8,
        "digit_9" to ButtonKey.DIGIT_9
    )

    private val COMPACT_ALIASES: Map<String, ButtonKey> = buildMap {
        for ((snake, key) in SNAKE_ALIASES) {
            val compact = snake.replace("_", "")
            if (compact.isNotEmpty() && compact !in this) {
                put(compact, key)
            }
        }
        put("volup", ButtonKey.VOLUME_UP)
        put("voldn", ButtonKey.VOLUME_DOWN)
        put("voldown", ButtonKey.VOLUME_DOWN)
        put("volumeup", ButtonKey.VOLUME_UP)
        put("volumedown", ButtonKey.VOLUME_DOWN)
        put("chup", ButtonKey.CHANNEL_UP)
        put("chdn", ButtonKey.CHANNEL_DOWN)
        put("chdown", ButtonKey.CHANNEL_DOWN)
        put("chnext", ButtonKey.CHANNEL_UP)
        put("chprev", ButtonKey.CHANNEL_DOWN)
        put("channelup", ButtonKey.CHANNEL_UP)
        put("channeldown", ButtonKey.CHANNEL_DOWN)
        put("focusplus", ButtonKey.FOCUS_PLUS)
        put("focusminus", ButtonKey.FOCUS_MINUS)
        put("tempup", ButtonKey.TEMPERATURE_UP)
        put("tempdown", ButtonKey.TEMPERATURE_DOWN)
        put("tempdn", ButtonKey.TEMPERATURE_DOWN)
    }

    /** Parses an external IR button label into a semantic [ButtonKey], or `null` when custom/unknown. */
    fun resolveButtonKey(rawLabel: String?): ButtonKey? {
        val trimmed = rawLabel?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        LegacyLabelMap.key(trimmed)?.let { return it }
        if (trimmed == "+10" || trimmed.equals("10+", ignoreCase = true)) return ButtonKey.PLUS_TEN

        var normalized = trimmed.lowercase(Locale.ROOT)
        // Preserve trailing +/- polarity before normalizing separators (e.g., "Vol+", "Focus -").
        normalized = when {
            normalized.endsWith("+") -> normalized.dropLast(1).trimEnd() + "_plus"
            normalized.endsWith("-") || normalized.endsWith("\u2212") -> normalized.dropLast(1).trimEnd() + "_minus"
            else -> normalized
        }
        // Handle interior + signs like "Focus+1"? Only replace standalone "+" with "_plus_".
        normalized = normalized.replace("+", "_plus_").replace("\u2212", "_minus_")
        var snake = SEPARATOR_REGEX.replace(normalized, "_").trim('_')
        for (prefix in listOf("key_", "btn_", "ir_")) {
            if (snake.startsWith(prefix) && snake.length > prefix.length) {
                snake = snake.removePrefix(prefix)
                break
            }
        }
        SNAKE_ALIASES[snake]?.let { return it }
        val compact = NON_ALNUM_REGEX.replace(snake, "")
        return COMPACT_ALIASES[compact]
    }

    /** Enriches an imported [RemoteButton] with parsed [ButtonKey] and [RemoteButton.builtinLabel]. */
    fun enrichButton(button: RemoteButton): RemoteButton {
        val resolvedKey = button.key ?: resolveButtonKey(button.label) ?: return button
        return button.copy(
            key = resolvedKey,
            builtinLabel = button.builtinLabel ?: resolvedKey.name
        )
    }

    /**
     * Infers a recommended [ApplianceType] from the remote/file name and parsed button set.
     * Explicit name cues take precedence, followed by distinctive button-key signatures.
     */
    fun inferApplianceType(
        remoteName: String?,
        fileName: String?,
        buttons: List<RemoteButton>
    ): ApplianceType {
        inferFromText(remoteName)?.let { return it }
        inferFromText(fileName?.substringBeforeLast('.'))?.let { return it }

        val keys = buttons.mapNotNullTo(HashSet()) { it.key ?: resolveButtonKey(it.label) }
        if (keys.isEmpty()) return ApplianceType.CUSTOM

        return when {
            ButtonKey.SHUTTER in keys || ButtonKey.SUB_SHUTTER in keys -> ApplianceType.CAMERA
            ButtonKey.FOCUS_PLUS in keys ||
                ButtonKey.FOCUS_MINUS in keys ||
                ButtonKey.ZOOM_IN in keys ||
                ButtonKey.ZOOM_OUT in keys ||
                ButtonKey.FREEZE in keys -> ApplianceType.PROJECTOR
            ButtonKey.KEEP_WARM in keys || ButtonKey.BATH_TIMER in keys -> ApplianceType.WATER_HEATER
            ButtonKey.TEMPERATURE_UP in keys ||
                ButtonKey.TEMPERATURE_DOWN in keys ||
                ButtonKey.QUICK_COOL in keys ||
                ButtonKey.QUICK_HEAT in keys ||
                ButtonKey.AUXILIARY_HEAT in keys -> ApplianceType.AC
            ButtonKey.ION in keys && (ButtonKey.FAN_SPEED in keys || ButtonKey.AUTO in keys || ButtonKey.CLEAN in keys) ->
                ApplianceType.AIR_PURIFIER
            ButtonKey.OSCILLATION in keys ||
                ButtonKey.SWING in keys ||
                ButtonKey.HORIZONTAL_SWING in keys ||
                ButtonKey.VERTICAL_SWING in keys ||
                ButtonKey.WIND_TYPE in keys ||
                ButtonKey.AIRFLOW in keys ||
                ButtonKey.FAN_SPEED in keys -> ApplianceType.FAN
            ButtonKey.BRIGHTNESS in keys &&
                ButtonKey.CHANNEL_UP !in keys &&
                ButtonKey.VOLUME_UP !in keys -> ApplianceType.LIGHT
            ButtonKey.EJECT in keys &&
                (ButtonKey.PLAY in keys || ButtonKey.PAUSE in keys || ButtonKey.PLAY_PAUSE in keys || ButtonKey.STOP in keys) ->
                ApplianceType.DVD
            ButtonKey.CHANNEL_UP in keys || ButtonKey.CHANNEL_DOWN in keys -> ApplianceType.TV
            (ButtonKey.VOLUME_UP in keys || ButtonKey.VOLUME_DOWN in keys) &&
                (ButtonKey.PLAY in keys || ButtonKey.PAUSE in keys || ButtonKey.PLAY_PAUSE in keys ||
                    ButtonKey.STOP in keys || ButtonKey.NEXT in keys || ButtonKey.PREVIOUS in keys) &&
                ButtonKey.SOURCE !in keys -> ApplianceType.AUDIO
            (ButtonKey.VOLUME_UP in keys || ButtonKey.VOLUME_DOWN in keys) &&
                (ButtonKey.SOURCE in keys || ButtonKey.MUTE in keys || ButtonKey.MENU in keys ||
                    ButtonKey.DIGIT_0 in keys || ButtonKey.DIGIT_1 in keys) -> ApplianceType.TV
            ButtonKey.UP in keys && ButtonKey.DOWN in keys &&
                ButtonKey.LEFT in keys && ButtonKey.RIGHT in keys &&
                ButtonKey.OK in keys && (ButtonKey.HOME in keys || ButtonKey.BACK in keys) ->
                ApplianceType.STREAMING_BOX
            else -> ApplianceType.CUSTOM
        }
    }

    private fun inferFromText(raw: String?): ApplianceType? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = text.lowercase(Locale.ROOT)

        // Multi-word / Chinese explicit cues first (more specific before broader categories).
        when {
            "空气净化" in text || "空氣清淨" in text || "净化器" in text || "清淨機" in text ||
                "空気清浄" in text || "air purifier" in lower || "air_purifier" in lower || "air-purifier" in lower ->
                return ApplianceType.AIR_PURIFIER
            "热水器" in text || "熱水器" in text || "給湯器" in text ||
                "water heater" in lower || "water_heater" in lower || "water-heater" in lower ->
                return ApplianceType.WATER_HEATER
            "扫地" in text || "掃地" in text || "吸尘" in text || "掃除機" in text ||
                "robot vacuum" in lower || "robot_vacuum" in lower || "robot-vacuum" in lower ->
                return ApplianceType.ROBOT_VACUUM
            "投影" in text || "プロジェクタ" in text -> return ApplianceType.PROJECTOR
            "机顶盒" in text || "機上盒" in text || "セットトップ" in text ||
                "set top box" in lower || "set_top_box" in lower || "set-top-box" in lower ->
                return ApplianceType.SET_TOP_BOX
            "网络盒子" in text || "網路盒子" in text || "电视盒" in text || "電視盒" in text ||
                "streaming box" in lower || "tv box" in lower || "tv_box" in lower || "tv-box" in lower ||
                "mi box" in lower || "mibox" in lower || "apple tv" in lower || "appletv" in lower ||
                "fire tv" in lower || "firetv" in lower ->
                return ApplianceType.STREAMING_BOX
            "空调" in text || "空調" in text || "冷氣" in text || "エアコン" in text ||
                "air conditioner" in lower || "air_conditioner" in lower || "air-conditioner" in lower ||
                "aircon" in lower || "air_con" in lower ->
                return ApplianceType.AC
            "风扇" in text || "電扇" in text || "風扇" in text || "扇風機" in text -> return ApplianceType.FAN
            "音响" in text || "音響" in text || "功放" in text || "スピーカー" in text || "アンプ" in text ->
                return ApplianceType.AUDIO
            "相机" in text || "相機" in text || "单反" in text || "カメラ" in text -> return ApplianceType.CAMERA
            "灯" in text || "燈" in text || "照明" in text || "开关" in text || "開關" in text ->
                return ApplianceType.LIGHT
            "电视" in text || "電視" in text || "テレビ" in text -> return ApplianceType.TV
        }

        val tokens = NAME_TOKEN_REGEX.split(lower).filter { it.isNotEmpty() }.toSet()
        return when {
            "purifier" in tokens -> ApplianceType.AIR_PURIFIER
            "heater" in tokens -> ApplianceType.WATER_HEATER
            "vacuum" in tokens || "roomba" in tokens -> ApplianceType.ROBOT_VACUUM
            "projector" in tokens || "beamer" in tokens || "pjt" in tokens -> ApplianceType.PROJECTOR
            "iptv" in tokens -> ApplianceType.IPTV
            "stb" in tokens || "cable" in tokens || "dvb" in tokens || "sat" in tokens -> ApplianceType.SET_TOP_BOX
            "ott" in tokens || "roku" in tokens || "shield" in tokens -> ApplianceType.STREAMING_BOX
            "dvd" in tokens || "bluray" in tokens || "vcd" in tokens -> ApplianceType.DVD
            "camera" in tokens || "dslr" in tokens || "cam" in tokens -> ApplianceType.CAMERA
            "light" in tokens || "lamp" in tokens || "led" in tokens || "bulb" in tokens || "switch" in tokens ->
                ApplianceType.LIGHT
            "ac" in tokens || "hvac" in tokens -> ApplianceType.AC
            "fan" in tokens -> ApplianceType.FAN
            "audio" in tokens || "amp" in tokens || "amplifier" in tokens || "avr" in tokens ||
                "receiver" in tokens || "soundbar" in tokens || "speaker" in tokens || "hifi" in tokens ||
                "stereo" in tokens -> ApplianceType.AUDIO
            "tv" in tokens || "television" in tokens || "oled" in tokens || "qled" in tokens -> ApplianceType.TV
            else -> null
        }
    }
}
