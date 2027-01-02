/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import com.osfans.trime.ime.page.InputRoute

/**
 * One clipboard search in progress. While [active], the keyboard page is
 * shown and everything the user commits is captured into [query] instead of
 * reaching the host editor; the service checks this object on its commit,
 * composing, backspace and return paths. Finishing hands the query back to
 * the clipboard page, which filters the tab the search started from.
 *
 * The query behaves like a small single-line editor of its own — cursor,
 * select-all and undo/redo included — so the keyboard's edit keys keep
 * working on the search box instead of leaking into the host editor. That
 * covers the backspace swipe presets in particular: swipe up sends
 * Control+a then BackSpace (select all, delete) and swipe down sends
 * Control+z, Control+a, End (undo, select all, cursor to end).
 */
object ClipboardSearchSession {
    var active = false
        private set
    var tab = 0
        private set
    var query = ""
        private set
    var composing = ""
        private set

    /** Cursor position within [query]; composing text renders at the cursor. */
    var cursor = 0
        private set

    /** Whether the whole query is selected (Control+a). */
    var selectedAll = false
        private set

    /** Called on every query/composing change and on start/finish/cancel. */
    var onChanged: (() -> Unit)? = null

    /** Set by the clipboard page; invoked with the final query on finish. */
    var onFinish: ((tab: Int, query: String) -> Unit)? = null

    /** Set by the clipboard page; invoked when the user cancels. */
    var onCancel: ((tab: Int) -> Unit)? = null

    /**
     * Set by the clipboard page; invoked when the session ends by navigating
     * back to the clipboard page, so the filter applies without the page
     * having to navigate anywhere itself.
     */
    var onApplyFilter: ((tab: Int, query: String) -> Unit)? = null

    private data class Snapshot(val query: String, val cursor: Int)

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()

    /** Query with the composing text spliced in at the cursor, for display. */
    val displayText: String
        get() = query.substring(0, cursor) + composing + query.substring(cursor)

    /** Cursor position within [displayText] (after the composing text). */
    val displayCursor: Int get() = cursor + composing.length

    /** Composing range within [displayText], for the preedit underline. */
    val composingStart: Int get() = cursor
    val composingEnd: Int get() = cursor + composing.length

    fun start(tab: Int) {
        this.tab = tab
        reset()
        active = true
        onChanged?.invoke()
    }

    private fun reset() {
        query = ""
        composing = ""
        cursor = 0
        selectedAll = false
        undoStack.clear()
        redoStack.clear()
    }

