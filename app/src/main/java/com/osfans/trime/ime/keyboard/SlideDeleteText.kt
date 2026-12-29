/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import java.text.BreakIterator

/**
 * Text slicing for slide-delete (backspace swipe left to delete, swipe
 * right to restore).
 *
 * The editor APIs count UTF-16 code units, so deleting a fixed single
 * unit splits surrogate pairs (CJK extension characters such as
 * U+30EDD) and multi-unit emoji, leaving a lone surrogate in the
 * editor that gets sanitized to a replacement character; restoring the
 * buffered half then yields mojibake. Always delete and restore a
 * whole grapheme cluster instead.
 */
internal object SlideDeleteText {

    /** The last grapheme cluster of [text], or "" when [text] is empty. */
    fun lastCluster(text: CharSequence): String {
        if (text.isEmpty()) return ""
        val iterator = BreakIterator.getCharacterInstance()
        val string = text.toString()
        iterator.setText(string)
        val end = iterator.last()
        val start = iterator.previous()
        return if (start == BreakIterator.DONE) string else string.substring(start, end)
    }
}
