/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files

class DictImportHelperTest :
    BehaviorSpec({
        fun tempDir(): File = Files.createTempDirectory("dict-manager-test").toFile()

        fun writeDict(
            dir: File,
            name: String,
            header: String,
        ): File = File(dir, "$name.dict.yaml").apply {
            writeText("---\nname: $name\n$header...\nword\tcode\n")
        }

        Given("a main dictionary with list-style import_tables") {
            val dir = tempDir()
            val main = writeDict(
                dir,
                "wubi86",
                "version: \"1.0\"\nimport_tables:\n  - wubi86_frost\n" +
                    "  - extra\ncolumns:\n  - text\n",
            )
            writeDict(dir, "wubi86_frost", "version: \"2.0\"\n")
            writeDict(dir, "extra", "")
            writeDict(dir, "orphan", "")
            File(dir, "wubi86.schema.yaml").writeText(
                "schema:\n  schema_id: wubi86\n  name: \"五笔86\"\ntranslator:\n  dictionary: wubi86\n" +
                    "reverse_lookup:\n  dictionary: pinyin_simp\n",
            )
            writeDict(dir, "pinyin_simp", "")
            File(dir, "pinyin_simp.schema.yaml").writeText(
                "schema:\n  schema_id: pinyin_simp\n  name: \"袖珍拼音\"\ntranslator:\n  dictionary: pinyin_simp\n",
            )

            Then("listDicts reports main, referenced and orphan status") {
                val dicts = DictImportHelper.listDicts(emptySet(), emptySet(), dir)
                dicts.map { it.name } shouldBe
                    listOf("pinyin_simp", "wubi86", "extra", "wubi86_frost", "orphan")
                dicts.first { it.name == "wubi86" }.isMain shouldBe true
                dicts.first { it.name == "wubi86" }.displayName shouldBe "五笔86"
                dicts.first { it.name == "orphan" }.displayName shouldBe "orphan"
                // Auxiliary dictionary referenced by Wubi reverse lookup
                // keeps its own schema name, not the Wubi name.
                dicts.first { it.name == "pinyin_simp" }.displayName shouldBe "袖珍拼音"
                dicts.first { it.name == "wubi86_frost" }.referencedBy shouldBe
                    listOf("wubi86")
                dicts.first { it.name == "wubi86_frost" }.version shouldBe "2.0"
                dicts.first { it.name == "orphan" }.referencedBy shouldBe emptyList()
            }

            Then("removeImport drops one entry and keeps the rest") {
                DictImportHelper.removeImport(main, "extra") shouldBe true
                main.readText().contains("- extra") shouldBe false
                main.readText().contains("- wubi86_frost") shouldBe true
                File(dir, "wubi86.dict.yaml.bak").exists() shouldBe true
            }

            Then("removeImport of the last entry drops the bare key") {
                DictImportHelper.removeImport(main, "wubi86_frost") shouldBe true
                main.readText().contains("import_tables") shouldBe false
                main.readText().contains("columns:") shouldBe true
            }

            Then("removeImport of a missing entry returns false") {
                DictImportHelper.removeImport(main, "orphan") shouldBe false
            }
        }

        Given("a main dictionary with inline import_tables") {
            val dir = tempDir()
            val main = writeDict(dir, "main", "import_tables: [alpha, beta]\n")

            Then("removeImport rewrites the inline list") {
                DictImportHelper.removeImport(main, "alpha") shouldBe true
                main.readText().contains("import_tables: [beta]") shouldBe true
            }

            Then("removing the last inline entry drops the key") {
                DictImportHelper.removeImport(main, "beta") shouldBe true
                main.readText().contains("import_tables") shouldBe false
            }
        }

        Given("a dictionary moved to trash") {
            val dir = tempDir()
            val dict = writeDict(dir, "orphan", "")
            val now = 1_700_000_000_000L

            Then("it lists, restores and refuses to overwrite") {
                DictImportHelper.trashDict(dict, dir, now) shouldBe
                    File(dir, "dict-trash/orphan.dict.yaml.$now")
                dict.exists() shouldBe false
                val trash = DictImportHelper.listTrash(dir)
                trash.size shouldBe 1
                trash[0].name shouldBe "orphan"
                trash[0].deletedAtMs shouldBe now
                DictImportHelper.restoreTrash(trash[0], dir) shouldBe true
                dict.exists() shouldBe true
                // Trash it again, then recreate the original: restore must refuse.
                DictImportHelper.trashDict(dict, dir, now + 1)
                writeDict(dir, "orphan", "")
                val again = DictImportHelper.listTrash(dir)
                DictImportHelper.restoreTrash(again[0], dir) shouldBe false
            }

            Then("cleanup only purges entries past the retention window") {
                val old = DictImportHelper.listTrash(dir)
                old.size shouldBe 1
                DictImportHelper.cleanupOldTrash(dir, now + 1000) shouldBe 0
                DictImportHelper.cleanupOldTrash(
                    dir,
                    now + DictImportHelper.TRASH_RETENTION_MS + 2000,
                ) shouldBe 1
                DictImportHelper.listTrash(dir).size shouldBe 0
            }
        }

        Given("preset-managed dictionaries") {
            val dir = tempDir()
            writeDict(dir, "wubi86", "import_tables:\n  - wubi86_frost\n")
            writeDict(dir, "wubi86_frost", "")
            val cnDir = File(dir, "cn_dicts").apply { mkdirs() }
            writeDict(cnDir, "base", "")
            File(dir, "essay.txt").writeText("word\t1\n")
            val preset = setOf(
                "wubi86_frost.dict.yaml",
                "cn_dicts/base.dict.yaml",
                "essay.txt",
            )

            Then("preset ownership marks root, cn_dicts and essay read-only") {
                val dicts = DictImportHelper.listDicts(preset, preset, dir)
                dicts.first { it.name == "wubi86_frost" }.presetManaged shouldBe true
                dicts.first { it.name == "cn_dicts/base" }.presetManaged shouldBe true
                val essay = dicts.first { it.name == "essay" }
                essay.presetManaged shouldBe true
                essay.isDictionary shouldBe false
                essay.autoUpdated shouldBe true
            }

            Then("custom mode owns nothing") {
                val dicts = DictImportHelper.listDicts(emptySet(), emptySet(), dir)
                dicts.none { it.presetManaged } shouldBe true
                dicts.none { it.name == "essay" } shouldBe true
            }
        }

        Given("a dictionary with a long comment header") {
            val dir = tempDir()
            val comments = (1..300).joinToString("\n") { "# comment $it" }
            File(dir, "base.dict.yaml").writeText(
                "$comments\n---\nname: base\nversion: \"9.9\"\n" +
                    "import_tables: [extra] # keep me\n...\nword\tcode\n",
            )
            writeDict(dir, "extra", "")

            Then("version and imports past line 200 are still read") {
                val dicts = DictImportHelper.listDicts(emptySet(), emptySet(), dir)
                dicts.first { it.name == "base" }.version shouldBe "9.9"
                dicts.first { it.name == "extra" }.referencedBy shouldBe listOf("base")
            }

            Then("inline list comment is not an entry and survives edits") {
                val base = File(dir, "base.dict.yaml")
                DictImportHelper.importTables(base) shouldBe listOf("extra")
                DictImportHelper.addImport(base, "more") shouldBe true
                base.readLines().first { it.startsWith("import_tables") } shouldBe
                    "import_tables: [extra, more] # keep me"
                DictImportHelper.removeImport(base, "extra") shouldBe true
                base.readLines().first { it.startsWith("import_tables") } shouldBe
                    "import_tables: [more] # keep me"
            }
        }

        Given("import cycles and multi-reference removal") {
            val dir = tempDir()
            val main = writeDict(dir, "main", "import_tables:\n  - alpha\n")
            val alpha = writeDict(dir, "alpha", "import_tables:\n  - main\n")
            writeDict(dir, "beta", "")

            Then("closing a cycle is refused") {
                DictImportHelper.wouldCreateCycle(dir, "main", "alpha") shouldBe true
                DictImportHelper.addImport(main, "alpha") shouldBe false
                DictImportHelper.addImport(alpha, "beta") shouldBe true
            }

            Then("a failing removal rolls back earlier headers") {
                val before = main.readText()
                DictImportHelper.removeImportFromAll(
                    dir,
                    listOf("main", "missing"),
                    "alpha",
                ) shouldBe false
                main.readText() shouldBe before
            }
        }

        Given("a cn_dicts dictionary in the trash") {
            val dir = tempDir()
            val cnDir = File(dir, "cn_dicts").apply { mkdirs() }
            val dict = writeDict(cnDir, "base", "")

            Then("it restores to cn_dicts, not the root") {
                DictImportHelper.trashDict(dict, dir, 1_700_000_000_000L)
                val trash = DictImportHelper.listTrash(dir)
                trash[0].name shouldBe "cn_dicts/base"
                trash[0].originalPath shouldBe "cn_dicts/base.dict.yaml"
                DictImportHelper.restoreTrash(trash[0], dir) shouldBe true
                File(dir, "cn_dicts/base.dict.yaml").exists() shouldBe true
                File(dir, "base.dict.yaml").exists() shouldBe false
            }
        }

        Given("a schema custom patch pointing at another dictionary") {
            val dir = tempDir()
            File(dir, "wubi86.schema.yaml").writeText(
                "schema:\n  schema_id: wubi86\n  name: \"五笔86\"\n" +
                    "translator:\n  dictionary: wubi86\n",
            )
            File(dir, "wubi86.custom.yaml").writeText(
                "patch:\n  translator/dictionary: mydict\n",
            )
            writeDict(dir, "mydict", "")

            Then("the patched dictionary counts as a main dictionary") {
                val dicts = DictImportHelper.listDicts(emptySet(), emptySet(), dir)
                dicts.first { it.name == "mydict" }.isMain shouldBe true
            }
        }

        Given("dictionaries of each family") {
            val dir = tempDir()

            fun familyDict(
                name: String,
                entry: String,
                count: Int = 30,
            ): File = File(dir, "$name.dict.yaml").apply {
                writeText(
                    "---\nname: $name\n...\n" +
                        (1..count).joinToString("\n") { entry } + "\n",
                )
            }

            Then("dictFamily tells English, pinyin and Wubi apart") {
                DictImportHelper.dictFamily(
                    familyDict("eng", "hello\thello\t100"),
                ) shouldBe "english"
                DictImportHelper.dictFamily(
                    familyDict("pin", "\u4f60\u597d\tnihao\t100"),
                ) shouldBe "pinyin"
                DictImportHelper.dictFamily(
                    familyDict("wub", "\u4f60\u597d\twqvb\t100"),
                ) shouldBe "wubi"
                DictImportHelper.dictFamily(
                    familyDict("few", "hello\thello\t100", count = 5),
                ) shouldBe null
            }
        }
    })
