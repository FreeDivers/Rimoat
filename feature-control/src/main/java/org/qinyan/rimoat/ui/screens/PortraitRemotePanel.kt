@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.visibleAcPresets
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.AcPresetCard
import org.qinyan.rimoat.ui.components.CenteredContent
import org.qinyan.rimoat.ui.components.ExtensionLayoutItem
import org.qinyan.rimoat.ui.components.LocalCompactRemoteButtons
import org.qinyan.rimoat.ui.components.RemoteControlPages
import org.qinyan.rimoat.ui.components.acButtonForAction
import org.qinyan.rimoat.ui.components.acRawExtensionButtons
import org.qinyan.rimoat.ui.components.compactExtensionsFit
import org.qinyan.rimoat.ui.components.extensionLayoutItem
import org.qinyan.rimoat.ui.components.hasAcControlPanel
import org.qinyan.rimoat.ui.components.labelRes
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AcControlState
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

@Composable
internal fun PortraitRemotePanel(
    viewModel: RemoteControlViewModel,
    profile: RemoteProfile,
    controls: AcPanelControls,
    acState: AcControlState,
    availableAcActions: Set<AcAction>,
    unavailableReasons: Map<AcAction, AcUnavailableReason>,
    isDemonstrating: Boolean,
    isTransmitting: Boolean,
    isLearningMode: Boolean,
    selectedPage: Int,
    onPageSelected: (Int) -> Unit,
    showNumberPad: Boolean,
    onNumberPadChange: (Boolean) -> Unit,
    regularListState: LazyListState,
    moreListState: LazyListState,
    explainUnavailable: (RemoteButton, AcUnavailableReason) -> Unit,
    onChildOverlayOpenChanged: (Boolean) -> Unit,
    onEdit: () -> Unit,
    isPendingConfirmation: Boolean = false,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    resolvedAcState: ResolvedAcControlState? = null,
    onOpenAcSyncSheet: (() -> Unit)? = null,
    onRetryPendingAcSave: (() -> Unit)? = null
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val acPanel = profile.hasAcControlPanel()
        val dynamicAc = acPanel && !profile.useStaticAcButtons && profile.acProtocolId != null
        val (inline, hasMore) = extensionPages(profile, controls, isLearningMode, acPanel, dynamicAc)
        RemoteControlPages(hasMore = hasMore, selectedPage = selectedPage, onPageSelected = onPageSelected) { morePage ->
            CompositionLocalProvider(LocalCompactRemoteButtons provides false) {
                val panelItems: LazyListScope.() -> Unit = {
                    when {
                        profile.category == DeviceCategory.TV -> {
                            tvRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = { viewModel.repeatButton(it) }, morePage = morePage,
                                inlineExtensions = inline,
                                showNumberPad = showNumberPad, onNumberPadChange = onNumberPadChange,
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                                onInspectInvalidButton = onInspectInvalidButton
                            )
                        }
                        acPanel && profile.category == DeviceCategory.AC -> remoteItem("ac_controls") {
                            AcRemoteLayout(
                                profile = profile,
                                controls = controls,
                                acState = acState,
                                isDemonstrating = isDemonstrating,
                                onTogglePower = { viewModel.toggleAcPower() },
                                onTempUp = { viewModel.increaseTemp() },
                                onTempDown = { viewModel.decreaseTemp() },
                                onCycleMode = { viewModel.cycleAcMode() },
                                onCycleWind = { viewModel.cycleAcFanSpeed() },
                                availableActions = availableAcActions,
                                unavailableReasons = unavailableReasons,
                                onUnavailable = explainUnavailable,
                                inlineExtensions = inline,
                                onAction = { action, minutes -> viewModel.performAcAction(action, minutes) },
                                onLoadChoices = viewModel::availableAcChoices,
                                onSelectChoice = viewModel::selectAcState,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                isTransmitting = isTransmitting,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                onOverlayOpenChanged = onChildOverlayOpenChanged,
                                isPendingConfirmation = isPendingConfirmation,
                                onInspectInvalidButton = onInspectInvalidButton,
                                resolvedAcState = resolvedAcState,
                                onOpenSyncSheet = onOpenAcSyncSheet,
                                onRetryPendingSave = onRetryPendingAcSave
                            )
                            if (dynamicAc && (morePage || inline) && !isLearningMode) {
                                Spacer(Modifier.height(Spacing.large))
                                AcPresetCard(profile,
                                    onResend = viewModel::resendAcSettings, onPreset = viewModel::applyAcPreset)
                            }
                        }
                        profile.category == DeviceCategory.FAN -> {
                            fanRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                inlineExtensions = inline,
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                                onInspectInvalidButton = onInspectInvalidButton
                            )
                        }
                        else -> {
                            genericRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                inlineExtensions = inline,
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                                onStartLearning = { viewModel.setLearningMode(true) }, onEdit = onEdit,
                                onInspectInvalidButton = onInspectInvalidButton
                            )
                        }
                    }

                    remoteItem("footer") {
                        Spacer(modifier = Modifier.height(Spacing.section))
                    }
                }
                CenteredContent(Modifier.fillMaxSize()) {
                    val activeListState = if (morePage) moreListState else regularListState
                    val expandScrollHost = rememberExpandScrollHost(
                        activeListState,
                        topMargin = 8.dp,
                        bottomMargin = 16.dp
                    )
                    ProvideExpandScrollHost(expandScrollHost) {
                        LazyColumn(
                            state = activeListState,
                            modifier = Modifier.fillMaxSize().expandScrollViewport(expandScrollHost),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) { panelItems() }
                    }
                }
            }
        }
    }
}

