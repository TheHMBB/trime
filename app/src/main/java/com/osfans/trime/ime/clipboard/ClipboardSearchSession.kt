/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

/**
 * One clipboard search in progress. While [active], the keyboard page is
 * shown and everything the user commits is captured into [query] instead of
 * reaching the host editor; the service checks this object on its commit,
 * composing, backspace and return paths. Finishing hands the query back to
 * the clipboard page, which filters the tab the search started from.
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

    /** Called on every query/composing change and on start/finish/cancel. */
    var onChanged: (() -> Unit)? = null

    /** Set by the clipboard page; invoked with the final query on finish. */
    var onFinish: ((tab: Int, query: String) -> Unit)? = null

    /** Set by the clipboard page; invoked when the user cancels. */
    var onCancel: ((tab: Int) -> Unit)? = null

    val displayText: String get() = query + composing

    fun start(tab: Int) {
        this.tab = tab
        query = ""
        composing = ""
        active = true
        onChanged?.invoke()
    }

    fun append(text: String) {
        if (!active || text.isEmpty()) return
        query += text
        composing = ""
        onChanged?.invoke()
    }

    fun setComposing(text: String) {
        if (!active) return
        composing = text
        onChanged?.invoke()
    }

    /** Drops the last committed character; composing is rime's to edit. */
    fun backspace() {
        if (!active || composing.isNotEmpty() || query.isEmpty()) return
        query = query.dropLast(1)
        onChanged?.invoke()
    }

    fun clear() {
        if (!active) return
        query = ""
        composing = ""
        onChanged?.invoke()
    }

    fun finish() {
        if (!active) return
        active = false
        val finalQuery = query
        query = ""
        composing = ""
        onChanged?.invoke()
        onFinish?.invoke(tab, finalQuery)
    }

    fun cancel() {
        if (!active) return
        active = false
        query = ""
        composing = ""
        onChanged?.invoke()
        onCancel?.invoke(tab)
    }
}
