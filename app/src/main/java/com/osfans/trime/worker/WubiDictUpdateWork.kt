/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.osfans.trime.R
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.prefs.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Periodically updates Rime dictionary files over HTTPS, then redeploys.
 *
 * Two sources share the same download/validate/replace/deploy pipeline:
 *  - the preset Wubi phrase supplement (wubi86_frost.dict.yaml) from the
 *    TheHMBB/Wubi-Dictionary GitHub repository, opt-in via
 *    AppPrefs.Profile.wubiDictAutoUpdate (default off);
 *  - one user-supplied dictionary URL (AppPrefs.Profile.customDictUrl),
 *    for users of other input methods. Only https URLs ending in
 *    .dict.yaml are accepted, and the file is written under that name in
 *    the user data directory, so a URL can never overwrite config files.
 *
 * Change detection is by content hash. Any failure keeps the old file.
 * Manual runs (settings button) toast the outcome; periodic runs are silent.
 * This is the only network access in the app.
 */
class WubiDictUpdateWork(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val manual: Boolean
        get() = inputData.getBoolean(KEY_MANUAL, false)

    private fun toast(resId: Int) {
        if (!manual) return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, resId, Toast.LENGTH_LONG).show()
        }
    }

    override suspend fun doWork(): Result {
        val prefs = AppPrefs.defaultInstance().profile
        val enabled = prefs.wubiDictAutoUpdate.getValue()
        val customUrl = prefs.customDictUrl.getValue().trim()
        if (!enabled) return Result.failure()
        if (!UserDataManager.isStorageAvailable()) {
            Timber.w("Dictionary update skipped: storage not available")
            return Result.retry()
        }
        return try {
            val outcomes = mutableListOf<Outcome>()
            if (customUrl.isNotEmpty()) {
                outcomes += updateCustom(customUrl)
            } else {
                outcomes += updateWubiPreset()
            }
            if (Outcome.UPDATED in outcomes) deploy()
            toast(
                when {
                    Outcome.UPDATED in outcomes -> R.string.wubi_dict_updated

                    outcomes.all { it == Outcome.NOT_INSTALLED } ->
                        R.string.wubi_dict_not_installed

                    else -> R.string.wubi_dict_up_to_date
                },
            )
            prefs.lastWubiDictUpdateStatus.setValue(true)
            prefs.lastWubiDictUpdateTime.setValue(System.currentTimeMillis())
            Result.success()
        } catch (e: Exception) {
            Timber.e(e, "Dictionary update failed")
            toast(R.string.wubi_dict_update_failed)
            prefs.lastWubiDictUpdateStatus.setValue(false)
            prefs.lastWubiDictUpdateTime.setValue(System.currentTimeMillis())
            Result.retry()
        }
    }

    private enum class Outcome { UP_TO_DATE, UPDATED, NOT_INSTALLED }

    /** Preset: Wubi phrase supplement, only when installed and imported. */
    private suspend fun updateWubiPreset(): Outcome {
        val userDir = UserDataManager.userDataDir
        val dictFile = File(userDir, WUBI_DICT_NAME)
        val mainDict = File(userDir, "wubi86.dict.yaml")
        if (!dictFile.exists() || !mainDict.exists()) return Outcome.NOT_INSTALLED
        val imported = withContext(Dispatchers.IO) {
            mainDict.bufferedReader().useLines { lines ->
                lines.take(40).any { it.contains("wubi86_frost") }
            }
        }
        if (!imported) return Outcome.NOT_INSTALLED
        val prefs = AppPrefs.defaultInstance().profile
        return downloadAndReplace(
            url = WUBI_RAW_URL,
            target = dictFile,
            lastHash = prefs.lastWubiDictSha.getValue(),
            saveHash = { prefs.lastWubiDictSha.setValue(it) },
            validate = { text ->
                text.contains("name: wubi86_frost") &&
                    text.count { it == '\t' } / 2 >= MIN_WUBI_ENTRIES
            },
        )
    }

    /** User-supplied dictionary URL, https + .dict.yaml only. */
    private suspend fun updateCustom(url: String): Outcome {
        val fileName = url.substringBefore('?').substringAfterLast('/')
        require(url.startsWith("https://") && fileName.endsWith(".dict.yaml")) {
            "Custom dictionary URL must be https and end with .dict.yaml"
        }
        require(!fileName.startsWith(".")) { "Invalid dictionary file name: $fileName" }
        val prefs = AppPrefs.defaultInstance().profile
        return downloadAndReplace(
            url = url,
            target = File(UserDataManager.userDataDir, fileName),
            lastHash = prefs.lastCustomDictHash.getValue(),
            saveHash = { prefs.lastCustomDictHash.setValue(it) },
            validate = { text ->
                // A Rime dictionary has a YAML header with name: and a
                // ... terminator before the entries.
                val header = text.substringBefore("\n...", "")
                header.lineSequence().any { it.trimStart().startsWith("name:") }
            },
        )
    }

    private suspend fun downloadAndReplace(
        url: String,
        target: File,
        lastHash: String,
        saveHash: (String) -> Unit,
        validate: (String) -> Boolean,
    ): Outcome {
        val bytes = download(url)
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        if (hash == lastHash) {
            Timber.i("${target.name} already up to date")
            return Outcome.UP_TO_DATE
        }
        val text = bytes.toString(Charsets.UTF_8)
        require(validate(text)) { "Downloaded ${target.name} failed validation" }
        withContext(Dispatchers.IO) {
            if (target.exists()) {
                target.copyTo(File(target.parentFile, "${target.name}.bak"), overwrite = true)
            }
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            check(tmp.renameTo(target)) { "Failed to replace ${target.name}" }
        }
        saveHash(hash)
        Timber.i("${target.name} updated ($hash)")
        return Outcome.UPDATED
    }

    private suspend fun deploy() {
        val rime = RimeDaemon.connect(javaClass.name)
        try {
            rime.runOnReady { deploy() }
        } finally {
            RimeDaemon.disconnect(javaClass.name)
        }
    }

    private suspend fun download(url: String): ByteArray = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", "Trime-DictUpdater")
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "HTTP ${connection.responseCode} from $url"
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            require(bytes.size <= MAX_DICT_BYTES) {
                "Dictionary too large: ${bytes.size} bytes"
            }
            bytes
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val PERIODIC_KEY = "periodic_wubi_dict_update"
        private const val KEY_MANUAL = "manual"
        private const val WUBI_DICT_NAME = "wubi86_frost.dict.yaml"
        private const val WUBI_RAW_URL =
            "https://raw.githubusercontent.com/TheHMBB/Wubi-Dictionary/main/wubi86_frost.dict.yaml"
        private const val MIN_WUBI_ENTRIES = 20_000
        private const val MAX_DICT_BYTES = 20 * 1024 * 1024

        /** Enqueue a one-off check, e.g. from the settings screen. */
        fun runOnce(context: Context) {
            val constraints = Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = OneTimeWorkRequestBuilder<WubiDictUpdateWork>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_MANUAL to true))
                .build()
            WorkManager.getInstance(context).enqueue(workRequest)
            Timber.i("WubiDictUpdateWork one-off check enqueued!")
        }

        /** (Re)schedule periodic checks from current preferences. */
        fun start(context: Context) {
            val prefs = AppPrefs.defaultInstance().profile
            val enabled = prefs.wubiDictAutoUpdate.getValue()
            if (!enabled) {
                WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_KEY)
                Timber.i("WubiDictUpdateWork cancelled!")
                return
            }
            val days = (prefs.dictUpdateIntervalDays.getValue().toIntOrNull() ?: 3).coerceAtLeast(1).toLong()
            val constraints = Constraints
                .Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val workRequest = PeriodicWorkRequestBuilder<WubiDictUpdateWork>(
                days,
                TimeUnit.DAYS,
                12,
                TimeUnit.HOURS,
            )
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_KEY,
                ExistingPeriodicWorkPolicy.UPDATE,
                workRequest,
            )
            Timber.i("WubiDictUpdateWork started (every $days days)!")
        }
    }
}
