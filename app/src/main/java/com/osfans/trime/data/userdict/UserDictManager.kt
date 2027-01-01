/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.userdict

import androidx.annotation.Keep
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.util.appContext
import com.osfans.trime.util.safeChildFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object UserDictManager {
    /** The userdb directory for [dictName], or null if it would escape [userDataDir]. */
    internal fun userDbDir(userDataDir: File, dictName: String): File? {
        if (dictName.isBlank() || dictName.startsWith("/") || dictName.contains('\\')) return null
        val root = userDataDir.canonicalFile
        val dir = File(root, "$dictName.userdb").canonicalFile
        return dir.takeIf { it.path.startsWith(root.path + File.separator) }
    }

    /**
     * Clear the learning records of every user dictionary: back up a snapshot
     * of each one first, then delete its userdb while the engine is stopped
     * and restart the engine. Deletions are synced to the external tree (when
     * enabled) so old records are not imported back on the next sync.
     *
     * @return the number of user dictionaries cleared
     */
    suspend fun clearLearningRecords(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val userDataDir = UserDataManager.userDataDir
            val targets = getUserDictList()
                .mapNotNull { name -> userDbDir(userDataDir, name)?.let { name to it } }
                .filter { (_, dir) -> dir.exists() }
            if (targets.isEmpty()) return@runCatching 0
            // librime's own backup cannot be used here: it fails while the
            // engine holds the userdb lock and crashes once the engine has
            // exited. Copy the userdb directories instead, while stopped.
            // Abort before deleting anything if a backup copy fails.
            val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
            val backupDir = File(userDataDir, "sync/clear-backup-$stamp")
            RimeDaemon.stopRime()
            try {
                targets.forEach { (name, dir) ->
                    val dest = File(backupDir, "$name.userdb")
                    check(dir.copyRecursively(dest)) { "Failed to back up user dictionary '$name'" }
                }
                targets.forEach { (name, dir) ->
                    check(dir.deleteRecursively()) { "Failed to delete user dictionary '$name'" }
                }
                if (!UserDataManager.sync()) {
                    Timber.w("External sync failed after clearing learning records")
                }
            } finally {
                RimeDaemon.restartRime()
            }
            targets.size
        }.onFailure { Timber.e(it, "Failed to clear learning records") }
    }

    fun restoreUserDict(stream: InputStream, snapshotFile: String): Result<Unit> {
        val tempFile =
            try {
                cacheFile(snapshotFile, "snapshot file name")
            } catch (e: Exception) {
                return Result.failure(e)
            }
        try {
            tempFile.outputStream().use {
                stream.copyTo(it)
            }
            val success = restoreUserDictNative(tempFile.absolutePath)
            return if (success) {
                Result.success(Unit)
            } else {
                Result.failure(Exception("Failed to restore"))
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    fun importUserDict(stream: InputStream, dictName: String, textFile: String): Result<Int> {
        val tempFile =
            try {
                cacheFile(textFile, "import file name")
            } catch (e: Exception) {
                return Result.failure(e)
            }
        try {
            tempFile.outputStream().use {
                stream.copyTo(it)
            }
            val count = importUserDictNative(dictName, tempFile.absolutePath)
            return if (count >= 0) {
                Result.success(count)
            } else {
                Result.failure(
                    Exception("Failed to import from '$textFile' to '$dictName'"),
                )
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    fun exportUserDict(dest: OutputStream, dictName: String, textFile: String): Result<Int> {
        val tempFile =
            try {
                cacheFile(textFile, "export file name")
            } catch (e: Exception) {
                return Result.failure(e)
            }
        try {
            val count = exportUserDictNative(dictName, tempFile.absolutePath)
            if (count >= 0 && tempFile.exists()) {
                tempFile.inputStream().use {
                    it.copyTo(dest)
                }
                return Result.success(count)
            } else {
                return Result.failure(
                    Exception("Failed to export '$dictName' to '$textFile'"),
                )
            }
        } catch (e: Exception) {
            return Result.failure(e)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    /**
     * Back up [dictName] to a snapshot in the sync folder.
     *
     * librime's backup fails while an input session holds the userdb lock,
     * and crashes if called after the engine has exited, so on failure the
     * engine is restarted (releasing the lock, with no session active yet)
     * and the backup is retried once it is ready again.
     */
    suspend fun backupUserDictReliably(dictName: String): Boolean = withContext(Dispatchers.IO) {
        // Snapshots go under sync/<installation_id>/, but librime does not
        // create the sync directory itself.
        File(UserDataManager.userDataDir, "sync").mkdirs()
        if (backupUserDict(dictName)) return@withContext true
        Timber.w("Backup of '$dictName' failed, restarting engine and retrying")
        val connection = RimeDaemon.connect("userdict-backup")
        try {
            RimeDaemon.restartRime()
            connection.runOnReady { }
            backupUserDict(dictName)
        } finally {
            RimeDaemon.disconnect("userdict-backup")
        }
    }

    private fun cacheFile(fileName: String, what: String): File = safeChildFile(appContext.cacheDir, fileName, what)

    @JvmStatic
    fun getUserDictList(): Array<String> = getUserDictListNative()

    @JvmStatic
    fun backupUserDict(dictName: String): Boolean = backupUserDictNative(dictName)

    @Keep
    @JvmStatic
    private external fun getUserDictListNative(): Array<String>

    @Keep
    @JvmStatic
    private external fun backupUserDictNative(dictName: String): Boolean

    @Keep
    @JvmStatic
    private external fun restoreUserDictNative(snapshotFile: String): Boolean

    @Keep
    @JvmStatic
    private external fun exportUserDictNative(dictName: String, textFile: String): Int

    @Keep
    @JvmStatic
    private external fun importUserDictNative(dictName: String, textFile: String): Int
}
