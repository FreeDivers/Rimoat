package org.qinyan.rimoat.ui.components

import androidx.annotation.StringRes
import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import org.qinyan.rimoat.ui.motion.AppMotion
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import androidx.compose.ui.platform.testTag

/** The indicator and gestures use one PagerState; each page owns its vertical scroll state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteControlPages(
    hasMore: Boolean,
    labels: List<String> = listOf(stringResource(R.string.control_regular_page), stringResource(R.string.control_more_page)),
    selectedPage: Int = 0,
    onPageSelected: (Int) -> Unit = {},
    content: @Composable (more: Boolean) -> Unit
) {
    if (!hasMore) { content(false); return }
    val pageScrollSpec = AppMotion.pageSpatialSpec<Float>()
    val pager = rememberPagerState(initialPage = selectedPage, pageCount = { 2 })
    LaunchedEffect(selectedPage) { if (pager.currentPage != selectedPage) pager.scrollToPage(selectedPage) }
    val currentOnPageSelected by rememberUpdatedState(onPageSelected)
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { currentOnPageSelected(it) }
    }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        ExpressivePageSwitcher(
            labels = labels,
            selectedIndex = pager.currentPage,
            onSelect = { index ->
                scope.launch { pager.animateScrollToPage(index, animationSpec = pageScrollSpec) }
            },
            pagePosition = { pager.currentPage + pager.currentPageOffsetFraction }
        )
        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("remote_pages"),
            flingBehavior = PagerDefaults.flingBehavior(state = pager, snapAnimationSpec = pageScrollSpec),
            key = { it }
        ) { page ->
            content(page == 1)
        }
    }
}

data class TvStandardKeys(
    val power: RemoteButton? = null,
    val source: RemoteButton? = null,
    val mute: RemoteButton? = null,
    val up: RemoteButton? = null,
    val down: RemoteButton? = null,
    val left: RemoteButton? = null,
    val right: RemoteButton? = null,
    val ok: RemoteButton? = null,
    val back: RemoteButton? = null,
    val home: RemoteButton? = null,
    val menu: RemoteButton? = null,
    val volUp: RemoteButton? = null,
    val volDown: RemoteButton? = null,
    val chUp: RemoteButton? = null,
    val chDown: RemoteButton? = null
) {
    val dpad: Map<DpadDirection, RemoteButton>
        get() = buildMap {
            up?.let { put(DpadDirection.UP, it) }
            down?.let { put(DpadDirection.DOWN, it) }
            left?.let { put(DpadDirection.LEFT, it) }
            right?.let { put(DpadDirection.RIGHT, it) }
            ok?.let { put(DpadDirection.OK, it) }
        }
    val dpadButtons: List<RemoteButton> get() = listOfNotNull(up, down, left, right, ok)
    val navigation: List<RemoteButton> get() = listOfNotNull(back, home, menu)
    val rockers: List<RemoteButton> get() = listOfNotNull(volUp, volDown, chUp, chDown)
    val all: List<RemoteButton>
        get() = listOfNotNull(
            power, source, mute, up, down, left, right, ok, back, home, menu, volUp, volDown, chUp, chDown
        )

    fun dpadButton(direction: DpadDirection): RemoteButton? = when (direction) {
        DpadDirection.UP -> up
        DpadDirection.DOWN -> down
        DpadDirection.LEFT -> left
        DpadDirection.RIGHT -> right
        DpadDirection.OK -> ok
    }
}

private fun Map<DpadDirection, RemoteButton>.hasDisplayableDpad(): Boolean =
    keys.count { it in DpadDirection.cardinal } >= 2

private fun List<RemoteButton>.firstPreferred(key: ButtonKey, used: Set<String> = emptySet()): RemoteButton? {
    val matches = filter { it.id !in used && it.key == key }
    return if (key == ButtonKey.SOURCE) {
        matches.firstOrNull { it.sourceKeyType != 2003 } ?: matches.firstOrNull()
    } else {
        matches.firstOrNull()
    }
}

/** Same classification supplies both page availability and the controls drawn on the first page. */
fun tvStandardButtons(profile: RemoteProfile): TvStandardKeys {
    fun find(key: ButtonKey, legacyMatch: (RemoteButton) -> Boolean) =
        profile.buttons.firstPreferred(key)
            ?: profile.buttons.firstOrNull { it.key == null && legacyMatch(it) }
    return TvStandardKeys(
        power = profile.buttons.firstOrNull { it.isPowerKey() },
        source = find(ButtonKey.SOURCE) { "source" in it.id },
        mute = find(ButtonKey.MUTE) { "mute" in it.id },
        up = find(ButtonKey.UP) { it.id == "tv_up" || it.id == "direction_up" },
        down = find(ButtonKey.DOWN) { it.id == "tv_down" || it.id == "direction_down" },
        left = find(ButtonKey.LEFT) { it.id == "tv_left" || it.id == "direction_left" },
        right = find(ButtonKey.RIGHT) { it.id == "tv_right" || it.id == "direction_right" },
        ok = find(ButtonKey.OK) { it.id == "tv_ok" || it.id == "direction_ok" },
        back = find(ButtonKey.BACK) { "back" in it.id },
        home = find(ButtonKey.HOME) { "home" in it.id },
        menu = find(ButtonKey.MENU) { "menu" in it.id },
        volUp = find(ButtonKey.VOLUME_UP) { "vol_up" in it.id },
        volDown = find(ButtonKey.VOLUME_DOWN) { "vol_down" in it.id },
        chUp = find(ButtonKey.CHANNEL_UP) { "ch_up" in it.id },
        chDown = find(ButtonKey.CHANNEL_DOWN) { "ch_down" in it.id }
    )
}

