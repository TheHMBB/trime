/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.symbol

import android.content.Context
import android.view.ViewGroup
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.chad.library.adapter4.BaseQuickAdapter
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.LiquidKeyboard
import com.osfans.trime.ime.core.AutoScaleTextView
import splitties.dimensions.dp
import splitties.views.gravityCenter

class LiquidAdapter(
    private val scope: ThemeScope,
    private val onItemClick: LiquidKeyboard.KeyItem.(Int) -> Unit,
) : BaseQuickAdapter<LiquidKeyboard.KeyItem, LiquidAdapter.ViewHolder>() {
    inner class ViewHolder(
        val ui: LiquidItemUi,
    ) : RecyclerView.ViewHolder(ui.root)

    override fun onCreateViewHolder(
        context: Context,
        parent: ViewGroup,
        viewType: Int,
    ): ViewHolder {
        val ui = LiquidItemUi(context, scope)
        ui.mainText.apply {
            scaleMode = AutoScaleTextView.Mode.Proportional
            gravity = gravityCenter
            updateLayoutParams {
                val marginPx = context.dp(scope.theme.liquidKeyboard.marginX).toInt()
                val availablePx = parent.width.takeIf { it > 0 }
                    ?: context.resources.displayMetrics.widthPixels
                width = liquidItemWidthPx(
                    availablePx,
                    context.dp(scope.theme.liquidKeyboard.singleWidth),
                    marginPx,
                )
            }
        }
        return ViewHolder(ui)
    }

    override fun onBindViewHolder(
        holder: ViewHolder,
        position: Int,
        item: LiquidKeyboard.KeyItem?,
    ) {
        item ?: return
        holder.ui.refreshColors()
        holder.ui.mainText.text = item.text
        holder.ui.root.setOnClickListener {
            onItemClick.invoke(item, position)
        }
    }
}

/**
 * Width for one liquid-keyboard item. [singleWidthPx] acts as the minimum
 * key width that decides how many columns fit; the actual width then
 * stretches so the columns fill the available width exactly instead of
 * leaving a blank strip on the right when the fixed width does not divide
 * the screen. Margins are the per-side item decoration, and the list itself
 * is padded by one margin on each side.
 */
internal fun liquidItemWidthPx(
    availableWidthPx: Int,
    singleWidthPx: Int,
    marginPx: Int,
): Int {
    if (availableWidthPx <= 0 || singleWidthPx <= 0) return singleWidthPx
    val innerPx = availableWidthPx - marginPx * 2
    val cellPx = singleWidthPx + marginPx * 2
    val columns = maxOf(1, innerPx / cellPx)
    return maxOf(1, innerPx / columns - marginPx * 2)
}
