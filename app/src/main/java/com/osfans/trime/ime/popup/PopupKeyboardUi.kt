/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.osfans.trime.ime.popup

import android.content.Context
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.ViewOutlineProvider
import android.widget.Space
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.isVisible
import com.mikepenz.iconics.IconicsDrawable
import com.mikepenz.iconics.utils.sizeDp
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.GeneralStyle
import com.osfans.trime.ime.core.AutoScaleTextView
import com.osfans.trime.ime.keyboard.KeyboardPage
import com.osfans.trime.ime.keyboard.isIconFont
import com.osfans.trime.ime.keyboard.toIconName
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.view
import splitties.views.gravityCenter
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * @param ctx [Context]
 * @param scope [ThemeScope]
 * @param outerBounds bound [Rect] of [PopupDelegate] root view.
 * @param triggerBounds bound [Rect] of popup trigger view. Used to calculate free space of both sides and
 * determine column order. See [focusColumn] and [columnOrder].
 * @param onDismissSelf callback when popup keyboard wants to close
 * @param radius popup keyboard and key radius
 * @param keyWidth key width in popup keyboard
 * @param keyHeight key height in popup keyboard
 * @param popupHeight popup preview view height. Used to transform gesture coordinate from
 * trigger view to popup keyboard view. See [offsetX] and [offsetY].
 * @param keys character to commit when triggered
 * @param labels symbols to show on keys
 */
