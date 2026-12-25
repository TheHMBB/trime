/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegateFragment

class ClipboardSettingsFragment : PreferenceDelegateFragment(AppPrefs.defaultInstance().clipboard) {

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val pref = screen.findPreference<Preference>(
            AppPrefs.Clipboard.SCREENSHOT_TO_CLIPBOARD,
        ) ?: return
        pref.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true &&
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    Manifest.permission.READ_MEDIA_IMAGES,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_IMAGES), 1)
            }
            true
        }
    }
}