/** Set-top box and IPTV primary quick-access keys promoted to the main control page. */
data class StbQuickKeys(
    val colorKeys: List<RemoteButton> = emptyList(),
    val programQuick: List<RemoteButton> = emptyList()
) {
    val all: List<RemoteButton> get() = colorKeys + programQuick
    val isEmpty: Boolean get() = colorKeys.isEmpty() && programQuick.isEmpty()
}

private val STB_COLOR_KEY_ORDER = listOf(
    ButtonKey.RED,
    ButtonKey.GREEN,
    ButtonKey.YELLOW,
    ButtonKey.BLUE
)

private val STB_PROGRAM_QUICK_ORDER = listOf(
    ButtonKey.RECALL,
    ButtonKey.INFO,
    ButtonKey.FAVORITE,
    ButtonKey.AUDIO_CHANNEL,
    ButtonKey.EXIT
)

fun stbQuickButtons(profile: RemoteProfile): StbQuickKeys {
    val type = profile.effectiveApplianceType()
    if (type != ApplianceType.SET_TOP_BOX && type != ApplianceType.IPTV) return StbQuickKeys()
    val standardIds = tvStandardButtons(profile).all.mapTo(mutableSetOf()) { it.id }
    val remaining = profile.buttons.filter { it.id !in standardIds && remoteButtonNumber(it) == null }
    val hasCustomOrder = profile.panelLayout.order.isNotEmpty()
    val colorKeys = STB_COLOR_KEY_ORDER.mapNotNull { key ->
        remaining.firstOrNull { it.key == key }
    }.let { list ->
        if (hasCustomOrder) list.sortedBy { profile.panelLayout.rank(panelKey(it)) } else list
    }
    val usedIds = colorKeys.mapTo(mutableSetOf()) { it.id }
    val programQuick = STB_PROGRAM_QUICK_ORDER.mapNotNull { key ->
        remaining.firstOrNull { it.id !in usedIds && it.key == key }
    }.let { list ->
        if (hasCustomOrder) list.sortedBy { profile.panelLayout.rank(panelKey(it)) } else list
    }
    return StbQuickKeys(colorKeys = colorKeys, programQuick = programQuick)
}

private val STREAMING_QUICK_ORDER = listOf(
    ButtonKey.PLAY_PAUSE,
    ButtonKey.PLAY,
    ButtonKey.PAUSE,
    ButtonKey.REWIND,
    ButtonKey.FAST_FORWARD,
    ButtonKey.SETTINGS
)

