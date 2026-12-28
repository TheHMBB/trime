/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class CustomDictUrlsTest :
    BehaviorSpec({
        given("a table of custom dictionary addresses") {
            val entries = listOf(
                CustomDictUrls.Entry(
                    name = "雾凇 8105",
                    url = "https://example.com/8105.dict.yaml",
                    enabled = true,
                    hash = "abc",
                ),
                CustomDictUrls.Entry(
                    name = "",
                    url = "https://example.com/ext.dict.yaml",
                    enabled = false,
                ),
            )

            `when`("serializing and parsing back") {
                then("entries survive the round trip") {
                    CustomDictUrls.parse(CustomDictUrls.serialize(entries)) shouldBe entries
                }
            }
        }

        given("display names") {
            `when`("the user named the row") {
                then("their name wins, capped for display") {
                    CustomDictUrls.displayNameOf(
                        "极点五笔",
                        "https://example.com/wubi86_jidian.dict.yaml",
                    ) shouldBe "极点五笔"
                    CustomDictUrls.displayNameOf(
                        "一二三四五六七八九十甲乙丙",
                        "https://example.com/a.dict.yaml",
                    ) shouldBe "一二三四五六七八九十甲乙…"
                }
            }
            `when`("the user left the name blank") {
                then("the file stem is the name") {
                    CustomDictUrls.displayNameOf(
                        "",
                        "https://example.com/wubi86_jidian.dict.yaml",
                    ) shouldBe "wubi86_jidian"
                }
            }
            `when`("a row recorded its last outcome") {
                then("it survives the round trip, old rows parse empty") {
                    val entry = CustomDictUrls.Entry(
                        name = "坏地址",
                        url = "https://example.invalid/bad.dict.yaml",
                        lastOutcome = "failed",
                    )
                    CustomDictUrls.parse(CustomDictUrls.serialize(listOf(entry)))
                        .single().lastOutcome shouldBe "failed"
                    CustomDictUrls.parse("1\t旧行\thttps://example.com/a.dict.yaml\thash")
                        .single().lastOutcome shouldBe ""
                }
            }
        }

        given("an empty stored table") {
            `when`("parsing") {
                then("no entries, meaning built-in preset") {
                    CustomDictUrls.parse("") shouldBe emptyList()
                }
            }
        }

        given("default.custom.yaml schema_list") {
            val text =
                """
                patch:
                  menu/page_size: 9
                  schema_list:
                    - {schema: wubi86}
                    - {schema: rime_frost} # pinyin
                  other_key: value
                    - {schema: should_not_appear}
                """.trimIndent()

            `when`("parsing enabled schema ids") {
                then("only the schema_list block is read") {
                    WubiDictUpdateWork.parseSchemaList(text) shouldBe
                        setOf("wubi86", "rime_frost")
                }
            }
        }

        given("build/default.yaml schema_list") {
            val text =
                """
                schema_list:
                  - schema: rime_frost_t9
                menu:
                  page_size: 9
                """.trimIndent()

            `when`("parsing enabled schema ids") {
                then("block entries are read") {
                    WubiDictUpdateWork.parseSchemaList(text) shouldBe
                        setOf("rime_frost_t9")
                }
            }
        }

        given("protected main dictionary file names") {
            val dir = java.nio.file.Files.createTempDirectory("dict-protected-test").toFile()

            `when`("checking custom download targets") {
                then("main dictionaries are protected, supplements are not") {
                    WubiDictUpdateWork.isProtectedDictFileName(
                        "wubi86.dict.yaml",
                        dir,
                    ) shouldBe true
                    WubiDictUpdateWork.isProtectedDictFileName(
                        "rime_frost.dict.yaml",
                        dir,
                    ) shouldBe true
                    WubiDictUpdateWork.isProtectedDictFileName(
                        "wubi86_frost.dict.yaml",
                        dir,
                    ) shouldBe false
                    WubiDictUpdateWork.isProtectedDictFileName(
                        "8105.dict.yaml",
                        dir,
                    ) shouldBe false
                }
            }
        }

        given("preset ownership and applicability") {
            val dir = java.nio.file.Files.createTempDirectory("dict-preset-test").toFile()
            java.io.File(dir, "default.custom.yaml").writeText(
                "patch:\n  schema_list:\n    - {schema: wubi86}\n",
            )
            java.io.File(dir, "wubi86.dict.yaml").writeText(
                "---\nname: wubi86\nimport_tables:\n  - wubi86_frost\n...\n",
            )
            java.io.File(dir, "wubi86_frost.dict.yaml").writeText(
                "---\nname: wubi86_frost\n...\n",
            )

            `when`("in preset mode") {
                then("the supplement is owned and auto-updated") {
                    WubiDictUpdateWork.presetManagedFileNames(emptySet())
                        .contains("wubi86_frost.dict.yaml") shouldBe true
                    WubiDictUpdateWork.presetManagedFileNames(emptySet())
                        .contains("essay.txt") shouldBe true
                    WubiDictUpdateWork.presetAutoFileNames(dir, emptySet())
                        .contains("wubi86_frost.dict.yaml") shouldBe true
                    WubiDictUpdateWork.presetAutoFileNames(dir, emptySet())
                        .contains("essay.txt") shouldBe false
                }
            }

            `when`("the supplement is unreferenced") {
                then("it stays owned but is no longer auto-updated") {
                    java.io.File(dir, "wubi86.dict.yaml").writeText(
                        "---\nname: wubi86\n...\n",
                    )
                    WubiDictUpdateWork.presetManagedFileNames(emptySet())
                        .contains("wubi86_frost.dict.yaml") shouldBe true
                    WubiDictUpdateWork.presetAutoFileNames(dir, emptySet())
                        .contains("wubi86_frost.dict.yaml") shouldBe false
                }
            }

            `when`("a custom supplement is enabled") {
                then("the preset still owns and updates its files") {
                    val custom = setOf("8105.dict.yaml")
                    WubiDictUpdateWork.presetManagedFileNames(custom)
                        .contains("wubi86_frost.dict.yaml") shouldBe true
                    WubiDictUpdateWork.presetManagedFileNames(custom)
                        .contains("essay.txt") shouldBe true
                }
            }

            `when`("a custom row targets the supplement itself") {
                then("only that file leaves preset ownership") {
                    val custom = setOf("wubi86_frost.dict.yaml")
                    WubiDictUpdateWork.presetManagedFileNames(custom)
                        .contains("wubi86_frost.dict.yaml") shouldBe false
                    WubiDictUpdateWork.presetManagedFileNames(custom)
                        .contains("essay.txt") shouldBe true
                    WubiDictUpdateWork.presetAutoFileNames(dir, custom)
                        .contains("wubi86_frost.dict.yaml") shouldBe false
                }
            }
        }
    })
