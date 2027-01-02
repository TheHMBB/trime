/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.room.withTransaction
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.util.WeakHashSet
import com.osfans.trime.util.matchesAny
import com.osfans.trime.util.removeRegexSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.systemservices.clipboardManager
import timber.log.Timber
import java.io.File

object ClipboardHelper :
    ClipboardManager.OnPrimaryClipChangedListener,
    CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Default) {
    private val database: ClipDatabase get() = ClipDatabaseHolder.get()
    private val dao: ClipboardDao get() = database.clipboardDao()

    fun interface OnClipboardUpdateListener {
        fun onUpdate(entity: ClipboardEntity)
    }

    private val mutex = Mutex()

    var itemCount: Int = 0
        private set

    private suspend fun updateItemCount() {
        itemCount = dao.itemCount()
    }

    private val onUpdateListeners = WeakHashSet<OnClipboardUpdateListener>()

    fun addOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.add(listener)
    }

    fun removeOnUpdateListener(listener: OnClipboardUpdateListener) {
        onUpdateListeners.remove(listener)
    }

    private val clipPref = AppPrefs.defaultInstance().clipboard

    private val enabledPref = clipPref.clipboardListening

    @Keep
    private val enabledListener = PreferenceDelegate.OnChangeListener<Boolean> { _, value ->
        if (value) {
            clipboardManager.addPrimaryClipChangedListener(this)
        } else {
            clipboardManager.removePrimaryClipChangedListener(this)
        }
    }

    private val limitPref = clipPref.clipboardLimit

    @Keep
    private val limitListener = PreferenceDelegate.OnChangeListener<Int> { _, _ ->
        launch { removeOutdated() }
    }

    private val compareRules: Set<Regex> by lazy {
        val rules by clipPref.clipboardCompareRules
        rules
            .split('\n')
            .map { Regex(it.trim()) }
            .toSet()
    }

    private val outputRules: Set<Regex> by lazy {
        val rules by clipPref.clipboardOutputRules
        rules
            .split('\n')
            .map { Regex(it) }
            .toSet()
    }

    var lastEntity: ClipboardEntity? = null

    private fun updateLastEntity(entity: ClipboardEntity) {
        lastEntity = entity
        onUpdateListeners.forEach { it.onUpdate(entity) }
    }

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        ClipDatabaseHolder.init(context)
        clipboardManager.addPrimaryClipChangedListener(this)
        enabledListener.onChange(enabledPref.key, enabledPref.getValue())
        enabledPref.registerOnChangeListener(enabledListener)
        limitListener.onChange(limitPref.key, limitPref.getValue())
        limitPref.registerOnChangeListener(limitListener)
        screenshotListener.onChange(screenshotPref.key, screenshotPref.getValue())
        screenshotPref.registerOnChangeListener(screenshotListener)
        launch {
            updateItemCount()
            sweepOrphanImages()
        }
    }

    private fun imageDir() = File(appContext.filesDir, "clip_images")

    private fun imageFileName(entity: ClipboardEntity): String? = if (entity.type.startsWith("image/")) {
        Uri.parse(entity.text).lastPathSegment
    } else {
        null
    }

    private fun deleteImageFile(entity: ClipboardEntity) {
        imageFileName(entity)?.let { File(imageDir(), it).delete() }
    }

    /**
     * Image files whose history row is gone (pruned, deleted, or left by an
     * older build that never cleaned up) would otherwise accumulate forever.
     */
    private suspend fun sweepOrphanImages() {
        val dir = imageDir()
        val files = dir.listFiles() ?: return
        if (files.isEmpty()) return
        // Favorites keep their own copies in the same directory (and legacy
        // favorites point at the clipboard copy), so both tables count.
        val referenced = ClipImages.referencedFileNames(database)
        files.forEach { file ->
            if (file.name !in referenced) file.delete()
        }
    }

    suspend fun get(id: Int) = dao.get(id)

    suspend fun haveUnpinned() = dao.haveUnpinned()

    fun allEntities() = dao.all()

    fun searchEntities(query: String) = dao.search(likePattern(query))

    suspend fun pin(id: Int) = dao.updatePinned(id, true)

    suspend fun unpin(id: Int) = dao.updatePinned(id, false)

    suspend fun updateText(
        id: Int,
        text: String,
    ) {
        lastEntity?.let {
            if (id == it.id) updateLastEntity(it.copy(text = text))
        }
        dao.updateText(id, text)
    }

    suspend fun delete(id: Int) {
        val entity = dao.get(id)
        dao.delete(id)
        if (entity != null) {
            ClipImages.deleteUnreferenced(
                appContext,
                database,
                listOf(imageFileName(entity)),
            )
        }
        updateItemCount()
    }

    suspend fun allIds() = dao.allIds()

    /** Batch delete; pinned entries go too, the user picked them explicitly. */
    suspend fun delete(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        val names = dao.getAll(ids.toList()).map { imageFileName(it) }
        dao.delete(ids.toList())
        ClipImages.deleteUnreferenced(appContext, database, names)
        updateItemCount()
    }

    /** Deletes every entry, pinned included; favorites are a separate table. */
    suspend fun deleteAll() {
        val names = (dao.getAllUnpinned() + dao.getAllPinned()).map { imageFileName(it) }
        dao.deleteAll()
        ClipImages.deleteUnreferenced(appContext, database, names)
        updateItemCount()
    }

    private var lastClipTimestamp = -1L

    /**
     * 此方法设置监听剪贴板变化，如有新的剪贴内容，就启动选定的剪贴板管理器
     *
     * - [compareRules] 比较规则。每次通知剪贴板管理器，都会保存 ClipBoardCompare 处理过的 string。
     * 如果两次处理过的内容不变，则不通知。
     *
     * - [outputRules] 输出规则。如果剪贴板内容与规则匹配，则不通知剪贴板管理器。
     */
    override fun onPrimaryClipChanged() {
        val clip = clipboardManager.primaryClip ?: return
        val timestamp = clip.description.timestamp
        if (timestamp == lastClipTimestamp) return
        lastClipTimestamp = timestamp
        launch {
            mutex.withLock {
                var entity = ClipboardEntity.fromClipData(clip) ?: return@withLock
                if (entity.text.isBlank()) return@withLock
                if (entity.type.startsWith("image/")) {
                    entity = persistImage(entity) ?: return@withLock
                }
                if (entity.text.matchesAny(outputRules) ||
                    entity.text.removeRegexSet(compareRules).isEmpty()
                ) {
                    // The image was already copied into clip_images; a
                    // filtered-out entry must not leave an orphan file.
                    deleteImageFile(entity)
                    return@withLock
                }
                try {
                    dao.find(entity.text, entity.sensitive)?.let {
                        // Duplicate: the freshly copied file is not referenced
                        // by the existing row, delete it instead of orphaning.
                        if (it.text != entity.text) deleteImageFile(entity)
                        updateLastEntity(it.copy(timestamp = entity.timestamp))
                        dao.updateTimestamp(it.id, entity.timestamp)
                        return@withLock
                    }
                    val insertedEntity =
                        database.withTransaction {
                            val rowId = dao.insert(entity)
                            removeOutdated()
                            updateItemCount()
                            dao.get(rowId) ?: entity
                        }
                    updateLastEntity(insertedEntity)
                    updateItemCount()
                    // Sweep after the row exists so the just-copied file is
                    // referenced; same lock as the insert, no race.
                    if (entity.type.startsWith("image/")) sweepOrphanImages()
                } catch (exception: Exception) {
                    deleteImageFile(entity)
                    Timber.w("Failed to update clipboard database: $exception")
                    updateLastEntity(entity)
                }
            }
        }
    }

    /**
     * Copies a clipped image into app storage and rewrites the entity to
     * point at our FileProvider Uri, so history survives the source app
     * clearing its cache. Returns null when the image cannot be read.
     */
    private fun persistImage(entity: ClipboardEntity): ClipboardEntity? {
        return try {
            val source = Uri.parse(entity.text)
            val ext = entity.type.substringAfter('/').substringBefore(';').ifBlank { "png" }
            val dir = imageDir().apply { mkdirs() }
            val file = File(dir, "${entity.timestamp}.$ext")
            appContext.contentResolver.openInputStream(source)?.use { input ->
                file.outputStream().use { input.copyTo(it) }
            } ?: return null
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                file,
            )
            entity.copy(text = uri.toString())
        } catch (e: Exception) {
            Timber.w("Failed to persist clipboard image: $e")
            null
        }
    }

    private val screenshotPref = clipPref.screenshotToClipboard

    private var lastScreenshotId = -1L

    private val screenshotObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            launch { checkLatestScreenshot() }
        }
    }

    @Keep
    private val screenshotListener = PreferenceDelegate.OnChangeListener<Boolean> { _, value ->
        if (!::appContext.isInitialized) return@OnChangeListener
        val resolver = appContext.contentResolver
        resolver.unregisterContentObserver(screenshotObserver)
        if (value) {
            lastScreenshotId = queryLatestScreenshotId()
            resolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                true,
                screenshotObserver,
            )
        }
    }

    private fun hasMediaPermission(): Boolean = ContextCompat.checkSelfPermission(
        appContext,
        Manifest.permission.READ_MEDIA_IMAGES,
    ) == PackageManager.PERMISSION_GRANTED

    private fun queryLatestScreenshotId(): Long {
        if (!hasMediaPermission()) return -1L
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%Screenshots%")
        appContext.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        return -1L
    }

    /**
     * Re-checks clipboard and screenshots when the keyboard becomes visible.
     * While hidden, the process may be frozen by the system, so change
     * callbacks can be delayed until the IME is shown again.
     */
    fun checkNow() {
        onPrimaryClipChanged()
        launch { checkLatestScreenshot() }
    }

    /** Imports a newly taken screenshot into clipboard history, Gboard-style. */
    private suspend fun checkLatestScreenshot() {
        if (!screenshotPref.getValue() || !hasMediaPermission()) return
        val id = queryLatestScreenshotId()
        if (id <= 0 || id == lastScreenshotId) return
        lastScreenshotId = id
        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
        val mime = appContext.contentResolver.getType(uri) ?: "image/png"
        val entity = persistImage(
            ClipboardEntity(text = uri.toString(), type = "$mime;screenshot"),
        ) ?: return
        mutex.withLock {
            dao.find(entity.text, entity.sensitive)?.let {
                if (it.text != entity.text) deleteImageFile(entity)
                return@withLock
            }
            val inserted = database.withTransaction {
                val rowId = dao.insert(entity)
                removeOutdated()
                updateItemCount()
                dao.get(rowId) ?: entity
            }
            updateLastEntity(inserted)
            updateItemCount()
            sweepOrphanImages()
        }
    }

    private suspend fun removeOutdated() {
        val limit = limitPref.getValue()
        val unpinned = dao.getAllUnpinned()
        if (unpinned.size > limit) {
            val outdated =
                unpinned
                    .sortedBy { it.id }
                    .getOrNull(unpinned.size - limit)
            val cutoff = outdated?.timestamp ?: System.currentTimeMillis()
            val names = unpinned.filter { it.timestamp < cutoff }.map { imageFileName(it) }
            dao.deleteUnpinnedEarlierThan(cutoff)
            ClipImages.deleteUnreferenced(appContext, database, names)
        }
    }
}
