package org.qinyan.rimoat.data.db

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.labelRes
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.AcStateCommand
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.IrSignalEnvelopeMatcher
import org.qinyan.rimoat.data.NormalizedPulseEnvelope
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.CatalogUpgrade
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.advanceAcState
import org.qinyan.rimoat.data.expandSearchQueries
import org.qinyan.rimoat.data.matchesAnyQuery
import org.qinyan.rimoat.data.matchingJapaneseBrandIds
import org.qinyan.rimoat.hardware.IrSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayInputStream
import java.lang.ref.SoftReference
import java.util.zip.InflaterInputStream
import kotlinx.serialization.json.*
import java.util.UUID
import kotlin.math.abs

sealed interface AcTrialStepResult {
    data class Ready(
        val baseSettings: AcSettings,
        val targetSettings: AcSettings,
        val committedSettings: AcSettings,
        val action: AcAction,
        val signals: List<org.qinyan.rimoat.hardware.IrSignal>
    ) : AcTrialStepResult

    data class Blocked(
        val reason: AcUnavailableReason,
        val message: UiText
    ) : AcTrialStepResult
}

/** Shared stateful AC transition and encoding helper for pairing trials, aligned with formal control. */
suspend fun prepareStatefulAcTrialStep(
    encoder: AcSignalEncoder,
    protocol: Int,
    base: AcSettings,
    action: AcAction
): AcTrialStepResult {
    val command = when (action) {
        AcAction.TEMP_UP, AcAction.TEMP_DOWN -> AcStateCommand.StepTemperature(action)
        AcAction.TIMER -> {
            val options = AcTimerOptions.forProtocol(protocol, base.powerOn)
            val timerMinutes = when {
                options.isEmpty() -> 60
                base.timerMinutes > 0 -> 0
                60 in options -> 60
                else -> options.firstOrNull { it > 0 } ?: 0
            }
            AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes)
        }
        else -> AcStateCommand.PerformAction(action)
    }
    base.powerOffRestrictionReason(action)?.let { reason ->
        return AcTrialStepResult.Blocked(
            reason = reason,
            message = UiText.Resource(R.string.msg_ac_power_off_temperature)
        )
    }
    val stepped = advanceAcState(base, protocol, command, encoder)
    if (stepped == null) {
        val reason = base.temperatureBoundaryReason(action)
            ?: AcUnavailableReason.STATE_RESTRICTED
        val messageRes = when (reason) {
            AcUnavailableReason.TEMPERATURE_MINIMUM -> R.string.control_reason_temperature_minimum
            AcUnavailableReason.TEMPERATURE_MAXIMUM -> R.string.control_reason_temperature_maximum
            else -> R.string.msg_action_unsupported
        }
        return AcTrialStepResult.Blocked(reason = reason, message = UiText.Resource(messageRes))
    }
    val (transformed, resolvedAction) = stepped
    val next = if (resolvedAction == AcAction.TIMER) transformed else transformed.copy(timerMinutes = 0)
    if (resolvedAction == AcAction.TIMER && !AcTimerOptions.supports(protocol, next)) {
        throw UiTextException(UiText.Resource(R.string.msg_timer_unsupported))
    }
    if (next.powerOn && next.mode !in encoder.supportedModes(protocol)) {
        throw UiTextException(UiText.Resource(R.string.msg_mode_unsupported))
    }
    if (!encoder.supportsAction(protocol, next, resolvedAction)) {
        throw UiTextException(
            if (resolvedAction == AcAction.TEMP_UP || resolvedAction == AcAction.TEMP_DOWN) {
                UiText.resource(R.string.msg_mode_no_temperature, UiText.Resource(next.mode.labelRes))
            } else {
                UiText.Resource(R.string.msg_action_unsupported)
            }
        )
    }
    val signals = encoder.encode(protocol, next, resolvedAction)
    if (signals.isEmpty()) {
        throw UiTextException(UiText.Resource(R.string.msg_ac_no_signals))
    }
    val committed = next.copy(counter = (next.counter + signals.size) and 1)
    return AcTrialStepResult.Ready(
        baseSettings = base,
        targetSettings = next,
        committedSettings = committed,
        action = resolvedAction,
        signals = signals
    )
}

interface IrCatalog {
    suspend fun getCategories(): List<IrCategory>
    suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String = ""): List<IrBrand>
    suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel>
    suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?>
    suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String? = null): RemoteProfile
    suspend fun testSignalsFor(model: IrRemoteModel, button: RemoteButton): List<org.qinyan.rimoat.hardware.IrSignal> = listOf(button.toIrSignal())
    suspend fun initialAcTrialSettings(model: IrRemoteModel): AcSettings? = null
    suspend fun prepareAcTrialStep(
        model: IrRemoteModel,
        button: RemoteButton,
        currentSettings: AcSettings
    ): AcTrialStepResult {
        val action = button.acAction ?: throw UiTextException(UiText.Resource(R.string.msg_ac_function_missing))
        currentSettings.powerOffRestrictionReason(action)?.let { reason ->
            return AcTrialStepResult.Blocked(
                reason = reason,
                message = UiText.Resource(R.string.msg_ac_power_off_temperature)
            )
        }
        currentSettings.temperatureBoundaryReason(action)?.let { reason ->
            return AcTrialStepResult.Blocked(
                reason = reason,
                message = UiText.Resource(
                    if (reason == AcUnavailableReason.TEMPERATURE_MINIMUM) {
                        R.string.control_reason_temperature_minimum
                    } else {
                        R.string.control_reason_temperature_maximum
                    }
                )
            )
        }
        val target = currentSettings.apply(action, if (action == AcAction.TIMER) 60 else 0)
        val signals = testSignalsFor(model, button)
        if (signals.isEmpty()) {
            throw UiTextException(UiText.Resource(R.string.msg_ac_no_signals))
        }
        val committed = target.copy(counter = (target.counter + signals.size) and 1)
        return AcTrialStepResult.Ready(
            baseSettings = currentSettings,
            targetSettings = target,
            committedSettings = committed,
            action = action,
            signals = signals
        )
    }
    suspend fun searchBrands(searchQuery: String, limit: Int = 20): List<IrBrand> = emptyList()
    suspend fun searchModels(
        searchQuery: String,
        categoryId: Int? = null,
        brandIdx: Int? = null,
        limit: Int = 20
    ): List<IrRemoteModel> = emptyList()
    suspend fun getPopularBrands(limit: Int = 20): List<IrBrand> = emptyList()
    suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> = emptyList()
    /** Static signal ids by remote and function, including both phases of alternating keys. */
    suspend fun captureKeySignals(remoteIds: Set<String>): Map<String, Map<Int, Set<String>>> = emptyMap()

    suspend fun matchCaptureKey(
        signal: IrSignal.Raw,
        keyType: Int,
        candidates: List<IrSignalMatchCandidate>,
        categoryId: Int?,
        brandIdx: Int?
    ): List<IrSignalMatchCandidate> {
        if (signal.isDemo || keyType < 0) return emptyList()
        val ids = candidates.filter { it.acProtocolId == null && it.model.categoryId != 2 }
            .mapTo(hashSetOf()) { it.model.remoteId }
        return matchCapturedSignal(signal, categoryId, brandIdx).filter {
            it.model.remoteId in ids && it.matchedKeyType == keyType
        }
    }

    /** Pairing needs every matching remote. Display limits apply after resolving signal references. */
    suspend fun matchCapturedSignal(
        signal: IrSignal.Raw,
        categoryId: Int? = null,
        brandIdx: Int? = null,
        limit: Int = Int.MAX_VALUE
    ): List<IrSignalMatchCandidate> = emptyList()
}

