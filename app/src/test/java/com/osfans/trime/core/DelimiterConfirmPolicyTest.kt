/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import com.osfans.trime.core.DelimiterConfirmPolicy.Action
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DelimiterConfirmPolicyTest :
    BehaviorSpec({
        given("the delimiter key with a highlighted candidate") {
            `when`("the candidate is a multi-character word") {
                then("it is locked") {
                    DelimiterConfirmPolicy.decide(true, 0, "你好") shouldBe Action.LOCK
                }
            }
            `when`("the candidate is a single-character first candidate") {
                then("it falls back to a plain delimiter") {
                    DelimiterConfirmPolicy.decide(true, 0, "系") shouldBe Action.PLAIN_DELIMITER
                }
            }
            `when`("the user highlighted a single character explicitly") {
                then("it is locked") {
                    DelimiterConfirmPolicy.decide(true, 3, "西") shouldBe Action.LOCK
                }
            }
            `when`("force segmentation is off") {
                then("it always falls back to a plain delimiter") {
                    DelimiterConfirmPolicy.decide(false, 0, "你好") shouldBe Action.PLAIN_DELIMITER
                    DelimiterConfirmPolicy.decide(false, 3, "西") shouldBe Action.PLAIN_DELIMITER
                }
            }
            `when`("there is no candidate") {
                then("it falls back to a plain delimiter") {
                    DelimiterConfirmPolicy.decide(true, 0, null) shouldBe Action.PLAIN_DELIMITER
                    DelimiterConfirmPolicy.decide(true, 0, "") shouldBe Action.PLAIN_DELIMITER
                }
            }
        }
    })
