/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class FloatingKeyboardGeometryTest :
    BehaviorSpec({
        given("the floating card mode transition interpolation") {
            `when`("the fraction is at either end") {
                then("it returns the resting values") {
                    FloatingKeyboardGeometry.lerp(100f, 300f, 0f) shouldBe 100f
                    FloatingKeyboardGeometry.lerp(100f, 300f, 1f) shouldBe 300f
                }
            }

            `when`("the fraction is in between") {
                then("it returns the value between the resting values") {
                    FloatingKeyboardGeometry.lerp(100f, 300f, 0.25f) shouldBe 150f
                    FloatingKeyboardGeometry.lerp(300f, 100f, 0.25f) shouldBe 250f
                }
            }

            `when`("the fraction overshoots") {
                then("it stays within the resting values") {
                    FloatingKeyboardGeometry.lerp(100f, 300f, -0.5f) shouldBe 100f
                    FloatingKeyboardGeometry.lerp(100f, 300f, 1.5f) shouldBe 300f
                }
            }
        }
    })
