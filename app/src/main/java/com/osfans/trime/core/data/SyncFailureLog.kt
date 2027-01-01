/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import java.io.File
import java.time.Instant

/**
 * Records per-file external-sync failures next to the librime logs.
 *
 * Sync is deliberately fault-tolerant per file: one unreadable entry is skipped
 * and retried on the next sync instead of aborting the whole import. Without a
 * record, that skip is invisible from outside the app, and the following deploy
 * can fail on the missing file with no hint why. This file is written into the
 * user data logs directory, so the next sync exports it to the external tree.
 *
 * Only relative paths are recorded, and absolute paths / content URIs are
 * stripped from exception messages, so the exported file carries no device
 * paths.
 */
object SyncFailureLog {
    const val FILE_NAME = "sync-failures.txt"

    data class Entry(
        val path: String,
        val error: Throwable,
    )

    private val absolutePath = Regex("""(/storage|/data|content://)\S*""")

    fun sanitize(message: String?): String = message
        ?.replace(absolutePath, "<path>")
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        .orEmpty()

    fun format(
        failures: List<Entry>,
        timestampMillis: Long,
    ): String = buildString {
        appendLine("sync failures=${failures.size} time=${Instant.ofEpochMilli(timestampMillis)}")
        failures.forEach { (path, error) ->
            val detail = sanitize(error.message)
            append(path)
            append(": ")
            append(error.javaClass.simpleName)
            if (detail.isNotEmpty()) {
                append(": ")
                append(detail)
            }
            appendLine()
        }
    }

    /**
     * Writes [failures] to `logs/sync-failures.txt` under [logsDir], or removes
     * the file when there were none so a stale record cannot mislead later.
     * The removal propagates to the external tree on the next sync through the
     * usual deletion handling.
     */
    fun write(
        logsDir: File,
        failures: List<Entry>,
        timestampMillis: Long = System.currentTimeMillis(),
    ) {
        val file = File(logsDir, FILE_NAME)
        if (failures.isEmpty()) {
            file.delete()
            return
        }
        logsDir.mkdirs()
        file.writeText(format(failures, timestampMillis))
    }
}
