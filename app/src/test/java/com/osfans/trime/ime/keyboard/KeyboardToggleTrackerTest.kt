/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class KeyboardToggleTrackerTest :
    BehaviorSpec({
        given("the main keyboard") {
            `when`("the emoji entry is tapped") {
                then("it opens the emoji keyboard") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("bqrw1", current = "default", main = "default") shouldBe "bqrw1"
                }
            }
        }

        given("the emoji keyboard opened from the main keyboard") {
            `when`("the emoji entry is tapped again") {
                then("it returns to the main keyboard") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("bqrw1", current = "default", main = "default")
                    tracker.resolve("bqrw1", current = "bqrw1", main = "default") shouldBe "default"
                }
            }

            `when`("the user paged deeper before tapping the entry again") {
                then("it still returns to the main keyboard") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("bqrw1", current = "default", main = "default")
                    tracker.resolve("bqrw2", current = "bqrw1", main = "default") shouldBe "bqrw2"
                    tracker.resolve("bqrw1", current = "bqrw2", main = "default") shouldBe "default"
                }
            }
        }

        given("the emoji keyboard with its category tabs") {
            `when`("the selected category tab is tapped again inside the keyboard") {
                then("it stays, and the toolbar entry can still toggle back") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("bqrw1", current = "default", main = "default")
                    tracker.resolve(
                        "bqrw1",
                        current = "bqrw1",
                        main = "default",
                        allowToggle = false,
                    ) shouldBe "bqrw1"
                    tracker.resolve("bqrw1", current = "bqrw1", main = "default") shouldBe "default"
                }
            }
        }

        given("a secondary keyboard entered without the tracker") {
            `when`("its own entry is tapped") {
                then("it returns to the main keyboard") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("number", current = "number", main = "default") shouldBe "default"
                }
            }
        }

        given("the main keyboard is a schema layout") {
            `when`("toggling back from emoji") {
                then("it returns to that layout, not the generic default") {
                    val tracker = KeyboardToggleTracker()
                    tracker.resolve("bqrw1", current = "rime_frost_t9", main = "rime_frost_t9")
                    tracker.resolve(
                        "bqrw1",
                        current = "bqrw1",
                        main = "rime_frost_t9",
                    ) shouldBe "rime_frost_t9"
                }
            }
        }
    })
