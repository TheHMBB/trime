/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

/** Wraps a user query as a contains-match LIKE pattern, escaping wildcards. */
internal fun likePattern(query: String): String = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
