package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import org.qinyan.rimoat.data.AtomicLocalFile
import org.qinyan.rimoat.data.LegacyDirectionIds
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.WidgetBindingSnapshot
import org.qinyan.rimoat.data.WidgetShortcutSnapshot
import org.qinyan.rimoat.i18n.requireUiText

@Serializable
private data class StoredWidgets(
    val configurations: Map<Int, WidgetConfiguration> = emptyMap(),
    val completedRestores: Set<String> = emptySet(),
    val importedTemplates: List<WidgetConfiguration> = emptyList()
)

class WidgetStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private var loaded = false
    private var restores = emptySet<String>()
    private val _configurations = MutableStateFlow<Map<Int, WidgetConfiguration>>(emptyMap())
    val configurations = _configurations.asStateFlow()
    private val _importedTemplates = MutableStateFlow<List<WidgetConfiguration>>(emptyList())
    val importedTemplates = _importedTemplates.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { readLocked() } }

    private fun readLocked() {
        if (loaded) return
        val stored = if (file.exists()) {
            val text = file.readText()
            try {
                val (decoded, changed) = decodeStoredWidgetsWithMigration(text)
                if (changed) {
                    AtomicLocalFile.write(file, json.encodeToString(decoded))
                }
                decoded
            } catch (e: IllegalArgumentException) {
                val backup = File(file.parentFile, "${file.nameWithoutExtension}-corrupt-${UUID.randomUUID()}.json")
                if (!file.renameTo(backup)) throw IOException("Unable to back up widget storage", e)
                StoredWidgets()
            }
        } else StoredWidgets()
        _configurations.value = stored.configurations
        _importedTemplates.value = stored.importedTemplates
        restores = stored.completedRestores
        loaded = true
    }

    private fun decodeStoredWidgetsWithMigration(text: String): Pair<StoredWidgets, Boolean> {
        val root = json.parseToJsonElement(text) as? JsonObject
            ?: throw SerializationException("Expected a widget storage object")
        // Older files store the configuration map directly at the root.
        val wrappedConfigurations = root["configurations"]
        val entries = if (wrappedConfigurations == null) root else {
            wrappedConfigurations as? JsonObject ?: throw SerializationException("Expected a widget configuration map")
        }
        val completedRestores = if (wrappedConfigurations == null) emptySet() else {
            root["completedRestores"]?.let { json.decodeFromJsonElement<Set<String>>(it) }.orEmpty()
        }
        var changed = false
        val configurations = buildMap {
            for ((key, entry) in entries) {
                val id = key.toIntOrNull()?.takeIf { it > 0 } ?: continue
                val configuration = decodeAndMigrateConfiguration(entry) { changed = true } ?: continue
                put(id, configuration)
            }
        }
        val importedTemplates = if (wrappedConfigurations == null) {
            emptyList()
        } else {
            val array = root["importedTemplates"] as? JsonArray
            array?.mapNotNull { element ->
                decodeAndMigrateConfiguration(element) { changed = true }
            }.orEmpty().distinct().take(RemoteBackupCodec.MAX_WIDGET_BINDINGS)
        }
        return StoredWidgets(configurations, completedRestores, importedTemplates) to changed
    }

    private fun decodeAndMigrateConfiguration(
        element: kotlinx.serialization.json.JsonElement,
        onMigrated: () -> Unit
    ): WidgetConfiguration? = try {
        val decoded = json.decodeFromJsonElement<WidgetConfiguration>(element)
        val migratedShortcuts = decoded.shortcuts
            .map { it.copy(buttonId = LegacyDirectionIds.migrateButtonId(it.buttonId)) }
            .distinct()
        val migrated = if (migratedShortcuts != decoded.shortcuts) {
            onMigrated()
            decoded.copy(shortcuts = migratedShortcuts)
        } else decoded
        migrated.also { it.validate() }
    } catch (_: IllegalArgumentException) {
        null
    }

    suspend fun save(id: Int, configuration: WidgetConfiguration) = withContext(Dispatchers.IO) {
        mutex.withLock {
            readLocked()
            requireUiText(id > 0, R.string.widget_invalid_id)
            configuration.validate()
            val isNewBinding = id !in _configurations.value
            val nextConfigs = _configurations.value + (id to configuration)
            val nextTemplates = if (isNewBinding && configuration in _importedTemplates.value) {
                val remaining = _importedTemplates.value.toMutableList()
                remaining.remove(configuration)
                remaining.toList()
            } else {
                _importedTemplates.value
            }
            writeLocked(nextConfigs, restores, nextTemplates)
        }
    }

    suspend fun remove(id: Int) = mutate { it - id }

    suspend fun remap(
        oldIds: IntArray,
        newIds: IntArray,
        restoreId: String = oldIds.joinToString() + ":" + newIds.joinToString()
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            readLocked()
            require(oldIds.size == newIds.size && newIds.all { it > 0 })
            if (restoreId in restores) return@withLock
            val previous = _configurations.value
            val migrated = oldIds.zip(newIds.toList()).mapNotNull { (old, new) -> previous[old]?.let { new to it } }.toMap()
            val next = (previous - oldIds.toSet()) + migrated
            val nextRestores = (restores + restoreId).toList().takeLast(64).toSet()
            writeLocked(next, nextRestores, _importedTemplates.value)
        }
    }

    /** Removes or trims widget bindings and imported templates referencing permanently deleted remotes. */
    suspend fun pruneDeletedRemotes(deletedRemoteIds: Set<String>): Boolean = withContext(Dispatchers.IO) {
        if (deletedRemoteIds.isEmpty()) return@withContext false
        mutex.withLock {
            readLocked()
            val previousConfigs = _configurations.value
            val nextConfigs = buildMap {
                for ((widgetId, config) in previousConfigs) {
                    val pruned = pruneConfiguration(config, deletedRemoteIds) ?: continue
                    put(widgetId, pruned)
                }
            }
            val previousTemplates = _importedTemplates.value
            val nextTemplates = previousTemplates.mapNotNull { pruneConfiguration(it, deletedRemoteIds) }.distinct()
            if (nextConfigs == previousConfigs && nextTemplates == previousTemplates) {
                return@withLock false
            }
            writeLocked(nextConfigs, restores, nextTemplates)
            true
        }
    }

    /** Exports portable widget shortcut layouts (independent of Android AppWidget IDs). */
    suspend fun exportPortableBindings(validRemoteIds: Set<String>? = null): List<WidgetBindingSnapshot> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                readLocked()
                val candidates = _configurations.value.entries.sortedBy { it.key }.map { it.value } +
                    _importedTemplates.value
                candidates.mapNotNull { config -> toPortableSnapshot(config, validRemoteIds) }
                    .distinct()
                    .take(RemoteBackupCodec.MAX_WIDGET_BINDINGS)
            }
        }

    /** Stores validated portable widget layouts from an imported backup for valid remote IDs. */
    suspend fun importPortableBindings(
        bindings: List<WidgetBindingSnapshot>,
        validRemoteIds: Set<String>
    ): Int = withContext(Dispatchers.IO) {
        if (bindings.isEmpty() || validRemoteIds.isEmpty()) return@withContext 0
        mutex.withLock {
            readLocked()
            val restored = bindings.mapNotNull { fromPortableSnapshot(it, validRemoteIds) }.distinct()
            if (restored.isEmpty()) return@withLock 0
            val merged = (restored + _importedTemplates.value)
                .distinct()
                .take(RemoteBackupCodec.MAX_WIDGET_BINDINGS)
            if (merged != _importedTemplates.value) {
                writeLocked(_configurations.value, restores, merged)
            }
            restored.size
        }
    }

    /** Returns the first valid imported template matching [kind] to pre-fill a newly placed widget. */
    fun suggestedInitialConfiguration(kind: WidgetKind, validRemoteIds: Set<String>): WidgetConfiguration? {
        if (validRemoteIds.isEmpty()) return null
        return _importedTemplates.value.firstNotNullOfOrNull { template ->
            if (template.kind != kind) return@firstNotNullOfOrNull null
            filterConfigurationToValidRemotes(template, validRemoteIds)
        }
    }

    private fun pruneConfiguration(
        config: WidgetConfiguration,
        deletedRemoteIds: Set<String>
    ): WidgetConfiguration? {
        val remainingShortcuts = config.shortcuts.filterNot { it.remoteId in deletedRemoteIds }
        if (remainingShortcuts.isEmpty()) return null
        return when (config.kind) {
            WidgetKind.SINGLE, WidgetKind.STATUS -> {
                if (config.remoteId in deletedRemoteIds) null
                else config.copy(shortcuts = remainingShortcuts).takeIf { runCatching { it.validate() }.isSuccess }
            }
            WidgetKind.PANEL -> {
                val nextRemoteId = if (config.remoteId in deletedRemoteIds) {
                    remainingShortcuts.first().remoteId
                } else {
                    config.remoteId
                }
                config.copy(remoteId = nextRemoteId, shortcuts = remainingShortcuts)
                    .takeIf { runCatching { it.validate() }.isSuccess }
            }
        }
    }

    private fun filterConfigurationToValidRemotes(
        config: WidgetConfiguration,
        validRemoteIds: Set<String>
    ): WidgetConfiguration? {
        val validShortcuts = config.shortcuts.filter { it.remoteId in validRemoteIds }.distinct()
        if (validShortcuts.isEmpty()) return null
        return when (config.kind) {
            WidgetKind.SINGLE -> {
                if (config.remoteId !in validRemoteIds) return null
                val first = validShortcuts.firstOrNull { it.remoteId == config.remoteId } ?: return null
                config.copy(shortcuts = listOf(first)).takeIf { runCatching { it.validate() }.isSuccess }
            }
            WidgetKind.STATUS -> {
                if (config.remoteId !in validRemoteIds) return null
                val matching = validShortcuts.filter { it.remoteId == config.remoteId }
                if (matching.isEmpty()) return null
                config.copy(shortcuts = matching).takeIf { runCatching { it.validate() }.isSuccess }
            }
            WidgetKind.PANEL -> {
                val remoteId = config.remoteId.takeIf { it.isBlank() || it in validRemoteIds }.orEmpty()
                config.copy(remoteId = remoteId, shortcuts = validShortcuts)
                    .takeIf { runCatching { it.validate() }.isSuccess }
            }
        }
    }

    private fun toPortableSnapshot(
        config: WidgetConfiguration,
        validRemoteIds: Set<String>?
    ): WidgetBindingSnapshot? {
        val filtered = if (validRemoteIds == null) {
            config.takeIf { it.shortcuts.isNotEmpty() && runCatching { it.validate() }.isSuccess }
        } else {
            filterConfigurationToValidRemotes(config, validRemoteIds)
        } ?: return null
        return WidgetBindingSnapshot(
            kind = filtered.kind.name,
            remoteId = filtered.remoteId,
            shortcuts = filtered.shortcuts.map { shortcut ->
                WidgetShortcutSnapshot(
                    remoteId = shortcut.remoteId,
                    buttonId = shortcut.buttonId,
                    timerMinutes = shortcut.timerMinutes
                )
            },
            arrangement = filtered.arrangement.name
        )
    }

    private fun fromPortableSnapshot(
        snapshot: WidgetBindingSnapshot,
        validRemoteIds: Set<String>
    ): WidgetConfiguration? {
        val kind = WidgetKind.entries.firstOrNull { it.name == snapshot.kind } ?: return null
        val arrangement = WidgetArrangement.entries.firstOrNull { it.name == snapshot.arrangement }
            ?: WidgetArrangement.GRID
        val shortcuts = snapshot.shortcuts
            .map { item ->
                WidgetShortcut(
                    remoteId = item.remoteId,
                    buttonId = LegacyDirectionIds.migrateButtonId(item.buttonId),
                    timerMinutes = item.timerMinutes
                )
            }
            .filter { it.remoteId in validRemoteIds && it.isSyntacticallyValid() }
            .distinct()
            .take(WidgetConfiguration.MAX_SHORTCUTS)
        if (shortcuts.isEmpty()) return null
        val candidate = when (kind) {
            WidgetKind.SINGLE -> {
                val targetRemote = snapshot.remoteId.takeIf { it in validRemoteIds } ?: shortcuts.first().remoteId
                val primary = shortcuts.firstOrNull { it.remoteId == targetRemote } ?: return null
                WidgetConfiguration(
                    kind = WidgetKind.SINGLE,
                    remoteId = targetRemote,
                    shortcuts = listOf(primary),
                    arrangement = arrangement
                )
            }
            WidgetKind.STATUS -> {
                val targetRemote = snapshot.remoteId.takeIf { it in validRemoteIds } ?: return null
                val matching = shortcuts.filter { it.remoteId == targetRemote }
                if (matching.isEmpty()) return null
                WidgetConfiguration(
                    kind = WidgetKind.STATUS,
                    remoteId = targetRemote,
                    shortcuts = matching,
                    arrangement = arrangement
                )
            }
            WidgetKind.PANEL -> {
                val targetRemote = snapshot.remoteId.takeIf { it in validRemoteIds }.orEmpty()
                WidgetConfiguration(
                    kind = WidgetKind.PANEL,
                    remoteId = targetRemote,
                    shortcuts = shortcuts,
                    arrangement = arrangement
                )
            }
        }
        return candidate.takeIf { runCatching { it.validate() }.isSuccess }
    }

    private suspend fun mutate(transform: (Map<Int, WidgetConfiguration>) -> Map<Int, WidgetConfiguration>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                readLocked()
                val next = transform(_configurations.value)
                writeLocked(next, restores, _importedTemplates.value)
            }
        }

    private fun writeLocked(
        nextConfigs: Map<Int, WidgetConfiguration>,
        nextRestores: Set<String>,
        nextTemplates: List<WidgetConfiguration>
    ) {
        AtomicLocalFile.write(file, json.encodeToString(StoredWidgets(nextConfigs, nextRestores, nextTemplates)))
        restores = nextRestores
        _configurations.value = nextConfigs
        _importedTemplates.value = nextTemplates
    }
}
