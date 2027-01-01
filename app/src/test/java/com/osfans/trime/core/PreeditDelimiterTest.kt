/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class PreeditDelimiterTest :
    BehaviorSpec({
        Given("nine-key preedit without the typed delimiter") {
            When("the delimiter was just pressed") {
                Then("it is appended for display") {
                    PreeditDelimiter.displayPreedit("ni hao", "64426'") shouldBe "ni hao'"
                    PreeditDelimiter.displayPreedit("你好", "64426'") shouldBe "你好'"
                }
            }
            When("typing continues after a locked segment") {
                Then("it sits between the locked text and the syllables") {
                    PreeditDelimiter.displayPreedit("你好shi jie", "64426'744543") shouldBe
                        "你好'shi jie"
                }
            }
            When("typing continues in plain mode") {
                Then("it sits after the syllable it terminated") {
                    PreeditDelimiter.displayPreedit("ni hao shi jie", "64426'744543") shouldBe
                        "ni hao' shi jie"
                    PreeditDelimiter.displayPreedit("xi an", "94'26") shouldBe "xi' an"
                }
            }
            When("the preedit already shows it or none was typed") {
                Then("it is left alone") {
                    PreeditDelimiter.displayPreedit("ni hao'", "64426'") shouldBe "ni hao'"
                    PreeditDelimiter.displayPreedit("ni hao", "64426") shouldBe "ni hao"
                }
            }
        }
        Given("a raw-input commit from Enter") {
            When("it ends with the delimiter") {
                Then("the bare delimiter is stripped") {
                    PreeditDelimiter.stripRawCommit("64426'", "64426'") shouldBe "64426"
                    PreeditDelimiter.stripRawCommit("nihao'", "nihao'") shouldBe "nihao"
                }
            }
            When("the commit is candidate text or a lone apostrophe") {
                Then("it is left alone") {
                    PreeditDelimiter.stripRawCommit("你好", "64426'") shouldBe "你好"
                    PreeditDelimiter.stripRawCommit("'", "'") shouldBe "'"
                }
            }
        }
    })
