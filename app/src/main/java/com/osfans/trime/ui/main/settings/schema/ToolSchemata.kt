/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings.schema

import com.osfans.trime.core.data.DataManager
import com.osfans.trime.core.data.UserDataManager

/**
 * Schemata that only serve as dependencies of a main schema (aux-code
 * lookup, English mixing, radical reverse lookup, pinyin reverse lookup
 * for Wubi). The enable dialog hides them by default so new users are
 * not confused, with a "show all" entry for anyone who wants them.
 *
 * Detection is not limited to the bundled set: any schema that another
 * schema file declares under `schema/dependencies` counts as a tool
 * schema, so user-installed packages get the same treatment.
 */
internal object ToolSchemata {
    // Bundled tool schemata, hidden even if the main schema that depends
    // on them was removed by the user.
    private val bundledToolIds =
        setOf(
            "pinyin_simp",
            "rime_frost_aux",
            "melt_eng",
            "radical_pinyin",
            "melt_eng_t9",
        )

    private val idPattern = Regex("[A-Za-z0-9_.-]+")

    fun hiddenIds(): Set<String> {
        val declared =
            listOf(UserDataManager.userDataDir, DataManager.sharedDataDir)
                .flatMap { dir ->
                    dir
                        .listFiles { file -> file.isFile && file.name.endsWith(".schema.yaml") }
                        ?.toList()
                        ?: emptyList()
                }.flatMap { file ->
                    val id = file.name.removeSuffix(".schema.yaml")
                    val dependencies =
                        runCatching { parseDependencies(file.readText()) }
                            .getOrDefault(emptySet())
                    dependencies - id
                }.toSet()
        return bundledToolIds + declared
    }

    internal fun parseDependencies(text: String): Set<String> {
        val result = mutableSetOf<String>()
        var dependenciesIndent = -1
        for (rawLine in text.lineSequence()) {
            val line = rawLine.substringBefore('#')
            if (line.isBlank()) continue
            val indent = line.length - line.trimStart().length
            val trimmed = line.trim()
            if (dependenciesIndent >= 0) {
                if (indent > dependenciesIndent && trimmed.startsWith("-")) {
                    val id = trimmed.removePrefix("-").trim().trim('"', '\'')
                    if (idPattern.matches(id)) result.add(id)
                    continue
                }
                dependenciesIndent = -1
            }
            if (trimmed.startsWith("dependencies:")) {
                val rest = trimmed.removePrefix("dependencies:").trim()
                when {
                    rest.isEmpty() -> dependenciesIndent = indent

                    rest.startsWith("[") ->
                        rest
                            .trim('[', ']')
                            .split(',')
                            .map { it.trim().trim('"', '\'') }
                            .filter { idPattern.matches(it) }
                            .forEach(result::add)
                }
            }
        }
        return result
    }
}
