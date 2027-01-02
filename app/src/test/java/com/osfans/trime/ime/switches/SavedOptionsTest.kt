/*
 * SPDX-FileCopyrightText: 2027 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.switches

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class SavedOptionsTest :
    StringSpec({
        val saveOptions = setOf("full_shape", "ascii_punct", "simplification", "extended_charset")

        "saved options persist in global mode" {
            shouldPersistSavedOption("full_shape", saveOptions, perApp = false) shouldBe true
            shouldPersistSavedOption("ascii_punct", saveOptions, perApp = false) shouldBe true
        }

        "options outside save_options never persist" {
            // The toolbar 中/En button toggles ascii_mode through the same
            // path; it must stay session-only.
            shouldPersistSavedOption("ascii_mode", saveOptions, perApp = false) shouldBe false
            shouldPersistSavedOption("emoji", saveOptions, perApp = false) shouldBe false
        }

        "per-app mode never persists" {
            shouldPersistSavedOption("full_shape", saveOptions, perApp = true) shouldBe false
        }
    })
