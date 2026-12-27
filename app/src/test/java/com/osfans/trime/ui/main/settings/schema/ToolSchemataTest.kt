// SPDX-FileCopyrightText: 2015 - 2026 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.ui.main.settings.schema

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class ToolSchemataTest :
    BehaviorSpec({
        Given("a schema with a block dependencies list") {
            val text =
                """
                schema:
                  schema_id: rime_frost
                  name: 白霜拼音
                  dependencies:
                    - melt_eng        # 英文输入
                    - radical_pinyin  # 部件拆字
                    - rime_frost_aux
                switches:
                  - name: ascii_mode
                """.trimIndent()
            Then("all declared dependencies are parsed") {
                ToolSchemata.parseDependencies(text) shouldBe
                    setOf("melt_eng", "radical_pinyin", "rime_frost_aux")
            }
        }

        Given("a schema with an inline dependencies list") {
            val text =
                """
                schema:
                  schema_id: wubi86
                  dependencies: [pinyin_simp, "stroke"]
                """.trimIndent()
            Then("inline dependencies are parsed") {
                ToolSchemata.parseDependencies(text) shouldBe setOf("pinyin_simp", "stroke")
            }
        }

        Given("a schema without dependencies") {
            val text =
                """
                schema:
                  schema_id: rime_frost_aux
                  name: 白霜单字辅码
                translator:
                  dictionary: rime_frost_aux
                """.trimIndent()
            Then("nothing is parsed") {
                ToolSchemata.parseDependencies(text) shouldBe emptySet()
            }
        }

        Given("list items after the dependencies block") {
            val text =
                """
                schema:
                  dependencies:
                    - melt_eng
                  author:
                    - someone
                """.trimIndent()
            Then("only the dependencies block is collected") {
                ToolSchemata.parseDependencies(text) shouldBe setOf("melt_eng")
            }
        }
    })
