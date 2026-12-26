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
                "schema:\n  schema_id: wubi86\n  name: \"五笔86\"\ntranslator:\n  dictionary: wubi86\n",
            )

            Then("listDicts reports main, referenced and orphan status") {
                val dicts = DictImportHelper.listDicts("", dir)
                dicts.map { it.name } shouldBe
                    listOf("wubi86", "extra", "wubi86_frost", "orphan")
                dicts.first { it.name == "wubi86" }.isMain shouldBe true
                dicts.first { it.name == "wubi86" }.displayName shouldBe "五笔86"
                dicts.first { it.name == "orphan" }.displayName shouldBe "orphan"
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
    })
