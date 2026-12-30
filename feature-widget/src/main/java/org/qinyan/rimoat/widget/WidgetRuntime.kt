package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.toAppError
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.TransmitterType
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PortableBackupRestoreResult(
    val touchpadRemoteIdsRestored: Set<String>,
    val widgetBindingsRestored: Int
)

data class WidgetFeedback(
    val text: UiText,
    val error: Boolean = false,
    val busy: Boolean = false,
    val shortcut: WidgetShortcut? = null,
    val persistenceOnly: Boolean = false
)
data class WidgetSnapshot(
    val loaded: Boolean = false,
    val profiles: List<RemoteProfile> = emptyList(),
    val configurations: Map<Int, WidgetConfiguration> = emptyMap(),
    val commands: Map<String, List<WidgetCommand>> = emptyMap(),
    val records: Map<String, RemoteCommandRecord> = emptyMap(),
    val simulated: Boolean = false,
    val dynamicColor: Boolean = false,
    val colorMode: AppColorMode = AppColorMode.SYSTEM,
    val fontScale: Float = 1f,
    val isRtl: Boolean = false,
    val error: UiText? = null,
    val localeTags: String = "",
    val sending: Boolean = false,
    val profileVersions: Map<String, Long> = emptyMap(),
    val evaluatedAtEpochMs: Long = 0L
)

@androidx.annotation.VisibleForTesting
fun WidgetSnapshot.withRepositoryError(error: UiText?): WidgetSnapshot =
    copy(error = error.takeIf { profiles.isEmpty() })

@androidx.annotation.VisibleForTesting
fun widgetRelevantProfilesEqual(old: List<RemoteProfile>, new: List<RemoteProfile>): Boolean =
    old.size == new.size && old.indices.all { index ->
        old[index].copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L) ==
            new[index].copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L)
    }

internal data class WidgetGlobalVisualState(
    val loaded: Boolean,
    val error: UiText?,
    val profilesEmpty: Boolean,
    val simulated: Boolean,
    val dynamicColor: Boolean,
    val colorMode: AppColorMode,
    val fontScale: Float,
    val isRtl: Boolean,
    val localeTags: String,
    val timeZoneId: String,
    val is24HourFormat: Boolean,
    val sending: Boolean
)

internal data class WidgetRemoteVisualState(
    val remoteId: String,
    val present: Boolean,
    val name: String = "",
    val room: String = "",
    val category: DeviceCategory? = null,
    val applianceType: ApplianceType? = null,
    val isDynamicAc: Boolean = false,
    val acProtocolId: Int? = null,
    val useStaticAcButtons: Boolean = false,
    val buttons: List<RemoteButton> = emptyList(),
    val commands: List<WidgetCommand> = emptyList(),
    val acSettings: AcSettings? = null,
    val timerState: AcTimerRecordState? = null,
    val timerCalendarDay: org.qinyan.rimoat.i18n.TimerCalendarDay? = null,
    val lastIndependentCommand: WidgetCommand? = null
)

internal data class WidgetRenderedSignature(
    val configuration: WidgetConfiguration,
    val remoteStates: List<WidgetRemoteVisualState>,
    val feedback: WidgetFeedback?
)

internal sealed interface WidgetRefreshTarget {
    data object None : WidgetRefreshTarget
    data object All : WidgetRefreshTarget
    data class Specific(val widgetIds: Set<Int>) : WidgetRefreshTarget
}

internal fun widgetGlobalVisualState(
    snapshot: WidgetSnapshot,
    timeZoneId: String = java.util.TimeZone.getDefault().id,
    is24HourFormat: Boolean = true
): WidgetGlobalVisualState = WidgetGlobalVisualState(
    loaded = snapshot.loaded,
    error = snapshot.error,
    profilesEmpty = snapshot.profiles.isEmpty(),
    simulated = snapshot.simulated,
    dynamicColor = snapshot.dynamicColor,
    colorMode = snapshot.colorMode,
    fontScale = snapshot.fontScale,
    isRtl = snapshot.isRtl,
    localeTags = snapshot.localeTags,
    timeZoneId = timeZoneId,
    is24HourFormat = is24HourFormat,
    sending = snapshot.sending
)

