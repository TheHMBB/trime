/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.theme.model

import kotlinx.serialization.Serializable

@Serializable
data class PresetKey(
    val command: String = "",
    val option: String = "",
    val select: String = "",
    val toggle: String = "",
    val label: String = "",
    val preview: String? = null,
    val shiftLock: String = "",
    val commit: String = "",
    val text: String = "",
    val sticky: Boolean = false,
    val repeatable: Boolean = false,
    val slideCursor: Boolean = false,
    val slideDelete: Boolean = false,
    // Swipe actions defined once on the preset (e.g. BackSpace swipe up to
    // clear, swipe down to restore) so every layout using the preset, and
    // the liquid keyboard fixed key bar which only names presets, share
    // them. A layout key swipe_* binding overrides the preset one.
    val swipeUp: KeyActionToken? = null,
    val swipeDown: KeyActionToken? = null,
    val swipeLeft: KeyActionToken? = null,
    val swipeRight: KeyActionToken? = null,
    val functional: Boolean = false,
    @Serializable(with = LenientStringListSerializer::class)
    val states: List<String> = emptyList(),
    val send: String = "",
)
