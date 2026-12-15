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
    val pendingAcSaves: Map<String, PendingAcSave> = emptyMap(),
    val profileVersions: Map<String, Long> = emptyMap(),
    val evaluatedAtEpochMs: Long = 0L
)

internal fun WidgetSnapshot.withRepositoryError(error: UiText?): WidgetSnapshot =
    copy(error = error.takeIf { profiles.isEmpty() })

internal fun widgetRelevantProfilesEqual(old: List<RemoteProfile>, new: List<RemoteProfile>): Boolean =
    old.size == new.size && old.indices.all { index ->
        old[index].copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L) ==
            new[index].copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L)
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
    private val sending = MutableStateFlow(false)
    private val ready = CompletableDeferred<Unit>()
    private val actionMutex = Mutex()
    private val observationLock = Any()
    private val observationMutex = Mutex()
    private var observation: Job? = null
    private val actions = java.util.concurrent.ConcurrentHashMap<Int, Set<AcAction>>()
    private val cachedCommands = mutableMapOf<String, Pair<CommandCacheKey, List<WidgetCommand>>>()
    internal var nowMillis: () -> Long = System::currentTimeMillis
    internal var availableActionsForProtocol: suspend (Int) -> Set<AcAction> = acSignals::availableActions
        set(value) {
            field = value
            actions.clear()
        }
    internal var updateDebounceMs: Long = 50L
    internal var updateWidgetById: suspend (Int) -> Unit = ::defaultUpdateWidget
    internal var updateAllWidgets: suspend () -> Unit = ::defaultUpdateAll
    private val updateAllRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    init {
        applicationScope.launch {
            @OptIn(FlowPreview::class)
            updateAllRequests
                .conflate()
                .debounce { updateDebounceMs }
                .collect { updateAll() }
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
        updateAllRequests.tryEmit(Unit)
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
                            commands.pendingAcSaves,
                            repository.instanceVersions
                        ) { records, pendingSaves, versions ->
                            Triple(records, pendingSaves, versions)
                        }
                        combine(
                            relevantProfiles,
                            store.configurations,
                            commandState,
                            appearance,
                            simulatedFlow
                        ) { profiles, configurations, cmdState, colors, isSimulated ->
                            val (records, pendingSaves, versions) = cmdState
                            WidgetSnapshot(
                                loaded = true,
                                profiles = profiles,
                                configurations = configurations,
                                records = records,
                                simulated = isSimulated,
                                dynamicColor = colors.first,
                                colorMode = colors.second,
                                error = if (profiles.isEmpty()) repository.errorMessage.value else null,
                                pendingAcSaves = pendingSaves,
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
                            snapshot.copy(fontScale = current.fontScale,
                                isRtl = current.isRtl,
                                localeTags = current.localeTags)
                        }.combine(sending) { snapshot, isSending ->
                            snapshot.copy(sending = isSending)
                        }.collect { snapshot ->
                            _state.value = snapshot.copy(evaluatedAtEpochMs = nowMillis())
                            _feedback.update { current ->
                                current.filterValues { entry ->
                                    if (!entry.persistenceOnly) true
                                    else {
                                        val rid = entry.shortcut?.remoteId ?: return@filterValues false
                                        val profile = snapshot.profiles.firstOrNull { it.id == rid }
                                        profile != null && widgetAcResolution(
                                            profile = profile,
                                            record = snapshot.records[rid],
                                            simulated = snapshot.simulated,
                                            pendingSave = snapshot.pendingAcSaves[rid],
                                            instanceVersion = snapshot.profileVersions[rid]
                                        ).pendingSave
                                    }
                                }
                            }
                            ready.complete(Unit)
                            requestUpdateAll()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        _state.value = WidgetSnapshot(loaded = true, error = UiText.Resource(R.string.widget_config_read_failed))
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
        _state.update { it.copy(configurations = store.configurations.value) }
        updateWidget(id)
    }

    suspend fun updateAll() {
        refreshEvaluationTime()
        updateAllWidgets()
    }

    suspend fun updateWidget(widgetId: Int) {
        refreshEvaluationTime()
        updateWidgetById(widgetId)
    }

    private suspend fun defaultUpdateWidget(widgetId: Int) {
        val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return
        val provider = runCatching { manager.getAppWidgetInfo(widgetId)?.provider }.getOrNull() ?: return
        val entry = WidgetPickerPreviews.entries.firstOrNull { it.receiver.name == provider.className } ?: return
        val glanceId = runCatching { GlanceAppWidgetManager(app).getGlanceIdBy(widgetId) }.getOrNull() ?: return
        try { entry.widget.update(app, glanceId) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.e("RimoatWidget", "Widget update failed for $widgetId", e) }
    }

    private suspend fun defaultUpdateAll() {
        val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull()
        for (entry in WidgetPickerPreviews.entries) {
            val hasBoundInstances = if (manager != null) {
                try {
                    manager.getAppWidgetIds(ComponentName(app, entry.receiver)).isNotEmpty()
                } catch (_: RuntimeException) {
                    true
                }
            } else true
            if (!hasBoundInstances) continue
            try { entry.widget.updateAll(app) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.e("RimoatWidget", "Widget update failed", e) }
        }
    }

    suspend fun retryPendingSave(remoteId: String): Boolean {
        awaitReady()
        val saved = commands.retryPendingAcSave(remoteId)
        if (saved) {
            _feedback.update { current ->
                current.filterValues { !(it.persistenceOnly && it.shortcut?.remoteId == remoteId) }
            }
            requestUpdateAll()
        }
        return saved
    }

    suspend fun perform(widgetId: Int, shortcut: WidgetShortcut) {
        awaitReady()
        if (!actionMutex.tryLock()) {
            // Refresh the rejected instance so it reflects the active global busy state without queuing IR commands.
            updateWidget(widgetId)
            return
        }
        try {
            sending.value = true
            _state.update { it.copy(sending = true) }
            val configuration = store.configurations.value[widgetId]
                ?: throw UiTextException(UiText.Resource(R.string.widget_select_remote_first))
            if (shortcut !in configuration.shortcuts) {
                throw UiTextException(UiText.Resource(R.string.widget_shortcut_changed))
            }
            val profile = repository.getRemote(shortcut.remoteId)
                ?: throw UiTextException(UiText.Resource(R.string.widget_remote_removed))
            val isSimulated = transmitterManager.transmitterType.value == TransmitterType.MOCK ||
                transmitterManager.forceMockMode.value
            val liveSettings = if (profile.isWidgetDynamicAc) {
                widgetAcSettings(
                    profile = profile,
                    record = commands.journal.records.value[profile.id],
                    simulated = isSimulated,
                    pendingSave = commands.pendingAcSaves.value[profile.id],
                    instanceVersion = repository.remoteInstanceVersion(profile.id)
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
            _feedback.update { it + (widgetId to WidgetFeedback(UiText.Resource(R.string.widget_sending), busy = true)) }
            updateWidget(widgetId)
            val validateBinding: suspend () -> Unit = {
                if (shortcut !in store.configurations.value[widgetId]?.shortcuts.orEmpty()) {
                    throw UiTextException(UiText.Resource(R.string.widget_shortcut_changed))
                }
            }
            val result = when (executionIntent) {
                is WidgetShortcutIntent.TransmitAc -> commands.executeAcCommand(
                    remoteId = profile.id,
                    command = executionIntent.command,
                    owner = "widget:$widgetId",
                    rejectIfBusy = true,
                    beforeTransmission = validateBinding
                )
                is WidgetShortcutIntent.TransmitButton -> commands.executeButton(
                    profile.id,
                    executionIntent.buttonId,
                    "widget:$widgetId",
                    rejectIfBusy = true,
                    beforeTransmission = validateBinding
                )
                is WidgetShortcutIntent.OpenTimerConfig,
                is WidgetShortcutIntent.Unavailable -> null
            }
            _feedback.update {
                val warning = result?.warning
                if (warning != null) {
                    it + (widgetId to WidgetFeedback(warning, error = true, shortcut = shortcut, persistenceOnly = true))
                } else it - widgetId
            }
        } catch (e: CancellationException) {
            _feedback.update { it + (widgetId to WidgetFeedback(UiText.Resource(R.string.widget_interrupted), error = true, shortcut = shortcut)) }
            throw e
        }
        catch (e: Exception) {
            val detail = e.toAppError(R.string.widget_send_failed).message
            _feedback.update { it + (widgetId to WidgetFeedback(detail, error = true, shortcut = shortcut)) }
        } finally {
            sending.value = false
            _state.update { it.copy(sending = false) }
            actionMutex.unlock()
            withContext(NonCancellable) {
                updateWidget(widgetId)
            }
        }
    }
}
