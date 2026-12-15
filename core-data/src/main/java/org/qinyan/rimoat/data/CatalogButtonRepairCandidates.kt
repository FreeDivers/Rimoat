package org.qinyan.rimoat.data

import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.isOtherCatalogBrand
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextCarryable
import org.qinyan.rimoat.i18n.UiTextException

/** Unambiguous static button function identity shared by pairing signal grouping and button repair. */
data class StaticButtonFunctionIdentity(
    val key: ButtonKey? = null,
    val sourceKeyType: Int? = null,
    val sourceLabel: String? = null
)

/** Full static IR signal equivalence key covering carrier, raw pattern, NEC params, and alternate raw pattern. */
sealed interface StaticButtonSignalKey {
    data class Nec(
        val address: Int,
        val command: Int,
        val extended: Boolean
    ) : StaticButtonSignalKey

    data class Raw(
        val frequencyHz: Int,
        val rawPattern: List<Int>,
        val alternateFrequencyHz: Int = 0,
        val alternateRawPattern: List<Int> = emptyList()
    ) : StaticButtonSignalKey
}

/** Signal-bearing fields extracted from a button or captured IR waveform for ephemeral trial and save. */
data class StaticButtonSignalPayload(
    val signalType: SignalType,
    val frequencyHz: Int = 38000,
    val rawPattern: List<Int> = emptyList(),
    val necAddress: Int? = null,
    val necCommand: Int? = null,
    val necExtended: Boolean = ((necAddress ?: 0) and 0xFF00) != 0,
    val alternateFrequencyHz: Int = 38000,
    val alternateRawPattern: List<Int> = emptyList(),
    val isLearned: Boolean = false,
    val captureSource: CaptureSource? = null
) {
    fun toIrSignal(pressIndex: Int = 0): IrSignal {
        if (signalType == SignalType.RAW && alternateRawPattern.isNotEmpty() && pressIndex and 1 == 1) {
            return IrSignal.Raw(alternateFrequencyHz, alternateRawPattern.toIntArray(), captureSource)
        }
        return when (signalType) {
            SignalType.NEC -> IrSignal.Nec(
                address = necAddress ?: 0,
                command = necCommand ?: 0,
                extended = necExtended
            )
            SignalType.RAW -> IrSignal.Raw(
                frequencyHz = frequencyHz,
                patternMicros = rawPattern.toIntArray(),
                captureSource = captureSource
            )
        }
    }

    fun toSignalKey(): StaticButtonSignalKey = when (signalType) {
        SignalType.NEC -> StaticButtonSignalKey.Nec(
            address = necAddress ?: 0,
            command = necCommand ?: 0,
            extended = necExtended
        )
        SignalType.RAW -> StaticButtonSignalKey.Raw(
            frequencyHz = frequencyHz,
            rawPattern = rawPattern.toList(),
            alternateFrequencyHz = if (alternateRawPattern.isEmpty()) 0 else alternateFrequencyHz,
            alternateRawPattern = alternateRawPattern.toList()
        )
    }

    /** Replaces only signal-bearing fields, keeping ID, label, layout position, key, and metadata intact. */
    fun applyTo(target: RemoteButton): RemoteButton = target.copy(
        signalType = signalType,
        frequencyHz = frequencyHz,
        rawPattern = rawPattern.toList(),
        necAddress = necAddress,
        necCommand = necCommand,
        necExtended = necExtended,
        alternateFrequencyHz = alternateFrequencyHz,
        alternateRawPattern = alternateRawPattern.toList(),
        isLearned = isLearned,
        captureSource = captureSource,
        matchConclusion = null
    )

    companion object {
        fun fromButton(
            button: RemoteButton,
            strictStorageLimits: Boolean = true,
            asCatalogCandidate: Boolean = false
        ): StaticButtonSignalPayload? {
            if (!button.hasValidStaticSignal(strictStorageLimits = strictStorageLimits)) return null
            return when (button.signalType) {
                SignalType.NEC -> StaticButtonSignalPayload(
                    signalType = SignalType.NEC,
                    frequencyHz = 38000,
                    rawPattern = emptyList(),
                    necAddress = button.necAddress ?: return null,
                    necCommand = button.necCommand ?: return null,
                    necExtended = button.necExtended,
                    alternateFrequencyHz = 38000,
                    alternateRawPattern = emptyList(),
                    isLearned = if (asCatalogCandidate) false else button.isLearned,
                    captureSource = if (asCatalogCandidate) null else button.captureSource
                )
                SignalType.RAW -> StaticButtonSignalPayload(
                    signalType = SignalType.RAW,
                    frequencyHz = button.frequencyHz,
                    rawPattern = button.rawPattern.toList(),
                    necAddress = null,
                    necCommand = null,
                    necExtended = false,
                    alternateFrequencyHz = if (button.alternateRawPattern.isEmpty()) 38000 else button.alternateFrequencyHz,
                    alternateRawPattern = button.alternateRawPattern.toList(),
                    isLearned = if (asCatalogCandidate) false else button.isLearned,
                    captureSource = if (asCatalogCandidate) null else button.captureSource
                )
            }
        }

        fun fromLearnedSignal(signal: IrSignal.Raw): StaticButtonSignalPayload? {
            if (signal.isDemo) return null
            val pattern = signal.patternMicros.toList()
            if (pattern.isEmpty() || pattern.size > 20000) return null
            if (signal.frequencyHz !in 1000..1_000_000) return null
            if (!pattern.all { it != 0 && it != Int.MIN_VALUE }) return null
            if (pattern.sumOf { abs(it.toLong()) } > 2_000_000L) return null
            return StaticButtonSignalPayload(
                signalType = SignalType.RAW,
                frequencyHz = signal.frequencyHz,
                rawPattern = pattern,
                necAddress = null,
                necCommand = null,
                necExtended = false,
                alternateFrequencyHz = 38000,
                alternateRawPattern = emptyList(),
                isLearned = true,
                captureSource = signal.captureSource ?: CaptureSource.HARDWARE
            )
        }
    }
}

