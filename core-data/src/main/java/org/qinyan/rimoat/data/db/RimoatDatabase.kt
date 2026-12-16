package org.qinyan.rimoat.data.db

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import java.io.File

@Database(
    entities = [
        RemoteEntity::class,
        RemoteButtonEntity::class,
        TrashRemoteEntity::class,
        RoomEntity::class,
        StorageMetaEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class RimoatDatabase : RoomDatabase() {
    abstract fun remoteDao(): RemoteDao
    abstract fun remoteButtonDao(): RemoteButtonDao
    abstract fun trashRemoteDao(): TrashRemoteDao
    abstract fun roomDao(): RoomDao
    abstract fun storageMetaDao(): StorageMetaDao

    internal data class Target(
        val roomContext: Context,
        val file: File
    )

    companion object {
        const val DB_NAME = "rimoat.db"
        const val LEGACY_MIGRATION_META_KEY = "legacy_json_migrated_v1"
        const val LEGACY_CLEANUP_PATHS_META_KEY = "legacy_json_cleanup_paths_v1"
        const val MIGRATION_STATE_MIGRATED = "migrated"
        const val MIGRATION_STATE_DONE = "done"

        val MIGRATION_1_TO_2: Migration = MIGRATION_1_2

        internal fun resolveTarget(context: Context): Target {
            val contextFilesDir = context.filesDir.normalizedFile()
            val appContext = runCatching { context.applicationContext }.getOrNull()
            val appFilesDir = runCatching { appContext?.filesDir?.normalizedFile() }.getOrNull()
            return if (appContext != null && appFilesDir != null && contextFilesDir == appFilesDir) {
                Target(
                    roomContext = appContext,
                    file = appContext.getDatabasePath(DB_NAME)
                )
            } else {
                val dbDir = File(context.filesDir, "db")
                Target(
                    roomContext = IsolatedDatabaseContext(context, dbDir),
                    file = File(dbDir, DB_NAME)
                )
            }
        }

        internal fun build(target: Target): RimoatDatabase {
            target.file.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            return Room.databaseBuilder(target.roomContext, RimoatDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        private fun File.normalizedFile(): File =
            runCatching { canonicalFile }.getOrElse { absoluteFile }
    }
}

/** Keeps database files under a caller-supplied filesDir even when Room unwraps applicationContext. */
private class IsolatedDatabaseContext(
    base: Context,
    private val dbDir: File
) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this

    override fun getDatabasePath(name: String): File {
        if (!dbDir.exists()) dbDir.mkdirs()
        val candidate = File(name)
        return if (candidate.isAbsolute) candidate else File(dbDir, name)
    }

    override fun getNoBackupFilesDir(): File =
        runCatching { super.getNoBackupFilesDir() }.getOrElse { dbDir }

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?
    ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?
    ): SQLiteDatabase {
        val file = getDatabasePath(name)
        val flags = SQLiteDatabase.CREATE_IF_NECESSARY or
            if ((mode and MODE_ENABLE_WRITE_AHEAD_LOGGING) != 0) {
                SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
            } else {
                0
            }
        return SQLiteDatabase.openDatabase(file.path, factory, flags, errorHandler)
    }

    override fun databaseList(): Array<String> = dbDir.list() ?: emptyArray()

    override fun deleteDatabase(name: String): Boolean {
        val target = getDatabasePath(name)
        val deleted = target.delete()
        File("${target.path}-wal").delete()
        File("${target.path}-shm").delete()
        File("${target.path}-journal").delete()
        return deleted
    }
}
