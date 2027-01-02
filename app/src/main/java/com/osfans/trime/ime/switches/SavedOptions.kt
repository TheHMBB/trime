/*
 * SPDX-FileCopyrightText: 2027 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.switches

import com.osfans.trime.core.RimeApi
import com.osfans.trime.core.RimeConfig
import com.osfans.trime.data.prefs.AppPrefs

/**
 * Whether toggling [option] should also be written under `var/option/` in
 * user.yaml, where librime restores it into every new session (so it
 * survives redeploy). Only options listed in `switcher/save_options`
 * qualify, and never in per-app input-state mode: librime restores the
 * saved value into every app's session, which would hand this app's
 * choice to all the others.
 */
internal fun shouldPersistSavedOption(
    option: String,
    saveOptions: Set<String>,
    perApp: Boolean,
): Boolean = !perApp && option in saveOptions

private val saveOptions: Set<String> by lazy {
    RimeConfig.openConfig("default").use {
        it.getList("switcher/save_options", RimeConfig::getString).toSet()
    }
}

/**
 * Sets a runtime option and, for saved options, persists it the same way
 * regardless of which UI toggled it: the switches page, the toolbar
 * full-shape button and theme toggle keys all land here, so a choice made
 * in one place is not silently reverted by the next redeploy.
 */
suspend fun RimeApi.applySavedOption(
    option: String,
    value: Boolean,
) {
    setRuntimeOption(option, value)
    val perApp = AppPrefs.defaultInstance().general.sharedInputState.getValue().isPerApp()
    if (shouldPersistSavedOption(option, saveOptions, perApp)) {
        RimeConfig.openUserConfig("user").use {
            it.setBool("var/option/$option", value)
            it.save()
        }
    }
}
