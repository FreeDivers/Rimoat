package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.ThemePreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsViewModel(
    private val themePreferences: ThemePreferences,
    val transmitterManager: org.qinyan.rimoat.hardware.IrTransmitterManager,
    private val launchPreferences: LaunchPreferences? = null
) : OperationViewModel() {
    private val fallbackOpenLastUsedRemoteOnLaunch = MutableStateFlow(false)
    val useDynamicColor: StateFlow<Boolean> = themePreferences.useDynamicColor
    val colorMode: StateFlow<AppColorMode> = themePreferences.colorMode
    val pureBlackBackground: StateFlow<Boolean> = themePreferences.pureBlackBackground
    val homeCardSubtitleMode: StateFlow<HomeCardSubtitleMode> = themePreferences.homeCardSubtitleMode
    val isDynamicColorSupported: Boolean = themePreferences.isDynamicColorSupported
    val rotationDirection: StateFlow<ScreenRotationDirection> = themePreferences.rotationDirection
    val autoRotateScreen: StateFlow<Boolean> = themePreferences.autoRotateScreen
    val rotationCondition: StateFlow<ScreenRotationCondition> = themePreferences.rotationCondition
    val rotationScope: StateFlow<ScreenRotationScope> = themePreferences.rotationScope
    val suppressRotationPrompt: StateFlow<Boolean> = themePreferences.suppressRotationPrompt
    val externalUsbPermissionMode: StateFlow<ExternalUsbPermissionMode> = themePreferences.externalUsbPermissionMode
    val volumeKeyMapping: StateFlow<Boolean> = themePreferences.volumeKeyMapping
    val openLastUsedRemoteOnLaunch: StateFlow<Boolean> =
        launchPreferences?.openLastUsedRemoteOnLaunch ?: fallbackOpenLastUsedRemoteOnLaunch.asStateFlow()
    val shortcutMode: StateFlow<ShortcutSelectionMode> = themePreferences.shortcutMode
    val manualShortcutIds: StateFlow<Set<String>> = themePreferences.manualShortcutIds

    fun setUseDynamicColor(useDynamic: Boolean) {
        themePreferences.setUseDynamicColor(useDynamic)
    }

    fun setColorMode(mode: AppColorMode) {
        themePreferences.setColorMode(mode)
    }

    fun setPureBlackBackground(enabled: Boolean) {
        themePreferences.setPureBlackBackground(enabled)
    }

    fun setHomeCardSubtitleMode(mode: HomeCardSubtitleMode) {
        themePreferences.setHomeCardSubtitleMode(mode)
    }

    fun setRotationDirection(direction: ScreenRotationDirection) {
        themePreferences.setRotationDirection(direction)
    }

    fun setAutoRotateScreen(enabled: Boolean) {
        themePreferences.setAutoRotateScreen(enabled)
    }

    fun setRotationCondition(condition: ScreenRotationCondition) {
        themePreferences.setRotationCondition(condition)
    }

    fun setRotationScope(scope: ScreenRotationScope) {
        themePreferences.setRotationScope(scope)
    }

    fun setSuppressRotationPrompt(suppressed: Boolean) {
        themePreferences.setSuppressRotationPrompt(suppressed)
    }

    fun setExternalUsbPermissionMode(mode: ExternalUsbPermissionMode) {
        themePreferences.setExternalUsbPermissionMode(mode)
    }

    fun setVolumeKeyMapping(enabled: Boolean) {
        themePreferences.setVolumeKeyMapping(enabled)
    }

    fun setOpenLastUsedRemoteOnLaunch(enabled: Boolean) {
        if (launchPreferences != null) {
            launchPreferences.setOpenLastUsedRemoteOnLaunch(enabled)
        } else {
            fallbackOpenLastUsedRemoteOnLaunch.value = enabled
        }
    }
}
