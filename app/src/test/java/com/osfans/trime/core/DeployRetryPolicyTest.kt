/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DeployRetryPolicyTest :
    BehaviorSpec({
        given("a deployment attempt") {
            `when`("the first of two attempts fails") {
                then("it is retried after re-syncing") {
                    DeployRetryPolicy.shouldRetry(DeployOutcome.FAILURE, 1, 2) shouldBe true
                }
            }

            `when`("the last attempt fails") {
                then("it is not retried again") {
                    DeployRetryPolicy.shouldRetry(DeployOutcome.FAILURE, 2, 2) shouldBe false
                    DeployRetryPolicy.shouldRetry(DeployOutcome.FAILURE, 1, 1) shouldBe false
                }
            }

            `when`("an attempt succeeds or times out") {
                then("it is never retried") {
                    DeployRetryPolicy.shouldRetry(DeployOutcome.SUCCESS, 1, 2) shouldBe false
                    DeployRetryPolicy.shouldRetry(DeployOutcome.TIMEOUT, 1, 2) shouldBe false
                }
            }
        }
    })