fun streamingBoxQuickButtons(profile: RemoteProfile): List<RemoteButton> {
    if (profile.effectiveApplianceType() != ApplianceType.STREAMING_BOX) return emptyList()
    val standardIds = tvStandardButtons(profile).all.mapTo(mutableSetOf()) { it.id }
    val remaining = profile.buttons.filter { it.id !in standardIds && remoteButtonNumber(it) == null }
    val picked = STREAMING_QUICK_ORDER.mapNotNull { key ->
        remaining.firstOrNull { it.key == key }
    }
    return if (profile.panelLayout.order.isNotEmpty()) {
        picked.sortedBy { profile.panelLayout.rank(panelKey(it)) }
    } else {
        picked
    }
}

/** Structured main-screen partition for Audio/Amplifier and DVD remotes. */
data class MediaApplianceKeys(
    val header: List<RemoteButton> = emptyList(),
    val volUp: RemoteButton? = null,
    val volDown: RemoteButton? = null,
    val transport: List<RemoteButton> = emptyList(),
    val dpad: Map<DpadDirection, RemoteButton> = emptyMap(),
    val navigation: List<RemoteButton> = emptyList(),
    val numbers: List<RemoteButton> = emptyList(),
    val fallbackMain: List<RemoteButton> = emptyList()
) {
    val hasFullDpad: Boolean get() = dpad.keys.containsAll(DpadDirection.cardinal)
    val hasDpad: Boolean get() = dpad.hasDisplayableDpad()
    val volume: List<RemoteButton> get() = listOfNotNull(volUp, volDown)
    val usedIds: Set<String>
        get() = (header + volume + transport + (if (hasDpad) dpad.values else emptyList()) +
            navigation + numbers + fallbackMain).mapTo(mutableSetOf()) { it.id }
}

private val MEDIA_HEADER_KEYS = listOf(
    ButtonKey.SOURCE,
    ButtonKey.MUTE,
    ButtonKey.VIDEO,
    ButtonKey.SIGNAL,
    ButtonKey.SWITCH
)

private val MEDIA_TRANSPORT_KEYS = listOf(
    ButtonKey.PLAY_PAUSE,
    ButtonKey.PLAY,
    ButtonKey.PAUSE,
    ButtonKey.STOP,
    ButtonKey.PREVIOUS,
    ButtonKey.NEXT,
    ButtonKey.REWIND,
    ButtonKey.FAST_FORWARD,
    ButtonKey.EJECT,
    ButtonKey.RECORD,
    ButtonKey.SLOW_PLAY
)

private val MEDIA_NAV_KEYS = listOf(
    ButtonKey.BACK,
    ButtonKey.HOME,
    ButtonKey.MENU,
    ButtonKey.TOP_MENU,
    ButtonKey.POPUP_MENU,
    ButtonKey.EXIT,
    ButtonKey.TITLE
)

fun mediaApplianceButtons(profile: RemoteProfile): MediaApplianceKeys {
    val buttons = profile.buttons.distinctBy { it.id }
    val hasCustomOrder = profile.panelLayout.order.isNotEmpty()
    val used = mutableSetOf<String>()
    fun takeMatching(keys: List<ButtonKey>, preservePowerFirst: Boolean = false): List<RemoteButton> {
        val list = keys.mapNotNull { key -> buttons.firstPreferred(key, used) }
        list.forEach { used += it.id }
        return if (hasCustomOrder && !preservePowerFirst) list.sortedBy { profile.panelLayout.rank(panelKey(it)) } else list
    }

    val power = buttons.firstOrNull { it.isPowerKey() }?.also { used += it.id }
    val headerRest = takeMatching(MEDIA_HEADER_KEYS)
    val header = listOfNotNull(power) + headerRest
    val volUp = buttons.firstOrNull { it.id !in used && it.key == ButtonKey.VOLUME_UP }?.also { used += it.id }
    val volDown = buttons.firstOrNull { it.id !in used && it.key == ButtonKey.VOLUME_DOWN }?.also { used += it.id }
    val transport = takeMatching(MEDIA_TRANSPORT_KEYS)
    val dpadCandidates = genericDirectionButtons(buttons.filter { it.id !in used })
    val dpad = if (dpadCandidates.hasDisplayableDpad()) {
        dpadCandidates.values.forEach { used += it.id }
        dpadCandidates
    } else {
        emptyMap()
    }
    val navigation = takeMatching(MEDIA_NAV_KEYS)
    val numbers = buttons.filter { it.id !in used && remoteButtonNumber(it) != null }
        .also { list -> list.forEach { used += it.id } }

    val hasStructured = (headerRest + listOfNotNull(volUp, volDown) + transport + navigation).isNotEmpty()
    val fallbackMain = if (!hasStructured) {
        buttons.filter { it.id !in used }.take(MAIN_PANEL_KEY_COUNT)
    } else {
        emptyList()
    }
    return MediaApplianceKeys(
        header = header,
        volUp = volUp,
        volDown = volDown,
        transport = transport,
        dpad = dpad,
        navigation = navigation,
        numbers = numbers,
        fallbackMain = fallbackMain
    )
}

