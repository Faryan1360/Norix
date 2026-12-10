package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        VpnConfigEntity::class,
        SubscriptionSourceEntity::class,
        TelegramProxyEntity::class,
        ProxySourceEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class SeparDatabase : RoomDatabase() {
    abstract fun vpnDao(): VpnDao

    companion object {
        @Volatile
        private var INSTANCE: SeparDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `telegram_proxies` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `server` TEXT NOT NULL,
                        `port` INTEGER NOT NULL,
                        `secret` TEXT NOT NULL,
                        `username` TEXT NOT NULL,
                        `password` TEXT NOT NULL,
                        `proxyType` TEXT NOT NULL,
                        `securityLabel` TEXT NOT NULL,
                        `shareUrl` TEXT NOT NULL,
                        `tgDeepLink` TEXT NOT NULL,
                        `sourceName` TEXT NOT NULL,
                        `latencyMs` INTEGER,
                        `addedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `proxy_sources` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `isEnabled` INTEGER NOT NULL,
                        `lastUpdatedAt` INTEGER,
                        `proxyCount` INTEGER NOT NULL,
                        `lastError` TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): SeparDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SeparDatabase::class.java,
                    "separ_net.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
