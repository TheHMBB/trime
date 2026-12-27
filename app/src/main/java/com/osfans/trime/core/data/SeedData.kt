/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import com.osfans.trime.util.appContext
import timber.log.Timber
import java.io.File
import java.util.zip.ZipInputStream

/**
 * First-run seed: bundled Wubi86 (with z pinyin reverse lookup) and Rime
 * Frost schemas so a fresh install works out of the box. The seed is only
 * extracted when the user data dir has no schema of its own yet; existing
 * configurations are never touched or overwritten.
 */
object SeedData {
    private const val SEED_ASSET = "seed.zip"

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
        "melt_eng_t9.schema.yaml",
        "custom_phrase_t9.txt",
        "english.schema.yaml",
        "english.dict.yaml",
        "lua/autocap_filter.lua",
        "lua/en_spacer.lua",
        "lua/english_spacer.lua",
        "opencc/emoji_en.json",
        "opencc/emoji_en.txt",
    )

    private val REFRESH_FILES = setOf(
        "english.schema.yaml",
        "english.dict.yaml",
        "lua/english_spacer.lua",
    )

    private val VERSION_PATTERN = Regex("""(?m)^\s*version:\s*"?([^"\s]+)"?\s*$""")

    internal fun versionOf(text: String): String? = VERSION_PATTERN.find(text)?.groupValues?.get(1)

    internal fun shouldRefresh(name: String, seedText: String, existingText: String): Boolean {
        if (name !in REFRESH_FILES) return false
        if (name.endsWith(".lua")) return seedText != existingText
        val seedVersion = versionOf(seedText) ?: return false
        val existingVersion = versionOf(existingText) ?: return true
        return seedVersion > existingVersion
    }

    fun ensureBundledSchemas(userDataDir: File) {
        runCatching {
            userDataDir.mkdirs()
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
