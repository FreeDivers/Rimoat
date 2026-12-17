package org.qinyan.rimoat.i18n

import android.content.Context
import org.qinyan.rimoat.data.RemoteButton

/** The data boundary supplies semantic metadata; presentation never reinterprets source text. */
fun localizedCatalogKeyLabel(button: RemoteButton, context: Context? = null): String? {
    if (button.sourceKeyType == null) return null
    val metadata = button.catalogLabel ?: return null
    fun text(id: Int, vararg args: Any) = context?.getString(id, *args) ?: AppStrings.get(id, *args)
    metadata.mode?.let { mode ->
        return text(R.string.catalog_power_temperature, text(mode.labelRes), metadata.temperature.orEmpty())
    }
    if (metadata.literalOk) return text(R.string.control_ok)
    metadata.key?.let { return text(it.labelRes) }
    val resource = when (metadata.customType) {
        2003 -> R.string.control_custom
        -100 -> R.string.control_custom_circle
        -99 -> R.string.control_custom_oval
        -98 -> R.string.control_custom_square
        else -> return null
    }
    return text(resource)
}

val org.qinyan.rimoat.data.CatalogFallbackLabel.labelRes: Int
    @androidx.annotation.StringRes get() = when (this) {
        org.qinyan.rimoat.data.CatalogFallbackLabel.CLEAR -> R.string.control_clear
        org.qinyan.rimoat.data.CatalogFallbackLabel.OFF -> R.string.control_off
        org.qinyan.rimoat.data.CatalogFallbackLabel.ON -> R.string.control_on
        org.qinyan.rimoat.data.CatalogFallbackLabel.DISABLED -> R.string.control_disabled
        org.qinyan.rimoat.data.CatalogFallbackLabel.CANCEL -> R.string.control_cancel
        org.qinyan.rimoat.data.CatalogFallbackLabel.DISPLAY -> R.string.control_display_group
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOUND -> R.string.control_sound_group
        org.qinyan.rimoat.data.CatalogFallbackLabel.TELEVISION -> R.string.control_category_tv
        org.qinyan.rimoat.data.CatalogFallbackLabel.CUSTOM -> R.string.control_custom
        org.qinyan.rimoat.data.CatalogFallbackLabel.TIMER_OFF -> R.string.control_timer_off
        org.qinyan.rimoat.data.CatalogFallbackLabel.SAVE -> R.string.control_save
        org.qinyan.rimoat.data.CatalogFallbackLabel.TEMPERATURE_DOWN -> R.string.control_temp_down
        org.qinyan.rimoat.data.CatalogFallbackLabel.ENABLED -> R.string.control_enabled
        org.qinyan.rimoat.data.CatalogFallbackLabel.AUDIO -> R.string.control_category_audio
        org.qinyan.rimoat.data.CatalogFallbackLabel.PICTURE -> R.string.control_picture_group
        org.qinyan.rimoat.data.CatalogFallbackLabel.TOGGLE -> R.string.control_toggle
        org.qinyan.rimoat.data.CatalogFallbackLabel.IMAGE -> R.string.catalog_key_image
        org.qinyan.rimoat.data.CatalogFallbackLabel.REPEAT -> R.string.catalog_key_repeat
        org.qinyan.rimoat.data.CatalogFallbackLabel.GUIDE -> R.string.catalog_key_guide
        org.qinyan.rimoat.data.CatalogFallbackLabel.OPTIONS -> R.string.catalog_key_options
        org.qinyan.rimoat.data.CatalogFallbackLabel.ANGLE -> R.string.catalog_key_angle
        org.qinyan.rimoat.data.CatalogFallbackLabel.TV_POWER -> R.string.catalog_key_tv_power
        org.qinyan.rimoat.data.CatalogFallbackLabel.JUMP -> R.string.catalog_key_jump
        org.qinyan.rimoat.data.CatalogFallbackLabel.USB -> R.string.catalog_key_usb
        org.qinyan.rimoat.data.CatalogFallbackLabel.PAGE_UP -> R.string.catalog_key_page_up
        org.qinyan.rimoat.data.CatalogFallbackLabel.PAGE_DOWN -> R.string.catalog_key_page_down
        org.qinyan.rimoat.data.CatalogFallbackLabel.WIDE -> R.string.catalog_key_wide
        org.qinyan.rimoat.data.CatalogFallbackLabel.TOOLS -> R.string.catalog_key_tools
        org.qinyan.rimoat.data.CatalogFallbackLabel.THEATER -> R.string.catalog_key_theater
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCENE -> R.string.catalog_key_scene
        org.qinyan.rimoat.data.CatalogFallbackLabel.PROGRAM -> R.string.catalog_key_program
        org.qinyan.rimoat.data.CatalogFallbackLabel.ON_DEMAND -> R.string.catalog_key_on_demand
        org.qinyan.rimoat.data.CatalogFallbackLabel.MUSIC -> R.string.catalog_key_music
        org.qinyan.rimoat.data.CatalogFallbackLabel.LIVE -> R.string.catalog_key_live
        org.qinyan.rimoat.data.CatalogFallbackLabel.GAME -> R.string.catalog_key_game
        org.qinyan.rimoat.data.CatalogFallbackLabel.SEARCH -> R.string.catalog_key_search
        org.qinyan.rimoat.data.CatalogFallbackLabel.AB_REPEAT -> R.string.catalog_key_ab_repeat
        org.qinyan.rimoat.data.CatalogFallbackLabel.DELETE -> R.string.catalog_key_delete
        org.qinyan.rimoat.data.CatalogFallbackLabel.STEP_BACK -> R.string.catalog_key_step_back
        org.qinyan.rimoat.data.CatalogFallbackLabel.ASPECT_RATIO -> R.string.catalog_key_aspect_ratio
        org.qinyan.rimoat.data.CatalogFallbackLabel.SEEK -> R.string.catalog_key_seek
        org.qinyan.rimoat.data.CatalogFallbackLabel.MOVIE -> R.string.catalog_key_movie
        org.qinyan.rimoat.data.CatalogFallbackLabel.SELECT -> R.string.catalog_key_select
        org.qinyan.rimoat.data.CatalogFallbackLabel.NEWS -> R.string.catalog_key_news
        org.qinyan.rimoat.data.CatalogFallbackLabel.ANALOG -> R.string.catalog_key_analog
        org.qinyan.rimoat.data.CatalogFallbackLabel.APPS -> R.string.catalog_key_apps
        org.qinyan.rimoat.data.CatalogFallbackLabel.AV_MODE -> R.string.catalog_key_av_mode
        org.qinyan.rimoat.data.CatalogFallbackLabel.PICTURE_MODE -> R.string.catalog_key_picture_mode
        org.qinyan.rimoat.data.CatalogFallbackLabel.TV_VOLUME_UP -> R.string.catalog_key_tv_volume_up
        org.qinyan.rimoat.data.CatalogFallbackLabel.TV_VOLUME_DOWN -> R.string.catalog_key_tv_volume_down
        org.qinyan.rimoat.data.CatalogFallbackLabel.EDIT -> R.string.catalog_key_edit
        org.qinyan.rimoat.data.CatalogFallbackLabel.INPUT -> R.string.catalog_key_input
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOUND_MODE -> R.string.catalog_key_sound_mode
        org.qinyan.rimoat.data.CatalogFallbackLabel.AV_SWITCH -> R.string.catalog_key_av_switch
        org.qinyan.rimoat.data.CatalogFallbackLabel.TV_POWER_OFF -> R.string.catalog_key_tv_power_off
        org.qinyan.rimoat.data.CatalogFallbackLabel.INQUIRY -> R.string.catalog_key_inquiry
        org.qinyan.rimoat.data.CatalogFallbackLabel.SEEK_KEYBOARD -> R.string.catalog_key_seek_keyboard
        org.qinyan.rimoat.data.CatalogFallbackLabel.DLNA_CONFIRM -> R.string.catalog_key_dlna_confirm
        org.qinyan.rimoat.data.CatalogFallbackLabel.COPY -> R.string.catalog_key_copy
        org.qinyan.rimoat.data.CatalogFallbackLabel.ALL -> R.string.catalog_key_all
        org.qinyan.rimoat.data.CatalogFallbackLabel.SURROUND -> R.string.catalog_key_surround
        org.qinyan.rimoat.data.CatalogFallbackLabel.CHANNEL_LIST -> R.string.catalog_key_channel_list
        org.qinyan.rimoat.data.CatalogFallbackLabel.DISPLAY_MODE -> R.string.catalog_key_display_mode
        org.qinyan.rimoat.data.CatalogFallbackLabel.DISC -> R.string.catalog_key_disc
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOUND_SWITCH -> R.string.catalog_key_sound_switch
        org.qinyan.rimoat.data.CatalogFallbackLabel.MAIN_MENU -> R.string.catalog_key_main_menu
        org.qinyan.rimoat.data.CatalogFallbackLabel.PROGRAM_UP -> R.string.catalog_key_program_up
        org.qinyan.rimoat.data.CatalogFallbackLabel.SLEEP_TIMER -> R.string.catalog_key_sleep_timer
        org.qinyan.rimoat.data.CatalogFallbackLabel.PROGRAM_DOWN -> R.string.catalog_key_program_down
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCREEN -> R.string.catalog_key_screen
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCREEN_MODE -> R.string.catalog_key_screen_mode
        org.qinyan.rimoat.data.CatalogFallbackLabel.SYNC_MENU -> R.string.catalog_key_sync_menu
        org.qinyan.rimoat.data.CatalogFallbackLabel.CATEGORY_SELECT -> R.string.catalog_key_category_select
        org.qinyan.rimoat.data.CatalogFallbackLabel.EPG -> R.string.catalog_key_epg
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCREEN_RATIO -> R.string.catalog_key_screen_ratio
        org.qinyan.rimoat.data.CatalogFallbackLabel.AUDIO_SWITCH -> R.string.catalog_key_audio_switch
        org.qinyan.rimoat.data.CatalogFallbackLabel.SUBTITLE_SETTINGS -> R.string.catalog_key_subtitle_settings
        org.qinyan.rimoat.data.CatalogFallbackLabel.PROGRAM_GUIDE -> R.string.catalog_key_program_guide
        org.qinyan.rimoat.data.CatalogFallbackLabel.USER_GUIDE -> R.string.catalog_key_user_guide
        org.qinyan.rimoat.data.CatalogFallbackLabel.APP_STORE -> R.string.catalog_key_app_store
        org.qinyan.rimoat.data.CatalogFallbackLabel.PHOTO_FRAME -> R.string.catalog_key_photo_frame
        org.qinyan.rimoat.data.CatalogFallbackLabel.DIGITAL_ANALOG -> R.string.catalog_key_digital_analog
        org.qinyan.rimoat.data.CatalogFallbackLabel.ANALOG_DIGITAL -> R.string.catalog_key_analog_digital
        org.qinyan.rimoat.data.CatalogFallbackLabel.RELATED_SEARCH -> R.string.catalog_key_related_search
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOUND_EFFECT -> R.string.catalog_key_sound_effect
        org.qinyan.rimoat.data.CatalogFallbackLabel.POWER_STANDBY -> R.string.catalog_key_power_standby
        org.qinyan.rimoat.data.CatalogFallbackLabel.PICTURE_IN_PICTURE -> R.string.catalog_key_pip
        org.qinyan.rimoat.data.CatalogFallbackLabel.NICAM -> R.string.catalog_key_nicam
        org.qinyan.rimoat.data.CatalogFallbackLabel.VISUAL -> R.string.catalog_key_visual
        org.qinyan.rimoat.data.CatalogFallbackLabel.BLU_RAY -> R.string.catalog_key_blu_ray
        org.qinyan.rimoat.data.CatalogFallbackLabel.MEDIA -> R.string.catalog_key_media
        org.qinyan.rimoat.data.CatalogFallbackLabel.AUDIO_TRACK -> R.string.catalog_key_audio_track
        org.qinyan.rimoat.data.CatalogFallbackLabel.SHUFFLE -> R.string.catalog_key_shuffle
        org.qinyan.rimoat.data.CatalogFallbackLabel.STILL -> R.string.catalog_key_still
        org.qinyan.rimoat.data.CatalogFallbackLabel.STEP -> R.string.catalog_key_step
        org.qinyan.rimoat.data.CatalogFallbackLabel.CUSTOM_CIRCLE -> R.string.control_custom_circle
        org.qinyan.rimoat.data.CatalogFallbackLabel.TIME_SEARCH -> R.string.catalog_key_time_search
        org.qinyan.rimoat.data.CatalogFallbackLabel.MEMORY -> R.string.catalog_key_memory
        org.qinyan.rimoat.data.CatalogFallbackLabel.EXECUTE -> R.string.catalog_key_execute
        org.qinyan.rimoat.data.CatalogFallbackLabel.DOWNLOAD -> R.string.catalog_key_download
        org.qinyan.rimoat.data.CatalogFallbackLabel.NETWORK -> R.string.catalog_key_network
        org.qinyan.rimoat.data.CatalogFallbackLabel.EQUALIZER -> R.string.catalog_key_equalizer
        org.qinyan.rimoat.data.CatalogFallbackLabel.SHUFFLE_PLAY -> R.string.catalog_key_shuffle_play
        org.qinyan.rimoat.data.CatalogFallbackLabel.SUBTITLE_COPY -> R.string.catalog_key_subtitle_copy
        org.qinyan.rimoat.data.CatalogFallbackLabel.SATELLITE -> R.string.catalog_key_satellite
        org.qinyan.rimoat.data.CatalogFallbackLabel.BOOKMARK -> R.string.catalog_key_bookmark
        org.qinyan.rimoat.data.CatalogFallbackLabel.CUSTOM_OVAL -> R.string.control_custom_oval
        org.qinyan.rimoat.data.CatalogFallbackLabel.ZOOM -> R.string.catalog_key_zoom
        org.qinyan.rimoat.data.CatalogFallbackLabel.ENTER -> R.string.catalog_key_enter
        org.qinyan.rimoat.data.CatalogFallbackLabel.TONE -> R.string.catalog_key_tone
        org.qinyan.rimoat.data.CatalogFallbackLabel.RADIO -> R.string.catalog_key_radio
        org.qinyan.rimoat.data.CatalogFallbackLabel.FM -> R.string.catalog_key_fm
        org.qinyan.rimoat.data.CatalogFallbackLabel.EJECT -> R.string.catalog_key_eject
        org.qinyan.rimoat.data.CatalogFallbackLabel.TUNER -> R.string.catalog_key_tuner
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOUNDTRACK -> R.string.catalog_key_soundtrack
        org.qinyan.rimoat.data.CatalogFallbackLabel.INPUT_METHOD -> R.string.catalog_key_input_method
        org.qinyan.rimoat.data.CatalogFallbackLabel.FUNCTION -> R.string.catalog_key_function
        org.qinyan.rimoat.data.CatalogFallbackLabel.ALTERNATE -> R.string.catalog_key_alternate
        org.qinyan.rimoat.data.CatalogFallbackLabel.TIME -> R.string.catalog_key_time
        org.qinyan.rimoat.data.CatalogFallbackLabel.INTERACTIVE -> R.string.catalog_key_interactive
        org.qinyan.rimoat.data.CatalogFallbackLabel.SYMBOL -> R.string.catalog_key_symbol
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCREEN_OFF -> R.string.catalog_key_screen_off
        org.qinyan.rimoat.data.CatalogFallbackLabel.TEMP_CONTROL -> R.string.catalog_key_temp_control
        org.qinyan.rimoat.data.CatalogFallbackLabel.SCHEDULE_TIMER -> R.string.catalog_key_schedule_timer
        org.qinyan.rimoat.data.CatalogFallbackLabel.NIGHT_LIGHT -> R.string.catalog_key_night_light
        org.qinyan.rimoat.data.CatalogFallbackLabel.ALPHA_NUMERIC -> R.string.catalog_key_alpha_numeric
        org.qinyan.rimoat.data.CatalogFallbackLabel.SLOW -> R.string.control_slow_play
        org.qinyan.rimoat.data.CatalogFallbackLabel.BROADCAST -> R.string.catalog_key_broadcast
        org.qinyan.rimoat.data.CatalogFallbackLabel.PREVIEW -> R.string.catalog_key_preview
        org.qinyan.rimoat.data.CatalogFallbackLabel.HELP -> R.string.catalog_key_help
        org.qinyan.rimoat.data.CatalogFallbackLabel.BLANK -> R.string.catalog_key_blank
        org.qinyan.rimoat.data.CatalogFallbackLabel.AUDIO_STANDARD -> R.string.catalog_key_audio_standard
        org.qinyan.rimoat.data.CatalogFallbackLabel.VIDEO_STANDARD -> R.string.catalog_key_video_standard
        org.qinyan.rimoat.data.CatalogFallbackLabel.RECALL -> R.string.catalog_key_recall
        org.qinyan.rimoat.data.CatalogFallbackLabel.SPACE -> R.string.catalog_key_space
        org.qinyan.rimoat.data.CatalogFallbackLabel.PROGRAM_ITEM -> R.string.catalog_key_program_item
        org.qinyan.rimoat.data.CatalogFallbackLabel.TV_RADIO -> R.string.catalog_key_tv_radio
        org.qinyan.rimoat.data.CatalogFallbackLabel.CUSTOM_SQUARE -> R.string.control_custom_square
        org.qinyan.rimoat.data.CatalogFallbackLabel.MARK -> R.string.catalog_key_mark
        org.qinyan.rimoat.data.CatalogFallbackLabel.MAIL -> R.string.catalog_key_mail
        org.qinyan.rimoat.data.CatalogFallbackLabel.PHOTO -> R.string.catalog_key_photo
        org.qinyan.rimoat.data.CatalogFallbackLabel.DESKTOP -> R.string.catalog_key_desktop
        org.qinyan.rimoat.data.CatalogFallbackLabel.ADD -> R.string.catalog_key_add
        org.qinyan.rimoat.data.CatalogFallbackLabel.SOFT_KEYBOARD -> R.string.catalog_key_soft_keyboard
        org.qinyan.rimoat.data.CatalogFallbackLabel.SETUP -> R.string.catalog_key_setup
        org.qinyan.rimoat.data.CatalogFallbackLabel.SEARCH_NEXT -> R.string.catalog_key_search_next
        org.qinyan.rimoat.data.CatalogFallbackLabel.SEARCH_PREV -> R.string.catalog_key_search_prev
        org.qinyan.rimoat.data.CatalogFallbackLabel.LIST -> R.string.catalog_key_list
        org.qinyan.rimoat.data.CatalogFallbackLabel.BROWSE -> R.string.catalog_key_browse
        org.qinyan.rimoat.data.CatalogFallbackLabel.CALENDAR -> R.string.catalog_key_calendar
        org.qinyan.rimoat.data.CatalogFallbackLabel.PREV_TRACK -> R.string.catalog_key_prev_track
        org.qinyan.rimoat.data.CatalogFallbackLabel.NEXT_TRACK -> R.string.catalog_key_next_track
        org.qinyan.rimoat.data.CatalogFallbackLabel.STEREO -> R.string.catalog_key_stereo
        org.qinyan.rimoat.data.CatalogFallbackLabel.STANDBY -> R.string.catalog_key_standby
    }
