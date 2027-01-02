/*
 * SPDX-FileCopyrightText: 2027 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class LockReturnKeyboardTest :
    StringSpec({
        "lock keyboard is returned to under the schema it was remembered in" {
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "rime_frost_bigkey") shouldBe
                "rime_frost_bigkey"
        }

        "lock keyboard from another schema is not returned to" {
            // The reported bug: big-key layout remembered, then Wubi active.
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "wubi86") shouldBe ""
            // Every other schema is a victim the same way, not just Wubi.
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "rime_frost") shouldBe ""
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "rime_frost_t9") shouldBe ""
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "english") shouldBe ""
            lockReturnKeyboard("rime_frost_bigkey", "rime_frost_bigkey", "wubi_trad") shouldBe ""
        }

        "a lock keyboard chosen manually under the current schema is kept" {
            lockReturnKeyboard("rime_frost_bigkey", "wubi86", "wubi86") shouldBe "rime_frost_bigkey"
            lockReturnKeyboard("letter", "wubi86", "wubi86") shouldBe "letter"
        }

        "no remembered lock keyboard falls back" {
            lockReturnKeyboard("", "", "wubi86") shouldBe ""
            lockReturnKeyboard("", "wubi86", "wubi86") shouldBe ""
        }
    })