/** True when this button belongs to the stateful AC protocol flow rather than independent static codes. */
fun RemoteProfile.isStatefulAcActionButton(button: RemoteButton): Boolean =
    button.acAction != null && !useStaticAcButtons && !button.isLearned

/** True when this button uses an independent static signal eligible for single-button repair. */
fun RemoteProfile.supportsStaticButtonRepair(button: RemoteButton): Boolean =
    !isStatefulAcActionButton(button)

fun RemoteButton.staticFunctionIdentity(): StaticButtonFunctionIdentity? {
    key?.let { return StaticButtonFunctionIdentity(key = it) }
    // Negative catalog types describe appearance. A label alone cannot identify a function.
    val type = sourceKeyType?.takeIf { it >= 0 } ?: return null
    if (label.isBlank()) return null
    return StaticButtonFunctionIdentity(sourceKeyType = type, sourceLabel = label)
}

fun RemoteButton.hasValidStaticSignal(strictStorageLimits: Boolean = false): Boolean {
    if (captureSource == CaptureSource.DEMO || !hasSignal) return false
    return when (signalType) {
        SignalType.NEC -> necAddress in 0..0xffff && necCommand in 0..0xff
        SignalType.RAW -> {
            val freqOk = if (strictStorageLimits) frequencyHz in 1000..1_000_000 else frequencyHz > 0
            if (!freqOk) return false
            if (strictStorageLimits) {
                if (rawPattern.size > 20000) return false
                if (rawPattern.sumOf { abs(it.toLong()) } > 2_000_000L) return false
            }
            if (alternateRawPattern.isEmpty()) return true
            val altFreqOk = if (strictStorageLimits) {
                alternateFrequencyHz in 1000..1_000_000
            } else {
                alternateFrequencyHz > 0
            }
            if (!altFreqOk) return false
            if (strictStorageLimits) {
                alternateRawPattern.size <= 20000 &&
                    alternateRawPattern.all { it > 0 } &&
                    alternateRawPattern.sumOf { it.toLong() } <= 2_000_000L
            } else {
                alternateRawPattern.all { it != 0 && it != Int.MIN_VALUE }
            }
        }
    }
}

fun RemoteButton.staticSignalKey(strictStorageLimits: Boolean = false): StaticButtonSignalKey? {
    if (!hasValidStaticSignal(strictStorageLimits = strictStorageLimits)) return null
    return when (signalType) {
        SignalType.NEC -> StaticButtonSignalKey.Nec(
            address = necAddress ?: return null,
            command = necCommand ?: return null,
            extended = necExtended
        )
        SignalType.RAW -> StaticButtonSignalKey.Raw(
            frequencyHz = frequencyHz,
            rawPattern = rawPattern.toList(),
            alternateFrequencyHz = if (alternateRawPattern.isEmpty()) 0 else alternateFrequencyHz,
            alternateRawPattern = alternateRawPattern.toList()
        )
    }
}

/**
 * Groups static buttons by unambiguous function identity and full signal equivalence.
 * Ambiguous labels, duplicate function identities, duplicate IDs, and invalid or stateful AC buttons are excluded.
 */
