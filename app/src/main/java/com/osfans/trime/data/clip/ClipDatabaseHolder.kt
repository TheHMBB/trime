/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Owns the single [ClipDatabase] instance. Both clipboard and favorites share it,
 * which also gives the legacy migration one place to run.
 */
internal object ClipDatabaseHolder {
    private const val DATABASE_NAME = "clip.db"

    /**
     * Favorites gain a type column so a favorited image stays an image
     * instead of degrading to its FileProvider Uri text. Rows already
     * stored that way are recognized by their Uri shape and retyped.
     */
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE ${FavoriteEntity.TABLE_NAME} " +
                    "ADD COLUMN type TEXT NOT NULL DEFAULT 'text/plain'",
            )
            val imageTypes = mapOf(
                "jpg" to "image/jpeg",
                "jpeg" to "image/jpeg",
                "png" to "image/png",
                "gif" to "image/gif",
                "webp" to "image/webp",
                "bmp" to "image/bmp",
                "heic" to "image/heic",
                "heif" to "image/heif",
                "avif" to "image/avif",
            )
            imageTypes.forEach { (ext, mime) ->
                db.execSQL(
                    "UPDATE ${FavoriteEntity.TABLE_NAME} SET type = ? " +
                        "WHERE text GLOB 'content://*.fileprovider/files_path/clip_images/*.' || ?",
                    arrayOf(mime, ext),
                )
            }
        }
    }

    @Volatile
    private var instance: ClipDatabase? = null

    fun init(context: Context) {
        if (instance != null) return
        synchronized(this) {
            if (instance != null) return
            val database =
                Room
                    .databaseBuilder(context, ClipDatabase::class.java, DATABASE_NAME)
                    .addMigrations(MIGRATION_1_2)
                    .build()
            // Old databases only exist during the first launch after the upgrade;
            // afterwards they are renamed and this becomes a cheap pair of file checks.
            runBlocking(Dispatchers.IO) {
                LegacyClipMigrator.migrate(context, database)
            }
            instance = database
        }
    }

    fun get(): ClipDatabase = instance ?: error("ClipDatabase has not been initialized yet")
}