suspend fun IrCatalog.matchCapturedSignal(
    signal: IrSignal.Raw,
    applianceType: ApplianceType?,
    brandIdx: Int? = null,
    limit: Int = Int.MAX_VALUE
): List<IrSignalMatchCandidate> {
    val categoryId = applianceType
        ?.takeUnless { it == ApplianceType.CUSTOM }
        ?.let { type -> getCategories().firstOrNull { it.code == type.catalogCode }?.id }
    if (applianceType != null && applianceType != ApplianceType.CUSTOM && categoryId == null) {
        return emptyList()
    }
    return matchCapturedSignal(
        signal = signal,
        categoryId = categoryId,
        brandIdx = brandIdx,
        limit = limit
    )
}

suspend fun IrCatalog.getBrandsForApplianceType(type: ApplianceType): List<IrBrand> {
    val code = type.catalogCode.takeUnless { type == ApplianceType.CUSTOM }
    val categories = getCategories().filter { code == null || it.code == code }
    return categories.flatMap { getBrandsForCategory(it.id) }.distinctBy { it.nameCn to it.nameEn }
}

class IrDatabaseRepository(
    private val context: Context,
    private val acSignals: org.qinyan.rimoat.data.AcSignalEncoder? = null
) : IrCatalog {

    private class IndexedCatalogSignal(
        val signalId: String,
        val envelope: NormalizedPulseEnvelope
    )

    private data class RemoteKeyRef(
        val model: IrRemoteModel,
        val keyName: String,
        val keyType: Int
    )

    private val dbFileName = "catalog_v1.db"
    private var database: SQLiteDatabase? = null
    @Volatile private var cachedCategories: List<IrCategory>? = null
    @Volatile private var remotesHasModelName: Boolean? = null
    @Volatile private var brandsHasNameTw: Boolean? = null
    @Volatile private var signalIndexRef: SoftReference<Map<Int, List<IndexedCatalogSignal>>>? = null
    private val signalIndexMutex = Mutex()
    private val mutex = Mutex()

    private suspend fun getDb(): SQLiteDatabase = withContext(Dispatchers.IO) {
        mutex.withLock {
            database?.let { if (it.isOpen) return@withLock it }

            val dbFile = context.getDatabasePath(dbFileName)
            val prefs = context.getSharedPreferences("ir_db_meta", Context.MODE_PRIVATE)
            val currentDbVersion = CatalogUpgrade.VERSION
            val installedVersion = prefs.getInt("installed_db_version", 0)

            if (!dbFile.exists() || dbFile.length() == 0L || installedVersion < currentDbVersion) {
                copyDatabaseFromAssets(dbFile)
                prefs.edit().putInt("installed_db_version", currentDbVersion).apply()
            }

            val db = SQLiteDatabase.openDatabase(
                dbFile.path,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            database = db
            cachedCategories = null
            remotesHasModelName = null
            brandsHasNameTw = null
            signalIndexRef = null
            db
        }
    }

    private fun copyDatabaseFromAssets(targetFile: File) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }

        val temporary = File(targetFile.path + ".tmp")
        try {
            context.assets.open(dbFileName).use { input ->
                FileOutputStream(temporary).use { output -> input.copyTo(output); output.fd.sync() }
            }
            SQLiteDatabase.openDatabase(temporary.path, null, SQLiteDatabase.OPEN_READONLY).use { copied ->
                check(copied.version == 1) { AppStrings.get(R.string.msg_catalog_format_unsupported) }
                copied.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
            }
            check(temporary.renameTo(targetFile)) { AppStrings.get(R.string.msg_catalog_update_failed) }
        } finally { temporary.delete() }
    }

    override suspend fun getCategories(): List<IrCategory> {
        cachedCategories?.let { return it }
        return withContext(Dispatchers.IO) {
            val db = getDb()
            cachedCategories?.let { return@withContext it }
            val list = mutableListOf<IrCategory>()
            val cursor = db.rawQuery("SELECT id, name_cn, name_en, code FROM categories ORDER BY id ASC", null)
            cursor.use {
                while (it.moveToNext()) {
                    list.add(
                        IrCategory(
                            id = it.getInt(0),
                            nameCn = it.getString(1) ?: "",
                            nameEn = it.getString(2) ?: "",
                            code = it.getString(3) ?: ""
                        )
                    )
                }
            }
            list.also { cachedCategories = it }
        }
    }

    /** Resolve saved catalog identities without changing user-entered brand names. */
    suspend fun getBrandsById(ids: Set<Int>): Map<Int, IrBrand> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyMap()
        val db = getDb()
        val nameTwSelect = if (hasBrandNameTwColumn(db)) "COALESCE(name_tw, '')" else "''"
        buildMap {
            ids.chunked(500).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                db.rawQuery("SELECT brand_idx, name_cn, name_en, pinyin, $nameTwSelect FROM brands WHERE brand_idx IN ($placeholders)",
                    chunk.map(Int::toString).toTypedArray()).use { cursor ->
                    while (cursor.moveToNext()) {
                        val brand = IrBrand(
                            brandIdx = cursor.getInt(0),
                            nameCn = cursor.getString(1).orEmpty(),
                            nameEn = cursor.getString(2).orEmpty(),
                            pinyin = cursor.getString(3).orEmpty(),
                            remoteCount = 0,
                            nameTw = cursor.getString(4).orEmpty()
                        )
                        put(brand.brandIdx, brand)
                    }
                }
            }
        }
    }

    private fun buildBrandSearchClause(searchQuery: String): Pair<String, List<String>>? {
        val queries = expandSearchQueries(searchQuery)
        if (queries.isEmpty()) return null
        val jpBrandIds = matchingJapaneseBrandIds(searchQuery)
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        for (q in queries) {
            val escaped = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            val likeArg = "%$escaped%"
            clauses.add("(r.brand_cn LIKE ? ESCAPE '\\' OR r.brand_en LIKE ? ESCAPE '\\' OR b.pinyin LIKE ? ESCAPE '\\')")
            args.add(likeArg)
            args.add(likeArg)
            args.add(likeArg)
        }
        if (jpBrandIds.isNotEmpty()) {
            val placeholders = jpBrandIds.joinToString(",") { "?" }
            clauses.add("r.brand_idx IN ($placeholders)")
            jpBrandIds.forEach { args.add(it.toString()) }
        }
        return clauses.joinToString(" OR ") to args
    }

    override suspend fun getBrandsForCategory(
        categoryId: Int,
        searchQuery: String
    ): List<IrBrand> = withContext(Dispatchers.IO) {
        val db = getDb()
        val nameTwSelect = if (hasBrandNameTwColumn(db)) "COALESCE(b.name_tw, '')" else "''"
        val list = mutableListOf<IrBrand>()
        val searchClause = buildBrandSearchClause(searchQuery)

        val sql = if (searchClause == null) {
            """
            SELECT g.brand_idx, g.brand_cn, g.brand_en, b.pinyin, g.cnt, $nameTwSelect
            FROM (
                SELECT brand_idx, brand_cn, brand_en, COUNT(remote_id) AS cnt
                FROM remotes
                WHERE category_id = ?
                GROUP BY brand_idx, brand_cn, brand_en
            ) g
            LEFT JOIN brands b ON g.brand_idx = b.brand_idx
            ORDER BY 
                CASE WHEN g.brand_cn = '其它' THEN 1 ELSE 0 END ASC,
                g.cnt DESC,
                g.brand_cn ASC
            """.trimIndent()
        } else {
            """
            SELECT r.brand_idx, r.brand_cn, r.brand_en, b.pinyin, COUNT(r.remote_id) as cnt, $nameTwSelect
            FROM remotes r
            LEFT JOIN brands b ON r.brand_idx = b.brand_idx
            WHERE r.category_id = ? AND (${searchClause.first})
            GROUP BY r.brand_idx, r.brand_cn, r.brand_en
            ORDER BY cnt DESC, r.brand_cn ASC
            """.trimIndent()
        }

        val args = if (searchClause == null) {
            arrayOf(categoryId.toString())
        } else {
            (listOf(categoryId.toString()) + searchClause.second).toTypedArray()
        }

        val cursor = db.rawQuery(sql, args)
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    IrBrand(
                        brandIdx = it.getInt(0),
                        nameCn = it.getString(1) ?: "未知品牌",
                        nameEn = it.getString(2) ?: "",
                        pinyin = it.getString(3) ?: "",
                        remoteCount = it.getInt(4),
                        nameTw = it.getString(5) ?: ""
                    )
                )
            }
        }
        if (searchClause != null) {
            val existingBrandIds = list.mapTo(HashSet()) { it.brandIdx }
            val extraBrandIds = searchModelsInDb(
                db = db,
                searchQuery = searchQuery,
                categoryId = categoryId,
                brandIdx = null,
                limit = 100
            ).map { it.brandIdx }
                .filter { it !in existingBrandIds }
                .distinct()
            if (extraBrandIds.isNotEmpty()) {
                val placeholders = extraBrandIds.joinToString(",") { "?" }
                val extraSql = """
                    SELECT r.brand_idx, r.brand_cn, r.brand_en, b.pinyin, COUNT(r.remote_id) AS cnt, $nameTwSelect
                    FROM remotes r
                    LEFT JOIN brands b ON r.brand_idx = b.brand_idx
                    WHERE r.category_id = ? AND r.brand_idx IN ($placeholders)
                    GROUP BY r.brand_idx, r.brand_cn, r.brand_en
                    ORDER BY cnt DESC, r.brand_cn ASC
                """.trimIndent()
                val extraArgs = (listOf(categoryId.toString()) + extraBrandIds.map(Int::toString)).toTypedArray()
                db.rawQuery(extraSql, extraArgs).use { extraCursor ->
                    while (extraCursor.moveToNext()) {
                        val brand = IrBrand(
                            brandIdx = extraCursor.getInt(0),
                            nameCn = extraCursor.getString(1) ?: "未知品牌",
                            nameEn = extraCursor.getString(2) ?: "",
                            pinyin = extraCursor.getString(3) ?: "",
                            remoteCount = extraCursor.getInt(4),
                            nameTw = extraCursor.getString(5) ?: ""
                        )
                        if (existingBrandIds.add(brand.brandIdx)) {
                            list.add(brand)
                        }
                    }
                }
            }
        }
        list
    }

    override suspend fun searchBrands(
        searchQuery: String,
        limit: Int
    ): List<IrBrand> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val searchClause = buildBrandSearchClause(searchQuery) ?: return@withContext emptyList()
        val db = getDb()
        val nameTwSelect = if (hasBrandNameTwColumn(db)) "COALESCE(b.name_tw, '')" else "''"

        val sql = """
            SELECT r.brand_idx,
                   COALESCE(NULLIF(b.name_cn, ''), MAX(r.brand_cn)) AS name_cn,
                   COALESCE(NULLIF(b.name_en, ''), MAX(r.brand_en)) AS name_en,
                   COALESCE(b.pinyin, '') AS pinyin,
                   COUNT(r.remote_id) AS cnt,
                   $nameTwSelect AS name_tw
            FROM remotes r
            LEFT JOIN brands b ON r.brand_idx = b.brand_idx
            WHERE r.brand_idx NOT IN (0, 1745) AND (${searchClause.first})
            GROUP BY r.brand_idx
            ORDER BY cnt DESC, name_cn ASC
            LIMIT ?
        """.trimIndent()
        val args = (searchClause.second + limit.toString()).toTypedArray()

        val list = mutableListOf<IrBrand>()
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    IrBrand(
                        brandIdx = cursor.getInt(0),
                        nameCn = cursor.getString(1) ?: "",
                        nameEn = cursor.getString(2) ?: "",
                        pinyin = cursor.getString(3) ?: "",
                        remoteCount = cursor.getInt(4),
                        nameTw = cursor.getString(5) ?: ""
                    )
                )
            }
        }
        if (list.size < limit) {
            val existingBrandIds = list.mapTo(HashSet()) { it.brandIdx }
            val extraBrandIds = searchModelsInDb(
                db = db,
                searchQuery = searchQuery,
                categoryId = null,
                brandIdx = null,
                limit = maxOf(limit * 2, 40)
            ).map { it.brandIdx }
                .filter { !isOtherCatalogBrand(it) && it !in existingBrandIds }
                .distinct()
            if (extraBrandIds.isNotEmpty()) {
                val placeholders = extraBrandIds.joinToString(",") { "?" }
                val extraSql = """
                    SELECT r.brand_idx,
                           COALESCE(NULLIF(b.name_cn, ''), MAX(r.brand_cn)) AS name_cn,
                           COALESCE(NULLIF(b.name_en, ''), MAX(r.brand_en)) AS name_en,
                           COALESCE(b.pinyin, '') AS pinyin,
                           COUNT(r.remote_id) AS cnt,
                           $nameTwSelect AS name_tw
                    FROM remotes r
                    LEFT JOIN brands b ON r.brand_idx = b.brand_idx
                    WHERE r.brand_idx IN ($placeholders)
                    GROUP BY r.brand_idx
                """.trimIndent()
                val byId = HashMap<Int, IrBrand>(extraBrandIds.size)
                db.rawQuery(extraSql, extraBrandIds.map(Int::toString).toTypedArray()).use { extraCursor ->
                    while (extraCursor.moveToNext()) {
                        val brand = IrBrand(
                            brandIdx = extraCursor.getInt(0),
                            nameCn = extraCursor.getString(1) ?: "",
                            nameEn = extraCursor.getString(2) ?: "",
                            pinyin = extraCursor.getString(3) ?: "",
                            remoteCount = extraCursor.getInt(4),
                            nameTw = extraCursor.getString(5) ?: ""
                        )
                        byId[brand.brandIdx] = brand
                    }
                }
                for (id in extraBrandIds) {
                    if (list.size >= limit) break
                    val brand = byId[id] ?: continue
                    if (existingBrandIds.add(brand.brandIdx)) {
                        list.add(brand)
                    }
                }
            }
        }
        list
    }

    private fun hasModelNameColumn(db: SQLiteDatabase): Boolean {
        remotesHasModelName?.let { return it }
        var found = false
        db.rawQuery("PRAGMA table_info(remotes)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                val colName = if (nameIdx >= 0) cursor.getString(nameIdx) else cursor.getString(1)
                if (colName == "model_name") {
                    found = true
                    break
                }
            }
        }
        remotesHasModelName = found
        return found
    }

    private fun hasBrandNameTwColumn(db: SQLiteDatabase): Boolean {
        brandsHasNameTw?.let { return it }
        var found = false
        db.rawQuery("PRAGMA table_info(brands)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                val colName = if (nameIdx >= 0) cursor.getString(nameIdx) else cursor.getString(1)
                if (colName == "name_tw") {
                    found = true
                    break
                }
            }
        }
        brandsHasNameTw = found
        return found
    }

    private fun compactSearchToken(value: String): String = buildString(value.length) {
        for (ch in value) {
            if (ch.isLetterOrDigit()) {
                append(ch.lowercaseChar())
            }
        }
    }

    private data class ScoredModelCandidate(
        val model: IrRemoteModel,
        val exactMatch: Boolean,
        val prefixMatch: Boolean,
        val modelTokenHits: Int
    )

    private fun searchModelsInDb(
        db: SQLiteDatabase,
        searchQuery: String,
        categoryId: Int?,
        brandIdx: Int?,
        limit: Int
    ): List<IrRemoteModel> {
        if (limit <= 0) return emptyList()
        val trimmed = searchQuery.trim()
        if (trimmed.length < 2) return emptyList()
        val rawTokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rawTokens.isEmpty() || rawTokens.none { token -> token.any(Char::isLetterOrDigit) }) {
            return emptyList()
        }
        if (!hasModelNameColumn(db)) return emptyList()

        data class PreparedToken(
            val raw: String,
            val expanded: List<String>,
            val jpBrandIds: Set<Int>,
            val compact: String
        )

        val preparedTokens = rawTokens.map { token ->
            PreparedToken(
                raw = token,
                expanded = expandSearchQueries(token),
                jpBrandIds = matchingJapaneseBrandIds(token),
                compact = compactSearchToken(token)
            )
        }
        val compactFullQuery = compactSearchToken(trimmed)

        val whereClauses = mutableListOf(
            "r.model_name != ''",
            "r.model_name NOT LIKE '%\\_方案%' ESCAPE '\\'",
            "r.model_name NOT LIKE '%\\_型号%' ESCAPE '\\'",
            "r.model_name NOT LIKE '%\\_专用方案%' ESCAPE '\\'"
        )
        val args = ArrayList<String>(2)
        if (categoryId != null) {
            whereClauses += "r.category_id = ?"
            args += categoryId.toString()
        }
        if (brandIdx != null) {
            whereClauses += "r.brand_idx = ?"
            args += brandIdx.toString()
        }
        val sql = """
            SELECT r.remote_id, r.category_id, r.category_name, r.brand_idx, r.brand_cn, r.brand_en,
                   r.model_id, r.model_name, r.key_count, COALESCE(b.pinyin, '')
            FROM remotes r
            LEFT JOIN brands b ON r.brand_idx = b.brand_idx
            WHERE ${whereClauses.joinToString(" AND ")}
        """.trimIndent()

        val matches = ArrayList<ScoredModelCandidate>()
        db.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val model = IrRemoteModel(
                    remoteId = cursor.getString(0) ?: continue,
                    categoryId = cursor.getInt(1),
                    categoryName = cursor.getString(2) ?: "",
                    brandIdx = cursor.getInt(3),
                    brandCn = cursor.getString(4) ?: "",
                    brandEn = cursor.getString(5) ?: "",
                    modelId = cursor.getInt(6),
                    modelName = cursor.getString(7) ?: "",
                    keyCount = cursor.getInt(8)
                )
                val realModel = model.realModelName ?: continue
                val pinyin = cursor.getString(9) ?: ""
                val compactModel = compactSearchToken(realModel)
                val compactBrandEn = compactSearchToken(model.brandEn)

                var allMatched = true
                var modelHits = 0
                for (token in preparedTokens) {
                    val hitsModel = matchesAnyQuery(realModel, token.expanded) ||
                        (token.compact.length >= 3 && compactModel.contains(token.compact))
                    val hitsBrand = matchesAnyQuery(model.brandCn, token.expanded) ||
                        matchesAnyQuery(model.brandEn, token.expanded) ||
                        matchesAnyQuery(pinyin, token.expanded) ||
                        (model.brandIdx in token.jpBrandIds) ||
                        (token.compact.length >= 2 && compactBrandEn.contains(token.compact))
                    if (!hitsModel && !hitsBrand) {
                        allMatched = false
                        break
                    }
                    if (hitsModel) {
                        modelHits++
                    }
                }
                if (!allMatched || modelHits == 0) continue

                val exact = realModel.equals(trimmed, ignoreCase = true) ||
                    (compactFullQuery.length >= 3 && compactModel == compactFullQuery)
                val prefix = realModel.startsWith(trimmed, ignoreCase = true) ||
                    (compactFullQuery.length >= 3 && compactModel.startsWith(compactFullQuery))
                matches += ScoredModelCandidate(
                    model = model,
                    exactMatch = exact,
                    prefixMatch = prefix,
                    modelTokenHits = modelHits
                )
            }
        }
        return matches
            .sortedWith(
                compareByDescending<ScoredModelCandidate> { it.exactMatch }
                    .thenByDescending { it.prefixMatch }
                    .thenByDescending { it.modelTokenHits }
                    .thenByDescending { it.model.keyCount }
                    .thenBy { it.model.brandIdx }
                    .thenBy { it.model.modelId }
            )
            .take(limit)
            .map { it.model }
    }

    override suspend fun searchModels(
        searchQuery: String,
        categoryId: Int?,
        brandIdx: Int?,
        limit: Int
    ): List<IrRemoteModel> = withContext(Dispatchers.IO) {
        if (limit <= 0 || searchQuery.isBlank()) return@withContext emptyList()
        val db = getDb()
        searchModelsInDb(db, searchQuery, categoryId, brandIdx, limit)
    }

    override suspend fun getPopularBrands(limit: Int): List<IrBrand> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()
        val ids = org.qinyan.rimoat.data.allPopularCatalogBrandIds.take(limit)
        if (ids.isEmpty()) return@withContext emptyList()
        val db = getDb()
        val nameTwSelect = if (hasBrandNameTwColumn(db)) "COALESCE(b.name_tw, '')" else "''"
        val placeholders = ids.joinToString(",") { "?" }
        val sql = """
            SELECT r.brand_idx,
                   COALESCE(NULLIF(b.name_cn, ''), MAX(r.brand_cn)) AS name_cn,
                   COALESCE(NULLIF(b.name_en, ''), MAX(r.brand_en)) AS name_en,
                   COALESCE(b.pinyin, '') AS pinyin,
                   COUNT(r.remote_id) AS cnt,
                   $nameTwSelect AS name_tw
            FROM remotes r
            LEFT JOIN brands b ON r.brand_idx = b.brand_idx
            WHERE r.brand_idx IN ($placeholders)
            GROUP BY r.brand_idx
        """.trimIndent()
        val byId = mutableMapOf<Int, IrBrand>()
        db.rawQuery(sql, ids.map(Int::toString).toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val brand = IrBrand(
                    brandIdx = cursor.getInt(0),
                    nameCn = cursor.getString(1) ?: "",
                    nameEn = cursor.getString(2) ?: "",
                    pinyin = cursor.getString(3) ?: "",
                    remoteCount = cursor.getInt(4),
                    nameTw = cursor.getString(5) ?: ""
                )
                byId[brand.brandIdx] = brand
            }
        }
        ids.mapNotNull(byId::get)
    }

    override suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> = withContext(Dispatchers.IO) {
        val db = getDb()
        val list = mutableListOf<IrCategory>()
        val sql = """
            SELECT DISTINCT c.id, c.name_cn, c.name_en, c.code
            FROM categories c
            INNER JOIN remotes r ON r.category_id = c.id
            WHERE r.brand_idx = ?
            ORDER BY c.id ASC
        """.trimIndent()
        db.rawQuery(sql, arrayOf(brandIdx.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(
                    IrCategory(
                        id = cursor.getInt(0),
                        nameCn = cursor.getString(1) ?: "",
                        nameEn = cursor.getString(2) ?: "",
                        code = cursor.getString(3) ?: ""
                    )
                )
            }
        }
        list
    }

    override suspend fun getRemotesForBrand(
        categoryId: Int,
        brandIdx: Int
    ): List<IrRemoteModel> = withContext(Dispatchers.IO) {
        val db = getDb()
        val list = mutableListOf<IrRemoteModel>()
        val sql = """
            SELECT remote_id, category_id, category_name, brand_idx, brand_cn, brand_en, model_id, model_name, key_count
            FROM remotes
            WHERE category_id = ? AND brand_idx = ?
            ORDER BY model_id ASC
        """.trimIndent()

        val cursor = db.rawQuery(sql, arrayOf(categoryId.toString(), brandIdx.toString()))
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    IrRemoteModel(
                        remoteId = it.getString(0),
                        categoryId = it.getInt(1),
                        categoryName = it.getString(2) ?: "",
                        brandIdx = it.getInt(3),
                        brandCn = it.getString(4) ?: "",
                        brandEn = it.getString(5) ?: "",
                        modelId = it.getInt(6),
                        modelName = it.getString(7) ?: "",
                        keyCount = it.getInt(8)
                    )
                )
            }
        }
        list
    }

    suspend fun getRemoteKeys(remoteId: String, legacy: Boolean = false): List<IrKeyDetail> = withContext(Dispatchers.IO) {
        val db = getDb()
        fun inflate(bytes: ByteArray) = InflaterInputStream(ByteArrayInputStream(bytes)).bufferedReader().use { it.readText() }
        val packed = db.rawQuery("SELECT data FROM key_sets WHERE remote_id=? AND legacy=?",
            arrayOf(remoteId, if (legacy) "1" else "0")).use { if (it.moveToFirst()) it.getBlob(0) else null }
            ?: return@withContext emptyList()
        val rows = Json.parseToJsonElement(inflate(packed)).jsonArray.map { it.jsonArray }
        val ids = rows.flatMap { listOfNotNull(it[2].jsonPrimitive.contentOrNull, it[4].jsonPrimitive.contentOrNull) }.distinct()
        val signals = mutableMapOf<String, Pair<Int, String>>()
        for (batch in ids.chunked(400)) {
            db.rawQuery("SELECT signal_id,frequency,pulses FROM signals WHERE signal_id IN (${batch.joinToString(",") { "?" }})",
                batch.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) signals[cursor.getString(0)] = cursor.getInt(1) to inflate(cursor.getBlob(2))
            }
        }
        rows.map { row ->
            val signal = checkNotNull(signals[row[2].jsonPrimitive.content]) { AppStrings.get(R.string.msg_catalog_signal_missing) }
            val alternate = row[4].jsonPrimitive.contentOrNull?.let { checkNotNull(signals[it]) }
            IrKeyDetail(keyName = row[1].jsonPrimitive.contentOrNull ?: "按键", keyType = row[0].jsonPrimitive.int,
                carrierFreq = signal.first, pulsesCsv = signal.second, sourceSlot = row[3].jsonPrimitive.contentOrNull,
                alternateFrequency = alternate?.first ?: 38000, alternatePulses = alternate?.second.orEmpty())
        }
    }

    private fun inflateUtf8(bytes: ByteArray): String =
        InflaterInputStream(ByteArrayInputStream(bytes)).bufferedReader().use { it.readText() }

    private suspend fun getOrBuildSignalIndex(db: SQLiteDatabase): Map<Int, List<IndexedCatalogSignal>> {
        signalIndexRef?.get()?.let { return it }
        return signalIndexMutex.withLock {
            signalIndexRef?.get()?.let { return@withLock it }
            val buckets = HashMap<Int, MutableList<IndexedCatalogSignal>>()
            db.rawQuery("SELECT signal_id, frequency, pulses FROM signals", null).use { cursor ->
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val signalId = cursor.getString(0) ?: continue
                    val frequency = cursor.getInt(1)
                    val csv = runCatching { inflateUtf8(cursor.getBlob(2)) }.getOrNull() ?: continue
                    val envelope = IrSignalEnvelopeMatcher.parseCatalogCsv(csv, frequency) ?: continue
                    buckets.getOrPut(envelope.size) { mutableListOf() }.add(IndexedCatalogSignal(signalId, envelope))
                }
            }
            buckets.also { signalIndexRef = SoftReference(it) }
        }
    }

    private fun loadRemoteModelsByIds(
        db: SQLiteDatabase,
        remoteIds: Collection<String>,
        categoryId: Int?,
        brandIdx: Int?
    ): List<IrRemoteModel> {
        if (remoteIds.isEmpty()) return emptyList()
        val result = mutableListOf<IrRemoteModel>()
        for (batch in remoteIds.distinct().chunked(400)) {
            val placeholders = batch.joinToString(",") { "?" }
            val whereClauses = mutableListOf("remote_id IN ($placeholders)")
            val args = ArrayList<String>(batch.size + 2)
            args.addAll(batch)
            if (categoryId != null) {
                whereClauses += "category_id = ?"
                args += categoryId.toString()
            }
            if (brandIdx != null) {
                whereClauses += "brand_idx = ?"
                args += brandIdx.toString()
            }
            val sql = """
                SELECT remote_id, category_id, category_name, brand_idx, brand_cn, brand_en, model_id, model_name, key_count
                FROM remotes
                WHERE ${whereClauses.joinToString(" AND ")}
            """.trimIndent()
            db.rawQuery(sql, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    result += IrRemoteModel(
                        remoteId = cursor.getString(0),
                        categoryId = cursor.getInt(1),
                        categoryName = cursor.getString(2) ?: "",
                        brandIdx = cursor.getInt(3),
                        brandCn = cursor.getString(4) ?: "",
                        brandEn = cursor.getString(5) ?: "",
                        modelId = cursor.getInt(6),
                        modelName = cursor.getString(7) ?: "",
                        keyCount = cursor.getInt(8)
                    )
                }
            }
        }
        return result
    }

    override suspend fun captureKeySignals(remoteIds: Set<String>): Map<String, Map<Int, Set<String>>> =
        withContext(Dispatchers.IO) {
            val db = getDb()
            val result = mutableMapOf<String, Map<Int, Set<String>>>()
            for (batch in remoteIds.chunked(400)) {
                val placeholders = batch.joinToString(",") { "?" }
                db.rawQuery(
                    "SELECT remote_id, data FROM key_sets WHERE legacy = 0 AND remote_id IN ($placeholders)",
                    batch.toTypedArray()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val rows = runCatching {
                            Json.parseToJsonElement(inflateUtf8(cursor.getBlob(1))).jsonArray
                        }.getOrNull() ?: continue
                        val signals = mutableMapOf<Int, MutableSet<String>>()
                        for (row in rows) {
                            val key = row.jsonArray
                            val type = key.firstOrNull()?.jsonPrimitive?.intOrNull ?: continue
                            if (type < 0) continue
                            for (index in 2..4 step 2) {
                                val id = key.getOrNull(index)?.jsonPrimitive?.contentOrNull ?: continue
                                if (id.isNotBlank()) signals.getOrPut(type) { mutableSetOf() }.add(id)
                            }
                        }
                        result[cursor.getString(0)] = signals
                    }
                }
            }
            result
        }

    override suspend fun matchCaptureKey(
        signal: IrSignal.Raw,
        keyType: Int,
        candidates: List<IrSignalMatchCandidate>,
        categoryId: Int?,
        brandIdx: Int?
    ): List<IrSignalMatchCandidate> = withContext(Dispatchers.IO) {
        if (signal.isDemo || keyType < 0) return@withContext emptyList()
        val queries = IrSignalEnvelopeMatcher.extractQueryEnvelopes(signal)
        if (queries.isEmpty()) return@withContext emptyList()
        val eligible = candidates.filter {
            it.acProtocolId == null && it.model.categoryId != 2 &&
                (categoryId == null || it.model.categoryId == categoryId) &&
                (brandIdx == null || it.model.brandIdx == brandIdx)
        }
        val keys = captureKeySignals(eligible.mapTo(hashSetOf()) { it.model.remoteId })
        val ids = keys.values.flatMapTo(hashSetOf()) { it[keyType].orEmpty() }
        val scores = mutableMapOf<String, Float>()
        val db = getDb()
        for (batch in ids.chunked(400)) {
            val placeholders = batch.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT signal_id, frequency, pulses FROM signals WHERE signal_id IN ($placeholders)",
                batch.toTypedArray()
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val csv = runCatching { inflateUtf8(cursor.getBlob(2)) }.getOrNull() ?: continue
                    val envelope = IrSignalEnvelopeMatcher.parseCatalogCsv(csv, cursor.getInt(1)) ?: continue
                    val score = IrSignalEnvelopeMatcher.bestScore(queries, envelope)
                    if (score > 0f) scores[cursor.getString(0)] = score
                }
            }
        }
        eligible.mapNotNull { candidate ->
            val score = keys[candidate.model.remoteId]?.get(keyType)?.mapNotNull(scores::get)?.maxOrNull()
                ?: return@mapNotNull null
            IrSignalMatchCandidate(candidate.model, score, "", keyType)
        }
    }

    override suspend fun matchCapturedSignal(
        signal: IrSignal.Raw,
        categoryId: Int?,
        brandIdx: Int?,
        limit: Int
    ): List<IrSignalMatchCandidate> = withContext(Dispatchers.IO) {
        if (limit <= 0 || signal.isDemo) return@withContext emptyList()
        val queries = IrSignalEnvelopeMatcher.extractQueryEnvelopes(signal)
        if (queries.isEmpty()) return@withContext emptyList()

        val db = getDb()
        val bestByRemote = LinkedHashMap<String, IrSignalMatchCandidate>()

        suspend fun recordCandidate(model: IrRemoteModel, score: Float, keyName: String, keyType: Int, explicitAcProtocol: Int? = null) {
            val existing = bestByRemote[model.remoteId]
            if (existing != null && existing.score >= score) return
            val acProtocol = explicitAcProtocol
                ?: if (model.categoryId == 2) acSignals?.protocolFor(model.remoteId) else null
            bestByRemote[model.remoteId] = IrSignalMatchCandidate(
                model = model,
                score = score,
                matchedKeyName = keyName,
                matchedKeyType = keyType,
                acProtocolId = acProtocol
            )
        }

        if (categoryId != null || brandIdx != null) {
            // Scoped query: load only candidate remotes in the requested category/brand and score their signals.
            val whereClauses = mutableListOf("k.legacy = 0")
            val args = mutableListOf<String>()
            if (categoryId != null) {
                whereClauses += "r.category_id = ?"
                args += categoryId.toString()
            }
            if (brandIdx != null) {
                whereClauses += "r.brand_idx = ?"
                args += brandIdx.toString()
            }
            val sql = """
                SELECT r.remote_id, r.category_id, r.category_name, r.brand_idx, r.brand_cn, r.brand_en,
                       r.model_id, r.model_name, r.key_count, k.data
                FROM remotes r
                INNER JOIN key_sets k ON k.remote_id = r.remote_id
                WHERE ${whereClauses.joinToString(" AND ")}
            """.trimIndent()
            val refsBySignalId = HashMap<String, MutableList<RemoteKeyRef>>()
            db.rawQuery(sql, args.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val model = IrRemoteModel(
                        remoteId = cursor.getString(0),
                        categoryId = cursor.getInt(1),
                        categoryName = cursor.getString(2) ?: "",
                        brandIdx = cursor.getInt(3),
                        brandCn = cursor.getString(4) ?: "",
                        brandEn = cursor.getString(5) ?: "",
                        modelId = cursor.getInt(6),
                        modelName = cursor.getString(7) ?: "",
                        keyCount = cursor.getInt(8)
                    )
                    val rows = runCatching {
                        Json.parseToJsonElement(inflateUtf8(cursor.getBlob(9))).jsonArray
                    }.getOrNull() ?: continue
                    for (entry in rows) {
                        val arr = entry.jsonArray
                        if (arr.size < 3) continue
                        val keyType = arr[0].jsonPrimitive.intOrNull ?: continue
                        val keyName = arr[1].jsonPrimitive.contentOrNull ?: ""
                        val primaryId = arr[2].jsonPrimitive.contentOrNull
                        if (!primaryId.isNullOrEmpty()) {
                            refsBySignalId.getOrPut(primaryId) { mutableListOf() }
                                .add(RemoteKeyRef(model, keyName, keyType))
                        }
                        val alternateId = arr.getOrNull(4)?.jsonPrimitive?.contentOrNull
                        if (!alternateId.isNullOrEmpty()) {
                            refsBySignalId.getOrPut(alternateId) { mutableListOf() }
                                .add(RemoteKeyRef(model, keyName, keyType))
                        }
                    }
                }
            }
            val validLengths = queries.flatMapTo(HashSet()) { q -> listOf(q.size - 1, q.size, q.size + 1) }
            for (batch in refsBySignalId.keys.chunked(400)) {
                val placeholders = batch.joinToString(",") { "?" }
                db.rawQuery(
                    "SELECT signal_id, frequency, pulses FROM signals WHERE signal_id IN ($placeholders)",
                    batch.toTypedArray()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val signalId = cursor.getString(0) ?: continue
                        val frequency = cursor.getInt(1)
                        val csv = runCatching { inflateUtf8(cursor.getBlob(2)) }.getOrNull() ?: continue
                        val envelope = IrSignalEnvelopeMatcher.parseCatalogCsv(csv, frequency) ?: continue
                        if (envelope.size !in validLengths) continue
                        val score = IrSignalEnvelopeMatcher.bestScore(queries, envelope)
                        if (score <= 0f) continue
                        for (ref in refsBySignalId[signalId].orEmpty()) {
                            recordCandidate(ref.model, score, ref.keyName, ref.keyType)
                        }
                    }
                }
            }
        } else {
            // Unscoped query: match against length-bucketed cached signal index first, then resolve referencing remotes.
            val index = getOrBuildSignalIndex(db)
            val checkedLengths = queries.flatMapTo(HashSet()) { q -> listOf(q.size - 1, q.size, q.size + 1) }
            val matchedSignalScores = HashMap<String, Float>()
            for (length in checkedLengths) {
                val bucket = index[length] ?: continue
                for (entry in bucket) {
                    val score = IrSignalEnvelopeMatcher.bestScore(queries, entry.envelope)
                    if (score > 0f) {
                        val prev = matchedSignalScores[entry.signalId]
                        if (prev == null || score > prev) {
                            matchedSignalScores[entry.signalId] = score
                        }
                    }
                }
            }
            if (matchedSignalScores.isNotEmpty()) {
                val sql = """
                    SELECT r.remote_id, r.category_id, r.category_name, r.brand_idx, r.brand_cn, r.brand_en,
                           r.model_id, r.model_name, r.key_count, k.data
                    FROM remotes r
                    INNER JOIN key_sets k ON k.remote_id = r.remote_id
                    WHERE k.legacy = 0
                """.trimIndent()
                db.rawQuery(sql, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val jsonText = runCatching { inflateUtf8(cursor.getBlob(9)) }.getOrNull() ?: continue
                        var bestScore = 0f
                        var bestKeyName = ""
                        var bestKeyType = 0
                        val rows = runCatching { Json.parseToJsonElement(jsonText).jsonArray }.getOrNull() ?: continue
                        for (entry in rows) {
                            val arr = entry.jsonArray
                            if (arr.size < 3) continue
                            val primaryScore = arr[2].jsonPrimitive.contentOrNull?.let(matchedSignalScores::get) ?: 0f
                            val altScore = arr.getOrNull(4)?.jsonPrimitive?.contentOrNull?.let(matchedSignalScores::get) ?: 0f
                            val rowScore = maxOf(primaryScore, altScore)
                            if (rowScore > bestScore) {
                                bestScore = rowScore
                                bestKeyType = arr[0].jsonPrimitive.intOrNull ?: 0
                                bestKeyName = arr[1].jsonPrimitive.contentOrNull ?: ""
                            }
                        }
                        if (bestScore > 0f) {
                            val model = IrRemoteModel(
                                remoteId = cursor.getString(0),
                                categoryId = cursor.getInt(1),
                                categoryName = cursor.getString(2) ?: "",
                                brandIdx = cursor.getInt(3),
                                brandCn = cursor.getString(4) ?: "",
                                brandEn = cursor.getString(5) ?: "",
                                modelId = cursor.getInt(6),
                                modelName = cursor.getString(7) ?: "",
                                keyCount = cursor.getInt(8)
                            )
                            recordCandidate(model, bestScore, bestKeyName, bestKeyType)
                        }
                    }
                }
            }
        }

        // Also match full AC state frames from AcSignalStore when AC is in scope and catalog sample keys had no exact hit.
        val acStore = acSignals as? AcSignalStore
        val hasHighConfidenceAcHit = bestByRemote.values.any { it.model.categoryId == 2 && it.score >= 0.92f }
        if (acStore != null && (categoryId == null || categoryId == 2) && !hasHighConfidenceAcHit) {
            val matchedProtocols = runCatching {
                acStore.matchProtocolsByRawSignal(signal, maxProtocols = Int.MAX_VALUE)
            }.getOrElse {
                currentCoroutineContext().ensureActive()
                emptyList()
            }
            for ((protocolId, protoScore) in matchedProtocols) {
                val remoteIds = acStore.remoteIdsForProtocol(protocolId)
                val models = loadRemoteModelsByIds(db, remoteIds, categoryId = 2, brandIdx = brandIdx)
                for (model in models) {
                    recordCandidate(
                        model = model,
                        score = protoScore,
                        keyName = AcAction.POWER_ON.label,
                        keyType = AcAction.POWER_ON.keyType,
                        explicitAcProtocol = protocolId
                    )
                }
            }
        }

        bestByRemote.values
            .sortedWith(
                compareByDescending<IrSignalMatchCandidate> { it.score }
                    .thenByDescending { it.model.keyCount }
                    .thenBy { it.model.brandIdx }
                    .thenBy { it.model.modelId }
                    .thenBy { it.model.remoteId }
            )
            .take(limit)
    }

    override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> = withContext(Dispatchers.IO) {
        val protocol = acSignals?.protocolFor(remoteId)
        if (protocol != null) {
            val buttons = acButtons(remoteId, protocol)
            return@withContext buttons.firstOrNull { it.acAction == org.qinyan.rimoat.data.AcAction.POWER_ON } to
                buttons.firstOrNull { it.acAction == org.qinyan.rimoat.data.AcAction.TEMP_UP }
        }
        val keys = getRemoteKeys(remoteId)
        if (keys.isEmpty()) return@withContext Pair(null, null)

        val powerKey = keys.firstOrNull { it.keyType == 800 || it.keyName.contains("电源") || it.keyName.contains("开机") || it.keyName.contains("关机") }
        val volUpKey = keys.firstOrNull { it.keyType == 809 || it.keyName.contains("音量+") || it.keyName.contains("模式") }
        val muteKey = keys.firstOrNull { it.keyType == 804 || it.keyName.contains("静音") }

        val primaryDetail = powerKey ?: keys.first()
        val secondaryDetail = volUpKey ?: muteKey ?: keys.getOrNull(1)

        val primaryButton = parseButton(remoteId, primaryDetail)
        val secondaryButton = if (secondaryDetail != null && secondaryDetail != primaryDetail) {
            parseButton(remoteId, secondaryDetail)
        } else null

        Pair(primaryButton, secondaryButton)
    }

    override suspend fun initialAcTrialSettings(model: IrRemoteModel): AcSettings? {
        val encoder = acSignals ?: return null
        val protocol = encoder.protocolFor(model.remoteId) ?: return null
        val modes = runCatching { encoder.supportedModes(protocol) }.getOrDefault(emptyList())
        val initialMode = if (AcMode.COOL in modes || modes.isEmpty()) AcMode.COOL else modes.first()
        return AcSettings(mode = initialMode)
    }

    override suspend fun prepareAcTrialStep(
        model: IrRemoteModel,
        button: RemoteButton,
        currentSettings: AcSettings
    ): AcTrialStepResult {
        val action = button.acAction ?: throw UiTextException(UiText.Resource(R.string.msg_ac_function_missing))
        val encoder = acSignals ?: throw UiTextException(UiText.Resource(R.string.msg_ac_encoder_missing))
        val protocol = encoder.protocolFor(model.remoteId)
            ?: throw UiTextException(UiText.Resource(R.string.msg_ac_protocol_missing))
        return prepareStatefulAcTrialStep(encoder, protocol, currentSettings, action)
    }

    override suspend fun testSignalsFor(model: IrRemoteModel, button: RemoteButton): List<org.qinyan.rimoat.hardware.IrSignal> {
        if (button.acAction == null) return listOf(button.toIrSignal())
        val initial = initialAcTrialSettings(model) ?: AcSettings()
        return when (val step = prepareAcTrialStep(model, button, initial)) {
            is AcTrialStepResult.Ready -> step.signals
            is AcTrialStepResult.Blocked -> throw UiTextException(step.message)
        }
    }

    override suspend fun buildRemoteProfile(
        model: IrRemoteModel,
        customName: String?
    ): RemoteProfile = withContext(Dispatchers.IO) {
        val rawKeys = getRemoteKeys(model.remoteId)
        val protocol = if (model.categoryId == 2) acSignals?.protocolFor(model.remoteId) else null
        val buttons = if (protocol != null) acButtons(model.remoteId, protocol)
            else rawKeys.map { parseButton(model.remoteId, it) }

        val applianceType = mapApplianceType(model.categoryId)
            ?: ApplianceType.fromSourceRemoteId(model.remoteId)
            ?: ApplianceType.fromCategory(mapCategory(model.categoryId))
        val category = applianceType.category
        val brandName = model.brandCn.ifBlank { model.brandEn }
        val fallbackSuffix = model.realModelName ?: model.categoryName
        val displayName = customName?.takeIf { it.isNotBlank() }
            ?: listOf(brandName, fallbackSuffix).filter { it.isNotBlank() }.joinToString(" ")

        org.qinyan.rimoat.data.LegacyRemoteMigration.normalizeKeys(RemoteProfile(
            id = UUID.randomUUID().toString(),
            name = displayName,
            brand = brandName,
            brandIdx = model.brandIdx,
            category = category,
            applianceType = applianceType,
            sourceRemoteId = model.remoteId,
            catalogVersion = CatalogUpgrade.VERSION,
            acProtocolId = protocol,
            buttons = buttons,
            updatedAt = System.currentTimeMillis()
        ))
    }

    private fun parseButton(remoteId: String, detail: IrKeyDetail, legacy: Boolean = false): RemoteButton {
        val pulses = detail.pulsesCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull()?.let { v -> abs(v) } }

        val iconName = resolveIconName(detail.keyType, detail.keyName, legacy)
        val label = cleanLabel(detail.keyName)

        return LegacyRemoteMigration.normalizeCatalogLabel(RemoteButton(
            id = if (detail.sourceSlot != null) "${remoteId}_slot_${detail.sourceSlot}"
                else "${remoteId}_${detail.keyType}_${abs(detail.keyName.hashCode())}",
            label = label,
            iconName = iconName,
            signalType = SignalType.RAW,
            frequencyHz = if (detail.carrierFreq > 0) detail.carrierFreq else 38000,
            rawPattern = pulses,
            sourceKeyType = detail.keyType,
            sourceSlot = detail.sourceSlot,
            alternateRawPattern = detail.alternatePulses.split(',').mapNotNull { it.toIntOrNull()?.let(::abs) },
            alternateFrequencyHz = detail.alternateFrequency
        ))
    }

    private fun resolveIconName(keyType: Int, keyName: String, legacy: Boolean = false): String? {
        if (!legacy) when (keyType) {
            833, 838 -> return "air"
            834, 835, 870 -> return "swap_calls"
            876 -> return "timer"
            875 -> return null
            1010 -> return "home"
        }
        return when {
            keyType == 800 || keyName.contains("电源") || keyName == "关机" -> "power"
            keyType == 801 || keyName.contains("信源") -> "input"
            keyType == 804 || keyName.contains("静音") -> "volume_off"
            keyType == 806 || keyName.contains("返回") -> "arrow_back"
            keyType == 807 || keyName.contains("频道+") -> "arrow_drop_up"
            keyType == 808 || keyName.contains("频道-") -> "arrow_drop_down"
            keyType == 809 || keyName.contains("音量+") -> "volume_up"
            keyType == 810 || keyName.contains("音量-") -> "volume_down"
            keyType == 811 || keyName.contains("温度加") || keyName.contains("温度+") -> "keyboard_arrow_up"
            keyType == 812 || keyName.contains("温度减") || keyName.contains("温度-") -> "keyboard_arrow_down"
            keyType == 817 || keyName == "OK" || keyName.contains("OK键") -> "filter_center_focus"
            keyType == 818 || keyName == "上" || keyName == "上翻" -> "keyboard_arrow_up"
            keyType == 819 || keyName == "下" || keyName == "下翻" -> "keyboard_arrow_down"
            keyType == 820 || keyName == "左" || keyName == "左翻" -> "keyboard_arrow_left"
            keyType == 821 || keyName == "右" || keyName == "右翻" -> "keyboard_arrow_right"
            keyType == 822 || keyName.contains("菜单") -> "menu"
            keyType == 832 || keyName.contains("模式") -> "tune"
            keyType == 836 || keyName.contains("摇头") || keyName.contains("扫风") -> "swap_calls"
            keyType == 838 || keyName.contains("风速") || keyName.contains("风量") -> "air"
            keyType == 875 || keyName.contains("定时") -> "timer"
            keyName.contains("主页") -> "home"
            else -> null
        }
    }

    private fun cleanLabel(keyName: String): String {
        return when {
            keyName.startsWith("数字键 ") -> keyName.removePrefix("数字键 ").trim()
            keyName == "OK键" -> "OK"
            keyName == "菜单键" -> "菜单"
            keyName == "信源键" -> "信源"
            keyName == "上翻" -> "上"
            keyName == "下翻" -> "下"
            keyName == "左翻" -> "左"
            keyName == "右翻" -> "右"
            else -> keyName
        }
    }

    private fun mapApplianceType(catId: Int): ApplianceType? =
        ApplianceType.fromCatalogCategoryId(catId)

    private fun mapCategory(catId: Int): DeviceCategory {
        return mapApplianceType(catId)?.category ?: DeviceCategory.CUSTOM
    }

    suspend fun upgradeProfile(profile: RemoteProfile): RemoteProfile = withContext(Dispatchers.IO) {
        if (profile.catalogVersion >= CatalogUpgrade.VERSION || profile.useStaticAcButtons) return@withContext profile
        val source = profile.sourceRemoteId ?: profile.buttons.mapNotNull {
            Regex("^(R_.+)_-?\\d+_-?\\d+$").find(it.id)?.groupValues?.get(1)
        }.distinct().singleOrNull() ?: return@withContext profile
        val protocol = if (profile.category == DeviceCategory.AC) profile.acProtocolId ?: acSignals?.protocolFor(source) else null
        val current = if (protocol != null) acButtons(source, protocol) else getRemoteKeys(source).map { parseButton(source, it) }
        val legacy = if (profile.id == org.qinyan.rimoat.data.LegacyRemoteMigration.greeAc.id) {
            val types = mapOf("ac_power" to 800,"ac_temp_up" to 811,"ac_temp_down" to 812,"ac_mode" to 832,"ac_wind" to 833,"ac_swing" to 870)
            org.qinyan.rimoat.data.LegacyRemoteMigration.greeAc.buttons.map { it.copy(sourceKeyType = types[it.id]) }
        } else getRemoteKeys(source, legacy = true).map { parseButton(source, it, legacy = true) }.map {
            if (protocol != null && it.sourceKeyType == 838) it.copy(sourceKeyType = 833) else it
        }
        CatalogUpgrade.merge(profile, source, legacy, current).copy(acProtocolId = protocol ?: profile.acProtocolId)
    }

    private suspend fun acButtons(source: String, protocol: Int): List<RemoteButton> {
        val encoder = acSignals ?: return emptyList()
        return encoder.availableActions(protocol).map { action ->
            val state = org.qinyan.rimoat.data.AcSettings().apply(action, if (action == org.qinyan.rimoat.data.AcAction.TIMER) 60 else 0)
            val signal = if (encoder.supportsAction(protocol, state, action)) encoder.encode(protocol, state, action).firstOrNull() else null
            LegacyRemoteMigration.normalizeCatalogLabel(RemoteButton(id = "${source}_ac_${action.name.lowercase()}", label = action.label,
                iconName = resolveIconName(action.keyType, action.label), sourceKeyType = action.keyType,
                sourceSlot = "ac_${action.name.lowercase()}", acAction = action,
                rawPattern = signal?.patternMicros?.toList() ?: emptyList(), frequencyHz = signal?.frequencyHz ?: 38000))
        }
    }
}