internal fun widgetRenderedSignature(
    widgetId: Int,
    snapshot: WidgetSnapshot,
    feedback: WidgetFeedback?,
    profilesById: Map<String, RemoteProfile> = snapshot.profiles.associateBy { it.id },
    timeZone: java.util.TimeZone = java.util.TimeZone.getDefault()
): WidgetRenderedSignature? {
    val configuration = snapshot.configurations[widgetId] ?: return null
    if (configuration.shortcuts.isEmpty()) {
        return WidgetRenderedSignature(
            configuration = configuration,
            remoteStates = emptyList(),
            feedback = feedback
        )
    }
    val nowEpochMs = widgetEvaluationNowMillis(snapshot)
    val remoteStates = configuration.referencedRemoteIds().map { remoteId ->
        val profile = profilesById[remoteId]
        if (profile == null) {
            WidgetRemoteVisualState(remoteId = remoteId, present = false)
        } else if (profile.isWidgetDynamicAc) {
            val effectiveSettings = widgetAcSettings(profile, snapshot).copy(counter = 0)
            val timerState = effectiveSettings.evaluateTimerRecord(nowEpochMs)
            val timerDay = when (timerState) {
                is AcTimerRecordState.ActiveWithEta ->
                    org.qinyan.rimoat.i18n.timerCalendarDay(nowEpochMs, timerState.estimatedTriggerEpochMs, timeZone)
                is AcTimerRecordState.PastEstimatedTime ->
                    org.qinyan.rimoat.i18n.timerCalendarDay(nowEpochMs, timerState.estimatedTriggerEpochMs, timeZone)
                else -> null
            }
            WidgetRemoteVisualState(
                remoteId = remoteId,
                present = true,
                name = profile.name,
                room = profile.room,
                category = profile.category,
                applianceType = profile.applianceType,
                isDynamicAc = true,
                acProtocolId = profile.acProtocolId,
                useStaticAcButtons = profile.useStaticAcButtons,
                buttons = profile.buttons,
                commands = snapshot.commands[remoteId].orEmpty(),
                acSettings = effectiveSettings,
                timerState = timerState,
                timerCalendarDay = timerDay,
                lastIndependentCommand = null
            )
        } else {
            val lastCmd = if (configuration.kind == WidgetKind.STATUS && remoteId == configuration.remoteId) {
                lastCommand(profile, snapshot.records[remoteId], snapshot.simulated)
            } else {
                null
            }
            WidgetRemoteVisualState(
                remoteId = remoteId,
                present = true,
                name = profile.name,
                room = profile.room,
                category = profile.category,
                applianceType = profile.applianceType,
                isDynamicAc = false,
                acProtocolId = profile.acProtocolId,
                useStaticAcButtons = profile.useStaticAcButtons,
                buttons = profile.buttons,
                commands = snapshot.commands[remoteId].orEmpty(),
                acSettings = null,
                timerState = null,
                timerCalendarDay = null,
                lastIndependentCommand = lastCmd
            )
        }
    }
    return WidgetRenderedSignature(
        configuration = configuration,
        remoteStates = remoteStates,
        feedback = feedback
    )
}

internal fun computeWidgetRefreshTarget(
    previousGlobal: WidgetGlobalVisualState?,
    nextGlobal: WidgetGlobalVisualState,
    previousSignatures: Map<Int, WidgetRenderedSignature>,
    nextSignatures: Map<Int, WidgetRenderedSignature>,
    extraWidgetIds: Set<Int> = emptySet()
): WidgetRefreshTarget {
    if (previousGlobal == null || previousGlobal != nextGlobal) {
        return WidgetRefreshTarget.All
    }
    val changedIds = LinkedHashSet<Int>(extraWidgetIds)
    for (widgetId in previousSignatures.keys) {
        if (previousSignatures[widgetId] != nextSignatures[widgetId]) {
            changedIds += widgetId
        }
    }
    for (widgetId in nextSignatures.keys) {
        if (previousSignatures[widgetId] != nextSignatures[widgetId]) {
            changedIds += widgetId
        }
    }
    return if (changedIds.isEmpty()) WidgetRefreshTarget.None else WidgetRefreshTarget.Specific(changedIds)
}

