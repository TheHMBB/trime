/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.symbol

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class LiquidAdapterTest :
    BehaviorSpec({
        Given("a 1080px wide screen, 32dp keys and 3dp margins at 2.75 density") {
            Then("ten columns fit and stretch to fill the width") {
                // single 88px, margin 8px: inner 1064, cell 104, 10 columns,
                // item 106 - 16 = 90px; 10 * (90 + 16) + 16 padding = 1076.
                liquidItemWidthPx(1080, 88, 8) shouldBe 90
            }
        }

        Given("the old 60dp keys with 5dp margins") {
            Then("five columns still fill the width instead of leaving a blank strip") {
                // single 165px, margin 14px: inner 1052, cell 193, 5 columns,
                // item 210 - 28 = 182px.
                liquidItemWidthPx(1080, 165, 14) shouldBe 182
            }
        }

        Given("degenerate inputs") {
            Then("the configured width is kept") {
                liquidItemWidthPx(0, 88, 8) shouldBe 88
                liquidItemWidthPx(1080, 0, 8) shouldBe 0
            }
            Then("a screen narrower than one cell still yields one column") {
                liquidItemWidthPx(100, 88, 8) shouldBe 68
            }
        }
    })
