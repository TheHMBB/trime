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
 *  - the preset Wubi phrase supplement (wubi86_frost.dict.yaml) from the
 *    TheHMBB/Wubi-Dictionary GitHub repository, opt-in via
 *    AppPrefs.Profile.wubiDictAutoUpdate (default off);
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
 * replaces the old file. The preset source must additionally carry a
 * valid ECDSA signature (see [verifySignature]), so a compromised
 * repository cannot publish a well-formed but poisoned dictionary.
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
            minEntries = MIN_WUBI_ENTRIES,
        )
    }

    /** User-supplied dictionary URL, https + whitelisted file name only. */
    private suspend fun updateCustom(url: String): Outcome {
        val fileName = dictFileName(url)
            ?: throw IllegalArgumentException("Invalid dictionary URL: $url")
        val prefs = AppPrefs.defaultInstance().profile
        return downloadAndReplace(
            url = url,
            target = File(UserDataManager.userDataDir, fileName),
            lastHash = prefs.lastCustomDictHash.getValue(),
            saveHash = { prefs.lastCustomDictHash.setValue(it) },
            // The default URL points at the Wubi supplement; hold it to
            // the same entry-count floor as the preset path.
            minEntries = if (fileName == WUBI_DICT_NAME) MIN_WUBI_ENTRIES else 1,
        )
    }

    private suspend fun downloadAndReplace(
        url: String,
        target: File,
        lastHash: String,
        saveHash: (String) -> Unit,
        minEntries: Int,
    ): Outcome {
        val bytes = download(url)
        val expectedName = target.name.removeSuffix(".dict.yaml")
        require(validateDictionary(bytes, expectedName, minEntries)) {
            "Downloaded ${target.name} failed validation"
        }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        if (hash == lastHash) {
            Timber.i("${target.name} already up to date")
            return Outcome.UP_TO_DATE
        }
        verifySignature(url, bytes)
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

    /**
     * The preset dictionary must carry a valid signature from the
     * maintainer key; a missing or invalid signature rejects the update
     * and keeps the old file. Custom URLs are not signature-checked:
     * third-party dictionaries rely on format validation and the user's
     * trust in the source they configured.
     */
    private suspend fun verifySignature(url: String, bytes: ByteArray) {
        if (url != WUBI_RAW_URL) return
        val signatureBytes = download("$url.sig", MAX_SIGNATURE_BYTES)
        val signature = runCatching {
            Base64.getMimeDecoder().decode(String(signatureBytes, StandardCharsets.US_ASCII).trim())
        }.getOrElse { throw IllegalStateException("Malformed signature for $url", it) }
        val publicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(SIGNING_PUBLIC_KEY))
        val valid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(bytes)
            verify(signature)
        }
        require(valid) { "Signature verification failed for $url" }
        Timber.i("Signature verified for $url")
    }

    private suspend fun deploy() {
        val rime = RimeDaemon.connect(javaClass.name)
        try {
            rime.runOnReady { deploy() }
        } finally {
            RimeDaemon.disconnect(javaClass.name)
        }
    }

    /**
     * Downloads [url] following at most [MAX_REDIRECTS] redirects by hand,
     * so every hop can be re-checked for https and a public host. The body
     * is streamed and aborted as soon as it exceeds [MAX_DICT_BYTES],
     * instead of being read fully into memory first.
     */
    private suspend fun download(url: String, maxBytes: Int = MAX_DICT_BYTES): ByteArray = withContext(Dispatchers.IO) {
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
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return@withContext readCapped(connection, maxBytes)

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

    private fun readCapped(connection: HttpURLConnection, maxBytes: Int): ByteArray {
        val declared = connection.contentLengthLong
        require(declared <= maxBytes) { "Download too large: $declared bytes" }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DOWNLOAD_DEADLINE_SECONDS)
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

    companion object {
        private const val PERIODIC_KEY = "periodic_wubi_dict_update"
        private const val KEY_MANUAL = "manual"
        private const val WUBI_DICT_NAME = "wubi86_frost.dict.yaml"
        private const val WUBI_RAW_URL =
            "https://raw.githubusercontent.com/TheHMBB/Wubi-Dictionary/main/wubi86_frost.dict.yaml"
        private const val MIN_WUBI_ENTRIES = 20_000
        private const val MAX_DICT_BYTES = 20 * 1024 * 1024
        private const val MAX_SIGNATURE_BYTES = 4 * 1024
        private const val MAX_RETRIES = 3

        // ECDSA P-256 public key (X.509 SubjectPublicKeyInfo) of the
        // maintainer signing key for the preset dictionary. The private
        // key lives only in the Wubi-Dictionary repository secrets and
        // the maintainer's offline backup.
        private val SIGNING_PUBLIC_KEY: ByteArray =
            (
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004" +
                    "ce7bd0df9ea5e1d22133131a12626a42ccc05c2b60da550ecbe0124bc0b521a01" +
                    "7dacddf8fd5cfdc4bf99d03b6d6e2ad38c1cad17306e6afb3404215a1681c47"
                )
                .chunked(2)
                .map { it.toInt(16).toByte() }
                .toByteArray()
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_DEADLINE_SECONDS = 120L
        private const val DEFAULT_BUFFER_BYTES = 64 * 1024
        private const val MAX_HEADER_LINES = 200
        private const val MAX_ENTRIES = 2_000_000
        private const val MAX_SKIPPED_ENTRIES = 100
        private const val MAX_SKIPPED_RATIO = 20
        private const val MAX_ENTRY_LINE_LENGTH = 2_048
        private const val MAX_TEXT_LENGTH = 256
        private const val MAX_CODE_LENGTH = 128

        private val FILE_NAME_REGEX = Regex("""[A-Za-z0-9][A-Za-z0-9_-]*\.dict\.yaml""")
        private val CODE_REGEX = Regex("""[\p{L}\p{N}][\p{L}\p{N} _.,'/-]*""")
        private val WEIGHT_REGEX = Regex("""-?\d+(\.\d+)?([eE][+-]?\d+)?""")
        private val KNOWN_COLUMNS = setOf("text", "code", "weight", "stem")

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
