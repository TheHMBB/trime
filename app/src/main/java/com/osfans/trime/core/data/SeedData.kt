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