fun groupStaticButtonSignals(
    candidates: Map<String, List<RemoteButton>?>,
    strictStorageLimits: Boolean = false
): Map<StaticButtonFunctionIdentity, Map<StaticButtonSignalKey, Map<String, RemoteButton>>> {
    val functions = LinkedHashMap<StaticButtonFunctionIdentity, LinkedHashMap<StaticButtonSignalKey, LinkedHashMap<String, RemoteButton>>>()
    for ((remoteId, buttons) in candidates) {
        if (buttons == null) continue
        val labels = buttons.groupingBy { it.label.trim() }.eachCount()
        val ids = buttons.groupingBy { it.id }.eachCount()
        for ((function, matches) in buttons.groupBy { it.staticFunctionIdentity() }) {
            if (function == null) continue
            val button = matches.singleOrNull() ?: continue
            if (button.acAction != null) continue
            if (button.label.isBlank() || labels[button.label.trim()] != 1 || ids[button.id] != 1) continue
            val signal = button.staticSignalKey(strictStorageLimits = strictStorageLimits) ?: continue
            val groups = functions.getOrPut(function) { LinkedHashMap() }
            groups.getOrPut(signal) { LinkedHashMap() }[remoteId] = button
        }
    }
    return functions
}

data class StaticButtonRepairCandidate(
    val signalKey: StaticButtonSignalKey,
    val payload: StaticButtonSignalPayload,
    val supportingRemoteCount: Int,
    val sourceRemoteIds: List<String>,
    val sampleModelName: String? = null
)

enum class CatalogButtonRepairLookupStatus {
    IDLE,
    FOUND,
    NO_CATALOG_CANDIDATES,
    AMBIGUOUS_FUNCTION,
    NO_BRAND_OR_CATEGORY,
    STATEFUL_AC_UNSUPPORTED,
    LOAD_ERROR
}

data class CatalogButtonRepairLookupResult(
    val status: CatalogButtonRepairLookupStatus,
    val candidates: List<StaticButtonRepairCandidate> = emptyList(),
    val resolvedCategoryId: Int? = null,
    val resolvedBrandIdx: Int? = null
)

/** Optional in-memory cache of loaded same-category, same-brand catalog remote button sets. */
data class CachedBrandCatalogRemotes(
    val models: List<IrRemoteModel>,
    val buttonsByRemoteId: Map<String, List<RemoteButton>?>
)

/**
 * Finds deduplicated same-category, same-brand static catalog signals matching [targetButton]'s
 * unambiguous function identity, excluding the current signal and ambiguous keys.
 */
