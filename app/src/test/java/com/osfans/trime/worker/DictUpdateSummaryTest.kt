/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DictUpdateSummaryTest :
    BehaviorSpec({
        given("a run summary") {
            `when`("encoding and decoding") {
                then("preset failure with custom success survives the round trip") {
                    val summary = WubiDictUpdateWork.RunSummary(
                        preset = WubiDictUpdateWork.Outcome.FAILED,
                        custom = WubiDictUpdateWork.CustomOutcomeCounts(updated = 1),
                        deployFailed = false,
                    )
                    WubiDictUpdateWork.decodeSummary(
                        WubiDictUpdateWork.encodeSummary(summary),
                    ) shouldBe summary
                }

                then("no custom addresses stays distinguishable from zero counts") {
                    val summary = WubiDictUpdateWork.RunSummary(
                        preset = WubiDictUpdateWork.Outcome.UPDATED,
                        custom = null,
                        deployFailed = true,
                    )
                    WubiDictUpdateWork.decodeSummary(
                        WubiDictUpdateWork.encodeSummary(summary),
                    ) shouldBe summary
                }

                then("skipped preset survives the round trip") {
                    val summary = WubiDictUpdateWork.RunSummary(
                        preset = null,
                        custom = WubiDictUpdateWork.CustomOutcomeCounts(upToDate = 1),
                        deployFailed = false,
                    )
                    WubiDictUpdateWork.decodeSummary(
                        WubiDictUpdateWork.encodeSummary(summary),
                    ) shouldBe summary
                }

                then("garbage decodes to null instead of crashing settings") {
                    WubiDictUpdateWork.decodeSummary("") shouldBe null
                    WubiDictUpdateWork.decodeSummary("v1|NOPE|-|0") shouldBe null
                    WubiDictUpdateWork.decodeSummary("v1|FAILED|1,2|0") shouldBe null
                }
            }

            `when`("deciding the one-line up-to-date message") {
                then("both sides up to date collapses to one line") {
                    WubiDictUpdateWork.allUpToDate(
                        WubiDictUpdateWork.RunSummary(
                            WubiDictUpdateWork.Outcome.UP_TO_DATE,
                            WubiDictUpdateWork.CustomOutcomeCounts(upToDate = 2),
                            deployFailed = false,
                        ),
                    ) shouldBe true
                }

                then("preset failure with custom up to date does not collapse") {
                    WubiDictUpdateWork.allUpToDate(
                        WubiDictUpdateWork.RunSummary(
                            WubiDictUpdateWork.Outcome.FAILED,
                            WubiDictUpdateWork.CustomOutcomeCounts(upToDate = 1),
                            deployFailed = false,
                        ),
                    ) shouldBe false
                }

                then("skipped preset with custom up to date collapses") {
                    WubiDictUpdateWork.allUpToDate(
                        WubiDictUpdateWork.RunSummary(
                            null,
                            WubiDictUpdateWork.CustomOutcomeCounts(upToDate = 1),
                            deployFailed = false,
                        ),
                    ) shouldBe true
                }

                then("a pending deploy failure does not collapse") {
                    WubiDictUpdateWork.allUpToDate(
                        WubiDictUpdateWork.RunSummary(
                            WubiDictUpdateWork.Outcome.UP_TO_DATE,
                            null,
                            deployFailed = true,
                        ),
                    ) shouldBe false
                }
            }
        }

        given("custom outcome counts") {
            `when`("shortening for the settings summary") {
                then("mixed success and failure is partial, not plain failure") {
                    WubiDictUpdateWork.customShort(
                        WubiDictUpdateWork.CustomOutcomeCounts(updated = 2, failed = 1),
                    ) shouldBe WubiDictUpdateWork.CustomShort.PARTIAL_FAILED
                }

                then("all failed is plain failure") {
                    WubiDictUpdateWork.customShort(
                        WubiDictUpdateWork.CustomOutcomeCounts(failed = 2),
                    ) shouldBe WubiDictUpdateWork.CustomShort.FAILED
                }

                then("deferred rows are reported as not fully checked") {
                    WubiDictUpdateWork.customShort(
                        WubiDictUpdateWork.CustomOutcomeCounts(upToDate = 1, deferred = 1),
                    ) shouldBe WubiDictUpdateWork.CustomShort.DEFERRED
                }
            }
        }
    })
