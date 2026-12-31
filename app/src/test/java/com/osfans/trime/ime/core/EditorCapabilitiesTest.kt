/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

private const val NO_LEARNING = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

private fun text(variation: Int = 0): Int = InputType.TYPE_CLASS_TEXT or variation

private fun number(variation: Int): Int = InputType.TYPE_CLASS_NUMBER or variation

private fun EditorCapabilities.shouldSkip(
    respectAppRequest: Boolean = true,
    vocabularyLearningEnabled: Boolean = true,
): Boolean = shouldSkipLearning(respectAppRequest, vocabularyLearningEnabled)

class EditorCapabilitiesTest :
    StringSpec({
        "honors the app request when it is respected" {
            EditorCapabilities.fromEditorInfo(NO_LEARNING, text()).shouldSkip() shouldBe true
        }

        "ignores the app request when the preference is off" {
            EditorCapabilities.fromEditorInfo(NO_LEARNING, text())
                .shouldSkip(respectAppRequest = false) shouldBe false
        }

        "an ordinary field is not private" {
            EditorCapabilities.fromEditorInfo(0, text()).shouldSkip() shouldBe false
            EditorCapabilities.fromEditorInfo(0, InputType.TYPE_NULL).shouldSkip() shouldBe false
        }

        "password fields are private even when the preference is off" {
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_PASSWORD))
                .shouldSkip(respectAppRequest = false) shouldBe true
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
                .shouldSkip(respectAppRequest = false) shouldBe true
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
                .shouldSkip(respectAppRequest = false) shouldBe true
            EditorCapabilities.fromEditorInfo(0, number(InputType.TYPE_NUMBER_VARIATION_PASSWORD))
                .shouldSkip(respectAppRequest = false) shouldBe true
        }

        "email fields are not private" {
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
                .shouldSkip() shouldBe false
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
                .shouldSkip() shouldBe false
        }

        "disabling vocabulary learning skips learning in ordinary fields" {
            EditorCapabilities.fromEditorInfo(0, text())
                .shouldSkip(vocabularyLearningEnabled = false) shouldBe true
            EditorCapabilities.fromEditorInfo(0, text(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
                .shouldSkip(vocabularyLearningEnabled = false) shouldBe true
        }

        "disabling vocabulary learning wins over other preferences" {
            EditorCapabilities.fromEditorInfo(NO_LEARNING, text())
                .shouldSkip(
                    respectAppRequest = false,
                    vocabularyLearningEnabled = false,
                ) shouldBe true
        }
    })
