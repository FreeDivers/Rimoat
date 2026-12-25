package org.qinyan.rimoat.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.qinyan.rimoat.data.ac.AcProtocolEngine
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import java.io.File
import java.io.FileNotFoundException

/**
 * Pure-Kotlin offline AC protocol encoder, capability resolver, and waveform matcher across all
 * 101 bundled air-conditioner protocols (`ac_index.json` / `ac_features.json`).
 */
class AcSignalStore(
    private val context: Context
) : AcSignalEncoder {

    private data class ParsedIndex(
        val remotes: Map<String, Int>,
        val modes: Map<Int, List<AcMode>>,
        val remotesByProtocol: Map<Int, List<String>>
    )

    private data class FrameCacheKey(
        val protocol: Int,
        val settings: AcSettings,
        val action: AcAction
    )

    private data class TempInvarianceKey(
        val protocol: Int,
        val normalizedSettings: AcSettings,
        val action: AcAction
    )

    private val parsedIndexLazy = lazy {
        val assetText = try {
            context.assets.open("ac_index.json").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            null
        }
        if (assetText != null) {
            val root = Json.parseToJsonElement(assetText).jsonObject
            val remotesObj = root.getValue("remotes").jsonObject
            val remotes = HashMap<String, Int>(remotesObj.size)
            val byProtocol = HashMap<Int, MutableList<String>>()
            for ((remoteId, value) in remotesObj) {
                val protocolId = value.jsonPrimitive.int
                remotes[remoteId] = protocolId
                byProtocol.getOrPut(protocolId) { mutableListOf() }.add(remoteId)
            }
            val modesObj = root.getValue("modes").jsonObject
            val modes = HashMap<Int, List<AcMode>>(modesObj.size)
            for ((protocolStr, arr) in modesObj) {
                val protocolId = protocolStr.toIntOrNull() ?: continue
                val available = arr.jsonArray.mapTo(HashSet()) { it.jsonPrimitive.int }
                modes[protocolId] = AcMode.entries.filter { it.nativeValue in available }
            }
            ParsedIndex(remotes, modes, byProtocol)
        } else {
            val modes = HashMap<Int, List<AcMode>>(AcProtocolEngine.allProtocolIds.size * 2)
            for (pid in AcProtocolEngine.allProtocolIds) {
                AcProtocolEngine.supportedModes(pid)?.let { modes[pid] = it }
            }
            ParsedIndex(
                remotes = AcProtocolEngine.allProtocolIds.flatMap { pid ->
                    AcProtocolEngine.remoteIdsForProtocol(pid).map { rid -> rid to pid }
                }.toMap(),
                modes = modes,
                remotesByProtocol = AcProtocolEngine.allProtocolIds.associateWith { pid ->
                    AcProtocolEngine.remoteIdsForProtocol(pid)
                }
            )
        }
    }

    private val parsedIndex: ParsedIndex
        get() = parsedIndexLazy.value

    private val featureKeysByProtocolLazy = lazy {
        val assetText = try {
            context.assets.open("ac_features.json").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            null
        }
        if (assetText != null) {
            val root = Json.parseToJsonElement(assetText).jsonObject
            val map = HashMap<Int, Set<Int>>(root.size)
            for ((protocolStr, obj) in root) {
                val protocolId = protocolStr.toIntOrNull() ?: continue
                val keysArr = obj.jsonObject["keys"]?.jsonArray ?: continue
                val keySet = HashSet<Int>(keysArr.size)
                for (el in keysArr) keySet.add(el.jsonPrimitive.int)
                map[protocolId] = keySet
            }
            map
        } else {
            val map = HashMap<Int, Set<Int>>(AcProtocolEngine.allProtocolIds.size * 2)
            for (pid in AcProtocolEngine.allProtocolIds) {
                AcProtocolEngine.declaredKeyTypes(pid)?.let { map[pid] = it }
            }
            map
        }
    }

    private suspend fun loadIndex(): ParsedIndex =
        if (parsedIndexLazy.isInitialized()) parsedIndexLazy.value
        else withContext(Dispatchers.IO) { parsedIndexLazy.value }

    private suspend fun loadFeatureKeysByProtocol(): Map<Int, Set<Int>> =
        if (featureKeysByProtocolLazy.isInitialized()) featureKeysByProtocolLazy.value
        else withContext(Dispatchers.IO) { featureKeysByProtocolLazy.value }

    private fun <K, V> lruMap(maxEntries: Int): MutableMap<K, V> =
        object : LinkedHashMap<K, V>(maxEntries, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
        }

    private val availableActionsCache = lruMap<Int, Set<AcAction>>(64)
    private val encodedFramesCache = lruMap<FrameCacheKey, List<IrSignal.Raw>>(64)
    private val temperatureInvariantCache = lruMap<TempInvarianceKey, Boolean>(128)

    private fun cloneFrames(frames: List<IrSignal.Raw>): List<IrSignal.Raw> = frames.toList()

    override suspend fun availableActions(protocol: Int): Set<AcAction> {
        synchronized(availableActionsCache) {
            availableActionsCache[protocol]?.let { return it }
        }
        val keys = loadFeatureKeysByProtocol()[protocol] ?: return emptySet()
        return withContext(Dispatchers.Default) {
            val computed = AcProtocolEngine.availableActions(protocol, declaredKeysOverride = keys)
            synchronized(availableActionsCache) {
                availableActionsCache[protocol] = computed
            }
            computed
        }
    }

    override suspend fun unavailableReason(protocol: Int, settings: AcSettings, action: AcAction): AcUnavailableReason? {
        val keys = loadFeatureKeysByProtocol()[protocol] ?: return AcUnavailableReason.CAPABILITY_UNAVAILABLE
        if (action.keyType !in keys) return AcUnavailableReason.MISSING_SIGNAL
        if (action == AcAction.TIMER && AcTimerOptions.forProtocol(protocol, settings.powerOn).isEmpty()) {
            return AcUnavailableReason.STATE_RESTRICTED
        }
        settings.powerOffRestrictionReason(action)?.let { return it }
        if ((action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) &&
            isTemperatureInvariant(protocol, settings, action)
        ) {
            return AcUnavailableReason.STATE_RESTRICTED
        }
        return super.unavailableReason(protocol, settings, action)
    }

    @androidx.annotation.VisibleForTesting
    suspend fun closeDatabaseForTest() {
        synchronized(availableActionsCache) { availableActionsCache.clear() }
        synchronized(encodedFramesCache) { encodedFramesCache.clear() }
        synchronized(temperatureInvariantCache) { temperatureInvariantCache.clear() }
    }

    override suspend fun protocolFor(sourceRemoteId: String): Int? =
        loadIndex().remotes[sourceRemoteId]

    internal fun remoteIdsForProtocol(protocolId: Int): List<String> =
        parsedIndex.remotesByProtocol[protocolId].orEmpty()

    /**
     * Matches a captured raw AC frame against representative protocol waveform envelopes in pure
     * Kotlin and resolves candidate protocol IDs ordered by descending similarity score.
     */
    internal suspend fun matchProtocolsByRawSignal(
        signal: IrSignal.Raw,
        maxProtocols: Int = 5
    ): List<Pair<Int, Float>> = withContext(Dispatchers.Default) {
        AcProtocolEngine.matchProtocolsByRawSignal(signal, maxProtocols)
    }

    override suspend fun supportedModes(protocol: Int): List<AcMode> =
        checkNotNull(loadIndex().modes[protocol]) {
            AppStrings.get(R.string.msg_ac_protocol_missing)
        }

    /** Removes obsolete disk-extracted `ac_states_v2.db` files and metadata left by older installs. */
    suspend fun compactExistingCache() = withContext(Dispatchers.IO) {
        val legacyDb = context.getDatabasePath(DB_FILE_NAME)
        runCatching { context.deleteDatabase(DB_FILE_NAME) }
        File(legacyDb.path + ".tmp").delete()
        File(legacyDb.path + "-journal").delete()
        File(legacyDb.path + "-wal").delete()
        File(legacyDb.path + "-shm").delete()
        legacyDb.delete()
        context.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_INSTALLED_AC_DB_VERSION)
            .remove(KEY_INSTALLED_AC_APP_VERSION_CODE)
            .apply()
    }

    /**
     * Detects protocols whose waveform across the full 16..30 °C range is completely identical in
     * the current mode (such as fan-only or fixed-auto modes with constant temperature bits).
     */
    internal suspend fun isTemperatureInvariant(
        protocol: Int,
        settings: AcSettings,
        action: AcAction
    ): Boolean {
        if (action != AcAction.TEMP_UP && action != AcAction.TEMP_DOWN) return false
        if (settings.temperature !in AC_TEMP_RANGE) return false
        val normalized = settings.copy(temperature = AC_TEMP_RANGE.first, counter = 0)
        val cacheKey = TempInvarianceKey(protocol, normalized, action)
        synchronized(temperatureInvariantCache) {
            temperatureInvariantCache[cacheKey]?.let { return it }
        }
        return withContext(Dispatchers.Default) {
            val invariant = AcProtocolEngine.isTemperatureInvariant(protocol, normalized, action)
            synchronized(temperatureInvariantCache) {
                temperatureInvariantCache[cacheKey] = invariant
            }
            invariant
        }
    }

    override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean {
        AcProtocolEngine.validateSettingsBounds(settings)
        val available = availableActions(protocol)
        if (action !in available) return false
        return withContext(Dispatchers.Default) {
            AcProtocolEngine.supportsAction(
                protocolId = protocol,
                settings = settings,
                action = action,
                availableActionsOverride = available
            )
        }
    }

    override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
        check(action in availableActions(protocol)) { AppStrings.get(R.string.msg_ac_function_missing) }
        AcProtocolEngine.validateSettingsBounds(settings)
        require(action != AcAction.TIMER || AcTimerOptions.supports(protocol, settings)) {
            AppStrings.get(R.string.msg_timer_unsupported)
        }
        val cacheKey = FrameCacheKey(protocol, settings, action)
        synchronized(encodedFramesCache) { encodedFramesCache[cacheKey] }?.let { cached ->
            if (cached.isNotEmpty()) return cloneFrames(cached)
        }
        return withContext(Dispatchers.Default) {
            val frames = AcProtocolEngine.encode(protocol, settings, action)
            check(frames.isNotEmpty()) { AppStrings.get(R.string.msg_ac_state_unsupported) }
            synchronized(encodedFramesCache) { encodedFramesCache[cacheKey] = frames }
            cloneFrames(frames)
        }
    }

    companion object {
        @androidx.annotation.VisibleForTesting const val DB_FILE_NAME = "ac_states_v2.db"
        @androidx.annotation.VisibleForTesting const val META_PREFS_NAME = "ir_db_meta"
        @androidx.annotation.VisibleForTesting const val KEY_INSTALLED_AC_DB_VERSION = "installed_ac_db_version"
        @androidx.annotation.VisibleForTesting const val KEY_INSTALLED_AC_APP_VERSION_CODE = "installed_ac_app_version_code"
    }
}