    private fun pushUndo() {
        undoStack.addLast(Snapshot(query, cursor))
        if (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        redoStack.clear()
    }

    fun append(text: String) {
        if (!active || text.isEmpty()) return
        pushUndo()
        if (selectedAll) {
            query = text
            cursor = text.length
            selectedAll = false
        } else {
            query = query.substring(0, cursor) + text + query.substring(cursor)
            cursor += text.length
        }
        composing = ""
        onChanged?.invoke()
    }

    fun setComposing(text: String) {
        if (!active) return
        if (text.isNotEmpty() && selectedAll) {
            // Typing over a selection replaces it, as in a real editor.
            pushUndo()
            query = ""
            cursor = 0
            selectedAll = false
        }
        composing = text
        onChanged?.invoke()
    }

    /**
     * Backspace within the query. With everything selected this clears the
     * whole query (the second half of the swipe-up preset); composing text
     * is rime's to edit, so a plain backspace leaves it alone.
     */
    fun backspace() {
        if (!active) return
        if (selectedAll) {
            if (query.isEmpty() && composing.isEmpty()) {
                selectedAll = false
                onChanged?.invoke()
                return
            }
            pushUndo()
            query = ""
            composing = ""
            cursor = 0
            selectedAll = false
            onChanged?.invoke()
            return
        }
        if (composing.isNotEmpty() || cursor == 0) return
        pushUndo()
        val from = query.offsetByCodePoints(cursor, -1)
        query = query.removeRange(from, cursor)
        cursor = from
        onChanged?.invoke()
    }

    fun forwardDelete() {
        if (!active || composing.isNotEmpty()) return
        if (selectedAll) {
            backspace()
            return
        }
        if (cursor >= query.length) return
        pushUndo()
        val to = query.offsetByCodePoints(cursor, 1)
        query = query.removeRange(cursor, to)
        onChanged?.invoke()
    }

    /** The clear (✕) button; undoable like any other deletion. */
    fun clear() {
        if (!active || (query.isEmpty() && composing.isEmpty())) return
        pushUndo()
        query = ""
        composing = ""
        cursor = 0
        selectedAll = false
        onChanged?.invoke()
    }

    fun selectAll() {
        if (!active || query.isEmpty()) return
        selectedAll = true
        cursor = query.length
        onChanged?.invoke()
    }

    /** Drops the selection, leaving the cursor where it is (the end). */
    fun deselect() {
        if (!active || !selectedAll) return
        selectedAll = false
        onChanged?.invoke()
    }

    /** The selected text for copy, or null when nothing is selected. */
    fun selectedText(): String? = if (active && selectedAll && query.isNotEmpty()) query else null

    /** Cuts the selection and returns it, or null when nothing is selected. */
    fun cut(): String? {
        val text = selectedText() ?: return null
        pushUndo()
        query = ""
        composing = ""
        cursor = 0
        selectedAll = false
        onChanged?.invoke()
        return text
    }

    fun moveCursor(delta: Int) {
        if (!active) return
        selectedAll = false
        cursor = try {
            query.offsetByCodePoints(cursor, delta)
        } catch (e: IndexOutOfBoundsException) {
            if (delta < 0) 0 else query.length
        }
        onChanged?.invoke()
    }

    fun moveHome() {
        if (!active) return
        selectedAll = false
        cursor = 0
        onChanged?.invoke()
    }

    fun moveEnd() {
        if (!active) return
        selectedAll = false
        cursor = query.length
        onChanged?.invoke()
    }

    /** Control+Left/Right: jump to the previous/next word boundary. */
    fun moveWord(forward: Boolean) {
        if (!active) return
        selectedAll = false
        var i = cursor
        if (forward) {
            while (i < query.length && query[i].isWhitespace()) i++
            while (i < query.length && !query[i].isWhitespace()) i++
        } else {
            while (i > 0 && query[i - 1].isWhitespace()) i--
            while (i > 0 && !query[i - 1].isWhitespace()) i--
        }
        cursor = i
        onChanged?.invoke()
    }

    /** Restores the query from before the last edit. True when it did. */
    fun undo(): Boolean {
        if (!active || undoStack.isEmpty()) return false
        redoStack.addLast(Snapshot(query, cursor))
        val snapshot = undoStack.removeLast()
        query = snapshot.query
        cursor = snapshot.cursor.coerceIn(0, query.length)
        composing = ""
        selectedAll = false
        onChanged?.invoke()
        return true
    }

    fun redo(): Boolean {
        if (!active || redoStack.isEmpty()) return false
        undoStack.addLast(Snapshot(query, cursor))
        val snapshot = redoStack.removeLast()
        query = snapshot.query
        cursor = snapshot.cursor.coerceIn(0, query.length)
        composing = ""
        selectedAll = false
        onChanged?.invoke()
        return true
    }

    fun finish() {
        if (!active) return
        active = false
        val finalQuery = query
        reset()
        onChanged?.invoke()
        onFinish?.invoke(tab, finalQuery)
    }

    fun cancel() {
        if (!active) return
        active = false
        reset()
        onChanged?.invoke()
        onCancel?.invoke(tab)
    }

    /**
     * Ends the session because the user left the keyboard page without
     * finishing or cancelling explicitly. Returning to the clipboard page
     * applies the filter; leaving anywhere else (emoji, switches, hiding
     * the keyboard, switching apps) cancels, so a session can never linger
     * and capture typing meant for the host editor. The expanded candidates
     * page is part of typing the query, so it keeps the session.
     */
    fun abandonForRoute(route: InputRoute) {
        if (!active) return
        when (route) {
            InputRoute.Keyboard, InputRoute.Candidates -> Unit
            is InputRoute.Clipboard -> abandon(applyFilter = true)
            else -> abandon(applyFilter = false)
        }
    }

    /** Ends the session silently; no navigation callbacks fire. */
    fun abandon(applyFilter: Boolean) {
        if (!active) return
        active = false
        val finalQuery = query
        reset()
        onChanged?.invoke()
        if (applyFilter) onApplyFilter?.invoke(tab, finalQuery)
    }

    private const val MAX_UNDO = 100
}