suspend fun findCatalogButtonRepairCandidates(
    catalog: IrCatalog,
    profile: RemoteProfile,
    targetButton: RemoteButton,
    brandCache: MutableMap<Pair<Int, Int>, CachedBrandCatalogRemotes>? = null
): CatalogButtonRepairLookupResult {
    if (profile.isStatefulAcActionButton(targetButton)) {
        return CatalogButtonRepairLookupResult(CatalogButtonRepairLookupStatus.STATEFUL_AC_UNSUPPORTED)
    }
    val normalizedProfile = if (profile.keySchemaVersion < LegacyRemoteMigration.KEY_SCHEMA_VERSION) {
        LegacyRemoteMigration.normalizeKeys(profile)
    } else {
        profile
    }
    val normalizedButton = normalizedProfile.buttons.firstOrNull { it.id == targetButton.id } ?: targetButton
    if (normalizedProfile.isStatefulAcActionButton(normalizedButton)) {
        return CatalogButtonRepairLookupResult(CatalogButtonRepairLookupStatus.STATEFUL_AC_UNSUPPORTED)
    }

    val targetFunction = normalizedButton.staticFunctionIdentity()
        ?: normalizedButton.acAction?.buttonKey?.let { StaticButtonFunctionIdentity(key = it) }
        ?: return CatalogButtonRepairLookupResult(CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION)

    val effectiveAppliance = normalizedProfile.effectiveApplianceType()
    if (effectiveAppliance == ApplianceType.CUSTOM) {
        return CatalogButtonRepairLookupResult(CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY)
    }

    val categories = catalog.getCategories()
    val category = categories.firstOrNull { it.code.equals(effectiveAppliance.catalogCode, ignoreCase = true) }
        ?: return CatalogButtonRepairLookupResult(CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY)

    val resolvedBrandIdx = resolveCatalogBrandIdx(catalog, category.id, normalizedProfile)
        ?: return CatalogButtonRepairLookupResult(
            status = CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY,
            resolvedCategoryId = category.id
        )

    val cacheKey = category.id to resolvedBrandIdx
    val cached = brandCache?.get(cacheKey)
    val brandData = if (cached != null) {
        cached
    } else {
        val models = catalog.getRemotesForBrand(category.id, resolvedBrandIdx)
        if (models.isEmpty()) {
            return CatalogButtonRepairLookupResult(
                status = CatalogButtonRepairLookupStatus.NO_CATALOG_CANDIDATES,
                resolvedCategoryId = category.id,
                resolvedBrandIdx = resolvedBrandIdx
            )
        }
        val loadedButtons = withContext(Dispatchers.Default) {
            val map = LinkedHashMap<String, List<RemoteButton>?>(models.size)
            for (model in models) {
                ensureActive()
                map[model.remoteId] = try {
                    val built = catalog.buildRemoteProfile(model)
                    if (built.acProtocolId != null && !built.useStaticAcButtons) {
                        // Stateful AC protocol models are excluded from static signal repair.
                        emptyList()
                    } else {
                        val normalized = if (built.keySchemaVersion < LegacyRemoteMigration.KEY_SCHEMA_VERSION) {
                            LegacyRemoteMigration.normalizeKeys(built)
                        } else {
                            built
                        }
                        normalized.buttons.filterNot { normalized.isStatefulAcActionButton(it) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            map
        }
        CachedBrandCatalogRemotes(models = models, buttonsByRemoteId = loadedButtons).also {
            brandCache?.put(cacheKey, it)
        }
    }

    val candidates = withContext(Dispatchers.Default) {
        val grouped = groupStaticButtonSignals(brandData.buttonsByRemoteId, strictStorageLimits = true)
        val signalGroups = grouped[targetFunction].orEmpty()
        if (signalGroups.isEmpty()) return@withContext emptyList()
        val currentSignalKey = normalizedButton.staticSignalKey(strictStorageLimits = false)
        val modelOrder = brandData.models.withIndex().associate { (idx, model) -> model.remoteId to idx }
        val modelById = brandData.models.associateBy { it.remoteId }

        signalGroups.entries
            .asSequence()
            .filter { (signalKey, _) -> signalKey != currentSignalKey }
            .mapNotNull { (signalKey, members) ->
                val orderedMembers = members.entries.sortedBy { modelOrder[it.key] ?: Int.MAX_VALUE }
                val representative = orderedMembers.firstOrNull() ?: return@mapNotNull null
                val payload = StaticButtonSignalPayload.fromButton(
                    button = representative.value,
                    strictStorageLimits = true,
                    asCatalogCandidate = true
                ) ?: return@mapNotNull null
                StaticButtonRepairCandidate(
                    signalKey = signalKey,
                    payload = payload,
                    supportingRemoteCount = orderedMembers.size,
                    sourceRemoteIds = orderedMembers.map { it.key },
                    sampleModelName = modelById[representative.key]?.modelName?.takeIf { it.isNotBlank() }
                )
            }
            .sortedWith(
                compareByDescending<StaticButtonRepairCandidate> { it.supportingRemoteCount }
                    .thenBy { modelOrder[it.sourceRemoteIds.firstOrNull()] ?: Int.MAX_VALUE }
            )
            .toList()
    }

    return CatalogButtonRepairLookupResult(
        status = if (candidates.isEmpty()) {
            CatalogButtonRepairLookupStatus.NO_CATALOG_CANDIDATES
        } else {
            CatalogButtonRepairLookupStatus.FOUND
        },
        candidates = candidates,
        resolvedCategoryId = category.id,
        resolvedBrandIdx = resolvedBrandIdx
    )
}

private suspend fun resolveCatalogBrandIdx(
    catalog: IrCatalog,
    categoryId: Int,
    profile: RemoteProfile
): Int? {
    profile.brandIdx?.takeUnless(::isOtherCatalogBrand)?.let { return it }
    val brandText = profile.brand.trim()
    if (brandText.isEmpty()) return null
    val searched = catalog.getBrandsForCategory(categoryId, brandText)
    val pool = searched.ifEmpty { catalog.getBrandsForCategory(categoryId) }
    val exactMatches = pool.filter { brand ->
        !brand.isOther && (
            brand.nameCn.equals(brandText, ignoreCase = true) ||
                brand.nameEn.equals(brandText, ignoreCase = true) ||
                "${brand.nameCn} (${brand.nameEn})".equals(brandText, ignoreCase = true)
            )
    }.distinctBy { it.brandIdx }
    return exactMatches.singleOrNull()?.brandIdx
}

sealed interface StaticButtonRepairReplacement {
    /** Keeps the existing button signal and marks it user-confirmed valid after real retry. */
    data object KeepOriginal : StaticButtonRepairReplacement

    /** Replaces only the button's static signal fields and marks it user-confirmed valid. */
    data class ReplaceSignal(val payload: StaticButtonSignalPayload) : StaticButtonRepairReplacement
}

enum class ButtonRepairConflictKind {
    REMOTE_DELETED,
    BUTTON_DELETED,
    BUTTON_MODIFIED,
    STATEFUL_AC_UNSUPPORTED
}

class ButtonRepairConflictException(
    val kind: ButtonRepairConflictKind,
    override val uiText: UiText,
    cause: Throwable? = null
) : IllegalStateException(kind.name, cause), UiTextCarryable {
    override val action: ErrorAction? = null
}

/**
 * Pure checked single-button repair transformation.
 * Verifies the target button still exists, is static, and matches [expectedOriginalButton],
 * preserving remote ID, button ID, label, layout, room, favorite, and all other buttons/conclusions.
 */
fun RemoteProfile.withRepairedStaticButton(
    buttonId: String,
    expectedOriginalButton: RemoteButton,
    replacement: StaticButtonRepairReplacement
): RemoteProfile {
    val rawIndex = buttons.indexOfFirst { it.id == buttonId }
    if (rawIndex < 0) {
        throw ButtonRepairConflictException(
            kind = ButtonRepairConflictKind.BUTTON_DELETED,
            uiText = UiText.Resource(R.string.button_repair_conflict_button_deleted)
        )
    }
    val rawExisting = buttons[rawIndex]
    if (isStatefulAcActionButton(rawExisting)) {
        throw ButtonRepairConflictException(
            kind = ButtonRepairConflictKind.STATEFUL_AC_UNSUPPORTED,
            uiText = UiText.Resource(R.string.button_repair_conflict_stateful_ac)
        )
    }
    if (rawExisting != expectedOriginalButton) {
        throw ButtonRepairConflictException(
            kind = ButtonRepairConflictKind.BUTTON_MODIFIED,
            uiText = UiText.Resource(R.string.button_repair_conflict_button_modified)
        )
    }

    val normalized = LegacyRemoteMigration.normalizeKeys(this)
    val index = normalized.buttons.indexOfFirst { it.id == buttonId }
    if (index < 0) {
        throw ButtonRepairConflictException(
            kind = ButtonRepairConflictKind.BUTTON_DELETED,
            uiText = UiText.Resource(R.string.button_repair_conflict_button_deleted)
        )
    }
    val existing = normalized.buttons[index]
    if (normalized.isStatefulAcActionButton(existing)) {
        throw ButtonRepairConflictException(
            kind = ButtonRepairConflictKind.STATEFUL_AC_UNSUPPORTED,
            uiText = UiText.Resource(R.string.button_repair_conflict_stateful_ac)
        )
    }

    val replacedBase = when (replacement) {
        StaticButtonRepairReplacement.KeepOriginal -> {
            if (existing.captureSource == CaptureSource.DEMO) {
                throw UiTextException(UiText.Resource(R.string.learning_demo_preview))
            }
            if (!existing.hasValidStaticSignal(strictStorageLimits = true)) {
                throw UiTextException(UiText.Resource(R.string.msg_button_no_signal))
            }
            existing
        }
        is StaticButtonRepairReplacement.ReplaceSignal -> {
            if (replacement.payload.captureSource == CaptureSource.DEMO) {
                throw UiTextException(UiText.Resource(R.string.learning_demo_preview))
            }
            val applied = replacement.payload.applyTo(existing)
            if (!applied.hasValidStaticSignal(strictStorageLimits = true)) {
                throw UiTextException(UiText.Resource(R.string.msg_pulses_invalid))
            }
            applied
        }
    }

    val newSignalVersion = normalized.signalVersionFor(replacedBase)
    val repairedButton = replacedBase.copy(
        matchConclusion = ButtonMatchConclusion(
            functionId = replacedBase.verifiedFunctionId,
            signalVersion = newSignalVersion,
            outcome = MatchConclusionOutcome.VALID,
            provenance = MatchConclusionProvenance.USER_CONFIRMED
        )
    )
    val updatedButtons = normalized.buttons.toMutableList()
    updatedButtons[index] = repairedButton
    val updatedVerified = reconcileVerifiedFunctions(
        profile = normalized,
        updatedButtons = updatedButtons,
        changedFunctionIds = setOf(existing.verifiedFunctionId, repairedButton.verifiedFunctionId)
    )
    val candidate = normalized.copy(
        buttons = updatedButtons,
        verifiedFunctions = updatedVerified
    )
    RemoteBackupCodec.validate(candidate)
    return LegacyRemoteMigration.normalizeKeys(candidate)
}