/** Structured main-screen partition for Projector remotes. */
data class ProjectorApplianceKeys(
    val header: List<RemoteButton> = emptyList(),
    val focus: List<RemoteButton> = emptyList(),
    val zoomAndPicture: List<RemoteButton> = emptyList(),
    val dpad: Map<DpadDirection, RemoteButton> = emptyMap(),
    val navigation: List<RemoteButton> = emptyList(),
    val volUp: RemoteButton? = null,
    val volDown: RemoteButton? = null,
    val numbers: List<RemoteButton> = emptyList(),
    val fallbackMain: List<RemoteButton> = emptyList()
) {
    val hasFullDpad: Boolean get() = dpad.keys.containsAll(DpadDirection.cardinal)
    val hasDpad: Boolean get() = dpad.hasDisplayableDpad()
    val volume: List<RemoteButton> get() = listOfNotNull(volUp, volDown)
    val usedIds: Set<String>
        get() = (header + focus + zoomAndPicture + (if (hasDpad) dpad.values else emptyList()) +
            navigation + volume + numbers + fallbackMain).mapTo(mutableSetOf()) { it.id }
}

private val PROJECTOR_HEADER_KEYS = listOf(
    ButtonKey.SOURCE,
    ButtonKey.SIGNAL,
    ButtonKey.VIDEO,
    ButtonKey.COMPUTER,
    ButtonKey.MUTE
)

private val PROJECTOR_FOCUS_KEYS = listOf(
    ButtonKey.FOCUS_PLUS,
    ButtonKey.FOCUS_MINUS
)

private val PROJECTOR_ZOOM_PICTURE_KEYS = listOf(
    ButtonKey.ZOOM_IN,
    ButtonKey.ZOOM_OUT,
    ButtonKey.FREEZE,
    ButtonKey.BRIGHTNESS,
    ButtonKey.OSD,
    ButtonKey.AUTO,
    ButtonKey.PICTURE_IN_PICTURE,
    ButtonKey.RESET
)

private val PROJECTOR_NAV_KEYS = listOf(
    ButtonKey.BACK,
    ButtonKey.HOME,
    ButtonKey.MENU,
    ButtonKey.EXIT,
    ButtonKey.SETTINGS,
    ButtonKey.INFO
)

