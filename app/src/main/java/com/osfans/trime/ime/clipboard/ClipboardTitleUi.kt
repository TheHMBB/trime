/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.content.Context
import android.view.View
import com.osfans.trime.R
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.bar.ui.ToolButton
import com.osfans.trime.ime.core.InputTabLayout
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent

class ClipboardTitleUi(override val ctx: Context, private val scope: ThemeScope) : Ui {
    private val theme: Theme get() = scope.theme

    val tabLayout = InputTabLayout(ctx)

    val searchButton = ToolButton(ctx, R.drawable.ic_baseline_search_24, scope)
    val selectButton = ToolButton(ctx, R.drawable.ic_baseline_check_circle_24, scope)
    val deleteAllButton = ToolButton(ctx, R.drawable.ic_baseline_delete_sweep_24, scope)

    // Selection-mode controls, hidden until multi-select starts.
    val cancelSelectButton = ToolButton(ctx, R.drawable.ic_outline_cancel_24, scope)
    val selectedCountLabel = textView {
        textSize = theme.style.candidateTextSize
        typeface = theme.fonts.candidate
        setTextColor(scope.colors.keyTextColor)
    }
    val selectAllButton = ToolButton(ctx, R.drawable.ic_baseline_select_all_24, scope)
    val deleteSelectedButton = ToolButton(ctx, R.drawable.ic_baseline_delete_24, scope)

    // Active search filter for the current tab; tap clears it.
    val filterLabel = textView {
        visibility = View.GONE
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        textSize = theme.style.candidateTextSize
        typeface = theme.fonts.candidate
        setTextColor(scope.colors.keyTextColor)
    }

    private val size = theme.style.run { candidateViewHeight + commentHeight }

    override val root = constraintLayout {
        add(
            tabLayout,
            lParams(wrapContent, dp(size)) {
                startOfParent()
                centerVertically()
            },
        )
        add(
            deleteAllButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                endOfParent()
            },
        )
        add(
            selectButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                before(deleteAllButton)
            },
        )
        add(
            searchButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                before(selectButton)
            },
        )
        add(
            filterLabel,
            lParams(wrapContent, wrapContent) {
                centerVertically()
                after(tabLayout, dp(8))
                before(searchButton)
                constrainedWidth = true
            },
        )
        add(
            cancelSelectButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                startOfParent()
            },
        )
        add(
            selectedCountLabel,
            lParams(wrapContent, wrapContent) {
                centerVertically()
                after(cancelSelectButton, dp(4))
            },
        )
        add(
            deleteSelectedButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                endOfParent()
            },
        )
        add(
            selectAllButton,
            lParams(dp(size), dp(size)) {
                centerVertically()
                before(deleteSelectedButton)
            },
        )
    }

    init {
        searchButton.contentDescription = ctx.getString(R.string.clipboard_search)
        selectButton.contentDescription = ctx.getString(R.string.clipboard_multi_select)
        deleteAllButton.contentDescription = ctx.getString(R.string.delete_all)
        cancelSelectButton.contentDescription = ctx.getString(R.string.cancel)
        selectAllButton.contentDescription = ctx.getString(R.string.clipboard_select_all)
        deleteSelectedButton.contentDescription = ctx.getString(R.string.delete)
        setSelecting(false, 0)
    }

    fun setSelecting(selecting: Boolean, count: Int) {
        tabLayout.visibility = if (selecting) View.GONE else View.VISIBLE
        searchButton.visibility = if (selecting) View.GONE else View.VISIBLE
        selectButton.visibility = if (selecting) View.GONE else View.VISIBLE
        deleteAllButton.visibility = if (selecting) View.GONE else View.VISIBLE
        cancelSelectButton.visibility = if (selecting) View.VISIBLE else View.GONE
        selectedCountLabel.visibility = if (selecting) View.VISIBLE else View.GONE
        selectAllButton.visibility = if (selecting) View.VISIBLE else View.GONE
        deleteSelectedButton.visibility = if (selecting) View.VISIBLE else View.GONE
        if (selecting) {
            selectedCountLabel.text = ctx.getString(R.string.clipboard_selected_count, count)
            selectedCountLabel.setTextColor(scope.colors.keyTextColor)
        }
    }

    fun setFilter(query: String) {
        filterLabel.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        if (query.isNotEmpty()) {
            filterLabel.text = ctx.getString(R.string.clipboard_search_filter, query)
            filterLabel.setTextColor(scope.colors.keyTextColor)
        }
    }

    fun refreshColors() {
        filterLabel.setTextColor(scope.colors.keyTextColor)
        searchButton.refreshColors()
        selectButton.refreshColors()
        deleteAllButton.refreshColors()
        cancelSelectButton.refreshColors()
        selectAllButton.refreshColors()
        deleteSelectedButton.refreshColors()
        selectedCountLabel.setTextColor(scope.colors.keyTextColor)
    }
}
