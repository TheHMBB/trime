/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DictUpdateBudgetTest :
    BehaviorSpec({
        val start = 1_000_000L
        val budget = 4 * 60 * 1000L

        given("a dictionary update run") {
            `when`("custom addresses are enabled") {
                then("the preset gets at most half the download budget") {
                    WubiDictUpdateWork.presetDeadlineMs(
                        start,
                        budget,
                        hasCustomEntries = true,
                    ) shouldBe start + budget / 2
                }
            }

            `when`("no custom addresses are enabled") {
                then("the preset may use the whole download budget") {
                    WubiDictUpdateWork.presetDeadlineMs(
                        start,
                        budget,
                        hasCustomEntries = false,
                    ) shouldBe start + budget
                }
            }
        }
    })
