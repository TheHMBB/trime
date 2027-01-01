/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core.data

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.File
import java.nio.file.Files

class SyncFailureLogTest :
    BehaviorSpec({
        given("per-file sync failures") {
            `when`("formatting the record") {
                then("relative paths are kept and absolute paths are stripped") {
                    val text = SyncFailureLog.format(
                        listOf(
                            SyncFailureLog.Entry(
                                "cn_dicts/8105.dict.yaml",
                                RuntimeException(
                                    "cannot read /storage/emulated/0/Rime/cn_dicts/8105.dict.yaml" +
                                        " via content://com.android.externalstorage.documents/tree/primary%3ARime",
                                ),
                            ),
                        ),
                        0L,
                    )
                    text shouldContain "sync failures=1"
                    text shouldContain "cn_dicts/8105.dict.yaml: RuntimeException"
                    text shouldNotContain "/storage/emulated"
                    text shouldNotContain "content://"
                }
            }

            `when`("writing and then clearing") {
                then("the file appears with failures and is removed when clean") {
                    val logsDir = Files.createTempDirectory("sync-failure-log").toFile()
                    SyncFailureLog.write(
                        logsDir,
                        listOf(SyncFailureLog.Entry("a/b.yaml", RuntimeException("boom"))),
                        0L,
                    )
                    val file = File(logsDir, SyncFailureLog.FILE_NAME)
                    file.exists() shouldBe true
                    file.readText() shouldContain "a/b.yaml"

                    SyncFailureLog.write(logsDir, emptyList(), 0L)
                    file.exists() shouldBe false
                }
            }
        }
    })
