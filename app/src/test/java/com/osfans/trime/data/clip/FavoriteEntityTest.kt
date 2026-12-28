/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.clip

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class FavoriteEntityTest :
    BehaviorSpec({
        Given("a favorite saved before favorites carried a type") {
            When("its text is a clipped image Uri") {
                Then("it is recognized as that image type") {
                    val uri = "content://com.thehmbb.trime.fileprovider" +
                        "/files_path/clip_images/1798419761792.jpeg"
                    FavoriteEntity.legacyImageType(uri) shouldBe "image/jpeg"
                    FavoriteEntity(text = uri).effectiveType shouldBe "image/jpeg"
                    FavoriteEntity(text = uri).isImage shouldBe true
                }
            }

            When("its text is ordinary text") {
                Then("it stays plain text") {
                    FavoriteEntity.legacyImageType("hello") shouldBe null
                    FavoriteEntity(text = "hello").isImage shouldBe false
                }
            }

            When("its text is a Uri outside clip_images") {
                Then("it is not treated as a clipped image") {
                    val uri = "content://com.example.fileprovider/files_path/photo.jpeg"
                    FavoriteEntity.legacyImageType(uri) shouldBe null
                }
            }
        }

        Given("a favorite with a stored type") {
            When("the type is an image type") {
                Then("the stored type wins") {
                    val entity = FavoriteEntity(
                        text = "content://com.thehmbb.trime.fileprovider" +
                            "/files_path/clip_images/fav_1.png",
                        type = "image/png",
                    )
                    entity.effectiveType shouldBe "image/png"
                    entity.isImage shouldBe true
                }
            }
        }
    })
