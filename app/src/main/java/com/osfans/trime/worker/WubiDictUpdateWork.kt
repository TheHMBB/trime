/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Periodically updates Rime dictionary files over HTTPS, then redeploys.
 *
 * Two sources share the same download/validate/replace/deploy pipeline:
 *  - the preset dictionaries from the TheHMBB/Wubi-Dictionary GitHub
 *    repository (Wubi phrase supplement plus the bundled pinyin
 *    dictionary data), opt-in via AppPrefs.Profile.wubiDictAutoUpdate
 *    (default off). The repository publishes a signed manifest.json
 *    listing SHA-256 hashes; only files whose hash differs locally are
 *    downloaded, each checked against the manifest, and the whole set
 *    is replaced atomically (any failure keeps every old file).
 *    Only dictionary data is ever mirrored there, never schemas or
 *    Lua scripts, so unattended updates cannot pull executable or
 *    config content;
 *  - one user-supplied dictionary URL (AppPrefs.Profile.customDictUrl),
 *    for users of other input methods. Only https URLs whose file name
 *    matches [FILE_NAME_REGEX] are accepted, and the file is written
 *    under that name in the user data directory, so a URL can never
 *    overwrite config files, schemas or Lua scripts.
 *
 * Downloaded content is treated as untrusted: redirects are followed
 * manually with every hop re-checked (https, public host only), the
 * body is streamed with a hard size cap enforced while reading, and
 * the dictionary must pass strict format validation (UTF-8, header
 * name matching the file name, well-formed entries) before it
 * replaces the old file. The preset manifest must additionally carry
 * a valid ECDSA signature (see [verifyManifestSignature]), so a
 * compromised repository cannot publish a well-formed but poisoned
 * dictionary.
 * Custom URLs skip signature checks entirely: third-party dictionaries
 * are covered by format validation only, and their own signatures
 * would not verify against the maintainer key anyway.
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

    private fun toast(text: String) {
        if (!manual) return
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * One toast, one line per source, so a failure on one side
     * never reads as a failure of the other: a user whose network
     * cannot reach GitHub sees the preset fail and their own
     * address succeed, not a vague "some dictionaries failed".
     */
    private fun summaryText(summary: RunSummary): String {
        if (allUpToDate(summary)) {
            return applicationContext.getString(R.string.wubi_dict_up_to_date)
        }
        val lines = mutableListOf<String>()
        if (summary.preset != null) {
            lines += applicationContext.getString(
                R.string.wubi_dict_preset_line,
                presetOutcomeText(summary),
            )
        }
        summary.custom?.let { counts ->
            lines += applicationContext.getString(
                R.string.wubi_dict_custom_line,
                customOutcomeText(counts, summary.deployFailed),
            )
        }
        if (summary.deployFailed) {
            lines += applicationContext.getString(R.string.wubi_dict_deploy_failed)
        }
        return lines.joinToString("\n")
    }

    private fun presetOutcomeText(summary: RunSummary): String = applicationContext.getString(
        when (summary.preset) {
            null -> R.string.wubi_dict_outcome_up_to_date

            Outcome.UPDATED ->
                if (summary.deployFailed) {
                    R.string.wubi_dict_outcome_downloaded
                } else {
                    R.string.wubi_dict_outcome_updated
                }

            Outcome.UP_TO_DATE -> R.string.wubi_dict_outcome_up_to_date

            Outcome.NOT_INSTALLED -> R.string.wubi_dict_not_installed

            Outcome.FAILED -> R.string.wubi_dict_outcome_failed
        },
    )

    private fun customOutcomeText(
        counts: CustomOutcomeCounts,
        deployFailed: Boolean,
    ): String {
        val parts = mutableListOf<String>()
        if (counts.updated > 0) {
            parts += if (counts.total == 1) {
                applicationContext.getString(
                    if (deployFailed) {
                        R.string.wubi_dict_outcome_downloaded
                    } else {
                        R.string.wubi_dict_outcome_updated
                    },
                )
            } else {
                applicationContext.getString(
                    if (deployFailed) {
                        R.string.wubi_dict_custom_downloaded_count
                    } else {
                        R.string.wubi_dict_custom_updated_count
                    },
                    counts.updated,
                )
            }
        }
        if (counts.upToDate > 0) {
            parts += if (counts.total == 1) {
                applicationContext.getString(R.string.wubi_dict_outcome_up_to_date)
            } else {
                applicationContext.getString(
                    R.string.wubi_dict_custom_up_to_date_count,
                    counts.upToDate,
                )
            }
        }
        if (counts.failed > 0) {
            parts += if (counts.total == 1) {
                applicationContext.getString(R.string.wubi_dict_outcome_failed)
            } else {
                applicationContext.getString(
                    R.string.wubi_dict_custom_failed_count,
                    counts.failed,
                )
            }
        }
        if (counts.deferred > 0) {
            parts += applicationContext.getString(
                R.string.wubi_dict_custom_deferred_count,
                counts.deferred,
            )
        }
        return parts.joinToString(applicationContext.getString(R.string.wubi_dict_part_separator))
    }

    override suspend fun doWork(): Result = workMutex.withLock { doWorkLocked() }

    private suspend fun doWorkLocked(): Result {
        val prefs = AppPrefs.defaultInstance().profile
        val enabled = prefs.wubiDictAutoUpdate.getValue()
        if (!enabled) return Result.failure()
        return try {
            if (!UserDataManager.isStorageAvailable()) {
                throw IllegalStateException("Storage not available")
            }
            // Trash retention is enforced here too, not only when
            // the dictionary manager happens to be opened.
            runCatching { DictImportHelper.cleanupOldTrash() }
            // WorkManager stops background work after ten minutes.
            // Downloads get a four-minute budget, leaving room for
            // the deploy; custom rows that do not fit are deferred
            // to the next run instead of being cut off mid-file.
            // The preset runs first but, when custom rows are
            // enabled, may only spend half the budget: a preset
            // source that is unreachable or crawling (for example
            // GitHub on a network that cannot reach it) must not
            // starve the user's own addresses, which may be the
            // only ones that work on that network.
            val downloadStartMs = SystemClock.elapsedRealtime()
            val downloadDeadlineMs = downloadStartMs + DOWNLOAD_BUDGET_MS
            var failures = 0
            var presetOutcome: Outcome? = Outcome.FAILED
            var customCounts: CustomOutcomeCounts? = null
            val customEntries = CustomDictUrls.load(prefs).filter { it.enabled }
            val customFileNames = customEntries.mapNotNull { it.fileName }.toSet()
            // The built-in preset updates while the master switch
            // is on; custom addresses are supplements, not a
            // replacement. The one overlap is a custom row targeting
            // a preset file itself (wubi86_frost): that file is the
            // user's choice and the preset leaves it alone. Neither
            // flow touches import_tables, so references the user set
            // up are never rewritten by an update. Users whose
            // network cannot reach GitHub may turn the preset off
            // and keep only their own addresses; that choice is
            // honoured only while a custom address is enabled, so
            // it can never leave nothing updating at all.
            if (prefs.presetDictUpdate.getValue() || customEntries.isEmpty()) {
                try {
                    presetOutcome = updatePreset(
                        customFileNames,
                        presetDeadlineMs(
                            downloadStartMs,
                            DOWNLOAD_BUDGET_MS,
                            customEntries.isNotEmpty(),
                        ),
                    )
                } catch (e: Exception) {
                    failures++
                    presetOutcome = Outcome.FAILED
                    writeFailureLog(e)
                    Timber.e(e, "Preset dictionary update failed")
                }
            } else {
                presetOutcome = null
            }
            if (customEntries.isNotEmpty()) {
                var counts = CustomOutcomeCounts()
                val updatedEntries = CustomDictUrls.load(prefs).toMutableList()
                for ((position, entry) in customEntries.withIndex()) {
                    if (SystemClock.elapsedRealtime() > downloadDeadlineMs) {
                        val deferred = customEntries.size - position
                        failures += deferred
                        counts = counts.copy(deferred = deferred)
                        for (rest in customEntries.drop(position)) {
                            val index = updatedEntries.indexOfFirst { it.url == rest.url }
                            if (index >= 0) {
                                updatedEntries[index] =
                                    updatedEntries[index].copy(lastOutcome = "deferred")
                            }
                        }
                        Timber.w("Deferred $deferred custom dictionaries: budget spent")
                        break
                    }
                    try {
                        val (outcome, hash, etag) =
                            updateCustom(entry, downloadDeadlineMs)
                        counts = when (outcome) {
                            Outcome.UPDATED -> counts.copy(updated = counts.updated + 1)
                            Outcome.UP_TO_DATE -> counts.copy(upToDate = counts.upToDate + 1)
                            else -> counts.copy(failed = counts.failed + 1)
                        }
                        val index = updatedEntries.indexOfFirst { it.url == entry.url }
                        if (index >= 0) {
                            updatedEntries[index] = updatedEntries[index].copy(
                                hash = hash.ifEmpty { updatedEntries[index].hash },
                                etag = etag,
                                lastOutcome = when (outcome) {
                                    Outcome.UPDATED -> "updated"
                                    Outcome.UP_TO_DATE -> "up_to_date"
                                    else -> "failed"
                                },
                            )
                        }
                    } catch (e: Exception) {
                        failures++
                        counts = counts.copy(failed = counts.failed + 1)
                        val index = updatedEntries.indexOfFirst { it.url == entry.url }
                        if (index >= 0) {
                            updatedEntries[index] =
                                updatedEntries[index].copy(lastOutcome = "failed")
                        }
                        writeFailureLog(e)
                        Timber.e(e, "Custom dictionary update failed: ${entry.fileName}")
                    }
                }
                customCounts = counts
                CustomDictUrls.save(prefs, updatedEntries)
            }
            // Deploy when files changed, and also when an earlier
            // change never got its deploy (deploy failure, process
            // death): the files are already new, so without the
            // pending flag every later check would say "up to date"
            // while the build stays stale.
            var deployFailed = false
            val anyUpdated = presetOutcome == Outcome.UPDATED ||
                (customCounts?.updated ?: 0) > 0
            if (anyUpdated || prefs.dictDeployPending.getValue()) {
                prefs.dictDeployPending.setValue(true)
                if (deploy()) {
                    prefs.dictDeployPending.setValue(false)
                } else {
                    deployFailed = true
                }
            }
            val success = failures == 0 && !deployFailed
            val summary = RunSummary(presetOutcome, customCounts, deployFailed)
            toast(summaryText(summary))
            prefs.lastWubiDictUpdateSummary.setValue(encodeSummary(summary))
            prefs.lastWubiDictUpdateStatus.setValue(success)
            prefs.lastWubiDictUpdateTime.setValue(System.currentTimeMillis())
            if (success || manual || runAttemptCount >= MAX_RETRIES) {
                if (success) Result.success() else Result.failure()
            } else {
                // Periodic partial/deploy failure: retry a few times
                // so the failed row or the pending deploy self-heals.
                Result.retry()
            }
        } catch (e: Exception) {
            Timber.e(e, "Dictionary update failed")
            writeFailureLog(e)
            toast(R.string.wubi_dict_update_failed)
            prefs.lastWubiDictUpdateSummary.setValue("")
            prefs.lastWubiDictUpdateStatus.setValue(false)
            prefs.lastWubiDictUpdateTime.setValue(System.currentTimeMillis())
            // Manual runs report once and stop; retrying would re-toast
            // the failure on every backoff attempt. Periodic runs retry
            // silently a few times so a transient network error
            // self-heals, then give up until the next period instead of
            // retrying forever against a broken source.
            if (manual || runAttemptCount >= MAX_RETRIES) {
                Result.failure()
            } else {
                Result.retry()
            }
        }
    }

    enum class Outcome { UP_TO_DATE, UPDATED, NOT_INSTALLED, FAILED }

    /** Per-row outcomes of the custom addresses, aggregated for display. */
    data class CustomOutcomeCounts(
        val updated: Int = 0,
        val upToDate: Int = 0,
        val failed: Int = 0,
        val deferred: Int = 0,
    ) {
        val total: Int
            get() = updated + upToDate + failed + deferred
    }

    /**
     * What one run did, per source. [custom] is null when no custom
     * address is enabled, so display code can leave that line out
     * instead of reporting on a source the user never configured.
     * [preset] is null when the user turned built-in updates off
     * in favour of their own addresses.
     */
    data class RunSummary(
        val preset: Outcome?,
        val custom: CustomOutcomeCounts?,
        val deployFailed: Boolean,
    )

    enum class CustomShort { UPDATED, UP_TO_DATE, FAILED, PARTIAL_FAILED, DEFERRED }

    /** Which preset groups would actually update right now. */
    data class PresetScope(val wubi: Boolean, val pinyin: Boolean)

    // The toast can only say "failed"; keep the reason in the user
    // directory logs/ so a failure is diagnosable from a backup
    // instead of guesswork. Overwritten each failure, never grows.
    private fun writeFailureLog(e: Exception) {
        runCatching {
            val dir = File(UserDataManager.userDataDir, "logs").apply { mkdirs() }
            val chain = generateSequence(e as Throwable) { it.cause }
                .joinToString("\ncaused by: ") { "${it.javaClass.simpleName}: ${it.message}" }
            File(dir, "dict-update.txt").writeText(
                "time=${System.currentTimeMillis()}\nmanual=$manual\n$chain\n",
            )
        }
    }

    /**
     * Preset: signed-manifest update of the bundled dictionaries.
     * Only groups whose scheme is enabled are updated (Wubi schemes
     * for the supplement, pinyin schemes for the pinyin data), and
     * only when installed. Files not applicable to this install are
     * skipped; everything else must match the manifest exactly or
     * nothing is replaced.
     */
    private suspend fun updatePreset(
        customFileNames: Set<String>,
        downloadDeadlineMs: Long,
    ): Outcome {
        val userDir = UserDataManager.userDataDir
        val applicable = applicablePresetFiles(userDir, customFileNames)
        if (applicable.isEmpty()) return Outcome.NOT_INSTALLED

        val manifestBytes = downloadBytes(
            MANIFEST_URL,
            MAX_MANIFEST_BYTES,
            remainingSeconds(downloadDeadlineMs),
        )
        val manifestText = String(manifestBytes, StandardCharsets.UTF_8)
        val meta = parseManifestMeta(manifestText)
        verifyManifestSignature(manifestBytes, meta.keyId, downloadDeadlineMs)
        val prefs = AppPrefs.defaultInstance().profile
        require(
            manifestAcceptable(
                meta = meta,
                manifestHash = sha256Hex(manifestBytes),
                storedVersion = prefs.lastManifestVersion.getValue(),
                storedIssuedAt = prefs.lastManifestIssuedAt.getValue(),
                storedHash = prefs.lastManifestHash.getValue(),
                nowSeconds = System.currentTimeMillis() / 1000,
            ),
        ) { "Manifest is expired or older than the last accepted one" }
        val manifest = parseManifest(manifestText)
        val byPath = manifest.associateBy { it.path }
        require(byPath.keys == PRESET_FILES.map { it.repoPath }.toSet()) {
            "Manifest file list does not match the preset whitelist"
        }

        // Download and validate everything before touching any file.
        val pending = mutableListOf<Pair<PresetFile, ByteArray>>()
        for (preset in applicable) {
            val entry = byPath.getValue(preset.repoPath)
            val target = File(userDir, preset.targetPath)
            if (target.exists() && target.length() == entry.size &&
                sha256Hex(target) == entry.sha256
            ) {
                continue
            }
            val bytes = downloadBytes(
                "$REPO_RAW_BASE/${preset.repoPath}",
                MAX_DICT_BYTES,
                remainingSeconds(downloadDeadlineMs),
            )
            require(bytes.size.toLong() == entry.size && sha256Hex(bytes) == entry.sha256) {
                "Downloaded ${preset.repoPath} does not match the signed manifest"
            }
            val valid = if (preset.targetPath.endsWith(".dict.yaml")) {
                validateDictionary(
                    bytes,
                    File(preset.targetPath).name.removeSuffix(".dict.yaml"),
                    preset.minEntries,
                )
            } else {
                validateEssay(bytes, preset.minEntries)
            }
            require(valid) { "Downloaded ${preset.repoPath} failed validation" }
            pending += preset to bytes
        }
        if (pending.isEmpty()) {
            rememberManifest(prefs, meta, manifestBytes)
            return Outcome.UP_TO_DATE
        }

        withContext(Dispatchers.IO) {
            val replaced = mutableListOf<File>()
            try {
                for ((preset, bytes) in pending) {
                    val target = File(userDir, preset.targetPath)
                    target.parentFile?.mkdirs()
                    if (target.exists()) {
                        target.copyTo(File(target.parentFile, "${target.name}.bak"), overwrite = true)
                    }
                    val tmp = File(target.parentFile, "${target.name}.tmp")
                    tmp.writeBytes(bytes)
                    check(tmp.renameTo(target)) { "Failed to replace ${preset.targetPath}" }
                    replaced += target
                }
            } catch (e: Exception) {
                // Roll back any file already replaced so the set is
                // never left half old, half new. A file that did not
                // exist before is removed again, not left behind.
                for (target in replaced) {
                    val bak = File(target.parentFile, "${target.name}.bak")
                    if (bak.exists()) {
                        bak.copyTo(target, overwrite = true)
                    } else {
                        target.delete()
                    }
                }
                for ((preset, _) in pending) {
                    val target = File(userDir, preset.targetPath)
                    File(target.parentFile, "${target.name}.tmp").delete()
                }
                throw e
            }
        }
        rememberManifest(prefs, meta, manifestBytes)
        Timber.i("Preset dictionaries updated: ${pending.map { it.first.repoPath }}")
        return Outcome.UPDATED
    }

    private fun isWubiSupplementInstalled(userDir: File): Boolean = Companion.isWubiSupplementInstalled(userDir)

    /** One user-supplied address row; returns outcome, hash, ETag. */
    private suspend fun updateCustom(
        entry: CustomDictUrls.Entry,
        downloadDeadlineMs: Long,
    ): Triple<Outcome, String, String> {
        val fileName = dictFileName(entry.url)
            ?: throw IllegalArgumentException("Invalid dictionary URL")
        require(!isProtectedDictFileName(fileName, UserDataManager.userDataDir)) {
            "Custom dictionary would overwrite a main dictionary: $fileName"
        }
        var newHash = entry.hash
        var newEtag = entry.etag
        val outcome = downloadAndReplace(
            url = entry.url,
            target = File(UserDataManager.userDataDir, fileName),
            etag = entry.etag,
            deadlineSeconds = remainingSeconds(downloadDeadlineMs),
            saveHash = { newHash = it },
            saveEtag = { newEtag = it },
            minEntries = if (fileName == WUBI_DICT_NAME) MIN_WUBI_ENTRIES else 1,
        )
        return Triple(outcome, newHash, newEtag)
    }

    private suspend fun downloadAndReplace(
        url: String,
        target: File,
        etag: String,
        deadlineSeconds: Long,
        saveHash: (String) -> Unit,
        saveEtag: (String) -> Unit,
        minEntries: Int,
    ): Outcome {
        // Conditional request when we have an ETag and a local
        // copy: an unchanged dictionary costs a 304 instead of a
        // whole-file download every check.
        var result = download(
            url,
            MAX_DICT_BYTES,
            deadlineSeconds,
            etag.takeIf { it.isNotEmpty() && target.exists() },
        )
        if (result.bytes == null) {
            if (target.exists()) {
                Timber.i("${target.name} already up to date (304)")
                return Outcome.UP_TO_DATE
            }
            result = download(url, MAX_DICT_BYTES, deadlineSeconds, null)
        }
        val bytes = result.bytes ?: error("Download returned no body")
        saveEtag(result.etag.orEmpty())
        val expectedName = target.name.removeSuffix(".dict.yaml")
        require(validateDictionary(bytes, expectedName, minEntries)) {
            "Downloaded ${target.name} failed validation"
        }
        val hash = sha256Hex(bytes)
        // The local file decides, not the stored hash: a deleted or
        // damaged local copy must be restored even when the remote
        // file has not changed since the last download.
        if (target.exists() && target.length() == bytes.size.toLong() &&
            sha256Hex(target) == hash
        ) {
            saveHash(hash)
            Timber.i("${target.name} already up to date")
            return Outcome.UP_TO_DATE
        }
        withContext(Dispatchers.IO) {
            if (target.exists()) {
                target.copyTo(File(target.parentFile, "${target.name}.bak"), overwrite = true)
            }
            val tmp = File(target.parentFile, "${target.name}.tmp")
            try {
                tmp.writeBytes(bytes)
                check(tmp.renameTo(target)) { "Failed to replace ${target.name}" }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
        saveHash(hash)
        Timber.i("${target.name} updated ($hash)")
        return Outcome.UPDATED
    }

    private fun remainingSeconds(deadlineMs: Long): Long = ((deadlineMs - SystemClock.elapsedRealtime()) / 1000)
        .coerceIn(1L, DOWNLOAD_DEADLINE_SECONDS)

    private fun rememberManifest(
        prefs: AppPrefs.Profile,
        meta: ManifestMeta,
        manifestBytes: ByteArray,
    ) {
        prefs.lastManifestVersion.setValue(meta.version)
        prefs.lastManifestIssuedAt.setValue(meta.issuedAt)
        prefs.lastManifestHash.setValue(sha256Hex(manifestBytes))
    }

    /**
     * The preset manifest must carry a valid signature from the
     * maintainer key; a missing or invalid signature rejects the
     * update and keeps every old file. Custom URLs are not
     * signature-checked: third-party dictionaries rely on format
     * validation and the user's trust in the source they configured.
     */
    private suspend fun verifyManifestSignature(
        manifestBytes: ByteArray,
        keyId: String,
        downloadDeadlineMs: Long,
    ) {
        val keyBytes = SIGNING_PUBLIC_KEYS[keyId]
            ?: throw IllegalStateException("Unknown manifest signing key: $keyId")
        val signatureBytes = downloadBytes(
            "$MANIFEST_URL.sig",
            MAX_SIGNATURE_BYTES,
            remainingSeconds(downloadDeadlineMs),
        )
        val signature = runCatching {
            Base64.getMimeDecoder().decode(String(signatureBytes, StandardCharsets.US_ASCII).trim())
        }.getOrElse { throw IllegalStateException("Malformed manifest signature", it) }
        val publicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(keyBytes))
        val valid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(manifestBytes)
            verify(signature)
        }
        require(valid) { "Manifest signature verification failed" }
        Timber.i("Manifest signature verified")
    }

    private suspend fun deploy(): Boolean {
        val rime = RimeDaemon.connect(javaClass.name)
        try {
            return rime.runOnReady { deploy() }
        } finally {
            RimeDaemon.disconnect(javaClass.name)
        }
    }

    /** [bytes] is null on a 304 (ETag still current). */
    private data class DownloadResult(val bytes: ByteArray?, val etag: String?)

    private suspend fun downloadBytes(
        url: String,
        maxBytes: Int,
        deadlineSeconds: Long,
    ): ByteArray = download(url, maxBytes, deadlineSeconds, null).bytes
        ?: error("Download returned no body")

    /**
     * Downloads [url] following at most [MAX_REDIRECTS] redirects by hand,
     * so every hop can be re-checked for https and a public host. The body
     * is streamed and aborted as soon as it exceeds [maxBytes] or the
     * deadline, instead of being read fully into memory first. With an
     * [etag], an unchanged resource answers 304 and no body is read.
     */
    private suspend fun download(
        url: String,
        maxBytes: Int,
        deadlineSeconds: Long,
        etag: String?,
    ): DownloadResult = withContext(Dispatchers.IO) {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            val uri = URI(current)
            requirePublicHttps(uri)
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "Trime-DictUpdater")
            // No transparent gzip: the size cap must apply to the bytes
            // actually stored, not to a compressed stream that expands.
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (etag != null) {
                connection.setRequestProperty("If-None-Match", etag)
            }
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return@withContext DownloadResult(
                        readCapped(connection, maxBytes, deadlineSeconds),
                        connection.getHeaderField("ETag"),
                    )

                    HttpURLConnection.HTTP_NOT_MODIFIED ->
                        return@withContext DownloadResult(null, etag)

                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location")
                            ?: error("Redirect without Location from $current")
                        current = uri.resolve(location).toString()
                    }

                    else -> error("HTTP $code from $current")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many redirects from $url")
    }

    private fun readCapped(
        connection: HttpURLConnection,
        maxBytes: Int,
        deadlineSeconds: Long,
    ): ByteArray {
        val declared = connection.contentLengthLong
        require(declared <= maxBytes) { "Download too large: $declared bytes" }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(deadlineSeconds)
        val output = ByteArrayOutputStream(
            if (declared > 0) declared.toInt() else DEFAULT_BUFFER_BYTES,
        )
        val buffer = ByteArray(DEFAULT_BUFFER_BYTES)
        connection.inputStream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                require(output.size() + read <= maxBytes) {
                    "Download exceeds $maxBytes bytes"
                }
                require(System.nanoTime() < deadline) { "Dictionary download timed out" }
                output.write(buffer, 0, read)
            }
        }
        val bytes = output.toByteArray()
        require(bytes.isNotEmpty()) { "Download is empty" }
        return bytes
    }

    /**
     * Manifest header fields. [version] is the issue date
     * (YYYYMMDD) and only moves forward; [issuedAt]/[expiresAt]
     * are epoch seconds (0 in legacy manifests); [keyId] names
     * the signing key ("bai1" when absent).
     */
    data class ManifestMeta(
        val version: Long,
        val issuedAt: Long,
        val expiresAt: Long,
        val keyId: String,
    )

    companion object {
        // Manual and periodic runs share files, .tmp/.bak names and
        // the deploy step; serialize them in-process. The manual
        // request is also unique work, so double-tapping the check
        // button does not queue a second run.
        private val workMutex = Mutex()
        private const val PERIODIC_KEY = "periodic_wubi_dict_update"
        private const val MANUAL_KEY = "manual_wubi_dict_update"
        private const val KEY_MANUAL = "manual"
        private const val WUBI_DICT_NAME = "wubi86_frost.dict.yaml"
        private const val REPO_RAW_BASE =
            "https://raw.githubusercontent.com/TheHMBB/Wubi-Dictionary/main"
        private const val MANIFEST_URL = "$REPO_RAW_BASE/manifest.json"
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MIN_WUBI_ENTRIES = 20_000
        private const val MAX_DICT_BYTES = 20 * 1024 * 1024
        private const val MAX_SIGNATURE_BYTES = 4 * 1024
        private const val MAX_RETRIES = 3
        private const val DOWNLOAD_BUDGET_MS = 4 * 60 * 1000L

        /**
         * Deadline for the preset half of a run. With custom rows
         * enabled the preset gets at most half the download budget
         * so the custom rows always keep the other half, however
         * slowly the preset source fails; without custom rows the
         * preset may use the whole budget.
         */
        fun presetDeadlineMs(
            startMs: Long,
            budgetMs: Long,
            hasCustomEntries: Boolean,
        ): Long = startMs + if (hasCustomEntries) budgetMs / 2 else budgetMs

        /** True when nothing changed anywhere; one line says it all. */
        fun allUpToDate(summary: RunSummary): Boolean = !summary.deployFailed &&
            (summary.preset == null || summary.preset == Outcome.UP_TO_DATE) &&
            (
                summary.custom == null ||
                    (
                        summary.custom.total > 0 &&
                            summary.custom.upToDate == summary.custom.total
                        )
                )

        /** One-word form of the custom counts for the settings summary. */
        fun customShort(counts: CustomOutcomeCounts): CustomShort = when {
            counts.failed > 0 && counts.total > counts.failed -> CustomShort.PARTIAL_FAILED
            counts.failed > 0 -> CustomShort.FAILED
            counts.deferred > 0 -> CustomShort.DEFERRED
            counts.updated > 0 -> CustomShort.UPDATED
            else -> CustomShort.UP_TO_DATE
        }

        /**
         * Compact, locale-free form of a run summary for the
         * settings page, which renders it in the current language
         * long after the toast is gone.
         */
        fun encodeSummary(summary: RunSummary): String {
            val custom = summary.custom?.let {
                "${it.updated},${it.upToDate},${it.failed},${it.deferred}"
            } ?: "-"
            return "v1|${summary.preset?.name ?: "-"}|$custom|${if (summary.deployFailed) 1 else 0}"
        }

        fun decodeSummary(encoded: String): RunSummary? = runCatching {
            val parts = encoded.split("|")
            require(parts.size == 4 && parts[0] == "v1")
            val custom = if (parts[2] == "-") {
                null
            } else {
                val counts = parts[2].split(",").map { it.toInt() }
                require(counts.size == 4 && counts.all { it >= 0 })
                CustomOutcomeCounts(counts[0], counts[1], counts[2], counts[3])
            }
            RunSummary(
                preset = if (parts[1] == "-") null else Outcome.valueOf(parts[1]),
                custom = custom,
                deployFailed = parts[3] == "1",
            )
        }.getOrNull()

        // ECDSA P-256 public key (X.509 SubjectPublicKeyInfo) of the
        // maintainer signing key for the preset dictionary. The private
        // key lives only in the Wubi-Dictionary repository secrets and
        // the maintainer's offline backup.
        // Manifests name their signing key (key_id) so a backup
        // key can be embedded here before it is ever needed and
        // switched to by the repository alone. Legacy manifests
        // without key_id are bai1.
        private val SIGNING_PUBLIC_KEYS: Map<String, ByteArray> = mapOf(
            "bai1" to hexBytes(
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004" +
                    "ce7bd0df9ea5e1d22133131a12626a42ccc05c2b60da550ecbe0124bc0b521a01" +
                    "7dacddf8fd5cfdc4bf99d03b6d6e2ad38c1cad17306e6afb3404215a1681c47",
            ),
            // Backup key, embedded ahead of need so a future key
            // switch does not strand installed apps. The private
            // half stays offline with the maintainer.
            "bai2" to hexBytes(
                "3059301306072a8648ce3d020106082a8648ce3d030107034200" +
                    "04daf75d1df167575275493cb97a357f571922f4efed641f9c325e45ae88c4432" +
                    "91327b7b7ad1780edaab6d48e7d9641795b0d0f8937f27bcf71dc8c1664e5627f",
            ),
        )

        private fun hexBytes(hex: String): ByteArray = hex.chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_DEADLINE_SECONDS = 120L
        private const val DEFAULT_BUFFER_BYTES = 64 * 1024

        // base.dict.yaml carries ~1900 comment lines before its header.
        private const val MAX_HEADER_LINES = 5_000
        private const val MAX_ENTRIES = 2_000_000
        private const val MAX_SKIPPED_ENTRIES = 100
        private const val MAX_SKIPPED_RATIO = 20
        private const val MAX_ENTRY_LINE_LENGTH = 2_048
        private const val MAX_TEXT_LENGTH = 256
        private const val MAX_CODE_LENGTH = 128

        private val FILE_NAME_REGEX = Regex("""[A-Za-z0-9][A-Za-z0-9_-]*\.dict\.yaml""")
        private val CODE_REGEX = Regex("""[\p{L}\p{N}][\p{L}\p{N} _.,'/-]*""")
        private val WEIGHT_REGEX = Regex("""-?\d+(\.\d+)?([eE][+-]?\d+)?""")

        // "comment" is a real librime column (the pinyin corrections
        // dictionary uses it); rejecting it failed the whole preset
        // update on first contact with the mirrored files.
        private val KNOWN_COLUMNS = setOf("text", "code", "weight", "stem", "comment")

        /**
         * Returns the dictionary file name for a user-supplied [url], or
         * null when the URL is not acceptable: https only, no embedded
         * credentials, and a whitelisted `*.dict.yaml` file name (letters,
         * digits, `_`, `-`), so it can never escape the user data
         * directory or overwrite a config/schema/script file. Host
         * reachability (public vs. private) is checked at download time.
         */
        fun dictFileName(url: String): String? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.userInfo != null) return null
            val host = uri.host ?: return null
            if (host.equals("localhost", ignoreCase = true) ||
                host.endsWith(".local", ignoreCase = true)
            ) {
                return null
            }
            val fileName = uri.path?.substringAfterLast('/') ?: return null
            return fileName.takeIf { FILE_NAME_REGEX.matches(it) }
        }

        /** Rejects non-https URLs and hosts resolving to non-public addresses. */
        private fun requirePublicHttps(uri: URI) {
            require(uri.scheme == "https" && uri.userInfo == null) {
                "Dictionary URL must be https without credentials: $uri"
            }
            val host = requireNotNull(uri.host) { "Dictionary URL has no host: $uri" }
            require(
                !host.equals("localhost", ignoreCase = true) &&
                    !host.endsWith(".local", ignoreCase = true),
            ) { "Dictionary URL host is not public: $host" }
            val addresses = InetAddress.getAllByName(host)
            require(addresses.isNotEmpty() && addresses.none { isNonPublic(it) }) {
                "Dictionary URL host resolves to a non-public address: $host"
            }
        }

        private fun isNonPublic(address: InetAddress): Boolean {
            if (address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress ||
                address.isAnyLocalAddress
            ) {
                return true
            }
            val bytes = address.address
            return when {
                address is Inet4Address -> isNonPublicIpv4(bytes)

                // IPv4-mapped IPv6 (::ffff:a.b.c.d): check the embedded v4.
                bytes.size == 16 && bytes.take(10).all { it == 0.toByte() } &&
                    bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte() ->
                    isNonPublicIpv4(bytes.copyOfRange(12, 16))

                // Unique local fc00::/7 (isSiteLocalAddress only covers
                // the deprecated fec0::/10).
                bytes.isNotEmpty() && (bytes[0].toInt() and 0xFE) == 0xFC -> true

                else -> false
            }
        }

        private fun isNonPublicIpv4(bytes: ByteArray): Boolean {
            val a = bytes[0].toInt() and 0xFF
            val b = bytes[1].toInt() and 0xFF
            return a == 0 || // 0.0.0.0/8 "this host"
                (a == 100 && b in 64..127) || // 100.64.0.0/10 CGNAT
                (a == 192 && b == 0) || // 192.0.0.0/24 + 192.0.2.0/24 TEST-NET-1
                (a == 198 && (b == 18 || b == 51)) || // benchmarking + TEST-NET-2
                (a == 203 && b == 0) || // 203.0.113.0/24 TEST-NET-3
                a >= 240 // 240.0.0.0/4 reserved + broadcast
        }

        /**
         * Strict format check for a downloaded Rime dictionary: valid
         * UTF-8 without control characters, a YAML header whose `name`
         * matches [expectedName] (the file name), known columns only,
         * and well-formed tab-separated entries within size limits.
         */
        private fun validateDictionary(
            bytes: ByteArray,
            expectedName: String,
            minEntries: Int,
        ): Boolean {
            val text = runCatching {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            }.getOrNull() ?: return false
            if (text.any { (it < ' ' && it != '\t' && it != '\n' && it != '\r') || it == '\u007F' }) {
                return false
            }
            val lines = text.removePrefix("\uFEFF").split('\n')
            val headerEnd = lines.indexOfFirst { it.trim() == "..." }
            if (headerEnd < 0 || headerEnd > MAX_HEADER_LINES) return false
            val header = lines.subList(0, headerEnd)
            val name = header.firstNotNullOfOrNull { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("name:")) {
                    trimmed.removePrefix("name:").substringBefore(" #")
                        .trim().trim('"', '\'')
                } else {
                    null
                }
            }
            if (name != expectedName) return false
            val columns = parseColumns(header) ?: return false
            val textIndex = columns.indexOf("text").takeIf { it >= 0 } ?: 0
            val codeIndex = columns.indexOf("code")
            val weightIndex = columns.indexOf("weight")
            var entries = 0
            var skipped = 0
            for (rawLine in lines.subList(headerEnd + 1, lines.size)) {
                val line = rawLine.removeSuffix("\r")
                if (line.isBlank() || line.startsWith("#")) continue
                // A few malformed lines are common in real-world
                // dictionaries (an empty-text entry, a stray comment
                // field); librime ignores them, so skip instead of
                // rejecting the whole dictionary. Only a file that is
                // mostly malformed is refused as not-a-dictionary.
                val fields = line.split('\t')
                val entryText = fields.getOrNull(textIndex)
                val code = if (codeIndex >= 0) fields.getOrNull(codeIndex) else null
                val weight = if (weightIndex >= 0) fields.getOrNull(weightIndex) else null
                val malformed = line.length > MAX_ENTRY_LINE_LENGTH ||
                    fields.size > columns.size ||
                    (columns.size > 1 && fields.size < 2) ||
                    entryText.isNullOrBlank() ||
                    entryText.length > MAX_TEXT_LENGTH ||
                    (
                        codeIndex >= 0 && (
                            code.isNullOrEmpty() || code.length > MAX_CODE_LENGTH ||
                                !CODE_REGEX.matches(code)
                            )
                        ) ||
                    (!weight.isNullOrEmpty() && !WEIGHT_REGEX.matches(weight))
                if (malformed) {
                    skipped++
                    continue
                }
                entries++
                if (entries > MAX_ENTRIES) return false
            }
            if (skipped > MAX_SKIPPED_ENTRIES &&
                skipped > entries / MAX_SKIPPED_RATIO
            ) {
                return false
            }
            return entries >= minEntries
        }

        /**
         * Reads the header `columns:` declaration (inline `[a, b]` or a
         * block list), defaulting to text/code/weight/stem. Returns null on
         * unknown column names.
         */
        private fun parseColumns(header: List<String>): List<String>? {
            val index = header.indexOfFirst { it.trimStart().startsWith("columns:") }
            if (index < 0) return listOf("text", "code", "weight", "stem")
            val inline = header[index].substringAfter("columns:").trim()
            val columns = if (inline.startsWith("[")) {
                inline.substringBefore(" #").trim('[', ']').split(',')
                    .map { it.trim().trim('"', '\'') }
                    .filter { it.isNotEmpty() }
            } else {
                header.subList(index + 1, header.size)
                    .takeWhile { it.startsWith(" ") || it.startsWith("\t") }
                    .mapNotNull { line ->
                        line.trim().takeIf { it.startsWith("-") }
                            ?.removePrefix("-")?.substringBefore(" #")
                            ?.trim()?.trim('"', '\'')
                    }
            }
            if (columns.isEmpty() || columns.any { it !in KNOWN_COLUMNS }) return null
            return columns
        }

        private enum class PresetGroup { WUBI, PINYIN }

        private data class PresetFile(
            val repoPath: String,
            val targetPath: String,
            val group: PresetGroup,
            val minEntries: Int,
        )

        /**
         * The only files the preset update may ever write, mirroring
         * scripts/build_pinyin_mirror.py in the Wubi-Dictionary repo.
         * A manifest listing anything else is rejected wholesale.
         */
        private val PRESET_FILES = listOf(
            PresetFile("wubi86_frost.dict.yaml", "wubi86_frost.dict.yaml", PresetGroup.WUBI, MIN_WUBI_ENTRIES),
            PresetFile("pinyin/cn_dicts/8105.dict.yaml", "cn_dicts/8105.dict.yaml", PresetGroup.PINYIN, 5_000),
            PresetFile("pinyin/cn_dicts/base.dict.yaml", "cn_dicts/base.dict.yaml", PresetGroup.PINYIN, 100_000),
            PresetFile("pinyin/cn_dicts/ext.dict.yaml", "cn_dicts/ext.dict.yaml", PresetGroup.PINYIN, 50_000),
            PresetFile("pinyin/cn_dicts/others.dict.yaml", "cn_dicts/others.dict.yaml", PresetGroup.PINYIN, 1_000),
            PresetFile("pinyin/cn_dicts/corrections.dict.yaml", "cn_dicts/corrections.dict.yaml", PresetGroup.PINYIN, 50),
            PresetFile("pinyin/essay.txt", "essay.txt", PresetGroup.PINYIN, 100_000),
        )

        private val WUBI_SCHEMA_IDS = setOf("wubi86", "wubi_trad")
        private val PINYIN_SCHEMA_IDS = setOf("rime_frost", "rime_frost_t9", "rime_frost_bigkey")

        private val SCHEMA_ID_REGEX =
            Regex("""schema:\s*([A-Za-z0-9_.-]+)""")

        /**
         * Preset files applicable to this install right now: the
         * group scheme is enabled (or no scheme list can be read,
         * the first-run fallback) and the data is installed and,
         * for the Wubi supplement, still referenced.
         */
        private fun isWubiSupplementInstalled(userDir: File): Boolean {
            val dictFile = File(userDir, WUBI_DICT_NAME)
            val mainDict = File(userDir, "wubi86.dict.yaml")
            if (!dictFile.exists() || !mainDict.exists()) return false
            return DictImportHelper.importTables(mainDict)
                .contains(WUBI_DICT_NAME.removeSuffix(".dict.yaml"))
        }

        private fun applicablePresetFiles(
            userDir: File,
            customFileNames: Set<String>,
        ): List<PresetFile> {
            val enabledIds = enabledSchemaIds(userDir)
            return PRESET_FILES.filter { preset ->
                // A custom row for this very file is the user's
                // choice; the preset does not fight it.
                if (preset.targetPath in customFileNames) return@filter false
                when (preset.group) {
                    PresetGroup.WUBI ->
                        (
                            enabledIds.isEmpty() ||
                                enabledIds.any { it in WUBI_SCHEMA_IDS }
                            ) &&
                            isWubiSupplementInstalled(userDir)

                    PresetGroup.PINYIN ->
                        (
                            enabledIds.isEmpty() ||
                                enabledIds.any { it in PINYIN_SCHEMA_IDS }
                            ) &&
                            isPinyinDataInstalled(userDir)
                }
            }
        }

        /**
         * Pinyin preset data applies only while the pinyin main
         * dictionary actually imports it; a user who swapped in
         * their own dictionary is not updated against their setup.
         */
        private fun isPinyinDataInstalled(userDir: File): Boolean {
            if (!File(userDir, "rime_frost.schema.yaml").exists()) return false
            if (!File(userDir, "cn_dicts").isDirectory) return false
            val mainDict = File(userDir, "rime_frost.dict.yaml")
            if (!mainDict.exists()) return true
            return DictImportHelper.importTables(mainDict)
                .any { it.startsWith("cn_dicts/") }
        }

        /**
         * Paths the preset flow would actually update right now,
         * for the auto-update label in dictionary management.
         * Custom rows only carve out their own file.
         */
        fun presetAutoFileNames(
            userDir: File,
            customFileNames: Set<String>,
        ): Set<String> = applicablePresetFiles(userDir, customFileNames)
            .map { it.targetPath }
            .toSet()

        /**
         * Scope for the settings summary, derived from the same
         * applicable-files decision the update itself uses, so
         * the text can never promise a group that will not run
         * (scheme not enabled, data not installed, supplement
         * unreferenced).
         */
        fun presetScope(
            userDir: File,
            customFileNames: Set<String>,
        ): PresetScope = scopeFromPaths(presetAutoFileNames(userDir, customFileNames))

        fun scopeFromPaths(paths: Set<String>): PresetScope = PresetScope(
            wubi = WUBI_DICT_NAME in paths,
            pinyin = paths.any { it.startsWith("cn_dicts/") || it == "essay.txt" },
        )

        /**
         * Paths the built-in preset owns, for read-only handling in
         * dictionary management. Ownership does not depend on the
         * scheme being enabled or the supplement being referenced:
         * unreferencing the Wubi phrases must not turn the file
         * deletable. A custom row targeting a preset file takes
         * that one file over; the rest stays preset-owned.
         */
        fun presetManagedFileNames(customFileNames: Set<String>): Set<String> = PRESET_FILES.map { it.targetPath }
            .filter { it !in customFileNames }
            .toSet()

        // Main/tool dictionaries of the bundled schemas, as a
        // fallback for when the schema files themselves are gone.
        // The Wubi supplement is deliberately absent: a custom
        // address for it is a supported setup.
        private val PROTECTED_DICT_NAMES = setOf(
            "wubi86", "rime_frost", "pinyin_simp", "rime_frost_aux",
            "melt_eng", "melt_eng_t9", "radical_pinyin", "stroke",
            "luna_pinyin",
        )

        /**
         * True when a custom download under [fileName] would
         * overwrite a main or tool dictionary a schema uses
         * directly. Supplement dictionaries stay downloadable.
         */
        fun isProtectedDictFileName(fileName: String, userDir: File): Boolean {
            val name = fileName.removeSuffix(".dict.yaml")
            if (name in PROTECTED_DICT_NAMES) return true
            return name in DictImportHelper.schemaDictionaryNames(userDir)
        }

        /**
         * Enabled schema ids from default.custom.yaml's schema_list
         * (falling back to the deployed build/default.yaml). Empty
         * when neither can be read; callers then fall back to the
         * installed-files check alone.
         */
        fun enabledSchemaIds(userDir: File): Set<String> {
            for (candidate in listOf(
                File(userDir, "default.custom.yaml"),
                File(userDir, "build/default.yaml"),
            )) {
                if (!candidate.exists()) continue
                val ids = parseSchemaList(candidate.readText())
                if (ids.isNotEmpty()) return ids
            }
            return emptySet()
        }

        /** Extracts schema ids listed under a `schema_list:` block. */
        fun parseSchemaList(text: String): Set<String> {
            val ids = linkedSetOf<String>()
            var inList = false
            var listIndent = 0
            for (rawLine in text.lineSequence()) {
                val line = rawLine.substringBefore(" #")
                if (line.isBlank()) continue
                val indent = line.length - line.trimStart().length
                val trimmed = line.trim()
                if (!inList) {
                    if (trimmed == "schema_list:") {
                        inList = true
                        listIndent = indent
                    }
                    continue
                }
                if (indent <= listIndent && !trimmed.startsWith("-")) break
                SCHEMA_ID_REGEX.find(trimmed)?.let { ids += it.groupValues[1] }
            }
            return ids
        }

        data class ManifestEntry(val path: String, val sha256: String, val size: Long)

        private val MANIFEST_ENTRY_REGEX = Regex(
            """"path"\s*:\s*"([^"]+)"\s*,\s*"sha256"\s*:\s*"([0-9a-f]{64})"\s*,\s*"size"\s*:\s*(\d+)""",
        )

        /** Parses manifest.json entries; rejects duplicates/empty. */
        fun parseManifest(text: String): List<ManifestEntry> {
            val entries = MANIFEST_ENTRY_REGEX.findAll(text).map { match ->
                ManifestEntry(match.groupValues[1], match.groupValues[2], match.groupValues[3].toLong())
            }.toList()
            require(entries.isNotEmpty()) { "Manifest has no file entries" }
            require(entries.map { it.path }.toSet().size == entries.size) {
                "Manifest has duplicate file entries"
            }
            return entries
        }

        fun parseManifestMeta(text: String): ManifestMeta {
            fun longField(name: String): Long = Regex(
                "\"" + name + "\"\\s*:\\s*(\\d+)",
            ).find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val version = Regex("\"version\"\\s*:\\s*\"(\\d+)\"")
                .find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val keyId = Regex("\"key_id\"\\s*:\\s*\"([^\"]+)\"")
                .find(text)?.groupValues?.get(1) ?: "bai1"
            return ManifestMeta(
                version = version,
                issuedAt = longField("issued_at"),
                expiresAt = longField("expires_at"),
                keyId = keyId,
            )
        }

        /**
         * Anti-rollback: a signed manifest is only accepted when
         * it is not expired, not issued implausibly far in the
         * future, and not older than the last accepted one. The
         * same version may be re-issued (same-day repair) only
         * with a newer issue time; replaying the superseded copy
         * is rejected. Legacy manifests carry no issue/expiry and
         * are held to the version rule alone, so the repository
         * can roll the new fields out without breaking old apps.
         */
        fun manifestAcceptable(
            meta: ManifestMeta,
            manifestHash: String,
            storedVersion: Long,
            storedIssuedAt: Long,
            storedHash: String,
            nowSeconds: Long,
        ): Boolean {
            if (meta.version <= 0L) return false
            if (meta.expiresAt > 0 && nowSeconds > meta.expiresAt) return false
            if (meta.issuedAt > nowSeconds + 7 * 24 * 3600) return false
            if (meta.version < storedVersion) return false
            if (meta.version == storedVersion && manifestHash != storedHash) {
                // Same-day re-issue must be newer than what we
                // already accepted; legacy manifests have no issue
                // time to compare and keep the repair path open.
                if (meta.issuedAt > 0 && meta.issuedAt <= storedIssuedAt) {
                    return false
                }
            }
            return true
        }

        private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

        private fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** essay.txt: UTF-8 `word<TAB>integer weight` lines only. */
        private fun validateEssay(bytes: ByteArray, minEntries: Int): Boolean {
            val text = runCatching {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            }.getOrNull() ?: return false
            var entries = 0
            for (rawLine in text.split('\n')) {
                val line = rawLine.removeSuffix("\r")
                if (line.isBlank()) continue
                val fields = line.split('\t')
                if (fields.size != 2 || fields[0].isBlank() ||
                    fields[0].length > MAX_TEXT_LENGTH ||
                    fields[1].toIntOrNull() == null
                ) {
                    return false
                }
                entries++
                if (entries > MAX_ENTRIES) return false
            }
            return entries >= minEntries
        }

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
            WorkManager.getInstance(context).enqueueUniqueWork(
                MANUAL_KEY,
                ExistingWorkPolicy.KEEP,
                workRequest,
            )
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
