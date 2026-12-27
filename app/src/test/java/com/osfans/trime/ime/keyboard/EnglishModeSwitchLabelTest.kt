/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class EnglishModeSwitchLabelTest :
    BehaviorSpec({
        Given("the language key in the English schema") {
            When("completion is on (ascii_mode off)") {
                Then("it is labelled 補全, not 中文") {
                    KeyAction.englishModeSwitchLabel("english", "ascii_mode", false) shouldBe "補全"
                }
            }

            When("raw letters are on (ascii_mode on)") {
                Then("it is labelled 直出, not 西文") {
                    KeyAction.englishModeSwitchLabel("english", "ascii_mode", true) shouldBe "直出"
                }
            }

            When("a T9 key carries a letter-group label") {
                Then("it stays visible in ASCII and punctuation modes") {
                    KeyAction.useCustomKeyLabel("ABC", false, false) shouldBe true
                    KeyAction.useCustomKeyLabel("ABC", false, true) shouldBe true
                    KeyAction.useCustomKeyLabel("ABC", true, true) shouldBe true
                }
            }

            When("a punctuation key carries a Chinese label") {
                Then("ASCII modes still hide it for the ASCII glyph") {
                    KeyAction.useCustomKeyLabel("，", false, false) shouldBe true
                    KeyAction.useCustomKeyLabel("，", false, true) shouldBe false
                    KeyAction.useCustomKeyLabel("，", true, false) shouldBe false
                }
            }

            When("the key is in a Chinese schema or toggles something else") {
                Then("the preset states still apply") {
                    KeyAction.englishModeSwitchLabel("wubi86", "ascii_mode", false) shouldBe null
                    KeyAction.englishModeSwitchLabel("english", "full_shape", false) shouldBe null
                }
            }
        }
    })