fun projectorApplianceButtons(profile: RemoteProfile): ProjectorApplianceKeys {
    val buttons = profile.buttons.distinctBy { it.id }
    val hasCustomOrder = profile.panelLayout.order.isNotEmpty()
    val used = mutableSetOf<String>()
    fun takeMatching(keys: List<ButtonKey>): List<RemoteButton> {
        val list = keys.mapNotNull { key -> buttons.firstPreferred(key, used) }
        list.forEach { used += it.id }
        return if (hasCustomOrder) list.sortedBy { profile.panelLayout.rank(panelKey(it)) } else list
    }

    val power = buttons.firstOrNull { it.isPowerKey() }?.also { used += it.id }
    val headerRest = takeMatching(PROJECTOR_HEADER_KEYS)
    val header = listOfNotNull(power) + headerRest
    val focus = takeMatching(PROJECTOR_FOCUS_KEYS)
    val zoomAndPicture = takeMatching(PROJECTOR_ZOOM_PICTURE_KEYS)
    val dpadCandidates = genericDirectionButtons(buttons.filter { it.id !in used })
    val dpad = if (dpadCandidates.hasDisplayableDpad()) {
        dpadCandidates.values.forEach { used += it.id }
        dpadCandidates
    } else {
        emptyMap()
    }
    val navigation = takeMatching(PROJECTOR_NAV_KEYS)
    val volUp = buttons.firstOrNull { it.id !in used && it.key == ButtonKey.VOLUME_UP }?.also { used += it.id }
    val volDown = buttons.firstOrNull { it.id !in used && it.key == ButtonKey.VOLUME_DOWN }?.also { used += it.id }
    val numbers = buttons.filter { it.id !in used && remoteButtonNumber(it) != null }
        .also { list -> list.forEach { used += it.id } }

    val hasStructured = (headerRest + focus + zoomAndPicture + navigation + listOfNotNull(volUp, volDown)).isNotEmpty()
    val fallbackMain = if (!hasStructured) {
        buttons.filter { it.id !in used }.take(MAIN_PANEL_KEY_COUNT)
    } else {
        emptyList()
    }
    return ProjectorApplianceKeys(
        header = header,
        focus = focus,
        zoomAndPicture = zoomAndPicture,
        dpad = dpad,
        navigation = navigation,
        volUp = volUp,
        volDown = volDown,
        numbers = numbers,
        fallbackMain = fallbackMain
    )
}

/** Structured main-screen partition for Light / Switch remotes. */
data class LightApplianceKeys(
    val power: List<RemoteButton> = emptyList(),
    val brightness: List<RemoteButton> = emptyList(),
    val modeAndColor: List<RemoteButton> = emptyList(),
    val dpad: Map<DpadDirection, RemoteButton> = emptyMap(),
    val numbers: List<RemoteButton> = emptyList(),
    val fallbackMain: List<RemoteButton> = emptyList()
) {
    val hasFullDpad: Boolean get() = dpad.keys.containsAll(DpadDirection.cardinal)
    val hasDpad: Boolean get() = dpad.hasDisplayableDpad()
    val usedIds: Set<String>
        get() = (power + brightness + modeAndColor + (if (hasDpad) dpad.values else emptyList()) +
            numbers + fallbackMain).mapTo(mutableSetOf()) { it.id }
}

private val LIGHT_POWER_KEYS = listOf(
    ButtonKey.POWER,
    ButtonKey.POWER_ON,
    ButtonKey.POWER_OFF,
    ButtonKey.SECOND_POWER,
    ButtonKey.SWITCH
)

private val LIGHT_BRIGHTNESS_KEYS = listOf(
    ButtonKey.BRIGHTNESS,
    ButtonKey.CONTINUOUS_UP,
    ButtonKey.CONTINUOUS_DOWN,
    ButtonKey.TEMPERATURE_UP,
    ButtonKey.TEMPERATURE_DOWN,
    ButtonKey.CONTINUOUS_LEFT,
    ButtonKey.CONTINUOUS_RIGHT
)

private val LIGHT_MODE_COLOR_KEYS = listOf(
    ButtonKey.MODE,
    ButtonKey.LIGHT,
    ButtonKey.SLEEP,
    ButtonKey.TIMER,
    ButtonKey.AUTO,
    ButtonKey.RED,
    ButtonKey.GREEN,
    ButtonKey.BLUE,
    ButtonKey.YELLOW,
    ButtonKey.ORANGE,
    ButtonKey.CYAN,
    ButtonKey.PURPLE,
    ButtonKey.MEMORY,
    ButtonKey.MEMORY_1,
    ButtonKey.MEMORY_2,
    ButtonKey.LOCK
)

