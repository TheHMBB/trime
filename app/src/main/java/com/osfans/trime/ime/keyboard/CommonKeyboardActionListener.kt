/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.keyboard

import android.app.Dialog
import android.content.Intent
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.KeyModifiers
import com.osfans.trime.core.RimeApi
import com.osfans.trime.core.RimeKeyEvent
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.ColorManager
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeManager
import com.osfans.trime.data.theme.model.LiquidKeyboard
import com.osfans.trime.ime.clipboard.ClipboardSearchSession
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.dialog.EnabledSchemaPickerDialog
import com.osfans.trime.ime.feedback.InputFeedbackManager
import com.osfans.trime.ime.keyboard.KeyboardPage
import com.osfans.trime.ime.page.InputNavigator
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ime.switches.applySavedOption
import com.osfans.trime.ime.symbol.LiquidPage
import com.osfans.trime.ui.main.settings.ColorPickerDialog
import com.osfans.trime.ui.main.settings.SoundEffectPickerDialog
import com.osfans.trime.ui.main.settings.ThemePickerDialog
import com.osfans.trime.util.AppUtils
import com.osfans.trime.util.InputMethodUtils
import com.osfans.trime.util.buildIntentFromAction
import com.osfans.trime.util.buildIntentFromArgument
import com.osfans.trime.util.customFormatDateTime
import com.osfans.trime.util.isAsciiPrintable
import com.osfans.trime.util.toast
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import splitties.systemservices.clipboardManager
import splitties.systemservices.inputMethodManager
import timber.log.Timber

private val BIGKEY_SCHEMA_IDS = setOf("rime_frost_bigkey", "wubi_bigkey")

class CommonKeyboardActionListener(override val di: DI) : DIAware {

    private val context: ContextThemeWrapper by instance()
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeConnection by instance()
    private val navigator: InputNavigator by instance()
    private val keyboardPage: KeyboardPage by instance()
    private val liquidPage: LiquidPage by instance()

    private val prefs = AppPrefs.defaultInstance()

    private fun showDialog(dialog: suspend (RimeApi) -> Dialog) {
        rime.launchOnReady { api ->
            service.lifecycleScope.launch {
                service.showDialog(dialog(api))
            }
        }
    }

