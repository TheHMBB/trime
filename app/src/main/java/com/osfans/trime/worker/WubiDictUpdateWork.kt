/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.prefs.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Periodically updates the Wubi phrase supplement dictionary
 * (wubi86_frost.dict.yaml) from the TheHMBB/Wubi-Dictionary GitHub repository.
 *
 * Opt-in via AppPrefs.Profile.wubiDictAutoUpdate (default off). When the remote
 * file changed, the new dictionary is downloaded, validated, backed up and
 * replaced, then Rime is redeployed. Any failure keeps the old dictionary.
 * This is the only network access in the app, and it only talks to GitHub.
 */
class WubiDictUpdateWork(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        if (!enable && !inputData.getBoolean(KEY_MANUAL, false)) return Result.failure()
        if (!UserDataManager.isStorageAvailable()) {
            Timber.w("Wubi dictionary update skipped: storage not available")
            return Result.retry()
        }
        return try {
            update()
            lastStatus = true
            lastTime = System.currentTimeMillis()
            Result.success()
        } catch (e: Exception) {
            Timber.e(e, "Wubi dictionary update failed")
            lastStatus = false
            lastTime = System.currentTimeMillis()
            Result.retry()
        }
    }

    private suspend fun update() {
        val userDir = UserDataManager.userDataDir
        val dictFile = File(userDir, DICT_NAME)
        val mainDict = File(userDir, "wubi86.dict.yaml")
        // Only update when the supplement is installed and imported.
        if (!dictFile.exists() || !mainDict.exists()) return
        val imported = withContext(Dispatchers.IO) {
            mainDict.bufferedReader().useLines { lines ->
                lines.take(40).any { it.contains("wubi86_frost") }
            }
        }
        if (!imported) return

        val remoteSha = fetchRemoteSha()
        if (remoteSha == lastSha) {
            Timber.i("Wubi dictionary already up to date ($remoteSha)")
            return
        }

        val bytes = download(RAW_URL)
        val text = bytes.toString(Charsets.UTF_8)
        val entries = text.count { it == '\t' } / 2
        require(text.contains("name: wubi86_frost") && entries >= MIN_ENTRIES) {
            "Downloaded dictionary failed validation (entries=$entries)"
        }

        withContext(Dispatchers.IO) {
            val backup = File(userDir, "$DICT_NAME.bak")
            dictFile.copyTo(backup, overwrite = true)
            val tmp = File(userDir, "$DICT_NAME.tmp")
            tmp.writeBytes(bytes)
            check(tmp.renameTo(dictFile)) { "Failed to replace dictionary file" }
        }
        lastSha = remoteSha
        Timber.i("Wubi dictionary updated to $remoteSha ($entries entries), redeploying")

        val rime = RimeDaemon.connect(javaClass.name)
        try {
            rime.runOnReady { deploy() }
        } finally {
            RimeDaemon.disconnect(javaClass.name)
        }
    }

    private suspend fun fetchRemoteSha(): String {
        val json = download(API_URL).toString(Charsets.UTF_8)
        val match = Regex(""""sha"\s*:\s*"([0-9a-f]{40})"""").find(json)
            ?: error("No sha in GitHub API response")
        return match.groupValues[1]
    }

    private suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", "Trime-WubiDictUpdater")
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "HTTP ${connection.responseCode} from $url"
            }
            connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val PERIODIC_WUBI_DICT_UPDATE_KEY = "periodic_wubi_dict_update"
        private const val KEY_MANUAL = "manual"
        private const val DICT_NAME = "wubi86_frost.dict.yaml"
        private const val MIN_ENTRIES = 20_000
        private const val API_URL =
            "https://api.github.com/repos/TheHMBB/Wubi-Dictionary/contents/wubi86_frost.dict.yaml"
        private const val RAW_URL =
            "https://raw.githubusercontent.com/TheHMBB/Wubi-Dictionary/main/wubi86_frost.dict.yaml"

        private val prefs = AppPrefs.defaultInstance().profile
        private val enable by prefs.wubiDictAutoUpdate
        private var lastSha by prefs.lastWubiDictSha
        private var lastStatus by prefs.lastWubiDictUpdateStatus
        private var lastTime by prefs.lastWubiDictUpdateTime

        /** Enqueue a one-off check, e.g. from the settings screen. */
        fun runOnce(context: Context) {
            val constraints = Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = OneTimeWorkRequestBuilder<WubiDictUpdateWork>()
                .setConstraints(constraints)
                .setInputData(
                    androidx.work.workDataOf(KEY_MANUAL to true),
                )
                .build()
            WorkManager.getInstance(context).enqueue(workRequest)
            Timber.i("WubiDictUpdateWork one-off check enqueued!")
        }

        fun start(context: Context) {
            val instance = WorkManager.getInstance(context)
            if (!enable) {
                instance.cancelUniqueWork(PERIODIC_WUBI_DICT_UPDATE_KEY)
                Timber.i("WubiDictUpdateWork canceled!")
                return
            }
            val constraints = Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val workRequest = PeriodicWorkRequestBuilder<WubiDictUpdateWork>(
                3,
                TimeUnit.DAYS,
                12,
                TimeUnit.HOURS,
            ).setConstraints(constraints)
                .build()
            instance.enqueueUniquePeriodicWork(
                PERIODIC_WUBI_DICT_UPDATE_KEY,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest,
            )
            Timber.i("WubiDictUpdateWork scheduled!")
        }
    }
}