fun lightApplianceButtons(profile: RemoteProfile): LightApplianceKeys {
    val buttons = profile.buttons.distinctBy { it.id }
    val hasCustomOrder = profile.panelLayout.order.isNotEmpty()
    val used = mutableSetOf<String>()
    fun takeMatching(keys: List<ButtonKey>, allowMultiplePower: Boolean = false): List<RemoteButton> {
        val list = if (allowMultiplePower) {
            buttons.filter { it.id !in used && it.key in keys }
        } else {
            keys.mapNotNull { key -> buttons.firstOrNull { it.id !in used && it.key == key } }
        }
        list.forEach { used += it.id }
        return if (hasCustomOrder && !allowMultiplePower) {
            list.sortedBy { profile.panelLayout.rank(panelKey(it)) }
        } else {
            list
        }
    }

    val power = takeMatching(LIGHT_POWER_KEYS, allowMultiplePower = true)
    val brightness = takeMatching(LIGHT_BRIGHTNESS_KEYS)
    val modeAndColor = takeMatching(LIGHT_MODE_COLOR_KEYS)
    val dpadCandidates = genericDirectionButtons(buttons.filter { it.id !in used })
    val dpad = if (dpadCandidates.hasDisplayableDpad()) {
        dpadCandidates.values.forEach { used += it.id }
        dpadCandidates
    } else {
        emptyMap()
    }
    val numbers = buttons.filter { it.id !in used && remoteButtonNumber(it) != null }
        .also { list -> list.forEach { used += it.id } }

    val hasStructured = (brightness + modeAndColor).isNotEmpty()
    val fallbackMain = if (!hasStructured) {
        buttons.filter { it.id !in used }.take(MAIN_PANEL_KEY_COUNT)
    } else {
        emptyList()
    }
    return LightApplianceKeys(
        power = power,
        brightness = brightness,
        modeAndColor = modeAndColor,
        dpad = dpad,
        numbers = numbers,
        fallbackMain = fallbackMain
    )
}

/** Named functional section displayed on the main control screen for grouped smart appliances. */
data class ApplianceControlSection(
    @StringRes val titleRes: Int,
    val buttons: List<RemoteButton>
)

data class GroupedApplianceKeys(
    val power: List<RemoteButton> = emptyList(),
    val dpad: Map<DpadDirection, RemoteButton> = emptyMap(),
    val sections: List<ApplianceControlSection> = emptyList(),
    val numbers: List<RemoteButton> = emptyList(),
    val fallbackMain: List<RemoteButton> = emptyList()
) {
    val hasFullDpad: Boolean get() = dpad.keys.containsAll(DpadDirection.cardinal)
    val hasDpad: Boolean get() = dpad.hasDisplayableDpad()
    val sectionButtons: List<RemoteButton> get() = sections.flatMap { it.buttons }
    val usedIds: Set<String>
        get() = (power + (if (hasDpad) dpad.values else emptyList()) + sectionButtons + numbers + fallbackMain)
            .mapTo(mutableSetOf()) { it.id }
}

private val FAN_AIRFLOW_KEYS = listOf(
    ButtonKey.FAN_SPEED,
    ButtonKey.AIRFLOW,
    ButtonKey.OSCILLATION,
    ButtonKey.SWING,
    ButtonKey.VERTICAL_SWING,
    ButtonKey.HORIZONTAL_SWING,
    ButtonKey.WIND_DIRECTION,
    ButtonKey.WIND_TYPE,
    ButtonKey.COOL_WIND,
    ButtonKey.CONTINUOUS_UP,
    ButtonKey.CONTINUOUS_DOWN
)

private val FAN_MODE_TIMER_KEYS = listOf(
    ButtonKey.MODE,
    ButtonKey.TIMER,
    ButtonKey.SLEEP,
    ButtonKey.TURBO,
    ButtonKey.AUTO
)

private val PURIFIER_AIRFLOW_KEYS = listOf(
    ButtonKey.FAN_SPEED,
    ButtonKey.AIRFLOW,
    ButtonKey.MODE,
    ButtonKey.AUTO,
    ButtonKey.TURBO,
    ButtonKey.SLEEP,
    ButtonKey.ECO,
    ButtonKey.COMFORT,
    ButtonKey.WIND_TYPE,
    ButtonKey.OSCILLATION,
    ButtonKey.SWING,
    ButtonKey.MUTE
)