    private fun showThemePicker() {
        showDialog { api ->
            ThemePickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showColorPicker() {
        showDialog { api ->
            ColorPickerDialog.build(service.lifecycleScope, context) {
                api.commitComposition()
            }
        }
    }

    private fun showSoundEffectPicker() {
        showDialog {
            SoundEffectPickerDialog.build(service.lifecycleScope, context)
        }
    }

    private fun showEnabledSchemaPicker() {
        showDialog { api ->
            EnabledSchemaPickerDialog.build(api, service.lifecycleScope, context) {
                setNegativeButton(R.string.enable_schemata) { _, _ ->
                    AppUtils.launchMainToSchemaList(context)
                }
            }
        }
    }

    private fun expandActiveText(input: String): String = if (input.matches(PLACEHOLDER_PATTERN)) {
        input.format(
            service.getActiveText(1),
            service.getActiveText(2),
            service.getActiveText(3),
            service.getActiveText(4),
        )
    } else {
        input
    }

    val listener by lazy {
        object : KeyboardActionListener {
            override fun onPress(keyEventCode: Int) {
                InputFeedbackManager.run {
                    keyPressSound(keyEventCode)
                    keyPressSpeak(keyEventCode)
                }
            }

            override fun onAction(
                action: KeyAction,
                keyboard: Keyboard?,
            ) {
                val sourceKeyboard = keyboard ?: KeyboardPage.currentKeyboard
                val text = action.getText(sourceKeyboard)
                val shouldHandle = when {
                    action.commit.isNotEmpty() -> {
                        service.commitText(action.commit)
                        false
                    }

                    text.isNotEmpty() -> {
                        onText(text)
                        // Prototype: a preset may name a layout to switch
                        // to after sending its text (two-stage keyboards).
                        if (action.select.isNotEmpty()) {
                            keyboardPage.switchKeyboard(action.select)
                        }
                        false
                    }

                    else -> true
                }

                if (shouldHandle) {
                    when (action.code) {
                        KeyEvent.KEYCODE_SWITCH_CHARSET -> handleSwitchCharset(action)

                        KeyEvent.KEYCODE_EISU -> keyboardPage.switchKeyboard(
                            action.select,
                            // Toolbar buttons pass no keyboard; keys inside
                            // a keyboard do, and must not toggle back.
                            allowToggle = keyboard == null,
                        )

                        KeyEvent.KEYCODE_LANGUAGE_SWITCH -> handleLanguageSwitch(action)

                        KeyEvent.KEYCODE_FUNCTION -> handleFunctionCommand(action)

                        KeyEvent.KEYCODE_SETTINGS -> handleSettings(action)

                        KeyEvent.KEYCODE_PROG_RED -> showColorPicker()

                        KeyEvent.KEYCODE_MENU -> showEnabledSchemaPicker()

                        KeyEvent.KEYCODE_VOICE_ASSIST -> switchToVoiceInputMethod()

                        else -> handleDefaultKeyAction(action, sourceKeyboard)
                    }
                }
            }

            private fun handleSwitchCharset(action: KeyAction) {
                val option = action.toggle.ifEmpty { return }
                // A preset may also name a layout to land on after toggling
                // (e.g. the number keyboard's EN/中 key returns to the main
                // layout in the toggled mode).
                if (action.select.isNotEmpty()) keyboardPage.switchKeyboard(action.select)

                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        val isEnabled = api.getRuntimeOption(option)
                        val isComposing = api.statusCached.isComposing
                        api.applySavedOption(option, !isEnabled)
                        // Big-key schema: En mode is the plain 26-key letter
                        // layout (the two-stage pages cannot type arbitrary
                        // letters); back to Chinese returns to the initial
                        // segment. Other schemas keep their layout.
                        if (option == "ascii_mode" &&
                            api.statusCached.schemaId in BIGKEY_SCHEMA_IDS
                        ) {
                            keyboardPage.switchKeyboard(
                                if (!isEnabled) {
                                    "letter"
                                } else {
                                    api.statusCached.schemaId
                                },
                            )
                        }
                        if (option == "ascii_mode" && isComposing) {
                            api.getRawInput().takeIf { it.isNotEmpty() }?.let {
                                service.commitText(it)
                                api.clearComposition()
                            }
                        }
                    }
                }
            }

            private fun handleLanguageSwitch(action: KeyAction) {
                when {
                    action.select == ".next" -> service.switchToNextIme()
                    action.select.isNotEmpty() -> service.switchToPrevIme()
                    else -> inputMethodManager.showInputMethodPicker()
                }
            }

            private fun handleFunctionCommand(action: KeyAction) {
                val arg = expandActiveText(action.option)

                when (action.command) {
                    "liquid_keyboard" -> handleLiquidKeyboard(arg)
                    "menu_keyboard" -> navigator.open(InputRoute.Switches)
                    "clipboard_window" -> handleClipboardWindow(arg)
                    "set_color_scheme" -> handleColorScheme(arg)
                    "set_theme" -> handleTheme(arg)
                    "broadcast" -> service.sendBroadcast(Intent(arg))
                    "clipboard" -> handleClipboard()
                    "commit" -> service.commitText(arg)
                    "date" -> service.commitText(customFormatDateTime(arg))
                    "run" -> handleRunCommand(arg)
                    "apply" -> handleApplyCommand(arg)
                    "share_text" -> service.shareText()
                    "select_candidate" -> handleSelectCandidate(arg)
                    "confirm_delimiter" -> handleConfirmDelimiter()
                    "bigkey_backspace" -> handleBigkeyBackspace()
                    "bigkey_edit" -> handleBigkeyEdit(arg)
                    "bigkey_reinput" -> handleBigkeyReinput()
                    "bigkey_at" -> handleBigkeyAt()
                    "switch_hide_key_symbol" -> switchHideKeySymbol()
                    "switch_hide_key_hint" -> switchHideKeyHint()
                    else -> handleIntentAction(action.command, arg)
                }
            }

            private fun handleLiquidKeyboard(arg: String) {
                // for compatibility
                if (arg == "剪贴" || arg == "clipboard") {
                    navigator.open(InputRoute.Clipboard())
                    return
                }
                val liquidTagList = theme.liquidKeyboard.getTagList()
                val index = liquidTagList.indexOfFirst { tag ->
                    tag.label == arg || runCatching {
                        LiquidKeyboard.DataType.valueOf(arg.uppercase())
                    }.getOrNull() == tag.type
                }

                if (index >= 0) {
                    navigator.open(InputRoute.Liquid)
                    liquidPage.setDataByIndex(index)
                } else {
                    navigator.resetTo(InputRoute.Keyboard)
                }
            }

            private fun handleClipboardWindow(arg: String) {
                val tabIndex = arg.toIntOrNull()?.coerceIn(0, 1) ?: 0
                val route = InputRoute.Clipboard(tabIndex)
                // Asking for another tab of the page already on screen should
                // switch the tab, not stack a second clipboard page.
                if (navigator.currentRoute is InputRoute.Clipboard) {
                    navigator.replace(route)
                } else {
                    navigator.open(route)
                }
            }

            private fun handleColorScheme(arg: String) {
                if (arg in ThemeManager.activeTheme.presetColorSchemes) {
                    ColorManager.setColorScheme(arg)
                }
            }

            private fun handleTheme(arg: String) {
                if (arg.isEmpty()) {
                    // 参数为空时，刷新当前主题
                    val themeId = ThemeManager.prefs.selectedTheme.getValue()
                    service.lifecycleScope.launch { ThemeManager.selectTheme(themeId) }
                } else {
                    // 通过主题名称查找对应的配置ID并切换主题
                    ThemeManager.getAllThemes()
                        .find { it.name.equals(arg, ignoreCase = true) }?.let { item ->
                            service.lifecycleScope.launch { ThemeManager.selectTheme(item.configId) }
                        }
                }
            }

            private fun handleClipboard() {
                clipboardManager.primaryClip
                    ?.getItemAt(0)
                    ?.coerceToText(service)
                    ?.let { service.commitText(it.toString()) }
            }

            private fun handleRunCommand(arg: String) {
                buildIntentFromArgument(arg)?.let { intent ->
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    service.startActivity(intent)
                }
            }

            private fun handleApplyCommand(arg: String) {
                when (arg) {
                    "DEPLOY" -> {
                        Timber.i("try to start maintenance via command ...")
                        rime.launchOnReady { api -> api.deploy() }
                    }

                    "SYNC_USER_DATA" -> {
                        Timber.i("try to sync rime user data via command ...")
                        rime.launchOnReady { api -> api.syncUserData() }
                    }

                    "UPDATE_CONFIG" -> {
                        Timber.i("try to update rime config via command ...")
                        rime.launchOnReady { api ->
                            api.updateConfig()
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    else -> Timber.w("Unknown apply method: $arg")
                }
            }

            private fun handleIntentAction(command: String, arg: String) {
                buildIntentFromAction(command, arg)?.let { intent ->
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY
                    service.startActivity(intent)
                }
            }

            private fun handleConfirmDelimiter() {
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        api.confirmDelimiter()
                    }
                }
            }

            /**
             * Big-key two-stage backspace: one tap deletes one input unit --
             * the whole final segment (group letter, or precise final plus
             * its delimiter) or the whole initial -- matching the two taps
             * that entered the syllable. The layout then returns to the
             * segment the remaining input awaits. With no composition (or
             * input this scheme did not generate) it is a plain BackSpace.
             * Slide-delete, swipe gestures and long-press repeat are kept
             * from the standard backspace preset.
             */
            private fun handleBigkeyBackspace() {
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        val input = api.getRawInput()
                        val unit = bigkeyLastUnit(input)
                        if (!api.statusCached.isComposing || unit == null) {
                            onKey(KeyEvent.KEYCODE_DEL, 0)
                            return@launch
                        }
                        // Not simulateKeySequence: a sequence that empties
                        // the composition is emitted as a literal commit.
                        repeat(unit) {
                            api.processKey(RimeKeyEvent.getKeycodeByName("BackSpace"), 0u)
                        }
                        val remaining = input.dropLast(unit)
                        keyboardPage.switchKeyboard(
                            if (bigkeyAwaitingFinal(remaining)) {
                                "bigkey_final"
                            } else {
                                "rime_frost_bigkey"
                            },
                        )
                    }
                }
            }

