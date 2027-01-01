/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

/**
 * Keeps the syllable delimiter (') visible and out of committed text.
 *
 * Nine-key schemas replace the candidate preedit with its spelling comment
 * (lua t9_preedit), which drops the delimiter the user typed: the raw input
 * carries it, the displayed preedit does not, and Enter (express_editor
 * commits the raw input) then surprises the user with a bare apostrophe.
 * The bundled lua is fixed too, but existing users may still run the old
 * copy, so the app layer restores the delimiter for display and strips a
 * trailing one from a raw-input commit.
 */
object PreeditDelimiter {
    fun displayPreedit(preedit: String?, rawInput: String): String? {
        if (preedit.isNullOrEmpty() || '\'' !in rawInput || '\'' in preedit) return preedit
        if (rawInput.endsWith('\'')) return preedit + '\''
        val delimiterPos = rawInput.indexOf('\'')
        // Locked segment: preedit is confirmed text followed by the next
        // segment's syllables; the delimiter sits between them.
        val lockedEnd = preedit.indexOfFirst { it.code < 128 }
        if (lockedEnd > 0) {
            return preedit.substring(0, lockedEnd) + '\'' + preedit.substring(lockedEnd)
        }
        // Plain syllable stream: insert after the syllable whose cumulative
        // letter count matches the digits typed before the delimiter
        // (ni hao' shi jie). No exact match, no guess.
        val syllables = preedit.split(' ')
        if (syllables.any { syllable -> syllable.any { !it.isLetter() } }) return preedit
        var cumulative = 0
        for ((index, syllable) in syllables.withIndex()) {
            cumulative += syllable.length
            if (cumulative == delimiterPos) {
                return (
                    syllables.take(index + 1).joinToString(" ") + '\'' +
                        if (index + 1 < syllables.size) {
                            " " + syllables.drop(index + 1).joinToString(" ")
                        } else {
                            ""
                        }
                    )
            }
            if (cumulative > delimiterPos) break
        }
        return preedit
    }

    /**
     * Enter in express_editor commits the raw input verbatim. A trailing
     * delimiter is a segmentation mark, not content, so drop it when the
     * commit is exactly the raw input the user had typed.
     */
    fun stripRawCommit(commitText: String?, rawInputBefore: String): String? {
        if (commitText.isNullOrEmpty() || commitText != rawInputBefore) return commitText
        val stripped = commitText.trimEnd('\'')
        return if (stripped.isNotEmpty() && stripped.length < commitText.length) {
            stripped
        } else {
            commitText
        }
    }
}
