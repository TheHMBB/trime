/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import org.junit.Assert.assertEquals
import org.junit.Test

class PresetScopeTest {
    @Test
    fun `wubi only`() {
        assertEquals(
            WubiDictUpdateWork.PresetScope(wubi = true, pinyin = false),
            WubiDictUpdateWork.scopeFromPaths(setOf("wubi86_frost.dict.yaml")),
        )
    }

    @Test
    fun `pinyin only`() {
        assertEquals(
            WubiDictUpdateWork.PresetScope(wubi = false, pinyin = true),
            WubiDictUpdateWork.scopeFromPaths(
                setOf("cn_dicts/base.dict.yaml", "essay.txt"),
            ),
        )
    }

    @Test
    fun `both and neither`() {
        assertEquals(
            WubiDictUpdateWork.PresetScope(wubi = true, pinyin = true),
            WubiDictUpdateWork.scopeFromPaths(
                setOf("wubi86_frost.dict.yaml", "cn_dicts/8105.dict.yaml"),
            ),
        )
        assertEquals(
            WubiDictUpdateWork.PresetScope(wubi = false, pinyin = false),
            WubiDictUpdateWork.scopeFromPaths(emptySet()),
        )
    }
}
