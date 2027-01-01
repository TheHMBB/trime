/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

/**
 * Decides what the delimiter (分词) key does with the highlighted candidate.
 *
 * A multi-character word, or a candidate the user explicitly highlighted
 * (non-first), is locked in as a confirmed segment so later input cannot
 * re-optimise it away. A single-character first candidate falls back to a
 * plain delimiter: locking it would break syllable splitting such as
 * xi'an （西安）, where the first candidate for xi is not the intended
 * character.
 *
 * The whole locking behaviour is opt-in (the 强制分词 setting, off by
 * default): pinyin users expect the delimiter to only split syllables and
 * let the sentence re-optimise, so with the setting off this always falls
 * back to a plain delimiter.
 */
object DelimiterConfirmPolicy {
    enum class Action { LOCK, PLAIN_DELIMITER }

    fun decide(enabled: Boolean, highlightedIndex: Int, candidateText: String?): Action {
        if (!enabled) return Action.PLAIN_DELIMITER
        if (candidateText.isNullOrEmpty()) return Action.PLAIN_DELIMITER
        if (highlightedIndex > 0) return Action.LOCK
        val codePoints = candidateText.codePointCount(0, candidateText.length)
        return if (codePoints >= 2) Action.LOCK else Action.PLAIN_DELIMITER
    }
}