            /**
             * Big-key top-row editing shortcuts (long-press b/p/m/f/d =
             * select all / paste / copy / cut / undo). Ignored while
             * composing: editing happens between sentences, and a paused
             * initial tap must not turn into a destructive edit mid-word.
             */
            private fun handleBigkeyEdit(arg: String) {
                val keyCode = when (arg) {
                    "a" -> KeyEvent.KEYCODE_A
                    "v" -> KeyEvent.KEYCODE_V
                    "c" -> KeyEvent.KEYCODE_C
                    "x" -> KeyEvent.KEYCODE_X
                    "z", "redo" -> KeyEvent.KEYCODE_Z
                    else -> return
                }
                val meta = if (arg == "redo") {
                    KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON
                } else {
                    KeyEvent.META_CTRL_ON
                }
                rime.launchOnReady { api ->
                    if (!api.statusCached.isComposing) {
                        onKey(keyCode, meta)
                    }
                }
            }

            /**
             * Big-key 重输 key (replaces 。): clears the whole composition
             * and returns to the initial segment. No-op when not composing,
             * so it never hides the keyboard by accident.
             */
            private fun handleBigkeyReinput() {
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        if (api.statusCached.isComposing) {
                            api.clearComposition()
                        }
                        keyboardPage.switchKeyboard("rime_frost_bigkey")
                    }
                }
            }

            /** Big-key h long-press @: commit literally, after any composition. */
            private fun handleBigkeyAt() {
                service.postRimeJob {
                    if (rime.run { statusCached }.isComposing) commitComposition()
                    service.commitText("@")
                }
            }

            private fun handleSelectCandidate(arg: String) {
                val index = arg.toIntOrNull() ?: return
                rime.launchOnReady { api ->
                    service.lifecycleScope.launch {
                        api.selectCandidate(index, false)
                    }
                }
            }

            private fun switchHideKeySymbol() {
                val preference = prefs.keyboard.hideKeySymbol
                preference.setValue(!preference.getValue())
            }

            private fun switchHideKeyHint() {
                val preference = prefs.keyboard.hideKeyHint
                preference.setValue(!preference.getValue())
            }

            private fun handleSettings(action: KeyAction) {
                when (action.option) {
                    "theme" -> showThemePicker()
                    "color" -> showColorPicker()
                    "schema" -> AppUtils.launchMainToSchemaList(context)
                    "sound" -> showSoundEffectPicker()
                    else -> AppUtils.launchMainActivity(service)
                }
            }

            private fun switchToVoiceInputMethod() {
                val pkgName = prefs.general.preferredVoiceInput.getValue()
                val voiceInputSubType = if (pkgName.isNotEmpty()) {
                    InputMethodUtils.voiceInputMethods().find {
                        it.first.packageName == pkgName
                    }?.let {
                        it.first.id to it.second
                    } ?: InputMethodUtils.firstVoiceInput()
                } else {
                    InputMethodUtils.firstVoiceInput()
                }
                if (voiceInputSubType != null) {
                    val (id, subType) = voiceInputSubType
                    InputMethodUtils.switchInputMethod(service, id, subType)
                } else {
                    service.toast(R.string.no_voice_input_installed)
                }
            }

            private fun handleDefaultKeyAction(
                action: KeyAction,
                keyboard: Keyboard,
            ) {
                val shouldHookShiftKey = when {
                    prefs.keyboard.hookShiftSpace.getValue() && action.code == KeyEvent.KEYCODE_SPACE -> true
                    prefs.keyboard.hookShiftNum.getValue() && action.code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in KeyEvent.KEYCODE_GRAVE..KeyEvent.KEYCODE_SLASH -> true
                    prefs.keyboard.hookShiftSymbol.getValue() && action.code in setOf(KeyEvent.KEYCODE_COMMA, KeyEvent.KEYCODE_PERIOD) -> true
                    else -> false
                }

                if (action.modifier == 0 && keyboard.isOnlyShiftOn && shouldHookShiftKey) {
                    onKey(action.code, 0)
                    return
                }

                val modifier = when {
                    action.modifier == 0 -> keyboard.modifier

                    (action.modifier and KeyEvent.META_CTRL_ON) != 0 && isNavigationKey(action.code) ->
                        action.modifier or keyboard.modifier

                    else -> action.modifier
                }

                onKey(action.code, modifier)
            }

            private fun isNavigationKey(keyCode: Int): Boolean = keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT ||
                keyCode == KeyEvent.KEYCODE_MOVE_HOME ||
                keyCode == KeyEvent.KEYCODE_MOVE_END

            override fun onKey(
                keyEventCode: Int,
                metaState: Int,
            ) {
                // An uppercase letter key (e.g. from `{x: A}`) is passed to
                // rime as the uppercase keysym with Shift, matching what a
                // physical keyboard reports via the unicode char, so that
                // rime commits the uppercase letter in ascii mode as well.
                // The generated reverse mapping would otherwise resolve e.g.
                // KEYCODE_A to the lowercase name "a" (XK_a).
                val value =
                    if (metaState and KeyEvent.META_SHIFT_ON != 0 &&
                        keyEventCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z
                    ) {
                        'A'.code + (keyEventCode - KeyEvent.KEYCODE_A) // XK_A..XK_Z
                    } else {
                        val name = KeyCode.codeToKeyName(keyEventCode) ?: "VoidSymbol"
                        RimeKeyEvent.getKeycodeByName(name)
                    }
                val m = if (keyEventCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_EQUALS) {
                    metaState or KeyEvent.META_NUM_LOCK_ON
                } else {
                    metaState
                }
                val modifiers = KeyModifiers.fromMetaState(m).modifiers
                // Explicit virtual edit keys (big-key long-press copy/cut/
                // paste, theme Control+c presets, ...) must not depend on
                // the physical-keyboard Ctrl hook preferences, which are
                // off by default and made copy silently do nothing.
                val forceEdit = (m and KeyEvent.META_CTRL_ON) != 0 &&
                    keyEventCode in VIRTUAL_EDIT_KEYS
                service.postRimeJob {
                    // Backspace with the search query fully selected (the
                    // swipe-up preset) clears the search box, composing
                    // included, instead of nibbling the composition.
                    if (ClipboardSearchSession.active &&
                        ClipboardSearchSession.selectedAll &&
                        keyEventCode == KeyEvent.KEYCODE_DEL
                    ) {
                        ClipboardSearchSession.backspace()
                        clearComposition()
                        return@postRimeJob
                    }
                    if (service.hookKeyboard(keyEventCode, m, forceEdit)) {
                        Timber.d("handleKey: hook")
                        return@postRimeJob
                    }
                    if (processKey(value, modifiers)) {
                        Timber.d("handleKey: processKey")
                        return@postRimeJob
                    }
                    if (AppUtils.launchKeyCategory(service, keyEventCode)) {
                        Timber.d("handleKey: openCategory")
                        return@postRimeJob
                    }
                    // other special cases
                    if (keyEventCode == KeyEvent.KEYCODE_BACK) {
                        service.requestHideSelf(0)
                    }
                }
            }

            override fun onText(input: String) {
                if (input.isEmpty()) return
                Timber.d("onText: $input")
                val status = rime.run { statusCached }
                if (!input[0].isAsciiPrintable() && status.isComposing) {
                    service.postRimeJob { commitComposition() }
                }

                // An ASCII bracket pair with a trailing {Left} (e.g. the {}
                // key on the symbol keyboard) must commit literally. Sending
                // the braces through rime as simulated keys lets the schema
                // punctuator remap them in Chinese mode ({} -> 『』), which
                // also breaks the label the user tapped. Commit the pair and
                // center the cursor in one job so ordering is preserved.
                val asciiPair = ASCII_BRACKET_PAIRS.firstOrNull { input == "$it{Left}" }
                if (asciiPair != null) {
                    service.postRimeJob {
                        if (rime.run { statusCached }.isComposing) commitComposition()
                        service.commitText(asciiPair)
                        service.moveEditorCursor(-1)
                    }
                    return
                }

                val escaped = input.replace("{}", "{braceleft}{braceright}")
                var i = 0
                while (i < escaped.length) {
                    val value = when (val match = TEXT_INPUT_PATTERN.matchEntire(escaped.substring(i))) {
                        match if (match != null) -> match.groupValues[1]
                        else -> escaped[i].toString()
                    }

                    service.postRimeJob {
                        if (value.run { startsWith('{') && endsWith('}') }) {
                            val token = value.removeSurrounding("{", "}")
                            // A {Left}/{Right} trailing a bracket pair (e.g.
                            // 『』{Left}) must land the editor cursor between
                            // the pair. Routing it through rime as a Left key
                            // event is unreliable: some editors ignore the
                            // DPAD event right after a CJK bracket commit, so
                            // 『』/「」 never centered while {} did. Move the
                            // editor selection directly when not composing;
                            // while composing, Left still moves the
                            // composition caret via rime.
                            val cursorDelta = when (token) {
                                "Left" -> -1
                                "Right" -> 1
                                else -> 0
                            }
                            if (cursorDelta != 0 && !rime.run { statusCached }.isComposing) {
                                // Queue behind the key jobs the preceding
                                // segments posted, or the move runs before
                                // the pair has actually committed.
                                service.postRimeJob { service.moveEditorCursor(cursorDelta) }
                            } else {
                                onAction(theme.resolveAction(token))
                            }
                        } else if (!value[0].isAsciiPrintable()) {
                            service.commitText(value)
                        } else {
                            simulateKeySequence(value)
                        }
                    }

                    i += value.length
                }
            }
        }
    }

    companion object {
        private val VIRTUAL_EDIT_KEYS = setOf(
            KeyEvent.KEYCODE_A,
            KeyEvent.KEYCODE_C,
            KeyEvent.KEYCODE_V,
            KeyEvent.KEYCODE_X,
            KeyEvent.KEYCODE_Y,
            KeyEvent.KEYCODE_Z,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
        )

        /**
         * Regex for combined key events.
         * group(1) captures either:
         *   - a plain prefix (optionally preceded by {Escape}) from the left branch,
         *   - or a standalone {xxx} block from the right branch.
         * The trailing .* consumes the rest of the input without affecting group(1).
         */
        private val TEXT_INPUT_PATTERN = """^((?:\{Escape\})?[^{}]+|\{[^{}]+\}).*$""".toRegex()

        private val PLACEHOLDER_PATTERN = Regex(".*(%([1-4]\\$)?s).*")

        private val ASCII_BRACKET_PAIRS = listOf("()", "[]", "{}", "<>")
    }
}

