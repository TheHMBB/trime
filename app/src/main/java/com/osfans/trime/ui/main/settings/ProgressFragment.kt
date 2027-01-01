/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package com.osfans.trime.ui.main.settings

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.ui.main.MainViewModel
import kotlinx.coroutines.launch
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.horizontalMargin
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.styles.AndroidStyles
import splitties.views.dsl.core.verticalMargin

abstract class ProgressFragment : Fragment() {
    private lateinit var root: FrameLayout

    @Volatile
    protected var isInitialized = false
        private set

    abstract suspend fun initialize(): View

    /** Optional explanation shown under the spinner while [initialize] runs. */
    protected open val loadingTextRes: Int? = null

    protected val viewModel: MainViewModel by activityViewModels()

    protected val rime
        get() = viewModel.rime

    final override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = requireContext()
        .frameLayout {
            val androidStyles = AndroidStyles(requireContext())
            add(
                LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(
                        androidStyles.progressBar.default { isIndeterminate = true },
                        LinearLayout.LayoutParams(matchParent, dp(20)).apply {
                            horizontalMargin = dp(26)
                        },
                    )
                    loadingTextRes?.let { res ->
                        addView(
                            TextView(requireContext()).apply {
                                setText(res)
                                gravity = Gravity.CENTER
                            },
                            LinearLayout.LayoutParams(matchParent, ViewGroup.LayoutParams.WRAP_CONTENT)
                                .apply {
                                    horizontalMargin = dp(26)
                                    verticalMargin = dp(12)
                                },
                        )
                    }
                },
                lParams {
                    width = matchParent
                    verticalMargin = dp(20)
                },
            )
        }.also { root = it }

    final override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?,
    ) {
        lifecycleScope.launch {
            val newView = initialize().apply { alpha = 0f }
            isInitialized = true
            root.removeAllViews()
            root.addView(newView)
            newView.animate().setDuration(150L).alphaBy(1f)
        }
    }
}
