package com.carlauncher.dtc.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DtcEntity::class],
    version = 1,
    exportSchema = false
)
abstract class DtcDatabase : RoomDatabase() {

    abstract fun dtcDao(): DtcDao

    companion object {
        private const val DB_NAME = "apexdrive_dtc_offline.db"
        private const val PREPACKAGED_ASSET_PATH = "databases/dtc_catalog_v1.db"

        fun build(context: Context): DtcDatabase {
            val builder = Room.databaseBuilder(
                context.applicationContext,
                DtcDatabase::class.java,
                DB_NAME
            )
            val hasPrepackagedDb = try {
                context.assets.list("databases")?.contains("dtc_catalog_v1.db") == true
            } catch (_: Throwable) {
                false
            }
            if (hasPrepackagedDb) {
                builder.createFromAsset(PREPACKAGED_ASSET_PATH)
            }
            return builder.fallbackToDestructiveMigration().build()
        }
    }
}
