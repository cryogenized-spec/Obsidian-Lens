package com.obsidianlens.core.mediaindex.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MediaIndexEntity::class,
        SyncCursorEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class MediaIndexDatabase : RoomDatabase() {

    abstract fun mediaIndexDao(): MediaIndexDao

    companion object {
        private const val DATABASE_NAME = "obsidian_media_index.db"

        @Volatile
        private var INSTANCE: MediaIndexDatabase? = null

        fun ftsCallback(): Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                MediaFtsIndex.ensureCreated(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                MediaFtsIndex.ensureCreated(db)
            }
        }

        fun getInstance(context: Context): MediaIndexDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MediaIndexDatabase::class.java,
                    DATABASE_NAME,
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .addCallback(ftsCallback())
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
