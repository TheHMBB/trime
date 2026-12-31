/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.data.userdict

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files

class UserDictManagerTest :
    StringSpec({
        val userDataDir = Files.createTempDirectory("rime-user-data").toFile()

        "resolves a plain user dictionary name" {
            UserDictManager.userDbDir(userDataDir, "wubi86") shouldBe
                File(userDataDir, "wubi86.userdb").canonicalFile
        }

        "resolves a nested user dictionary name" {
            UserDictManager.userDbDir(userDataDir, "en_dicts/cn_en") shouldBe
                File(userDataDir, "en_dicts/cn_en.userdb").canonicalFile
        }

        "rejects names escaping the user data directory" {
            UserDictManager.userDbDir(userDataDir, "../outside") shouldBe null
            UserDictManager.userDbDir(userDataDir, "en_dicts/../../outside") shouldBe null
            UserDictManager.userDbDir(userDataDir, "/etc/passwd") shouldBe null
        }

        "rejects blank names" {
            UserDictManager.userDbDir(userDataDir, "") shouldBe null
            UserDictManager.userDbDir(userDataDir, "  ") shouldBe null
        }
    })