private val PURIFIER_AIR_KEYS = listOf(
    ButtonKey.ION,
    ButtonKey.HUMIDIFY,
    ButtonKey.VENTILATION,
    ButtonKey.DRY,
    ButtonKey.CLEAN,
    ButtonKey.LIGHT,
    ButtonKey.TEMPERATURE_DISPLAY,
    ButtonKey.LOCK,
    ButtonKey.TIMER,
    ButtonKey.RESET
)

private val HEATER_TEMP_KEYS = listOf(
    ButtonKey.TEMPERATURE_UP,
    ButtonKey.TEMPERATURE_DOWN,
    ButtonKey.CONTINUOUS_UP,
    ButtonKey.CONTINUOUS_DOWN,
    ButtonKey.KEEP_WARM,
    ButtonKey.QUICK_HEAT,
    ButtonKey.AUXILIARY_HEAT,
    ButtonKey.TURBO
)

private val HEATER_SCHEDULE_KEYS = listOf(
    ButtonKey.MODE,
    ButtonKey.BATH_TIMER,
    ButtonKey.TIMER,
    ButtonKey.ECO,
    ButtonKey.COMFORT,
    ButtonKey.AUTO,
    ButtonKey.SLEEP,
    ButtonKey.MEMORY,
    ButtonKey.MEMORY_1,
    ButtonKey.MEMORY_2,
    ButtonKey.LOCK,
    ButtonKey.TEMPERATURE_DISPLAY,
    ButtonKey.CLEAN
)

private val VACUUM_POWER_KEYS = listOf(
    ButtonKey.POWER,
    ButtonKey.POWER_ON,
    ButtonKey.POWER_OFF,
    ButtonKey.PLAY_PAUSE,
    ButtonKey.PLAY,
    ButtonKey.PAUSE,
    ButtonKey.STOP
)

private val VACUUM_CLEAN_KEYS = listOf(
    ButtonKey.CLEAN,
    ButtonKey.AUTO,
    ButtonKey.MODE,
    ButtonKey.FAN_SPEED,
    ButtonKey.AIRFLOW,
    ButtonKey.TURBO,
    ButtonKey.ECO,
    ButtonKey.SLEEP,
    ButtonKey.SWING,
    ButtonKey.MUTE
)

private val VACUUM_DOCK_KEYS = listOf(
    ButtonKey.HOME,
    ButtonKey.TIMER,
    ButtonKey.SETTINGS,
    ButtonKey.LOCK,
    ButtonKey.LIGHT,
    ButtonKey.RESET,
    ButtonKey.INFO
)

