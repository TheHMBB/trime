/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.content.ClipDescription
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = FavoriteEntity.TABLE_NAME)
data class FavoriteEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val text: String,
    @ColumnInfo(defaultValue = "-1")
    val timestamp: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = ClipDescription.MIMETYPE_TEXT_PLAIN)
    val type: String = ClipDescription.MIMETYPE_TEXT_PLAIN,
) {
    companion object {
        const val TABLE_NAME = "favorite"

        /**
         * Favorites saved before the type column existed stored a clipped
         * image as its bare FileProvider Uri text, so the favorites page
         * showed (and pasted) the address instead of the image. Recognize
         * that exact shape so those rows work as images again.
         */
        fun legacyImageType(text: String): String? {
            val match = LEGACY_IMAGE_URI.matchEntire(text) ?: return null
            return when (match.groupValues[1].lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "bmp" -> "image/bmp"
                "heic" -> "image/heic"
                "heif" -> "image/heif"
                "avif" -> "image/avif"
                else -> null
            }
        }

        private val LEGACY_IMAGE_URI =
            Regex("""content://[^/]+\.fileprovider/files_path/clip_images/[^/]+\.([A-Za-z0-9]+)""")
    }
}

/** The stored type, with legacy image rows (see [FavoriteEntity.legacyImageType]) recovered. */
val FavoriteEntity.effectiveType: String
    get() = if (type.startsWith("image/")) {
        type
    } else {
        FavoriteEntity.legacyImageType(text) ?: type
    }

val FavoriteEntity.isImage: Boolean
    get() = effectiveType.startsWith("image/")