/** Application-scoped observations wake widgets on changes; no periodic refresh work. */
class WidgetRuntime(
    private val app: android.content.Context,
    private val applicationScope: CoroutineScope,
    private val repository: RemoteRepository,
    private val commands: RemoteCommandExecutor,
    private val themePreferences: ThemePreferences,
    private val transmitterManager: org.qinyan.rimoat.hardware.IrTransmitterManager,
    private val acSignals: AcSignalStore
) {
    private data class CommandCacheKey(
        val id: String,
        val category: DeviceCategory,
        val buttons: List<RemoteButton>,
        val acProtocolId: Int?,
        val useStaticAcButtons: Boolean,
        val actions: Set<AcAction>
    )

    private data class DisplayConfig(
        val fontScale: Float,
        val isRtl: Boolean,
        val localeTags: String,
        val timeZoneId: String,
        val is24HourFormat: Boolean
    )

    val store = WidgetStore(File(app.filesDir, "widgets.json"))
    private val _state = MutableStateFlow(WidgetSnapshot())
    private val configuration = MutableStateFlow(readDisplayConfig())
    val state = _state.asStateFlow()
    private val _feedback = MutableStateFlow<Map<Int, WidgetFeedback>>(emptyMap())
    val feedback = _feedback.asStateFlow()
    private val ready = CompletableDeferred<Unit>()
    @androidx.annotation.VisibleForTesting
    var elapsedMillis: () -> Long = android.os.SystemClock::elapsedRealtime
    private val scheduler = WidgetActionScheduler(
        applicationScope, { elapsedMillis() }, ::executeSingleAction, ::onActionEvent
    ) { widgetId, touched, failed ->
        if (touched.isEmpty()) {
            updateWidget(widgetId)
        } else {
            refreshWidgetsAfterPerform(
                touchedWidgetIds = setOf(widgetId),
                touchedRemoteIds = touched,
                failedWidgetIds = if (failed) setOf(widgetId) else emptySet()
            )
        }
    }
    private val observationLock = Any()
    private val observationMutex = Mutex()
    private var observation: Job? = null
    private val actions = java.util.concurrent.ConcurrentHashMap<Int, Set<AcAction>>()
    private val cachedCommands = mutableMapOf<String, Pair<CommandCacheKey, List<WidgetCommand>>>()
    private val refreshLock = Any()
    private val backupRestoreWatchersLock = Any()
    private val backupRestoreWatchers = java.util.WeakHashMap<Any, Job>()
    private var lastPublishedGlobalState: WidgetGlobalVisualState? = null
    private val lastPublishedWidgetState = mutableMapOf<Int, WidgetRenderedSignature>()
    private var pendingRefreshAll = false
    private val pendingRefreshWidgetIds = LinkedHashSet<Int>()
    @androidx.annotation.VisibleForTesting
    var nowMillis: () -> Long = System::currentTimeMillis
    @androidx.annotation.VisibleForTesting
    var performKeyPressHaptic: (android.content.Context) -> Unit = { context ->
        org.qinyan.rimoat.ui.HapticHelper.performRemoteClick(context = context)
    }
    @androidx.annotation.VisibleForTesting
    var beforeCommandExecution: (suspend (Int, WidgetShortcut) -> Unit)? = null
    @androidx.annotation.VisibleForTesting
    var availableActionsForProtocol: suspend (Int) -> Set<AcAction> = acSignals::availableActions
        set(value) {
            field = value
            actions.clear()
        }
    @androidx.annotation.VisibleForTesting
    var updateDebounceMs: Long = 50L
    @androidx.annotation.VisibleForTesting
    var updateWidgetById: suspend (Int) -> Unit = ::defaultUpdateWidget
    @androidx.annotation.VisibleForTesting
    var updateAllWidgets: suspend () -> Unit = ::defaultUpdateAll
    private val refreshRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    init {
        applicationScope.launch {
            @OptIn(FlowPreview::class)
            refreshRequests
                .conflate()
                .debounce { updateDebounceMs }
                .collect {
                    val (runAll, widgetIds) = synchronized(refreshLock) {
                        val all = pendingRefreshAll
                        val ids = if (all) emptyList() else pendingRefreshWidgetIds.toList()
                        pendingRefreshAll = false
                        pendingRefreshWidgetIds.clear()
                        all to ids
                    }
                    if (runAll) {
                        updateAll()
                    } else {
                        for (widgetId in widgetIds) {
                            updateWidget(widgetId)
                        }
                    }
                }
        }
    }

    private fun readDisplayConfig(): DisplayConfig {
        val localized = AppLanguage.wrap(app)
        val current = localized.resources.configuration
        return DisplayConfig(
            fontScale = current.fontScale,
            isRtl = current.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL,
            localeTags = current.locales.toLanguageTags(),
            timeZoneId = java.util.TimeZone.getDefault().id,
            is24HourFormat = android.text.format.DateFormat.is24HourFormat(localized)
        )
    }

    /** Re-evaluates timer freshness against the current wall clock without emitting IR or polling. */
    fun refreshEvaluationTime() {
        val now = nowMillis()
        _state.update { current ->
            if (current.loaded) current.copy(evaluatedAtEpochMs = now) else current
        }
    }

    private fun requestUpdateAll() {
        synchronized(refreshLock) {
            pendingRefreshAll = true
            pendingRefreshWidgetIds.clear()
        }
        refreshRequests.tryEmit(Unit)
    }

    private fun requestTargetedUpdate(widgetIds: Collection<Int>) {
        if (widgetIds.isEmpty()) return
        synchronized(refreshLock) {
            if (!pendingRefreshAll) {
                pendingRefreshWidgetIds.addAll(widgetIds)
            }
        }
        refreshRequests.tryEmit(Unit)
    }

    private fun buildWidgetSignatures(
        snapshot: WidgetSnapshot,
        feedbackMap: Map<Int, WidgetFeedback>
    ): Map<Int, WidgetRenderedSignature> {
        if (snapshot.configurations.isEmpty()) return emptyMap()
        val profilesById = snapshot.profiles.associateBy { it.id }
        val timeZone = java.util.TimeZone.getDefault()
        return buildMap(snapshot.configurations.size) {
            for (widgetId in snapshot.configurations.keys) {
                widgetRenderedSignature(widgetId, snapshot, feedbackMap[widgetId], profilesById, timeZone)?.let {
                    put(widgetId, it)
                }
            }
        }
    }

    private fun recordFullPublishedStateLocked(
        snapshot: WidgetSnapshot,
        displayConfig: DisplayConfig,
        feedbackMap: Map<Int, WidgetFeedback>
    ) {
        lastPublishedGlobalState = widgetGlobalVisualState(
            snapshot = snapshot,
            timeZoneId = displayConfig.timeZoneId,
            is24HourFormat = displayConfig.is24HourFormat
        )
        lastPublishedWidgetState.clear()
        lastPublishedWidgetState.putAll(buildWidgetSignatures(snapshot, feedbackMap))
    }

    private fun diffAndCommitPublishedState(
        snapshot: WidgetSnapshot,
        displayConfig: DisplayConfig,
        feedbackMap: Map<Int, WidgetFeedback>,
        extraWidgetIds: Set<Int>
    ): WidgetRefreshTarget {
        val nextGlobal = widgetGlobalVisualState(
            snapshot = snapshot,
            timeZoneId = displayConfig.timeZoneId,
            is24HourFormat = displayConfig.is24HourFormat
        )
        val nextSignatures = buildWidgetSignatures(snapshot, feedbackMap)
        return synchronized(refreshLock) {
            val target = computeWidgetRefreshTarget(
                previousGlobal = lastPublishedGlobalState,
                nextGlobal = nextGlobal,
                previousSignatures = lastPublishedWidgetState,
                nextSignatures = nextSignatures,
                extraWidgetIds = extraWidgetIds
            )
            lastPublishedGlobalState = nextGlobal
            lastPublishedWidgetState.clear()
            lastPublishedWidgetState.putAll(nextSignatures)
            target
        }
    }

    private fun scheduleRefreshTarget(target: WidgetRefreshTarget) {
        when (target) {
            WidgetRefreshTarget.None -> Unit
            WidgetRefreshTarget.All -> requestUpdateAll()
            is WidgetRefreshTarget.Specific -> requestTargetedUpdate(target.widgetIds)
        }
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun start() {
        synchronized(observationLock) {
            observation?.cancel()
            val next = applicationScope.launch(start = CoroutineStart.LAZY) {
                observationMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    try {
                        WidgetPickerPreviews.synchronize(app)
                        repository.awaitLoaded()
                        store.load()
                        commands.journal.load()
                        val relevantProfiles = repository.remotes.distinctUntilChanged(::widgetRelevantProfilesEqual)
                        val appearance = combine(themePreferences.useDynamicColor, themePreferences.colorMode) { dynamic, mode ->
                            dynamic to mode
                        }
                        val simulatedFlow = combine(
                            transmitterManager.transmitterType,
                            transmitterManager.forceMockMode
                        ) { type, forced ->
                            type == TransmitterType.MOCK || forced
                        }
                        val commandState = combine(
                            commands.journal.records,
                            repository.instanceVersions
                        ) { records, versions ->
                            records to versions
                        }
                        combine(
                            relevantProfiles,
                            store.configurations,
                            commandState,
                            appearance,
                            simulatedFlow
                        ) { profiles, configurations, cmdState, colors, isSimulated ->
                            val (records, versions) = cmdState
                            WidgetSnapshot(
                                loaded = true,
                                profiles = profiles,
                                configurations = configurations,
                                records = records,
                                simulated = isSimulated,
                                dynamicColor = colors.first,
                                colorMode = colors.second,
                                error = if (profiles.isEmpty()) repository.errorMessage.value else null,
                                profileVersions = versions
                            )
                        }.combine(repository.errorMessage) { snapshot, error -> snapshot.withRepositoryError(error) }
                        .mapLatest { snapshot ->
                            val currentIds = snapshot.profiles.mapTo(HashSet()) { it.id }
                            cachedCommands.keys.retainAll(currentIds)
                            snapshot.copy(commands = snapshot.profiles.associate { profile ->
                                currentCoroutineContext().ensureActive()
                                val availableActions = if (profile.isWidgetDynamicAc) {
                                    try {
                                        val protocol = requireNotNull(profile.acProtocolId)
                                        actions[protocol] ?: availableActionsForProtocol(protocol).also { actions[protocol] = it }
                                    }
                                    catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { emptySet() }
                                } else emptySet()
                                val key = CommandCacheKey(
                                    profile.id, profile.category, profile.buttons,
                                    profile.acProtocolId, profile.useStaticAcButtons, availableActions
                                )
                                val existing = cachedCommands[profile.id]
                                val choices = if (existing != null && existing.first == key) {
                                    existing.second
                                } else {
                                    WidgetCommands.choices(profile, availableActions).also {
                                        cachedCommands[profile.id] = key to it
                                    }
                                }
                                profile.id to choices
                            })
                        }.combine(configuration) { snapshot, current ->
                            snapshot.copy(
                                fontScale = current.fontScale,
                                isRtl = current.isRtl,
                                localeTags = current.localeTags
                            ) to current
                        }.collect { (rawSnapshot, displayConfig) ->
                            val snapshot = rawSnapshot.copy(evaluatedAtEpochMs = nowMillis())
                            _state.value = snapshot
                            val clearedFeedbackIds = LinkedHashSet<Int>()
                            _feedback.update { current ->
                                current.filter { (widgetId, entry) ->
                                    val keep = if (!entry.persistenceOnly) true else {
                                        val rid = entry.shortcut?.remoteId
                                        rid != null && snapshot.profiles.any { it.id == rid }
                                    }
                                    if (!keep) clearedFeedbackIds += widgetId
                                    keep
                                }
                            }
                            val target = diffAndCommitPublishedState(
                                snapshot = snapshot,
                                displayConfig = displayConfig,
                                feedbackMap = _feedback.value,
                                extraWidgetIds = clearedFeedbackIds
                            )
                            ready.complete(Unit)
                            scheduleRefreshTarget(target)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        val errorSnapshot = WidgetSnapshot(
                            loaded = true,
                            error = UiText.Resource(R.string.widget_config_read_failed)
                        )
                        _state.value = errorSnapshot
                        synchronized(refreshLock) {
                            recordFullPublishedStateLocked(errorSnapshot, configuration.value, _feedback.value)
                        }
                        ready.complete(Unit)
                        android.util.Log.e("RimoatWidget", "Widget initialization failed", e)
                        requestUpdateAll()
                    }
                }
            }
            observation = next
            next.start()
        }
    }

    suspend fun awaitReady() { ready.await() }

    suspend fun configurationChanged() {
        WidgetPickerPreviews.synchronize(app)
        val next = readDisplayConfig()
        if (configuration.value != next) {
            configuration.value = next
        }
    }

    suspend fun retry() {
        repository.loadAllRemotes()
        start()
    }

    suspend fun save(id: Int, configuration: WidgetConfiguration) {
        store.save(id, configuration)
        val nextConfigs = store.configurations.value
        var snapshot = _state.value
        _state.update { current ->
            current.copy(configurations = nextConfigs).also { snapshot = it }
        }
        val feedback = _feedback.value[id]
        if (snapshot.loaded) {
            synchronized(refreshLock) {
                val sig = widgetRenderedSignature(id, snapshot, feedback)
                if (sig != null) lastPublishedWidgetState[id] = sig
                else lastPublishedWidgetState.remove(id)
                pendingRefreshWidgetIds.remove(id)
            }
        }
        updateWidget(id)
    }

    suspend fun pruneDeletedRemotes(deletedRemoteIds: Set<String>): Boolean {
        if (deletedRemoteIds.isEmpty()) return false
        store.load()
        val previousConfigs = store.configurations.value
        val changed = store.pruneDeletedRemotes(deletedRemoteIds)
        val nextConfigs = store.configurations.value
        val clearedFeedbackIds = LinkedHashSet<Int>()
        _feedback.update { current ->
            current.filter { (widgetId, entry) ->
                val keep = entry.shortcut?.remoteId !in deletedRemoteIds
                if (!keep) clearedFeedbackIds += widgetId
                keep
            }
        }
        val affectedIds = LinkedHashSet<Int>(clearedFeedbackIds)
        for (widgetId in previousConfigs.keys + nextConfigs.keys) {
            if (previousConfigs[widgetId] != nextConfigs[widgetId]) {
                affectedIds += widgetId
            }
        }
        if (changed) {
            _state.update { it.copy(configurations = nextConfigs) }
        }
        if (affectedIds.isNotEmpty()) {
            requestTargetedUpdate(affectedIds)
        }
        return changed
    }

    suspend fun exportPortableBindings(validRemoteIds: Set<String>? = null): List<WidgetBindingSnapshot> {
        store.load()
        val activeIds = validRemoteIds ?: run {
            repository.awaitLoaded()
            repository.remotes.value.mapTo(HashSet()) { it.id }
        }
        return store.exportPortableBindings(activeIds)
    }

    suspend fun exportPortableBackup(
        scope: BackupExportScope = BackupExportScope.Full(includePreferences = true),
        preferences: PortablePreferences? = null
    ): ValidatedBackupExport {
        repository.awaitLoaded()
        val activeIds = when (scope) {
            is BackupExportScope.Full -> repository.remotes.value.mapTo(HashSet()) { it.id }
            is BackupExportScope.SingleRemote -> setOf(scope.remoteId)
            is BackupExportScope.Room -> repository.remotes.value.filter { it.room == scope.room }.mapTo(HashSet()) { it.id }
            is BackupExportScope.Subset -> scope.remoteIds.toSet()
        }
        val effectivePreferences = if (scope.includePreferences || preferences != null) {
            val base = preferences ?: repository.portablePreferences()
            val filteredTouchpad = base.touchpadEnabledRemoteIds.filterTo(linkedSetOf()) { it in activeIds }
            base.copy(touchpadEnabledRemoteIds = filteredTouchpad)
        } else null
        val bindings = exportPortableBindings(activeIds)
        return repository.exportBackup(scope, effectivePreferences, bindings)
    }

    fun schedulePortableBackupRestore(
        backup: RemoteBackup,
        validRemoteIds: Set<String>? = null,
        restoreTouchpadPreferences: Boolean = true,
        remoteIdMap: Map<String, String>? = null
    ): Job = applicationScope.launch {
        try {
            restorePortableBackup(
                backup = backup,
                validRemoteIds = validRemoteIds,
                restoreTouchpadPreferences = restoreTouchpadPreferences,
                remoteIdMap = remoteIdMap
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("RimoatWidget", "Portable backup restore failed", e)
        }
    }

    /**
     * Watches an import lifecycle on [applicationScope] so leaving the originating destination
     * does not cancel observation or drop an in-flight widget binding restore.
     */
    fun observePortableBackupRestore(
        owner: Any,
        ownerScope: CoroutineScope,
        pendingImport: StateFlow<ImportDocument?>,
        transferBusy: StateFlow<Boolean>,
        transferMessage: StateFlow<UiText?>,
        activeRemoteIds: () -> Set<String> = { repository.remotes.value.mapTo(HashSet()) { it.id } },
        completedImport: StateFlow<CompletedBackupImport?>? = null
    ) {
        if (!ownerScope.isActive || !applicationScope.isActive) return
        synchronized(backupRestoreWatchersLock) {
            if (backupRestoreWatchers[owner]?.isActive == true) return
            val candidateRef = java.util.concurrent.atomic.AtomicReference<RemoteBackup?>(
                if (completedImport == null) pendingImport.value?.backup else null
            )
            val lastHandledSequence = java.util.concurrent.atomic.AtomicLong(
                completedImport?.value?.sequence ?: Long.MIN_VALUE
            )
            val evaluate = {
                if (completedImport != null) {
                    val outcome = completedImport.value
                    if (outcome != null) {
                        var shouldHandle = false
                        while (true) {
                            val prev = lastHandledSequence.get()
                            if (outcome.sequence <= prev) break
                            if (lastHandledSequence.compareAndSet(prev, outcome.sequence)) {
                                shouldHandle = true
                                break
                            }
                        }
                        if (shouldHandle &&
                            outcome.widgetBindings.isNotEmpty() &&
                            outcome.importedRemoteIdMap.isNotEmpty()
                        ) {
                            // Run as a sibling job on applicationScope so clearing the owning
                            // ViewModel never cancels widget restoration mid-write.
                            schedulePortableBackupRestore(
                                backup = RemoteBackup(
                                    remotes = emptyList(),
                                    widgetBindings = outcome.widgetBindings
                                ),
                                validRemoteIds = activeRemoteIds(),
                                restoreTouchpadPreferences = false,
                                remoteIdMap = outcome.importedRemoteIdMap
                            )
                        }
                    }
                } else {
                    val pending = pendingImport.value
                    if (pending != null) {
                        candidateRef.set(pending.backup)
                    } else if (!transferBusy.value) {
                        val candidate = candidateRef.getAndSet(null)
                        if (candidate != null && transferMessage.value != null && candidate.widgetBindings.isNotEmpty()) {
                            // Run as a sibling job on applicationScope so clearing the owning
                            // ViewModel never cancels widget restoration mid-write.
                            schedulePortableBackupRestore(
                                backup = candidate,
                                validRemoteIds = activeRemoteIds(),
                                restoreTouchpadPreferences = false
                            )
                        }
                    }
                }
            }
            var ownerCompletion: DisposableHandle? = null
            // Use Unconfined + UNDISPATCHED so every StateFlow transition updates candidateRef
            // or consumes completedImport synchronously before rapid follow-up writes conflate it.
            val job = applicationScope.launch(
                context = Dispatchers.Unconfined,
                start = CoroutineStart.UNDISPATCHED
            ) {
                val self = coroutineContext[Job]
                try {
                    coroutineScope {
                        if (completedImport != null) {
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                completedImport.collect { evaluate() }
                            }
                        } else {
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                pendingImport.collect { observed ->
                                    if (observed != null) candidateRef.set(observed.backup)
                                    evaluate()
                                }
                            }
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                transferBusy.collect { evaluate() }
                            }
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                transferMessage.collect { evaluate() }
                            }
                        }
                    }
                } finally {
                    ownerCompletion?.dispose()
                    synchronized(backupRestoreWatchersLock) {
                        if (backupRestoreWatchers[owner] === self) {
                            backupRestoreWatchers.remove(owner)
                        }
                    }
                }
            }
            if (job.isActive) {
                backupRestoreWatchers[owner] = job
                ownerCompletion = ownerScope.coroutineContext[Job]?.invokeOnCompletion {
                    evaluate()
                    job.cancel()
                }
            }
        }
    }

    suspend fun restorePortableBackup(
        backup: RemoteBackup,
        validRemoteIds: Set<String>? = null,
        restoreTouchpadPreferences: Boolean = true,
        remoteIdMap: Map<String, String>? = null
    ): PortableBackupRestoreResult {
        repository.awaitLoaded()
        store.load()
        val activeIds = validRemoteIds ?: repository.remotes.value.mapTo(HashSet()) { it.id }
        val validTouchpadIds = if (restoreTouchpadPreferences) {
            backup.preferences?.touchpadEnabledRemoteIds
                .orEmpty()
                .mapNotNullTo(linkedSetOf()) { rawId ->
                    if (remoteIdMap == null) rawId.takeIf { it in activeIds }
                    else resolvePortableRemoteId(rawId, activeIds, remoteIdMap)
                }
        } else {
            emptySet()
        }
        if (validTouchpadIds.isNotEmpty()) {
            RemoteTouchpadPreferences.get(app).mergeEnabled(validTouchpadIds)
        }
        val effectiveBindings = when {
            remoteIdMap == null -> backup.widgetBindings
            remoteIdMap.isEmpty() || backup.widgetBindings.isEmpty() -> emptyList()
            else -> backup.widgetBindings.mapNotNull { binding ->
                remapWidgetBindingSnapshot(binding, activeIds, remoteIdMap)
            }
        }
        val restoredBindings = store.importPortableBindings(effectiveBindings, activeIds)
        if (restoredBindings > 0) {
            requestUpdateAll()
        }
        return PortableBackupRestoreResult(
            touchpadRemoteIdsRestored = validTouchpadIds,
            widgetBindingsRestored = restoredBindings
        )
    }

    private fun resolvePortableRemoteId(
        sourceId: String,
        activeIds: Set<String>,
        remoteIdMap: Map<String, String>
    ): String? {
        if (!PORTABLE_REMOTE_ID_PATTERN.matches(sourceId)) return null
        val mappedId = remoteIdMap[sourceId] ?: return null
        if (!PORTABLE_REMOTE_ID_PATTERN.matches(mappedId)) return null
        return mappedId.takeIf { it in activeIds }
    }

    private fun remapWidgetBindingSnapshot(
        binding: WidgetBindingSnapshot,
        activeIds: Set<String>,
        remoteIdMap: Map<String, String>
    ): WidgetBindingSnapshot? {
        val kind = WidgetKind.entries.firstOrNull { it.name == binding.kind } ?: return null
        val mappedShortcuts = binding.shortcuts
            .mapNotNull { shortcut ->
                val targetRemoteId = resolvePortableRemoteId(shortcut.remoteId, activeIds, remoteIdMap)
                    ?: return@mapNotNull null
                shortcut.copy(remoteId = targetRemoteId)
            }
            .distinctBy { Triple(it.remoteId, LegacyDirectionIds.migrateButtonId(it.buttonId), it.timerMinutes) }
        if (mappedShortcuts.isEmpty()) return null
        val mappedRemoteId = when (kind) {
            WidgetKind.SINGLE, WidgetKind.STATUS -> {
                if (binding.remoteId.isNotBlank()) {
                    resolvePortableRemoteId(binding.remoteId, activeIds, remoteIdMap) ?: return null
                } else {
                    ""
                }
            }
            WidgetKind.PANEL -> {
                if (binding.remoteId.isNotBlank()) {
                    resolvePortableRemoteId(binding.remoteId, activeIds, remoteIdMap).orEmpty()
                } else {
                    ""
                }
            }
        }
        return binding.copy(
            remoteId = mappedRemoteId,
            shortcuts = mappedShortcuts
        )
    }

    suspend fun updateAll() {
        refreshEvaluationTime()
        val snapshot = _state.value
        val displayConfig = configuration.value
        val feedbackMap = _feedback.value
        if (snapshot.loaded) {
            synchronized(refreshLock) {
                recordFullPublishedStateLocked(snapshot, displayConfig, feedbackMap)
            }
        }
        updateAllWidgets()
    }

    suspend fun updateWidget(widgetId: Int) {
        refreshEvaluationTime()
        val snapshot = _state.value
        val feedback = _feedback.value[widgetId]
        if (snapshot.loaded) {
            synchronized(refreshLock) {
                val sig = widgetRenderedSignature(widgetId, snapshot, feedback)
                if (sig != null) lastPublishedWidgetState[widgetId] = sig
                else lastPublishedWidgetState.remove(widgetId)
            }
        }
        updateWidgetById(widgetId)
    }

    private suspend fun defaultUpdateWidget(widgetId: Int) {
        val manager = safeAppWidgetManager(app) ?: return
        val provider = manager.safeCall("getAppWidgetInfo($widgetId)") {
            it.getAppWidgetInfo(widgetId)?.provider
        } ?: return
        val entry = WidgetPickerPreviews.entries.firstOrNull { it.receiver.name == provider.className } ?: return
        val glanceId = try {
            GlanceAppWidgetManager(app).getGlanceIdBy(widgetId)
        } catch (error: RuntimeException) {
            android.util.Log.w("RimoatWidget", "GlanceAppWidgetManager lookup failed for $widgetId", error)
            null
        } ?: return
        try { entry.widget.update(app, glanceId) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.e("RimoatWidget", "Widget update failed for $widgetId", e) }
    }

    private suspend fun defaultUpdateAll() {
        val manager = safeAppWidgetManager(app) ?: return
        for (entry in WidgetPickerPreviews.entries) {
            val hasBoundInstances = manager.safeCall("getAppWidgetIds(${entry.receiver.simpleName})") {
                it.getAppWidgetIds(ComponentName(app, entry.receiver)).isNotEmpty()
            } ?: true
            if (!hasBoundInstances) continue
            try { entry.widget.updateAll(app) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.e("RimoatWidget", "Widget update failed", e) }
        }
    }

    private fun syncTouchedRemotesIntoSnapshot(remoteIds: Set<String>): WidgetSnapshot {
        val now = nowMillis()
        if (remoteIds.isEmpty()) {
            refreshEvaluationTime()
            return _state.value
        }
        val liveProfilesById = repository.remotes.value
            .filter { it.id in remoteIds }
            .associateBy { it.id }
        val liveRecords = commands.journal.records.value
        val liveVersions = repository.instanceVersions.value
        var updated = _state.value
        _state.update { current ->
            if (!current.loaded) {
                current
            } else {
                val nextProfiles = current.profiles.mapNotNull { existing ->
                    if (existing.id in remoteIds) liveProfilesById[existing.id] else existing
                }
                val nextRecords = current.records.toMutableMap().apply {
                    for (remoteId in remoteIds) {
                        val latest = liveRecords[remoteId]
                        if (latest != null) put(remoteId, latest) else remove(remoteId)
                    }
                }
                val nextVersions = current.profileVersions.toMutableMap().apply {
                    for (remoteId in remoteIds) {
                        val latest = liveVersions[remoteId]
                        if (latest != null) put(remoteId, latest) else remove(remoteId)
                    }
                }
                current.copy(
                    profiles = nextProfiles,
                    records = nextRecords,
                    profileVersions = nextVersions,
                    evaluatedAtEpochMs = now
                )
            }.also { updated = it }
        }
        return updated
    }

    private suspend fun refreshWidgetsAfterPerform(
        touchedWidgetIds: Set<Int>,
        touchedRemoteIds: Set<String>,
        failedWidgetIds: Set<Int>
    ) {
        if (touchedWidgetIds.isEmpty() && touchedRemoteIds.isEmpty() && failedWidgetIds.isEmpty()) return
        val snapshot = syncTouchedRemotesIntoSnapshot(touchedRemoteIds)
        val currentFeedback = _feedback.value
        val candidateIds = LinkedHashSet<Int>(touchedWidgetIds)
        candidateIds.addAll(failedWidgetIds)
        if (touchedRemoteIds.isNotEmpty()) {
            for ((widgetId, config) in snapshot.configurations) {
                if (config.referencedRemoteIds().any { it in touchedRemoteIds }) {
                    candidateIds += widgetId
                }
            }
        }
        val profilesById = snapshot.profiles.associateBy { it.id }
        val timeZone = java.util.TimeZone.getDefault()
        val widgetsToRefresh = synchronized(refreshLock) {
            val result = ArrayList<Int>()
            for (widgetId in candidateIds) {
                val nextSig = if (snapshot.loaded) {
                    widgetRenderedSignature(widgetId, snapshot, currentFeedback[widgetId], profilesById, timeZone)
                } else {
                    null
                }
                val prevSig = lastPublishedWidgetState[widgetId]
                val wasQueued = pendingRefreshWidgetIds.remove(widgetId)
                val shouldRefresh = widgetId in failedWidgetIds || nextSig != prevSig || wasQueued
                if (shouldRefresh) {
                    if (nextSig != null) {
                        lastPublishedWidgetState[widgetId] = nextSig
                    } else {
                        lastPublishedWidgetState.remove(widgetId)
                    }
                    result += widgetId
                }
            }
            result
        }
        for (widgetId in widgetsToRefresh) {
            updateWidget(widgetId)
        }
    }

    suspend fun perform(widgetId: Int, shortcut: WidgetShortcut) {
        awaitReady()
        val route = transmitterManager.currentTransmitterTypeAfterCheck()
        val profile = repository.getRemote(shortcut.remoteId)
        val request = WidgetAction(
            widgetId, shortcut, store.configurations.value[widgetId],
            repository.remoteInstanceVersion(shortcut.remoteId), route,
            if (route == TransmitterType.AUDIO) transmitterManager.audioTransmitter.confirmedConnection else null,
            WidgetCommand(shortcut.buttonId, "", null).isPower(profile), elapsedMillis()
        )
        scheduler.perform(request)
    }

    private fun onActionEvent(request: WidgetAction, event: WidgetActionScheduler.Event): Boolean {
        val reason = when (event) {
            WidgetActionScheduler.Event.COMPLETED -> {
                _feedback.update { it - request.widgetId }
                return false
            }
            WidgetActionScheduler.Event.BUSY -> R.string.widget_action_busy
            WidgetActionScheduler.Event.INTERRUPTED -> R.string.widget_interrupted
        }
        val feedback = WidgetFeedback(UiText.Resource(reason), error = true, shortcut = request.shortcut)
        if (_feedback.value[request.widgetId] == feedback) return false
        _feedback.update { it + (request.widgetId to feedback) }
        return true
    }

    private fun validateRequest(request: WidgetAction, queued: Boolean) {
        applicationScope.ensureActive()
        if (queued && scheduler.expired(request)) throw UiTextException(UiText.Resource(R.string.widget_interrupted))
        val binding = store.configurations.value[request.widgetId]
            ?: throw UiTextException(UiText.Resource(R.string.widget_select_remote_first))
        if (binding !== request.binding || request.shortcut !in binding.shortcuts) {
            throw UiTextException(UiText.Resource(R.string.widget_shortcut_changed))
        }
        if (repository.remoteInstanceVersion(request.shortcut.remoteId) != request.version) {
            throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
        }
        if (transmitterManager.currentTransmitterType() != request.route ||
            (request.route == TransmitterType.AUDIO && transmitterManager.audioTransmitter.confirmedConnection !== request.audioConnection)) {
            throw UiTextException(UiText.Resource(R.string.msg_transmitter_changed))
        }
    }

    private suspend fun executeSingleAction(request: WidgetAction, queued: Boolean): Boolean {
        val widgetId = request.widgetId
        val shortcut = request.shortcut
        return try {
            currentCoroutineContext().ensureActive()
            validateRequest(request, queued)
            val profile = repository.getRemote(shortcut.remoteId)
                ?: throw UiTextException(UiText.Resource(R.string.widget_remote_removed))
            val isSimulated = request.route == TransmitterType.MOCK
            val liveSettings = if (profile.isWidgetDynamicAc) {
                widgetAcSettings(
                    profile = profile,
                    record = commands.journal.records.value[profile.id],
                    simulated = isSimulated
                )
            } else null
            val availableActions = if (profile.isWidgetDynamicAc) {
                try {
                    val protocol = requireNotNull(profile.acProtocolId)
                    actions[protocol] ?: availableActionsForProtocol(protocol).also { actions[protocol] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptySet()
                }
            } else emptySet()
            val availableCommands = WidgetCommands.choices(profile, availableActions)
            val executionIntent = WidgetCommands.resolveExecutionIntent(
                shortcut = shortcut,
                profile = profile,
                choices = availableCommands,
                settings = liveSettings
            )
            when (executionIntent) {
                is WidgetShortcutIntent.Unavailable -> {
                    throw UiTextException(UiText.Resource(executionIntent.reasonRes))
                }
                is WidgetShortcutIntent.OpenTimerConfig -> {
                    throw UiTextException(UiText.Resource(R.string.widget_timer_open_in_app))
                }
                is WidgetShortcutIntent.TransmitAc,
                is WidgetShortcutIntent.TransmitButton -> Unit
            }
            val action = widgetAcActionForId(profile, shortcut.buttonId)
            if (action != null && liveSettings?.temperatureBoundaryReason(action) != null) {
                val reason = if (action == AcAction.TEMP_UP) R.string.control_reason_temperature_maximum
                    else R.string.control_reason_temperature_minimum
                throw UiTextException(UiText.Resource(reason))
            }
            beforeCommandExecution?.invoke(widgetId, shortcut)
            val validateBinding: suspend () -> Unit = {
                currentCoroutineContext().ensureActive()
                validateRequest(request, queued)
                performKeyPressHaptic(app)
            }
            val result = when (executionIntent) {
                is WidgetShortcutIntent.TransmitAc -> commands.executeAcCommand(
                    remoteId = profile.id,
                    command = executionIntent.command,
                    owner = "widget:$widgetId",
                    rejectIfBusy = false,
                    beforeTransmission = validateBinding
                )
                is WidgetShortcutIntent.TransmitButton -> commands.executeButton(
                    profile.id,
                    executionIntent.buttonId,
                    "widget:$widgetId",
                    rejectIfBusy = false,
                    beforeTransmission = validateBinding
                )
                is WidgetShortcutIntent.OpenTimerConfig,
                is WidgetShortcutIntent.Unavailable -> null
            }
            if (result == null) throw UiTextException(UiText.Resource(R.string.widget_interrupted))
            val warning = result.warning
            if (warning != null) {
                _feedback.update {
                    it + (widgetId to WidgetFeedback(warning, error = true, shortcut = shortcut, persistenceOnly = true))
                }
            }
            warning == null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = e.toAppError(R.string.widget_send_failed).message
            _feedback.update { it + (widgetId to WidgetFeedback(detail, error = true, shortcut = shortcut)) }
            false
        }
    }

    companion object {
        private val PORTABLE_REMOTE_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
