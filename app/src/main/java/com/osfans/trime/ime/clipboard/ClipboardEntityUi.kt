/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.content.Context
import android.net.Uri
import android.text.TextUtils
import android.view.View
import android.widget.ImageView
import com.osfans.trime.R
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.keyboard.GestureFrame
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.setPaddingDp

class ClipboardEntityUi(
    override val ctx: Context,
    private val scope: ThemeScope,
) : Ui {
    private val theme: Theme get() = scope.theme

    val textView =
        textView {
            minLines = 1
            maxLines = 4
            textSize = (theme.style.keyTextSize * 0.7f).coerceIn(13f, 15f)
            typeface = theme.fonts.key
            setPaddingDp(8, 4, 8, 4)
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(scope.colors.keyTextColor)
        }

    val thumb =
        imageView {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8).toFloat())
                }
            }
            clipToOutline = true
        }

    val check =
        imageView {
            visibility = View.GONE
            imageDrawable = drawable(R.drawable.ic_baseline_check_circle_24)
        }

    val pin =
        imageView {
            imageDrawable =
                drawable(R.drawable.ic_baseline_push_pin_24)!!.apply {
                    setTint(scope.colors.keySymbolColor)
                    setAlpha(0.3f)
                }
        }

    // The minimum height lives here rather than on the root: the root is a
    // FrameLayout, which leaves a single match_parent child at its wrapped
    // height, so one-line entries would sit at the top of the row.
    val layout =
        constraintLayout {
            minHeight = dp(72)
            add(
                thumb,
                lParams(0, 0) {
                    startOfParent()
                    endOfParent()
                    topOfParent()
                    dimensionRatio = "1:1"
                },
            )
            add(
                textView,
                lParams(matchParent, wrapContent) {
                    centerVertically()
                },
            )
            add(
                check,
                lParams(dp(20), dp(20)) {
                    topOfParent(dp(4))
                    endOfParent(dp(4))
                },
            )
            add(
                pin,
                lParams(dp(12), dp(12)) {
                    bottomOfParent(dp(2))
                    endOfParent(dp(2))
                },
            )
        }

    override val root =
        GestureFrame(ctx).apply {
            isClickable = true
            background =
                scope.decorDrawable(
                    "key_back_color",
                    "key_border_color",
                    dp(theme.style.keyBorder),
                    dp(theme.style.roundCorner),
                )
            add(layout, lParams(matchParent, wrapContent))
            layoutParams = lParams(matchParent, wrapContent) { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        }

    fun setEntity(
        text: String,
        pinned: Boolean,
    ) {
        textView.text = text
        textView.visibility = View.VISIBLE
        thumb.visibility = View.GONE
        pin.visibility = if (pinned) View.VISIBLE else View.GONE
    }

    fun setImageEntity(
        uri: Uri,
        pinned: Boolean,
    ) {
        textView.visibility = View.GONE
        thumb.visibility = View.VISIBLE
        ThumbnailLoader.load(thumb, uri, 512)
        pin.visibility = if (pinned) View.VISIBLE else View.GONE
    }

    /** Selection-mode marker: solid accent when picked, faint otherwise. */
    fun setSelectionState(selecting: Boolean, selected: Boolean) {
        check.visibility = if (selecting) View.VISIBLE else View.GONE
        if (selecting) {
            check.drawable?.apply {
                setTint(scope.colors.candidateTextColor)
                alpha = if (selected) 255 else 64
            }
        }
    }

    /** Restyles the row after a scheme switch. */
    fun refreshColors() {
        textView.setTextColor(scope.colors.keyTextColor)
        pin.drawable?.setTint(scope.colors.keySymbolColor)
        root.background =
            scope.decorDrawable(
                "key_back_color",
                "key_border_color",
                ctx.dp(theme.style.keyBorder),
                ctx.dp(theme.style.roundCorner),
            )
    }
}
