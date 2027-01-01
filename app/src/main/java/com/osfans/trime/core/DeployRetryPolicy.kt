/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

/** Outcome of one deployment attempt. */
enum class DeployOutcome {
    SUCCESS,
    FAILURE,
    TIMEOUT,
}

/**
 * A failed deployment is retried once after re-syncing: the usual cause is a
 * file that had not landed in the user data dir yet when librime compiled the
 * schemas, which the next sync fixes. A timeout is not retried, so a hung
 * deployment cannot turn into two consecutive five-minute waits.
 */
object DeployRetryPolicy {
    fun shouldRetry(
        outcome: DeployOutcome,
        attempt: Int,
        maxAttempts: Int,
    ): Boolean = outcome == DeployOutcome.FAILURE && attempt < maxAttempts
}
