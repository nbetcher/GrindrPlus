package com.grindrplus.persistence

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.grindrplus.core.LogSource
import com.grindrplus.core.Logger
import com.grindrplus.persistence.converters.DateConverter
import com.grindrplus.persistence.dao.AlbumDao
import com.grindrplus.persistence.dao.SavedPhraseDao
import com.grindrplus.persistence.dao.TeleportLocationDao
import com.grindrplus.persistence.model.AlbumContentEntity
import com.grindrplus.persistence.model.AlbumEntity
import com.grindrplus.persistence.model.SavedPhraseEntity
import com.grindrplus.persistence.model.TeleportLocationEntity

/**
 * Raise this with every table change, and add a migration for it. Without one the app can't open an
 * existing database; saved places, phrases and albums are never erased to get around that.
 */
internal const val GP_DATABASE_VERSION = 6

@Database(
    entities = [
        AlbumEntity::class,
        AlbumContentEntity::class,
        TeleportLocationEntity::class,
        SavedPhraseEntity::class
    ],
    version = GP_DATABASE_VERSION,
    exportSchema = true
)
@TypeConverters(DateConverter::class)
abstract class GPDatabase : RoomDatabase() {
    abstract fun albumDao(): AlbumDao
    abstract fun teleportLocationDao(): TeleportLocationDao
    abstract fun savedPhraseDao(): SavedPhraseDao

    companion object {
        private const val DATABASE_NAME = "grindrplus.db"

        /** Adds the place of each photo in its album. Existing albums get it the next time they load. */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `AlbumContentEntity` ADD COLUMN `position` INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context): GPDatabase {
            setAsideIfNewer(context)
            return Room.databaseBuilder(context, GPDatabase::class.java, DATABASE_NAME)
                .addMigrations(MIGRATION_5_6)
                // Earlier builds already erased these old versions; there is no migration for them.
                .fallbackToDestructiveMigrationFrom(false, 1, 2, 3, 4)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        /** After going back to an older build: keep the newer build's database under another name. */
        private fun setAsideIfNewer(context: Context) {
            try {
                val file = context.getDatabasePath(DATABASE_NAME)
                if (!file.exists()) return
                val version = SQLiteDatabase.openDatabase(
                    file.path,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
                    // Android's own handler deletes a database it can't read.
                    DatabaseErrorHandler { }
                ).use { it.version }
                if (version <= GP_DATABASE_VERSION) return

                val kept = setAsideDatabase(file, version)
                Logger.w(
                    "The saved places, phrases and albums come from a newer GrindrPlus (version $version). " +
                        if (kept != null) "Kept as ${kept.name}, starting empty." else "Couldn't set them aside.",
                    LogSource.MODULE
                )
            } catch (t: Throwable) {
                Logger.w("Couldn't check the database version: ${t.message}", LogSource.MODULE)
            }
        }
    }
}
