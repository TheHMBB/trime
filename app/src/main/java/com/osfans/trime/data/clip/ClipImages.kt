/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import timber.log.Timber
import java.io.File

/**
 * The image files behind clipboard and favorite rows, all under
 * `files/clip_images/`. A favorited image gets its own copy (`fav_` prefix)
 * so clearing clipboard history can never break the favorite; legacy
 * favorites still point at the clipboard copy, so a file is only deleted
 * once neither table references it.
 */
internal object ClipImages {
    fun dir(context: Context) = File(context.filesDir, "clip_images")

    /** File name of a clip_images Uri text, or null for anything else. */
    fun fileName(text: String): String? {
        val name = Uri.parse(text).lastPathSegment ?: return null
        return name.takeIf { text.contains("/clip_images/") && it.isNotBlank() }
    }

    private fun clipboardFileName(entity: ClipboardEntity): String? = if (entity.type.startsWith("image/")) fileName(entity.text) else null

    private fun favoriteFileName(entity: FavoriteEntity): String? = if (entity.isImage) fileName(entity.text) else null

    suspend fun referencedFileNames(database: ClipDatabase): Set<String> {
        val clipboard = database.clipboardDao()
        val fromClipboard = (clipboard.getAllUnpinned() + clipboard.getAllPinned())
            .mapNotNull { clipboardFileName(it) }
        val fromFavorites = database.favoriteDao().getAll()
            .mapNotNull { favoriteFileName(it) }
        return (fromClipboard + fromFavorites).toSet()
    }

    /**
     * Deletes [names] that no remaining row references. Call after the rows
     * themselves are gone, so the check sees the post-delete state.
     */
    suspend fun deleteUnreferenced(
        context: Context,
        database: ClipDatabase,
        names: Collection<String?>,
    ) {
        val candidates = names.filterNotNull().toSet()
        if (candidates.isEmpty()) return
        val referenced = referencedFileNames(database)
        candidates.forEach { name ->
            if (name !in referenced) File(dir(context), name).delete()
        }
    }

    /**
     * Copies a clipped image to the favorite's own file and returns its
     * FileProvider Uri text, or null when the image cannot be read. The
     * destination name derives from the source name, so favoriting the
     * same clipboard image twice lands on the same row instead of piling
     * up copies.
     */
    fun copyForFavorite(
        context: Context,
        sourceText: String,
        mimeType: String,
    ): String? {
        val sourceName = fileName(sourceText)
        val ext = mimeType.substringAfter('/').substringBefore(';').ifBlank { "png" }
        val destName = when {
            sourceName == null -> "fav_${System.currentTimeMillis()}.$ext"
            sourceName.startsWith("fav_") -> sourceName
            else -> "fav_$sourceName"
        }
        val dest = File(dir(context).apply { mkdirs() }, destName)
        val existedBefore = dest.exists()
        return try {
            val sourceFile = sourceName?.let { File(dir(context), it) }
            if (sourceFile != null && sourceFile.exists()) {
                if (sourceFile.absolutePath != dest.absolutePath) {
                    sourceFile.inputStream().use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    }
                }
            } else {
                context.contentResolver.openInputStream(Uri.parse(sourceText))?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: return null
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                dest,
            ).toString()
        } catch (e: Exception) {
            Timber.w("Failed to copy image for favorite: $e")
            if (!existedBefore) dest.delete()
            null
        }
    }
}
