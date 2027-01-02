/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar.ui

import android.content.Context
import android.text.TextUtils
import com.osfans.trime.R
import com.osfans.trime.data.theme.ThemeScope
import splitties.dimensions.dp
import splitties.resources.drawable
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.imageDrawable

/** Search bar shown in the toolbar while a clipboard search captures typing. */
class ClipboardSearchUi(
    override val ctx: Context,
    private val scope: ThemeScope,
) : Ui {
    val cancelButton =
        imageView {
            isFocusable = false
            contentDescription = ctx.getString(R.string.cancel)
            imageDrawable =
                drawable(R.drawable.ic_baseline_search_24)!!.apply {
                    setTint(scope.colors.candidateTextColor)
                }
        }

    val queryLabel =
        textView {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.START
            setTextColor(scope.colors.candidateTextColor)
            hint = ctx.getString(R.string.clipboard_search_hint)
            setHintTextColor(scope.colors.candidateTextColor)
        }

    val clearButton =
        imageView {
            isFocusable = false
            contentDescription = ctx.getString(R.string.clipboard_search_clear)
            imageDrawable = drawable(R.drawable.ic_outline_cancel_24)!!.apply {
                setTint(scope.colors.candidateTextColor)
            }
        }

    val doneButton =
        imageView {
            isFocusable = false
            contentDescription = ctx.getString(R.string.clipboard_search_done)
            imageDrawable = drawable(R.drawable.ic_baseline_check_circle_24)!!.apply {
                setTint(scope.colors.candidateTextColor)
            }
        }

    override val root =
        constraintLayout {
            val spacing = dp(6)
            add(
                cancelButton,
                lParams(dp(20), dp(20)) {
                    startOfParent(spacing)
                    before(queryLabel)
                    centerVertically()
                },
            )
            add(
                queryLabel,
                lParams(matchConstraints, matchParent) {
                    after(cancelButton, spacing)
                    before(clearButton)
                    centerVertically()
                },
            )
            add(
                clearButton,
                lParams(dp(22), dp(22)) {
                    before(doneButton, spacing)
                    centerVertically()
                },
            )
            add(
                doneButton,
                lParams(dp(22), dp(22)) {
                    endOfParent(spacing)
                    centerVertically()
                },
            )
        }

    fun refreshColors() {
        cancelButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
        queryLabel.setTextColor(scope.colors.candidateTextColor)
        queryLabel.setHintTextColor(scope.colors.candidateTextColor)
        clearButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
        doneButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
    }
}