private data class PanelPages(val inline: Boolean, val hasMore: Boolean)

@Composable
private fun BoxWithConstraintsScope.extensionPages(
    profile: RemoteProfile,
    controls: AcPanelControls,
    isLearningMode: Boolean,
    acPanel: Boolean,
    dynamicAc: Boolean
): PanelPages {
    val context = androidx.compose.ui.platform.LocalContext.current
    val mainAc = MainAcActions
    val extras = remember(profile, acPanel) { if (acPanel) emptyList() else remoteExtraButtons(profile) }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val acMainActions = remember(controls, acPanel) { if (acPanel) controls.actions.filter { it in mainAc } else emptyList() }
    val acExtraItems = remember(profile, controls, acPanel, dynamicAc, configuration) {
        if (acPanel) controls.actions.filter { it !in mainAc }.map { action ->
            ExtensionLayoutItem(
                label = context.getString(action.labelRes),
                hasSelectionEntry = dynamicAc && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
            )
        } + acRawExtensionButtons(profile).map {
            ExtensionLayoutItem(localizedAcRawButtonLabel(it, context))
        } else emptyList()
    }
    val acPresetItems = remember(profile, dynamicAc, isLearningMode, configuration) {
        if (dynamicAc && !isLearningMode) profile.visibleAcPresets().map {
            ExtensionLayoutItem(context.getString(it.labelRes), preset = true)
        } else emptyList()
    }
    val inlineGroups = remember(extras, acExtraItems, acPresetItems, acPanel, configuration) {
        if (acPanel) listOf(acExtraItems, acPresetItems)
        else listOf(extras.map { it.extensionLayoutItem(localizedButtonLabel(it, context)) })
    }
    val leadingItems = remember(acMainActions, dynamicAc, configuration) {
        acMainActions.map { action ->
            ExtensionLayoutItem(
                label = context.getString(action.labelRes),
                hasSelectionEntry = dynamicAc && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
            )
        }
    }
    val inline = !isLearningMode && compactExtensionsFit(
        rowGroups = inlineGroups,
        width = maxWidth - 40.dp,
        height = maxHeight,
        leadingItems = leadingItems
    )
    val hasMore = if (acPanel) (acExtraItems.isNotEmpty() || acPresetItems.isNotEmpty()) || dynamicAc && isLearningMode else extras.isNotEmpty()
    return PanelPages(inline, hasMore && !inline)
}

private val MainAcActions = setOf(
    AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
    AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION
)

internal fun resolveAcActionButton(profile: RemoteProfile, action: AcAction): RemoteButton {
    val bound = acButtonForAction(profile, action)
    return bound?.let { if (it.acAction == null) it.copy(acAction = action) else it }
        ?: RemoteButton(
            id = "ac_function_${action.name}",
            label = action.name,
            sourceKeyType = action.keyType,
            acAction = action
        )
}
