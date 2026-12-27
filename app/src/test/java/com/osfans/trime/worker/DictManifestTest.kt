/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class DictManifestTest :
    BehaviorSpec({
        val hash = "a".repeat(64)
        val manifest =
            """
            {
              "version": "20261227",
              "upstream_commit": "abc123",
              "files": [
                {
                  "path": "wubi86_frost.dict.yaml",
                  "sha256": "$hash",
                  "size": 627005
                },
                {
                  "path": "pinyin/essay.txt",
                  "sha256": "${"b".repeat(64)}",
                  "size": 5887849
                }
              ]
            }
            """.trimIndent()

        given("a signed manifest") {
            `when`("parsing") {
                then("entries are read in order") {
                    val entries = WubiDictUpdateWork.parseManifest(manifest)
                    entries.size shouldBe 2
                    entries[0].path shouldBe "wubi86_frost.dict.yaml"
                    entries[0].sha256 shouldBe hash
                    entries[0].size shouldBe 627005L
                    entries[1].path shouldBe "pinyin/essay.txt"
                }
            }
        }

        given("a manifest with duplicate paths") {
            `when`("parsing") {
                then("it is rejected") {
                    val dup = manifest.replace("pinyin/essay.txt", "wubi86_frost.dict.yaml")
                    shouldThrow<IllegalArgumentException> {
                        WubiDictUpdateWork.parseManifest(dup)
                    }
                }
            }
        }

        given("a manifest with no entries") {
            `when`("parsing") {
                then("it is rejected") {
                    shouldThrow<IllegalArgumentException> {
                        WubiDictUpdateWork.parseManifest("""{"version":"1","files":[]}""")
                    }
                }
            }
        }

        given("manifest anti-rollback") {
            val now = 1_800_000_000L
            fun meta(
                version: Long = 20261227,
                issuedAt: Long = now - 3600,
                expiresAt: Long = now + 90L * 24 * 3600,
            ) = WubiDictUpdateWork.ManifestMeta(version, issuedAt, expiresAt, "bai1")

            `when`("parsing header fields") {
                then("version, times and key id are read") {
                    val parsed = WubiDictUpdateWork.parseManifestMeta(
                        """{"version":"20261227","issued_at":123,"expires_at":456,"key_id":"bai2","files":[]}""",
                    )
                    parsed.version shouldBe 20261227L
                    parsed.issuedAt shouldBe 123L
                    parsed.expiresAt shouldBe 456L
                    parsed.keyId shouldBe "bai2"
                }

                then("a legacy manifest defaults to bai1 without expiry") {
                    val parsed = WubiDictUpdateWork.parseManifestMeta(manifest)
                    parsed.version shouldBe 20261227L
                    parsed.issuedAt shouldBe 0L
                    parsed.expiresAt shouldBe 0L
                    parsed.keyId shouldBe "bai1"
                }
            }

            `when`("checking acceptance") {
                then("a fresh manifest is accepted") {
                    WubiDictUpdateWork.manifestAcceptable(
                        meta(),
                        "hash",
                        20261220,
                        now - 86400,
                        "old",
                        now,
                    ) shouldBe true
                }

                then("an older version is rejected") {
                    WubiDictUpdateWork.manifestAcceptable(
                        meta(version = 20261220),
                        "hash",
                        20261227,
                        now - 3600,
                        "hash",
                        now,
                    ) shouldBe false
                }

                then("an expired manifest is rejected") {
                    WubiDictUpdateWork.manifestAcceptable(
                        meta(expiresAt = now - 1),
                        "hash",
                        0,
                        0,
                        "",
                        now,
                    ) shouldBe false
                }

                then("a same-day replay of the superseded copy is rejected") {
                    WubiDictUpdateWork.manifestAcceptable(
                        meta(issuedAt = now - 7200),
                        "oldhash",
                        20261227,
                        now - 3600,
                        "newhash",
                        now,
                    ) shouldBe false
                }

                then("a same-day repair re-issue is accepted") {
                    WubiDictUpdateWork.manifestAcceptable(
                        meta(issuedAt = now - 60),
                        "newhash",
                        20261227,
                        now - 3600,
                        "oldhash",
                        now,
                    ) shouldBe true
                }
            }
        }
    })
