/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.bar.ui

import android.content.Context
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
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
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setTextColor(scope.colors.candidateTextColor)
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

    // The query is rendered with a blinking cursor spliced in, a highlight
    // over the whole text while it is selected, and an underline under the
    // composing part — the search box should read as a real input field.
    private var queryText = ""
    private var cursorPos = 0
    private var selectedAll = false
    private var composingStart = 0
    private var composingEnd = 0
    private var cursorOn = true
    private var blinking = false

    private val blinkRunnable =
        object : Runnable {
            override fun run() {
                if (!blinking) return
                cursorOn = !cursorOn
                render()
                queryLabel.postDelayed(this, BLINK_MS)
            }
        }

    init {
        queryLabel.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (blinking) restartBlink()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    queryLabel.removeCallbacks(blinkRunnable)
                }
            },
        )
        render()
    }

    fun setQuery(
        text: String,
        cursor: Int,
        selectedAll: Boolean,
        composingStart: Int,
        composingEnd: Int,
    ) {
        queryText = text
        cursorPos = cursor.coerceIn(0, text.length)
        this.selectedAll = selectedAll
        this.composingStart = composingStart.coerceIn(0, text.length)
        this.composingEnd = composingEnd.coerceIn(this.composingStart, text.length)
        // Any edit or cursor move shows the cursor solid again, like an editor.
        if (blinking) restartBlink() else render()
    }

    fun setBlinking(on: Boolean) {
        if (blinking == on) return
        blinking = on
        if (on) {
            restartBlink()
        } else {
            queryLabel.removeCallbacks(blinkRunnable)
            cursorOn = true
            render()
        }
    }

    private fun restartBlink() {
        queryLabel.removeCallbacks(blinkRunnable)
        cursorOn = true
        render()
        if (queryLabel.isAttachedToWindow) {
            queryLabel.postDelayed(blinkRunnable, BLINK_MS)
        }
    }

    private fun render() {
        val colors = scope.colors
        val builder = SpannableStringBuilder()
        if (queryText.isEmpty()) {
            builder.append(CURSOR)
            builder.setSpan(
                ForegroundColorSpan(if (cursorOn) colors.candidateTextColor else Color.TRANSPARENT),
                0,
                1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            val hintStart = builder.length
            builder.append(ctx.getString(R.string.clipboard_search_hint))
            builder.setSpan(
                ForegroundColorSpan(
                    Color.argb(
                        140,
                        Color.red(colors.candidateTextColor),
                        Color.green(colors.candidateTextColor),
                        Color.blue(colors.candidateTextColor),
                    ),
                ),
                hintStart,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            queryLabel.text = builder
            return
        }
        builder.append(queryText)
        if (composingEnd > composingStart) {
            builder.setSpan(
                UnderlineSpan(),
                composingStart,
                composingEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        if (selectedAll) {
            builder.setSpan(
                BackgroundColorSpan(colors.hilitedCandidateBackColor),
                0,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            builder.setSpan(
                ForegroundColorSpan(colors.hilitedCandidateTextColor),
                0,
                builder.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        } else {
            builder.insert(cursorPos, CURSOR)
            builder.setSpan(
                ForegroundColorSpan(if (cursorOn) colors.candidateTextColor else Color.TRANSPARENT),
                cursorPos,
                cursorPos + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        queryLabel.text = builder
    }

    fun refreshColors() {
        cancelButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
        queryLabel.setTextColor(scope.colors.candidateTextColor)
        clearButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
        doneButton.imageDrawable?.setTint(scope.colors.candidateTextColor)
        render()
    }

    private companion object {
        const val CURSOR = "▏"
        const val BLINK_MS = 530L
    }
}
