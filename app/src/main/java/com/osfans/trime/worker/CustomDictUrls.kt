/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import com.osfans.trime.data.prefs.AppPrefs

/**
 * User-supplied dictionary update addresses, as an editable table.
 *
 * Stored one entry per line as `enabled<TAB>name<TAB>url<TAB>hash`
 * in a single preference. An empty table means "use the built-in
 * preset dictionaries" (signed manifest); any enabled entry takes
 * precedence over the preset, matching the old single-address rule.
 *
 * Migration from the old single address: a stored address equal to
 * the old built-in default is dropped (it was never really custom,
 * and keeping it would bypass the signed preset flow); any other
 * address becomes the first table row with its name and hash.
 */
object CustomDictUrls {
    const val OLD_DEFAULT_URL =
        "https://raw.githubusercontent.com/TheHMBB/Wubi-Dictionary/main/wubi86_frost.dict.yaml"

    data class Entry(
        val name: String,
        val url: String,
        val enabled: Boolean = true,
        val hash: String = "",
        /** Last ETag seen, for conditional re-download. */
        val etag: String = "",
    ) {
        val fileName: String? get() = WubiDictUpdateWork.dictFileName(url)
    }

    fun parse(stored: String): List<Entry> = stored.lineSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
            val fields = line.split('\t')
            if (fields.size < 3) return@mapNotNull null
            Entry(
                name = fields[1],
                url = fields[2],
                enabled = fields[0] == "1",
                hash = fields.getOrElse(3) { "" },
                etag = fields.getOrElse(4) { "" },
            )
        }
        .filter { it.url.isNotBlank() }
        .toList()

    fun serialize(entries: List<Entry>): String = entries.joinToString("\n") { entry ->
        listOf(
            if (entry.enabled) "1" else "0",
            entry.name.replace('\t', ' ').replace('\n', ' '),
            entry.url.trim(),
            entry.hash,
            entry.etag.replace('\t', ' ').replace('\n', ' '),
        ).joinToString("\t")
    }

    /**
     * Loads the table, migrating the old single address once. The
     * legacy values are cleared as part of the migration: an empty
     * table is also what "user deleted every row" looks like, and
     * leaving the old address behind would resurrect it on the
     * next load.
     */
    fun load(profile: AppPrefs.Profile): List<Entry> {
        val stored = profile.customDictUrls.getValue()
        if (stored.isNotBlank()) {
            clearLegacy(profile)
            return parse(stored)
        }
        val oldUrl = profile.customDictUrl.getValue().trim()
        if (oldUrl.isEmpty() || oldUrl == OLD_DEFAULT_URL) {
            clearLegacy(profile)
            return emptyList()
        }
        val migrated = listOf(
            Entry(
                name = profile.customDictName.getValue().trim(),
                url = oldUrl,
                enabled = true,
                hash = profile.lastCustomDictHash.getValue(),
            ),
        )
        save(profile, migrated)
        return migrated
    }

    fun save(profile: AppPrefs.Profile, entries: List<Entry>) {
        profile.customDictUrls.setValue(serialize(entries))
        clearLegacy(profile)
    }

    private fun clearLegacy(profile: AppPrefs.Profile) {
        if (profile.customDictUrl.getValue().isNotEmpty()) {
            profile.customDictUrl.setValue("")
        }
        if (profile.customDictName.getValue().isNotEmpty()) {
            profile.customDictName.setValue("")
        }
        if (profile.lastCustomDictHash.getValue().isNotEmpty()) {
            profile.lastCustomDictHash.setValue("")
        }
    }
}
