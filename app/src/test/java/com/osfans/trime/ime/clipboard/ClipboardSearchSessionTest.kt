/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.osfans.trime.ime.clipboard

import com.osfans.trime.ime.page.InputRoute
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class ClipboardSearchSessionTest :
    StringSpec({
        beforeTest { ClipboardSearchSession.start(0) }
        afterTest { ClipboardSearchSession.cancel() }

        "typing appends at the cursor and backspace deletes before it" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.query shouldBe "bank"
            ClipboardSearchSession.cursor shouldBe 4
            ClipboardSearchSession.backspace()
            ClipboardSearchSession.query shouldBe "ban"
            ClipboardSearchSession.moveCursor(-1)
            ClipboardSearchSession.append("d")
            ClipboardSearchSession.query shouldBe "badn"
            ClipboardSearchSession.cursor shouldBe 3
        }

        "backspace swipe up (select all, delete) clears the whole query" {
            ClipboardSearchSession.append("bank card")
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.selectedAll shouldBe true
            ClipboardSearchSession.backspace()
            ClipboardSearchSession.query shouldBe ""
            ClipboardSearchSession.cursor shouldBe 0
            ClipboardSearchSession.selectedAll shouldBe false
        }

        "backspace swipe down (undo, select all, end) restores the cleared query" {
            ClipboardSearchSession.append("bank card")
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.backspace()
            ClipboardSearchSession.query shouldBe ""
            // Control+z, Control+a, End
            ClipboardSearchSession.undo() shouldBe true
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.moveEnd()
            ClipboardSearchSession.query shouldBe "bank card"
            ClipboardSearchSession.cursor shouldBe 9
            ClipboardSearchSession.selectedAll shouldBe false
        }

        "clear button is undoable and redo reapplies the clear" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.clear()
            ClipboardSearchSession.query shouldBe ""
            ClipboardSearchSession.undo() shouldBe true
            ClipboardSearchSession.query shouldBe "bank"
            ClipboardSearchSession.redo() shouldBe true
            ClipboardSearchSession.query shouldBe ""
        }

        "typing over a selection replaces it" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.append("card")
            ClipboardSearchSession.query shouldBe "card"
            ClipboardSearchSession.selectedAll shouldBe false
        }

        "composing renders at the cursor and is not backspaced by the session" {
            ClipboardSearchSession.append("ab")
            ClipboardSearchSession.moveCursor(-1)
            ClipboardSearchSession.setComposing("ni")
            ClipboardSearchSession.displayText shouldBe "anib"
            ClipboardSearchSession.displayCursor shouldBe 3
            ClipboardSearchSession.backspace()
            ClipboardSearchSession.query shouldBe "ab"
            ClipboardSearchSession.composing shouldBe "ni"
        }

        "select all then backspace also drops composing text" {
            ClipboardSearchSession.append("ab")
            ClipboardSearchSession.setComposing("ni")
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.backspace()
            ClipboardSearchSession.query shouldBe ""
            ClipboardSearchSession.composing shouldBe ""
            ClipboardSearchSession.undo() shouldBe true
            ClipboardSearchSession.query shouldBe "ab"
        }

        "home, end and word jumps move the cursor" {
            ClipboardSearchSession.append("bank card list")
            ClipboardSearchSession.moveHome()
            ClipboardSearchSession.cursor shouldBe 0
            ClipboardSearchSession.moveWord(forward = true)
            ClipboardSearchSession.cursor shouldBe 4
            ClipboardSearchSession.moveWord(forward = true)
            ClipboardSearchSession.cursor shouldBe 9
            ClipboardSearchSession.moveWord(forward = false)
            ClipboardSearchSession.cursor shouldBe 5
            ClipboardSearchSession.moveEnd()
            ClipboardSearchSession.cursor shouldBe 14
        }

        "cut returns the selection and undo brings it back" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.cut() shouldBe null
            ClipboardSearchSession.selectAll()
            ClipboardSearchSession.selectedText() shouldBe "bank"
            ClipboardSearchSession.cut() shouldBe "bank"
            ClipboardSearchSession.query shouldBe ""
            ClipboardSearchSession.undo() shouldBe true
            ClipboardSearchSession.query shouldBe "bank"
        }

        "forward delete removes the character after the cursor" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.moveHome()
            ClipboardSearchSession.forwardDelete()
            ClipboardSearchSession.query shouldBe "ank"
            ClipboardSearchSession.cursor shouldBe 0
        }

        "finish hands back the query and resets the editor state" {
            var finished: Pair<Int, String>? = null
            ClipboardSearchSession.onFinish = { tab, query -> finished = tab to query }
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.finish()
            finished shouldBe (0 to "bank")
            ClipboardSearchSession.active shouldBe false
            ClipboardSearchSession.query shouldBe ""
            ClipboardSearchSession.undo() shouldBe false
        }

        "leaving to the clipboard page applies the filter" {
            var applied: Pair<Int, String>? = null
            ClipboardSearchSession.onApplyFilter = { tab, query -> applied = tab to query }
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.abandonForRoute(InputRoute.Clipboard(0))
            applied shouldBe (0 to "bank")
            ClipboardSearchSession.active shouldBe false
            ClipboardSearchSession.query shouldBe ""
        }

        "leaving anywhere else cancels without applying" {
            var applied: Pair<Int, String>? = null
            ClipboardSearchSession.onApplyFilter = { tab, query -> applied = tab to query }
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.abandonForRoute(InputRoute.Liquid)
            applied shouldBe null
            ClipboardSearchSession.active shouldBe false

            ClipboardSearchSession.start(1)
            ClipboardSearchSession.append("card")
            ClipboardSearchSession.abandon(applyFilter = false)
            applied shouldBe null
            ClipboardSearchSession.active shouldBe false
        }

        "keyboard and expanded candidates keep the session" {
            ClipboardSearchSession.append("bank")
            ClipboardSearchSession.abandonForRoute(InputRoute.Keyboard)
            ClipboardSearchSession.active shouldBe true
            ClipboardSearchSession.abandonForRoute(InputRoute.Candidates)
            ClipboardSearchSession.active shouldBe true
            ClipboardSearchSession.query shouldBe "bank"
        }
    })