// --- Big-key two-stage input parsing (prototype) ---
// A syllable is [initial] + final segment, where the final segment is
// either one group letter (a/o/e/i/u, optional delimiter) or a precise
// final followed by a delimiter. Zero-initial syllables have no initial.
private val bigkeyInitials = listOf(
    "zh", "ch", "sh",
    "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
    "j", "q", "x", "r", "z", "c", "s", "y", "w",
)
private val bigkeyPreciseFinals = listOf(
    "iang", "iong", "uang", "iao", "ian", "ing", "uan", "uai",
    "ang", "eng", "ong", "ian", "uan",
    "ao", "an", "ai", "ou", "ei", "er", "en", "ia", "ie", "iu", "in",
    "uo", "ui", "ua", "un", "ve", "vn",
    "a", "o", "e", "i", "u", "v",
).distinct().sortedByDescending { it.length }
private const val BIGKEY_GROUP_LETTERS = "aoeiu"

/** One parsed syllable: initial length and final-segment length. */
private data class BigkeySyllable(val initialLength: Int, val finalLength: Int)

private fun bigkeyParse(input: String): List<BigkeySyllable>? {
    if (input.isEmpty()) return emptyList()
    // Try syllable parses at this position, longest initial first.
    val initialOptions = bigkeyInitials.filter { input.startsWith(it) } + listOf("")
    for (initial in initialOptions) {
        val rest = input.drop(initial.length)
        // Precise final + delimiter.
        for (final in bigkeyPreciseFinals) {
            if (rest.startsWith(final + "'")) {
                val tail = bigkeyParse(rest.drop(final.length + 1))
                if (tail != null) {
                    return listOf(BigkeySyllable(initial.length, final.length + 1)) + tail
                }
            }
        }
        // Group letter, optional delimiter.
        if (rest.isNotEmpty() && rest[0] in BIGKEY_GROUP_LETTERS) {
            val delim = if (rest.length > 1 && rest[1] == '\'') 1 else 0
            val tail = bigkeyParse(rest.drop(1 + delim))
            if (tail != null) {
                return listOf(BigkeySyllable(initial.length, 1 + delim)) + tail
            }
        }
        // Incomplete syllable: initial only, at end of input.
        if (initial.isNotEmpty() && rest.isEmpty()) {
            return listOf(BigkeySyllable(initial.length, 0))
        }
    }
    return null
}

/** Length of the unit one backspace tap deletes, or null if unparseable. */
private fun bigkeyLastUnit(input: String): Int? {
    val syllables = bigkeyParse(input) ?: return null
    val last = syllables.lastOrNull() ?: return null
    return if (last.finalLength > 0) last.finalLength else last.initialLength
}

/** True when the remaining input ends with an initial awaiting its final. */
private fun bigkeyAwaitingFinal(input: String): Boolean {
    val syllables = bigkeyParse(input) ?: return false
    val last = syllables.lastOrNull() ?: return false
    return last.finalLength == 0 && last.initialLength > 0
}
