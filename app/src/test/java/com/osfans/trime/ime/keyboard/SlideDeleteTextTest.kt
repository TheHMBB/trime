/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

/**
 * Slide-delete must take a whole grapheme cluster: taking a single
 * UTF-16 code unit splits surrogate pairs and emoji sequences, and
 * restoring the buffered half produces mojibake.
 */
class SlideDeleteTextTest :
    BehaviorSpec({
        given("text before the cursor") {
            `when`("it ends with a CJK extension character (surrogate pair)") {
                then("the whole character is taken, not half of it") {
                    // U+30EDD, the character bai reported as mojibake.
                    SlideDeleteText.lastCluster("五笔\uD883\uDEDD") shouldBe "\uD883\uDEDD"
                    SlideDeleteText.lastCluster("\uD883\uDEDD") shouldBe "\uD883\uDEDD"
                }
            }
            `when`("it ends with emoji sequences") {
                then("ZWJ, flag, skin-tone and keycap sequences stay whole") {
                    SlideDeleteText.lastCluster("a👨‍👩‍👧‍👦") shouldBe "👨‍👩‍👧‍👦"
                    SlideDeleteText.lastCluster("a🇨🇳") shouldBe "🇨🇳"
                    SlideDeleteText.lastCluster("a👍🏽") shouldBe "👍🏽"
                    SlideDeleteText.lastCluster("a1️⃣") shouldBe "1️⃣"
                    SlideDeleteText.lastCluster("a😀") shouldBe "😀"
                }
            }
            `when`("it ends with a combining character") {
                then("the base letter and its mark are taken together") {
                    SlideDeleteText.lastCluster("xe\u0301") shouldBe "e\u0301"
                }
            }
            `when`("it is plain Chinese or ASCII") {
                then("exactly one character is taken") {
                    SlideDeleteText.lastCluster("输入法") shouldBe "法"
                    SlideDeleteText.lastCluster("abc") shouldBe "c"
                    SlideDeleteText.lastCluster("a ") shouldBe " "
                }
            }
            `when`("it is empty") {
                then("nothing is taken") {
                    SlideDeleteText.lastCluster("") shouldBe ""
                }
            }
        }
    })