fun groupedApplianceButtons(profile: RemoteProfile): GroupedApplianceKeys {
    val type = profile.effectiveApplianceType()
    val buttons = profile.buttons.distinctBy { it.id }
    val hasCustomOrder = profile.panelLayout.order.isNotEmpty()
    val used = mutableSetOf<String>()

    fun takeSection(titleRes: Int, keys: List<ButtonKey>): ApplianceControlSection? {
        val list = buttons.filter { it.id !in used && it.key in keys }
        if (list.isEmpty()) return null
        list.forEach { used += it.id }
        val ordered = if (hasCustomOrder) {
            list.sortedBy { profile.panelLayout.rank(panelKey(it)) }
        } else {
            list.sortedBy { keys.indexOf(it.key) }
        }
        return ApplianceControlSection(titleRes, ordered)
    }

    val power = if (type == ApplianceType.ROBOT_VACUUM) {
        buttons.filter { it.key in VACUUM_POWER_KEYS }
            .sortedBy { VACUUM_POWER_KEYS.indexOf(it.key) }
    } else {
        buttons.filter { it.isPowerKey() }
    }.also { list -> list.forEach { used += it.id } }

    val dpad = if (type == ApplianceType.ROBOT_VACUUM) {
        val candidates = genericDirectionButtons(buttons.filter { it.id !in used })
        if (candidates.hasDisplayableDpad()) {
            candidates.values.forEach { used += it.id }
            candidates
        } else {
            emptyMap()
        }
    } else {
        emptyMap()
    }

    val sections = when (type) {
        ApplianceType.FAN -> listOfNotNull(
            takeSection(R.string.control_panel_group_fan_airflow, FAN_AIRFLOW_KEYS),
            takeSection(R.string.control_panel_group_fan_mode, FAN_MODE_TIMER_KEYS)
        )
        ApplianceType.AIR_PURIFIER -> listOfNotNull(
            takeSection(R.string.control_panel_group_purifier_airflow, PURIFIER_AIRFLOW_KEYS),
            takeSection(R.string.control_panel_group_purifier_air, PURIFIER_AIR_KEYS)
        )
        ApplianceType.WATER_HEATER -> listOfNotNull(
            takeSection(R.string.control_panel_group_heater_temp, HEATER_TEMP_KEYS),
            takeSection(R.string.control_panel_group_heater_schedule, HEATER_SCHEDULE_KEYS)
        )
        ApplianceType.ROBOT_VACUUM -> listOfNotNull(
            takeSection(R.string.control_panel_group_vacuum_clean, VACUUM_CLEAN_KEYS),
            takeSection(R.string.control_panel_group_vacuum_dock, VACUUM_DOCK_KEYS)
        )
        else -> emptyList()
    }

    val numbers = if (type != ApplianceType.FAN) {
        buttons.filter { it.id !in used && remoteButtonNumber(it) != null }
            .also { list -> list.forEach { used += it.id } }
    } else {
        emptyList()
    }

    val fallbackMain = if (sections.isEmpty()) {
        buttons.filter { it.id !in used }.take(MAIN_PANEL_KEY_COUNT)
    } else {
        emptyList()
    }

    return GroupedApplianceKeys(
        power = power,
        dpad = dpad,
        sections = sections,
        numbers = numbers,
        fallbackMain = fallbackMain
    )
}

fun remoteExtraButtons(profile: RemoteProfile): List<RemoteButton> {
    return when (profile.effectiveApplianceType()) {
        ApplianceType.TV -> {
            val used = tvStandardButtons(profile).all.map { it.id }.toSet() +
                (0..9).mapNotNull { number -> profile.buttons.firstOrNull { remoteButtonNumber(it) == number }?.id }
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.SET_TOP_BOX,
        ApplianceType.IPTV -> {
            val used = tvStandardButtons(profile).all.map { it.id }.toSet() +
                stbQuickButtons(profile).all.map { it.id } +
                (0..9).mapNotNull { number -> profile.buttons.firstOrNull { remoteButtonNumber(it) == number }?.id }
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.STREAMING_BOX -> {
            val used = tvStandardButtons(profile).all.map { it.id }.toSet() +
                streamingBoxQuickButtons(profile).map { it.id } +
                (0..9).mapNotNull { number -> profile.buttons.firstOrNull { remoteButtonNumber(it) == number }?.id }
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.AUDIO,
        ApplianceType.DVD -> {
            val used = mediaApplianceButtons(profile).usedIds
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.PROJECTOR -> {
            val used = projectorApplianceButtons(profile).usedIds
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.LIGHT -> {
            val used = lightApplianceButtons(profile).usedIds
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.FAN,
        ApplianceType.AIR_PURIFIER,
        ApplianceType.WATER_HEATER,
        ApplianceType.ROBOT_VACUUM -> {
            val used = groupedApplianceButtons(profile).usedIds
            profile.buttons.filter { it.id !in used }
        }
        ApplianceType.AC,
        ApplianceType.CAMERA,
        ApplianceType.CUSTOM -> {
            val power = profile.buttons.firstOrNull { it.isPowerKey() }
            val directions = genericDirectionButtons(profile.buttons)
            val useDpad = directions.keys.containsAll(DpadDirection.cardinal)
            profile.buttons.filter {
                it != power && (!useDpad || it !in directions.values) && remoteButtonNumber(it) == null
            }.drop(MAIN_PANEL_KEY_COUNT)
        }
    }
}
