/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.content.ClipDescription
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

object FavoriteHelper : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private val database: ClipDatabase get() = ClipDatabaseHolder.get()
    private val dao: FavoriteDao get() = database.favoriteDao()

    private val mutex = Mutex()

    private var lastEntity: FavoriteEntity? = null

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        ClipDatabaseHolder.init(context)
    }

    suspend fun get(id: Int) = dao.get(id)

    fun allEntities() = dao.all()

    fun searchEntities(query: String) = dao.search(likePattern(query))

    suspend fun delete(id: Int) {
        val entity = dao.get(id)
        dao.delete(id)
        if (entity != null && entity.isImage) {
            ClipImages.deleteUnreferenced(
                appContext,
                database,
                listOf(ClipImages.fileName(entity.text)),
            )
        }
    }

    suspend fun allIds() = dao.allIds()

    suspend fun delete(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        val names = dao.getAll(ids.toList())
            .filter { it.isImage }
            .map { ClipImages.fileName(it.text) }
        dao.delete(ids.toList())
        ClipImages.deleteUnreferenced(appContext, database, names)
    }

    suspend fun deleteAll() {
        val names = dao.getAll()
            .filter { it.isImage }
            .map { ClipImages.fileName(it.text) }
        dao.deleteAll()
        ClipImages.deleteUnreferenced(appContext, database, names)
    }

    suspend fun updateText(
        id: Int,
        text: String,
    ) {
        lastEntity?.let {
            if (id == it.id) lastEntity = it.copy(text = text)
        }
        dao.updateText(id, text)
    }

    /**
     * Stores [text] as a favorite, keeping its [type]. An image favorite
     * gets its own copy of the file (see [ClipImages.copyForFavorite]) so
     * it survives the clipboard row being deleted or pruned; when the copy
     * fails nothing is stored and false is returned.
     *
     * Callers must never pass a sensitive clip here; hide the action
     * instead (see `ClipboardAdapter` and `SegmentsPage`).
     */
    fun addNewEntity(
        text: String,
        type: String = ClipDescription.MIMETYPE_TEXT_PLAIN,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        launch {
            val ok = mutex.withLock { addNewEntityLocked(text, type) }
            onResult?.invoke(ok)
        }
    }

    private suspend fun addNewEntityLocked(
        text: String,
        type: String,
    ): Boolean {
        if (text.isBlank()) return false
        val timestamp = System.currentTimeMillis()
        // Screenshot clips carry a ";screenshot" marker in the type; a
        // favorite is just an image.
        val cleanType = type.substringBefore(';')
        val storedText = if (cleanType.startsWith("image/")) {
            ClipImages.copyForFavorite(appContext, text, cleanType) ?: return false
        } else {
            text
        }
        return try {
            dao.find(storedText, cleanType)?.let {
                lastEntity = it.copy(timestamp = timestamp)
                dao.updateTimestamp(it.id, timestamp)
                return true
            }
            // A legacy favorite still points at the clipboard copy; upgrade
            // it to the favorite's own copy instead of duplicating the row.
            if (storedText != text) {
                dao.find(text, cleanType)?.let {
                    dao.updateText(it.id, storedText)
                    dao.updateTimestamp(it.id, timestamp)
                    lastEntity = it.copy(text = storedText, timestamp = timestamp)
                    return true
                }
            }
            val entity = FavoriteEntity(text = storedText, type = cleanType)
            val rowId = dao.insert(entity)
            lastEntity = dao.get(rowId) ?: entity
            true
        } catch (e: Exception) {
            Timber.w("Failed to update favorite database: $e")
            // The copied file has no row pointing at it; do not orphan it.
            if (cleanType.startsWith("image/")) {
                ClipImages.deleteUnreferenced(
                    appContext,
                    database,
                    listOf(ClipImages.fileName(storedText)),
                )
            }
            false
        }
    }
}