class PopupKeyboardUi(
    override val ctx: Context,
    scope: ThemeScope,
    outerBounds: Rect,
    triggerBounds: Rect,
    onDismissSelf: PopupContainerUi.() -> Unit = {},
    private val radius: Float,
    private val keyWidth: Int,
    private val keyHeight: Int,
    private val popupHeight: Int,
    private val keys: List<String>,
    private val labels: List<String>,
    layout: GeneralStyle.PopupLayout = GeneralStyle.PopupLayout.CENTER,
) : PopupContainerUi(ctx, scope, outerBounds, triggerBounds, onDismissSelf) {

    val theme: Theme get() = scope.theme

    // Reading layout (style popup_layout: reading): items display in config
    // order top-to-bottom, left-to-right, and the first item is focused by
    // default. Used by the big-key final menus, whose config order is
    // frequency order, so the most frequent final is pre-selected.
    private val readingLayout = layout == GeneralStyle.PopupLayout.READING

    inner class PopupKeyUi(val text: String) : Ui {
        override val ctx: Context = this@PopupKeyboardUi.ctx

        val textView = view(::AutoScaleTextView) {
            scaleMode = AutoScaleTextView.Mode.Proportional
            textSize = theme.style.popupTextSize
            setTextColor(scope.colors.popupTextColor)
            typeface = theme.fonts.popup
        }

        val imageView = view(::AppCompatImageView) {}

        override val root = frameLayout {
            add(
                textView,
                lParams {
                    gravity = gravityCenter
                },
            )
            add(
                imageView,
                lParams {
                    gravity = gravityCenter
                },
            )
        }

        init {
            if (text.isIconFont) {
                imageView.setImageDrawable(
                    IconicsDrawable(ctx, text.toIconName()).apply {
                        sizeDp = theme.style.popupTextSize.toInt()
                        colorFilter = PorterDuffColorFilter(scope.colors.popupTextColor, PorterDuff.Mode.SRC_IN)
                    },
                )
                imageView.isVisible = true
                textView.isVisible = false
            } else {
                textView.text = text
                textView.isVisible = true
                imageView.isVisible = false
            }
        }
    }

    private val inactiveBackground = GradientDrawable().apply {
        cornerRadius = radius
        setColor(scope.colors.popupBackColor)
    }

    private val focusBackground = GradientDrawable().apply {
        cornerRadius = radius
        setColor(scope.colors.hilitedPopupBackColor)
    }

    private val rowCount: Int
    private val columnCount: Int

    // those 2 variables meas initial focus row/column during initialization
    private val focusRow: Int
    private val focusColumn: Int

    init {
        val keyCount: Float = keys.size.toFloat()
        rowCount = ceil(keyCount / 5).toInt()
        columnCount = ceil(keyCount / rowCount).toInt()

        if (readingLayout) {
            // Internal row 0 is the bottom visual row; first item sits top-left.
            focusRow = rowCount - 1
            focusColumn = 0
        } else {
            focusRow = 0
            focusColumn = calcInitialFocusedColumn(columnCount, keyWidth, outerBounds, triggerBounds)
        }
    }

    /**
     * Offset on X axis made up of 2 parts:
     *  1. from trigger view bounds left to popup entry view left
     *  2. from left-most column to initial focused column
     *
     * Offset on Y axis made up of 2 parts as well:
     *  1. from trigger view top to popup entry view top
     *  2. from top-most row to initial focused row (bottom row)
     *
     * ```
     *                    c───┬───┬───┐
     *                    │   │ 4 │ 5 │
     *                 ┌─ ├───p───┼───┤ ─┐
     *   popupKeyHeight│  │ 3 │ 1 │ 2 │  │
     *                 └─ └───┼───┼───┘  │
     *                        │   │      │popupHeight
     *                 ┌───── │o─┐│      │
     *  bounds.height()│      ││a││      │
     *                 └───── └┴─┴┘ ─────┘
     * ```
     * o: trigger view top-left origin
     *
     * p: popup preview ([PopupEntryUi]) top-left origin
     *
     * c: container view top-left origin
     *
     * Applying only `1.` parts of both X and Y offset, the origin should transform from `o` to `p`.
     * `2.` parts of both offset transform it from `p` to `c`.
     */
    override val offsetX: Int
        get() {
            val desired = ((triggerBounds.width() - keyWidth) / 2) - (keyWidth * focusColumn)
            if (!readingLayout) return desired
            // Keep the whole menu inside the outer bounds; with focus at the
            // top-left the menu extends right from the trigger otherwise.
            val maxLeft = maxOf(outerBounds.left, outerBounds.right - columnCount * keyWidth)
            val left = (triggerBounds.left + desired).coerceIn(outerBounds.left, maxLeft)
            return left - triggerBounds.left
        }

    // Lift the menu one popup-key height above its original position so the
    // finger does not occlude it; selection is relative, see onChangeFocus.
    private val liftY = keyHeight
    override val offsetY =
        (triggerBounds.height() - popupHeight) - (keyHeight * (rowCount - 1)) - liftY

    private val columnOrder = createColumnOrder(columnCount, focusColumn)

    /**
     * row with smaller index displays at bottom.
     * for example, keyOrders array:
     * ```
     * [[2, 0, 1, 3], [6, 4, 5, 7]]
     * ```
     * displays as
     * ```
     * | 6 | 4 | 5 | 7 |
     * | 2 | 0 | 1 | 3 |
     * ```
     * in which `0` indicates default focus
     */
    private val keyOrders = if (readingLayout) {
        // Visual top row holds the first items; internal row 0 is bottom.
        Array(rowCount) { row ->
            IntArray(columnCount) { col -> (rowCount - 1 - row) * columnCount + col }
        }
    } else {
        Array(rowCount) { row ->
            IntArray(columnCount) { col -> row * columnCount + columnOrder[col] }
        }
    }

    private var focusedIndex = keyOrders[focusRow][focusColumn]

    // Relative slide-to-select state: selection follows finger movement
    // deltas, not absolute position, so it stays controllable wherever
    // the finger is on screen.
    private var focusRowCurrent = focusRow
    private var focusColumnCurrent = focusColumn
    private var lastFocusX: Float? = null
    private var lastFocusY: Float? = null
    private var accumulatedX = 0f
    private var accumulatedY = 0f
    private val columnStep = keyWidth * 0.8f
    private val rowStep = keyHeight * 0.8f

    private val keyUis = labels.map { label ->
        val displayLabel =
            if (label.length == 1 && label[0].code < 128) {
                label
            } else {
                theme.resolveAction(label).getLabel(KeyboardPage.currentKeyboard)
            }

        PopupKeyUi(displayLabel)
    }

    init {
        markFocus(focusedIndex)
    }

    override val root = verticalLayout root@{
        background = inactiveBackground
        outlineProvider = ViewOutlineProvider.BACKGROUND
        elevation = dp(2f)
        // add rows in reverse order, because newly added view shows at bottom
        for (i in rowCount - 1 downTo 0) {
            val order = keyOrders[i]
            add(
                horizontalLayout row@{
                    for (j in 0 until columnCount) {
                        val keyUi = keyUis.getOrNull(order[j])
                        add(keyUi?.root ?: Space(ctx), lParams(keyWidth, keyHeight))
                    }
                },
                lParams(width = matchParent),
            )
        }
    }

    private fun markFocus(index: Int) {
        keyUis.getOrNull(index)?.apply {
            root.background = focusBackground
            val color = scope.colors.hilitedPopupTextColor
            textView.setTextColor(color)
            imageView.drawable?.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        }
    }

    private fun markInactive(index: Int) {
        keyUis.getOrNull(index)?.apply {
            root.background = null
            val color = scope.colors.popupTextColor
            textView.setTextColor(color)
            imageView.drawable?.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        }
    }

    override fun refreshColors() {
        inactiveBackground.setColor(scope.colors.popupBackColor)
        focusBackground.setColor(scope.colors.hilitedPopupBackColor)
        keyUis.forEachIndexed { index, _ ->
            if (index == focusedIndex) markFocus(index) else markInactive(index)
        }
    }

    override fun onChangeFocus(x: Float, y: Float): Boolean {
        // Relative mapping: accumulate finger movement and step the focus
        // one item per step-size travelled. Movement past an edge is
        // discarded instead of banked, so reversing direction anywhere on
        // screen -- top, bottom, far left or right -- immediately moves
        // the selection back; there is no dead zone to travel through and
        // no slide-away cancel. Only releasing ends the long-press.
        val lastX = lastFocusX
        val lastY = lastFocusY
        lastFocusX = x
        lastFocusY = y
        if (lastX == null || lastY == null) return false
        accumulatedX += x - lastX
        accumulatedY += y - lastY
        while (accumulatedX >= columnStep) {
            if (focusColumnCurrent >= columnCount - 1) {
                accumulatedX = 0f
                break
            }
            focusColumnCurrent++
            accumulatedX -= columnStep
        }
        while (accumulatedX <= -columnStep) {
            if (focusColumnCurrent <= 0) {
                accumulatedX = 0f
                break
            }
            focusColumnCurrent--
            accumulatedX += columnStep
        }
        while (accumulatedY <= -rowStep) {
            if (focusRowCurrent >= rowCount - 1) {
                accumulatedY = 0f
                break
            }
            focusRowCurrent++
            accumulatedY += rowStep
        }
        while (accumulatedY >= rowStep) {
            if (focusRowCurrent <= 0) {
                accumulatedY = 0f
                break
            }
            focusRowCurrent--
            accumulatedY -= rowStep
        }
        // The focus cell may be an empty slot in a short last row; settle
        // on the nearest real item in that row.
        if (keyOrders[focusRowCurrent][focusColumnCurrent] >= keyUis.size) {
            focusColumnCurrent = (0 until columnCount)
                .sortedBy { kotlin.math.abs(it - focusColumnCurrent) }
                .first { keyOrders[focusRowCurrent][it] < keyUis.size }
        }
        val newFocus = keyOrders[focusRowCurrent][focusColumnCurrent]
        if (newFocus != focusedIndex) {
            if (focusedIndex >= 0) markInactive(focusedIndex)
            markFocus(newFocus)
            focusedIndex = newFocus
        }
        return false
    }

    override fun onTrigger(): String? = keys.getOrNull(focusedIndex)
}
