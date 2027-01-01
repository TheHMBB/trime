/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class SeedDataTest :
    BehaviorSpec({
        Given("bundled English top-up refresh") {
            When("the seed dictionary is newer") {
                Then("it refreshes the existing copy") {
                    SeedData.shouldRefresh(
                        "english.dict.yaml",
                        "name: english\nversion: \"20261227-2\"\n",
                        "name: english\nversion: \"20261227\"\n",
                    ) shouldBe true
                }
            }

            When("the seed dictionary is the same or older") {
                Then("the existing copy is kept") {
                    SeedData.shouldRefresh(
                        "english.dict.yaml",
                        "version: \"20261227\"\n",
                        "version: \"20261227\"\n",
                    ) shouldBe false
                    SeedData.shouldRefresh(
                        "english.dict.yaml",
                        "version: \"20261227\"\n",
                        "version: \"20261227-2\"\n",
                    ) shouldBe false
                }
            }

            When("the file is not a bundled English file") {
                Then("it is never refreshed") {
                    SeedData.shouldRefresh(
                        "rime_frost_t9.schema.yaml",
                        "version: \"2\"\n",
                        "version: \"1\"\n",
                    ) shouldBe false
                }
            }

            When("the emoji table is the previous bundled copy") {
                Then("it refreshes to the expanded table") {
                    SeedData.shouldRefresh(
                        "opencc/emoji.txt",
                        "new table",
                        "old table",
                        mapOf("opencc/emoji.txt" to setOf("0456d38536cc9846c3b6adbc2b37cd79c013848303f9fe190827bbe3881a0601")),
                    ) shouldBe true
                }
            }

            When("the emoji table was edited by the user") {
                Then("it is never overwritten") {
                    SeedData.shouldRefresh(
                        "opencc/emoji.txt",
                        "new table",
                        "my own table",
                        mapOf("opencc/emoji.txt" to setOf("0456d38536cc9846c3b6adbc2b37cd79c013848303f9fe190827bbe3881a0601")),
                    ) shouldBe false
                }
            }

            When("the t9 preedit helper is the previous bundled copy") {
                Then("it refreshes, but a user-edited copy is kept") {
                    val hashes = mapOf(
                        "lua/t9_preedit.lua" to setOf(
                            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                        ),
                    )
                    SeedData.shouldRefresh("lua/t9_preedit.lua", "new", "hello", hashes) shouldBe true
                    SeedData.shouldRefresh("lua/t9_preedit.lua", "new", "mine", hashes) shouldBe false
                }
            }

            When("the English algebra files are the previous bundled copies") {
                Then("they refresh, but user-edited copies are kept") {
                    // sha256("hello"), standing in for the registered
                    // hash of the previous bundled content.
                    val hashes = mapOf(
                        "melt_eng_algebra_common.yaml" to setOf(
                            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                        ),
                        "melt_eng_t9.schema.yaml" to setOf(
                            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                        ),
                    )
                    SeedData.shouldRefresh("melt_eng_algebra_common.yaml", "new", "hello", hashes) shouldBe true
                    SeedData.shouldRefresh("melt_eng_algebra_common.yaml", "new", "mine", hashes) shouldBe false
                    SeedData.shouldRefresh("melt_eng_t9.schema.yaml", "new", "hello", hashes) shouldBe true
                    SeedData.shouldRefresh("melt_eng_t9.schema.yaml", "new", "mine", hashes) shouldBe false
                }
            }

            When("the Lua helper changed") {
                Then("it refreshes by content") {
                    SeedData.shouldRefresh(
                        "lua/english_spacer.lua",
                        "new",
                        "old",
                    ) shouldBe true
                    SeedData.shouldRefresh(
                        "lua/english_spacer.lua",
                        "same",
                        "same",
                    ) shouldBe false
                }
            }
        }

        Given("seed top-up skip marker") {
            When("the marker matches this version and all files are present") {
                Then("the zip scan is skipped") {
                    SeedData.shouldSkipTopUp("20270113", 20270113, true) shouldBe true
                }
            }

            When("the app was updated or a top-up file is missing") {
                Then("the scan runs again") {
                    SeedData.shouldSkipTopUp("20270112", 20270113, true) shouldBe false
                    SeedData.shouldSkipTopUp("20270113", 20270113, false) shouldBe false
                    SeedData.shouldSkipTopUp(null, 20270113, true) shouldBe false
                }
            }
        }
    })
