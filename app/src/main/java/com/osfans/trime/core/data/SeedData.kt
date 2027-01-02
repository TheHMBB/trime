/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import com.osfans.trime.BuildConfig
import com.osfans.trime.util.appContext
import timber.log.Timber
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * First-run seed: bundled Wubi86 (with z pinyin reverse lookup) and Rime
 * Frost schemas so a fresh install works out of the box. The seed is only
 * extracted when the user data dir has no schema of its own yet; existing
 * configurations are never touched or overwritten.
 */
object SeedData {
    private const val SEED_ASSET = "seed.zip"

    // Records the app version whose seed top-up already ran. Scanning the
    // seed means inflating the whole 23 MB zip on every engine start just
    // to reach a handful of top-up files; within one app version the seed
    // cannot change, so a matching marker plus all files present skips it.
    private const val TOP_UP_MARKER = ".seed-topup-version"

    // Schemas added to the seed after the first release. Existing users
    // never re-run the first-run seed, so these are topped up individually:
    // extracted when missing and not enabled in schema_list (the user
    // turns them on explicitly). The bundled English files in
    // REFRESH_FILES are also refreshed when the seed carries a newer
    // version (or, for the Lua helper, different content), so dictionary
    // expansions reach existing users; everything else is never
    // overwritten.
    private val TOP_UP_FILES = listOf(
        "rime_frost_t9.schema.yaml",
        "rime_frost_bigkey.schema.yaml",
        "wubi_bigkey.schema.yaml",
        "melt_eng_t9.schema.yaml",
        "melt_eng_algebra_common.yaml",
        "custom_phrase_t9.txt",
        "english.schema.yaml",
        "english.dict.yaml",
        "lua/autocap_filter.lua",
        "lua/en_spacer.lua",
        "lua/english_spacer.lua",
        "lua/t9_preedit.lua",
        "opencc/emoji.json",
        "opencc/emoji.txt",
        "opencc/emoji_en.json",
        "opencc/emoji_en.txt",
    )

    private val REFRESH_FILES = setOf(
        "english.schema.yaml",
        "english.dict.yaml",
        "lua/english_spacer.lua",
    )

    // Files without a usable version comparison (emoji tables, the Lua
    // helper, the English algebra rules) refresh only when the existing
    // copy is byte-identical to a previously bundled one, so updates
    // reach existing users without overwriting a copy the user edited.
    private val PREVIOUS_BUNDLED_HASHES = mapOf(
        // Prefix-capitalization derivations (first 2-10 letters upper)
        // multiplied melt_eng spellings and slowed first deployment;
        // dropped, keeping lower/upper/capitalized. Also fixes the
        // malformed "derive / slash" rule in the common file.
        "melt_eng_algebra_common.yaml" to setOf(
            "821e7e80e889f5e51983364d4e81cd96975f236aaf65639b93603c64a1207ee5",
        ),
        "melt_eng_t9.schema.yaml" to setOf(
            "fabbc5846d840751da26507b85c2769c72d86e62267377221ba8bbf70399218b",
        ),
        // t9_preedit gained delimiter display; refresh only the previous
        // bundled copy so a user-edited helper is never overwritten.
        "lua/t9_preedit.lua" to setOf(
            "5cc4b77f35f2aee89edb3c28ccd8249225f7938f88066b7f2e5f1b1db3f70849",
        ),
        "opencc/emoji.txt" to setOf(
            "bcff9976943d17d1d8783c9339e89c01d4e1ce57de4f3e56801472488b49c4b0",
        ),
        "opencc/emoji_en.txt" to setOf(
            "cce467bb08e3d6c599dd54ad6141bc2293406c9023827aabd1f99c908804ed42",
        ),
    )

    private val VERSION_PATTERN = Regex("""(?m)^\s*version:\s*"?([^"\s]+)"?\s*$""")

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    internal fun versionOf(text: String): String? = VERSION_PATTERN.find(text)?.groupValues?.get(1)

    internal fun shouldRefresh(
        name: String,
        seedText: String,
        existingText: String,
        previousHashes: Map<String, Set<String>> = PREVIOUS_BUNDLED_HASHES,
    ): Boolean {
        previousHashes[name]?.let { hashes ->
            return seedText != existingText && sha256(existingText) in hashes
        }
        if (name !in REFRESH_FILES) return false
        if (name.endsWith(".lua")) return seedText != existingText
        val seedVersion = versionOf(seedText) ?: return false
        val existingVersion = versionOf(existingText) ?: return true
        return seedVersion > existingVersion
    }

    internal fun shouldSkipTopUp(marker: String?, versionCode: Int, allPresent: Boolean): Boolean = allPresent && marker?.trim() == versionCode.toString()

    fun ensureBundledSchemas(userDataDir: File) {
        runCatching {
            userDataDir.mkdirs()
            // Outside the user data dir so external sync never mirrors it.
            val marker = File(appContext.filesDir, TOP_UP_MARKER)
            val allPresent = TOP_UP_FILES.all { File(userDataDir, it).exists() }
            val markerText = if (marker.exists()) marker.readText() else null
            if (shouldSkipTopUp(markerText, BuildConfig.VERSION_CODE, allPresent)) return
            ZipInputStream(appContext.assets.open(SEED_ASSET)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name in TOP_UP_FILES) {
                        val target = File(userDataDir, entry.name)
                        val bytes = zip.readBytes()
                        val extract = !target.exists() ||
                            shouldRefresh(
                                entry.name,
                                bytes.decodeToString(),
                                target.readText(),
                            )
                        if (extract) {
                            target.parentFile?.mkdirs()
                            target.writeBytes(bytes)
                            Timber.i("Topped up bundled schema file: %s", entry.name)
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            marker.writeText(BuildConfig.VERSION_CODE.toString())
        }.onFailure {
            Timber.w(it, "Failed to top up bundled schemas")
        }
    }

    fun seedIfEmpty(userDataDir: File): Boolean {
        val hasSchema = userDataDir.listFiles()
            ?.any { it.isFile && it.name.endsWith(".schema.yaml") } == true
        if (hasSchema) return false
        return runCatching {
            userDataDir.mkdirs()
            val root = userDataDir.canonicalPath
            ZipInputStream(appContext.assets.open(SEED_ASSET)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(userDataDir, entry.name)
                    // Zip-slip guard: entries must stay inside the user dir.
                    require(target.canonicalPath.startsWith(root + File.separator)) {
                        "Seed entry escapes user dir: ${entry.name}"
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else if (!target.exists()) {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            Timber.i("Seeded bundled Wubi86 + Rime Frost schemas")
            true
        }.onFailure {
            Timber.w(it, "Failed to extract seed data")
        }.getOrDefault(false)
    }
}
