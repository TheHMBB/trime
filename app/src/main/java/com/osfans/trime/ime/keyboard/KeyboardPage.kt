// SPDX-FileCopyrightText: 2015 - 2024 Rime community
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.osfans.trime.ime.keyboard

import android.graphics.Point
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import com.osfans.trime.R
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.daemon.RimeConnection
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.model.TextKeyboard
import com.osfans.trime.ime.broadcast.EnterKeyDisplayDelegate
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.keyboard.KeyboardPrefs.isLandscapeMode
import com.osfans.trime.ime.page.InputPage
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ime.page.PageRetention
import com.osfans.trime.ime.popup.PopupDelegate
import com.osfans.trime.util.isLandscape
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.systemservices.windowManager
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber

class KeyboardPage(di: DI) :
    InputPage(di),
    InputBroadcastReceiver {
    private val service: TrimeInputMethodService by instance()
    private val theme: Theme by instance()
    private val rime: RimeConnection by instance()
    private val commonKeyboardActionListener: CommonKeyboardActionListener by instance()
    private val popup: PopupDelegate by instance()
    private val enterKeyDisplay: EnterKeyDisplayDelegate by instance()

    private val cursorCapsMode: Int
        get() =
            service.currentInputEditorInfo.run {
                if (inputType != InputType.TYPE_NULL) {
                    service.currentInputConnection?.getCursorCapsMode(inputType) ?: 0
                } else {
                    0
                }
            }

    private val _currentKeyboardHeight =
        MutableSharedFlow<Int>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val currentKeyboardHeight = _currentKeyboardHeight.asSharedFlow()

    /**
     * Unscaled key area height of the floating keyboard.
     *
     * Right after a mode switch the active keyboard is still the docked one,
     * so fall back to the base keyboard's configured height to keep the height
     * limit in effect until the floating keyboard is built.
     */
    val baseKeyboardHeightPx: Int
        get() {
            activeKeyboard?.takeIf { it.isFloatingLayout }?.unscaledKeyboardHeight?.let { return it }
            val config = theme.presetKeyboards[currentKeyboardBaseId] ?: theme.presetKeyboards["default"]
            val height = config?.keyboardHeight?.takeIf { it > 0 } ?: theme.style.keyboardHeight
            return context.dp(height)
        }

    private lateinit var keyboardView: FrameLayout

    /**
     * Whether the keyboard is laid out for the floating card.
     *
     * Set by the input view before this window is created: the service still
     * points at the previous view while the new one is being constructed.
     */
    var isFloating: Boolean = false

    /** Scale of the floating card's key area, chosen by the user. */
    var floatingScalePercent: Int = 100

    companion object {
        lateinit var currentKeyboard: Keyboard

        private const val MAX_CACHED_KEYBOARDS = 3

        private const val PAGE_TURN_MS = 220L

        private val PAGE_ID_REGEX = Regex("^(.+?)(\\d+)$")
    }

    override val route: InputRoute
        get() = InputRoute.Keyboard

    override val retention: PageRetention
        get() = PageRetention.Retained

    override val observesWhileHidden: Boolean
        get() = true

    private val presetKeyboardIds = theme.presetKeyboards.keys.toList()
    private var currentKeyboardId = ""

    /**
     * The keyboard requested by the user, before the landscape variant is
     * applied for the current floating mode. It lets a mode change resolve the
     * layout again without losing the original selection.
     */
    private var currentKeyboardBaseId = ""
    private var lastKeyboardId = ""
    private var lastLockKeyboardId = ""

    /** Schema that was active when [lastLockKeyboardId] was remembered. */
    private var lastLockSchemaId = ""
    private val keyboardToggle = KeyboardToggleTracker()

    /**
     * Built keyboards are expensive: one [Keyboard] with all its keys plus one [KeyboardView]
     * with a view per key. Keep a few of them so switching between the common layouts stays
     * instant, but never unbounded — a theme can define dozens of keyboards.
     *
     * Access order so the least recently used entry is evicted first; the current keyboard is
     * always the most recently used one and is additionally excluded from eviction.
     */
    private val cachedKeyboards =
        object : LinkedHashMap<String, Pair<Keyboard, KeyboardView>>(4, 0.75f, true) {}

    /** ASCII mode survives eviction, since a rebuilt keyboard would otherwise forget it. */
    private val lastAsciiModes = mutableMapOf<String, Boolean>()

    private val activeKeyboard: Keyboard? get() = cachedKeyboards[currentKeyboardId]?.first
    private val currentKeyboardView: KeyboardView? get() = cachedKeyboards[currentKeyboardId]?.second

    private val keyboardActionListener = commonKeyboardActionListener.listener

    private var lastIsPortrait: Boolean? = null
    private var containerWidth: Int = 0
    private var allowedWidth: Int = 0

    /**
     * While the floating card is being resized, its width changes on every
     * touch move. Building keys for each of those widths is expensive, so the
     * width is recorded but the rebuild is left to the caller's final refresh.
     */
    private var layoutRefreshSuspended = false

    /** Rebuilds the keyboard when the user drags the height slider, for live preview. */
    @Keep
    private val heightScaleListener = PreferenceDelegate.OnChangeListener<Int> { _, _ ->
        if (::keyboardView.isInitialized) keyboardView.post { refreshKeyboards() }
    }

    init {
        AppPrefs.defaultInstance().keyboard.keyboardHeightScale
            .registerOnChangeListener(heightScaleListener)
    }

    private val onKeyboardViewLayoutChangeListener =
        View.OnLayoutChangeListener { v, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0 && allowedWidth != width) {
                val isPortrait = !context.resources.configuration.isLandscape()
                lastIsPortrait = isPortrait
                containerWidth = width
                allowedWidth = width
                // Cached keyboards were laid out for the old width, and the
                // floating flag applies to every cached layout.
                if (!layoutRefreshSuspended) v.post { refreshKeyboards() }
            }
        }

    override fun contentView(): View {
        keyboardView = context.frameLayout(R.id.keyboard_view)
        keyboardView.addOnLayoutChangeListener(onKeyboardViewLayoutChangeListener)
        val baseId = resolveBaseKeyboard(".default")
        attachKeyboard(resolveKeyboardId(baseId), baseId)
        return keyboardView
    }

    private fun detachCurrentView(keepForAnimation: Boolean = false): KeyboardView? {
        val old = currentKeyboardView
        old?.also {
            it.onDetach()
            if (!keepForAnimation) keyboardView.removeView(it)
        }
        activeKeyboard?.lastAsciiMode = rime.run { statusCached }.isAsciiMode
        activeKeyboard?.setShiftHooked(false)
        return old
    }

    /** 计算键盘可用宽度：优先使用已测量的容器宽度，否则回退到系统窗口测量。 */
    private fun computeAllowedWidth(): Int {
        val isPortrait = !context.resources.configuration.isLandscape()

        if (containerWidth > 0 && lastIsPortrait == isPortrait) {
            return containerWidth
        }

        val padding = theme.style.run {
            // The floating card uses the portrait layout, so it also uses the
            // portrait side padding.
            if (!isFloating && context.isLandscapeMode()) keyboardPaddingLand else keyboardPadding
        }

        val safeWidth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = context.windowManager.maximumWindowMetrics
            val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val displayWidth = context.resources.displayMetrics.widthPixels
            val windowWidth = windowMetrics.bounds.width() - insets.left - insets.right
            if (windowWidth < displayWidth - context.dp(1)) displayWidth else windowWidth
        } else {
            @Suppress("DEPRECATION")
            val size = Point()
            @Suppress("DEPRECATION")
            context.windowManager.defaultDisplay.getSize(size)
            size.x
        }

        val width = safeWidth - 2 * context.dp(padding)
        allowedWidth = width
        return width
    }

    private fun selectKeyboardConfig(name: String): TextKeyboard? {
        val config = theme.presetKeyboards[name] ?: theme.presetKeyboards["default"]
        val importPreset = config?.importPreset
        if (!importPreset.isNullOrEmpty()) {
            return selectKeyboardConfig(importPreset)
        }
        return config
    }

    private fun attachKeyboard(
        target: String,
        baseId: String = target,
        resetInputState: Boolean = true,
    ) {
        currentKeyboardId = target
        currentKeyboardBaseId = baseId
        lastKeyboardId = baseId

        val config = selectKeyboardConfig(target)
        val cached = cachedKeyboards[target]
        val keyboard =
            cached?.first
                ?: Keyboard(
                    context,
                    theme,
                    computeAllowedWidth(),
                    config,
                    floating = isFloating,
                    floatingScalePercent = floatingScalePercent,
                )
        val view =
            cached?.second
                ?: KeyboardView(context, theme, keyboard, popup, service, keyboardActionListener, enterKeyDisplay)

        if (cached == null) {
            keyboard.lastAsciiMode = lastAsciiModes[target] ?: keyboard.asciiMode
            cacheKeyboard(target, keyboard to view)
        }

        keyboard.also {
            runBlocking { _currentKeyboardHeight.emit(it.keyboardHeight) }
            if (it.isLock) {
                lastLockKeyboardId = baseId
                lastLockSchemaId = rime.run { statusCached }.schemaId
            }
            dispatchCapsState(it::setShifted)

            // Only a real keyboard switch may reset ASCII mode, and only for
            // keyboards that ask for it (reset_ascii_mode). Otherwise the live
            // mode carries over: restoring a per-keyboard remembered mode here
            // would silently undo a Mode_switch the user just made on another
            // layout (e.g. long-press space to Chinese, then the number
            // keyboard forcing ASCII back on). Rebuilding the same keyboard
            // for a width or floating-mode change must also keep the live
            // mode and composition untouched.
            if (resetInputState && it.resetAsciiMode) {
                val currentMode = rime.run { statusCached }.isAsciiMode
                val targetMode = it.asciiMode

                if (currentMode != targetMode) {
                    service.postRimeJob {
                        commitComposition()
                        setRuntimeOption("ascii_mode", targetMode)
                    }
                }
            }

            currentKeyboard = it
        }

        view.pageSwipeEnabled = { pageNeighbor(1) != null || pageNeighbor(-1) != null }
        view.onPageSwipe = { direction ->
            pageNeighbor(direction)?.let { switchKeyboard(it) }
        }
        view.let {
            keyboardView.apply {
                (it.parent as? android.view.ViewGroup)?.removeView(it)
                add(it, lParams(matchParent, matchParent))
            }
        }
    }

    private fun smartMatchKeyboard(): String {
        // 主题的布局中包含方案id，直接采用
        val currentSchema = rime.run { statusCached }.schemaId
        if (presetKeyboardIds.contains(currentSchema)) {
            return currentSchema
        }
        val alphabet = rime.run { schemaCached }.alphabet
        val layout =
            when {
                alphabet.all { it.isLetter() } -> "qwerty"

                // 包含 26 个字母
                alphabet.all { it.isLetter() || ",./;".any(it::equals) } -> "qwerty_"

                // 包含 26 个字母和,./;
                alphabet.all { it.isLetterOrDigit() } -> "qwerty0"

                // 包含 26 个字母和数字键
                else -> "default"
            }
        return if (presetKeyboardIds.contains(layout)) layout else "default"
    }

    /** Keyboards that can be navigated to; landscape variants are not entries of their own. */
    private val baseKeyboardIds: List<String> by lazy {
        val variants = theme.presetKeyboards.values.mapNotNull { it.landscapeKeyboard }.toSet()
        presetKeyboardIds.filterNot { it in variants }.ifEmpty { presetKeyboardIds }
    }

    /** Resolves aliases such as `.next` to a keyboard's logical ID. */
    private fun resolveBaseKeyboard(id: String): String {
        val currentIdx = baseKeyboardIds.indexOf(currentKeyboardBaseId)
        val dot =
            when (id) {
                ".default" -> smartMatchKeyboard()

                ".prior" -> baseKeyboardIds.getOrNull(currentIdx - 1) ?: currentKeyboardBaseId

                ".next" -> baseKeyboardIds.getOrNull(currentIdx + 1) ?: currentKeyboardBaseId

                ".last" -> lastKeyboardId

                ".last_lock" -> lockReturnKeyboard()

                ".ascii" -> {
                    var ascii = activeKeyboard?.asciiKeyboard
                    if (ascii.isNullOrEmpty()) {
                        ascii = lockReturnKeyboard()
                    }
                    if (presetKeyboardIds.contains(ascii)) ascii else currentKeyboardBaseId
                }

                else -> {
                    id.ifEmpty {
                        if (activeKeyboard?.isLock == true) currentKeyboardBaseId else lockReturnKeyboard()
                    }
                }
            }
        return dot.ifEmpty { smartMatchKeyboard() }
    }

    /**
     * The remembered lock keyboard, but only while the schema it was
     * remembered under is still active. A schema layout with `lock: true`
     * (the big-key pinyin keyboard) must not pull the user back after they
     * switch to another schema: focus changes and returns from secondary
     * pages resolve through here, and without the schema check a Wubi user
     * who once visited the big-key layout kept landing back on it.
     */
    private fun lockReturnKeyboard(): String = lockReturnKeyboard(
        lastLockKeyboardId,
        lastLockSchemaId,
        rime.run { statusCached }.schemaId,
    )

    /** Applies the landscape variant only to the docked keyboard. */
    private fun resolveKeyboardId(baseId: String): String {
        var final = baseId
        // 切换到横屏布局；悬浮键盘始终使用竖屏布局。
        if (!isFloating && service.isLandscapeMode()) {
            val landscape =
                theme.presetKeyboards[final]?.landscapeKeyboard ?: ""
            if (landscape.isNotEmpty() && presetKeyboardIds.contains(landscape)) final = landscape
        }
        return final
    }

    private fun cacheKeyboard(id: String, entry: Pair<Keyboard, KeyboardView>) {
        cachedKeyboards[id] = entry
        while (cachedKeyboards.size > MAX_CACHED_KEYBOARDS) {
            val eldest = cachedKeyboards.entries.firstOrNull { it.key != currentKeyboardId } ?: break
            lastAsciiModes[eldest.key] = eldest.value.first.lastAsciiMode
            cachedKeyboards.remove(eldest.key)
        }
    }

    private fun clearKeyboardCache() {
        cachedKeyboards.forEach { (id, entry) -> lastAsciiModes[id] = entry.first.lastAsciiMode }
        cachedKeyboards.clear()
    }

    /**
     * Drops every built keyboard but the current one, e.g. when the system is short on memory.
     */
    fun trimCache() {
        val current = cachedKeyboards[currentKeyboardId] ?: return
        if (cachedKeyboards.size <= 1) return
        clearKeyboardCache()
        cachedKeyboards[currentKeyboardId] = current
    }

    /** Drops drawables cached by every built keyboard's keys. */
    fun releaseKeyDrawables() {
        cachedKeyboards.values.forEach { (keyboard, _) ->
            keyboard.keys.forEach { it.clearCachedDrawables() }
        }
    }

    /**
     * Sibling page of a paged keyboard (bqrw3 -> bqrw4), or null when the
     * current keyboard is not part of a numbered page series. Powers
     * horizontal swipe paging on emoji/symbol pages, whose 上页/下页
     * buttons are small targets.
     */
    private fun pageNeighbor(direction: Int): String? {
        val match = PAGE_ID_REGEX.matchEntire(currentKeyboardBaseId) ?: return null
        val (prefix, page) = match.destructured
        val target = prefix + (page.toInt() + direction)
        return target.takeIf { it in theme.presetKeyboards }
    }

    /** +1/-1 when both ids are pages of the same numbered series, else 0. */
    private fun pageTurnDirection(from: String, to: String): Int {
        val a = PAGE_ID_REGEX.matchEntire(from) ?: return 0
        val b = PAGE_ID_REGEX.matchEntire(to) ?: return 0
        if (a.groupValues[1] != b.groupValues[1]) return 0
        return b.groupValues[2].toInt().compareTo(a.groupValues[2].toInt())
    }

    private fun animatePageTurn(oldView: KeyboardView, direction: Int) {
        val newView = currentKeyboardView ?: return
        if (keyboardView.width <= 0) {
            keyboardView.removeView(oldView)
            return
        }
        // A rapid second turn may leave an older view mid-animation.
        for (i in keyboardView.childCount - 1 downTo 0) {
            val child = keyboardView.getChildAt(i)
            if (child !== oldView && child !== newView) {
                keyboardView.removeView(child)
            }
        }
        // Only the paged content slides; the category row and the bottom
        // function row are chrome and stay fixed.
        oldView.slideMiddleRows(direction, entering = false, PAGE_TURN_MS) {
            keyboardView.removeView(oldView)
        }
        newView.slideMiddleRows(direction, entering = true, PAGE_TURN_MS)
    }

    fun switchKeyboard(
        to: String,
        allowToggle: Boolean = false,
    ) {
        val requested = resolveBaseKeyboard(to)
        // Tapping the toolbar entry again (e.g. the emoji button while the
        // emoji keyboard is open) returns to the main keyboard. Keys inside
        // the keyboard itself never toggle: re-tapping the selected emoji
        // category tab must stay put, like a tab bar.
        val baseId = keyboardToggle.resolve(
            requested = requested,
            current = currentKeyboardBaseId,
            main = smartMatchKeyboard(),
            allowToggle = allowToggle,
        )
        val target = resolveKeyboardId(baseId)
        ContextCompat.getMainExecutor(service).execute {
            if (target == currentKeyboardId && baseId == currentKeyboardBaseId) return@execute
            // Paged keyboards (emoji/symbol pages) slide in from the side
            // the page turn came from, so the change reads as paging
            // instead of an unexplained instant swap.
            val direction = pageTurnDirection(currentKeyboardBaseId, baseId)
            val oldView = detachCurrentView(keepForAnimation = direction != 0)
            attachKeyboard(target, baseId)
            if (direction != 0 && oldView != null) {
                animatePageTurn(oldView, direction)
            }
        }
        Timber.d("Switched to keyboard: $target")
    }

    /**
     * Suspends the rebuild triggered by the keyboard view's width changing.
     *
     * The floating card is resized on every touch move, but rebuilding all key
     * views for every intermediate width is wasteful. The caller must resume
     * the listener and call [refreshKeyboards] once the final width is laid
     * out.
     */
    fun setLayoutRefreshSuspended(suspended: Boolean) {
        layoutRefreshSuspended = suspended
    }

    /**
     * Drops every built keyboard and rebuilds the current one. Needed when the available width
     * changes, because keys are laid out with absolute pixel sizes: keeping the other entries
     * would leave them at the previous width.
     *
     * This is a geometry-only rebuild: it must not run the keyboard-switch ASCII reset.
     */
    fun refreshKeyboards() {
        val target = currentKeyboardId.ifEmpty { return }
        rebuildKeyboard(target, currentKeyboardBaseId.ifEmpty { target })
    }

    /**
     * Rebuilds the current keyboard after the floating mode changed.
     *
     * Scaled or docked keyboards use different dimensions depending on whether
     * they are floating, and the landscape variant must be re-evaluated while
     * keeping the user's original keyboard selection and input state.
     */
    fun refreshKeyboardsForFloatingMode() {
        val baseId = currentKeyboardBaseId.ifEmpty { currentKeyboardId.ifEmpty { return } }
        rebuildKeyboard(resolveKeyboardId(baseId), baseId)
    }

    private fun rebuildKeyboard(target: String, baseId: String) {
        val liveAsciiMode = rime.run { statusCached }.isAsciiMode
        detachCurrentView()
        clearKeyboardCache()
        // A landscape variant may not have been cached under the new target.
        // Carry the live mode over so the rebuilt keyboard starts in sync.
        lastAsciiModes[target] = liveAsciiMode
        attachKeyboard(target, baseId, resetInputState = false)
    }

    /** Repaints the keyboard after a color-scheme switch; keys re-resolve their colors. */
    override fun refreshColors() {
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onEnterKeyLabelUpdate(label: String) {
        cachedKeyboards.values.forEach { (_, view) -> view.invalidateAllKeys() }
    }

    override fun onStartInput(info: EditorInfo) {
        // A focus change can reuse the current keyboard (switchKeyboard returns
        // early for an unchanged ID), so detachCurrentView won't clear it here.
        // Drop the arrow-hook flag explicitly, otherwise dispatchCapsState keeps
        // returning early and suppresses auto-capitalization in the new editor.
        activeKeyboard?.setShiftHooked(false)
        val targetKeyboard =
            when (info.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) {
                EditorInfo.IME_FLAG_FORCE_ASCII -> ".ascii"

                else -> {
                    when (info.inputType and InputType.TYPE_MASK_CLASS) {
                        InputType.TYPE_CLASS_NUMBER,
                        InputType.TYPE_CLASS_PHONE,
                        InputType.TYPE_CLASS_DATETIME,
                        -> "number"

                        InputType.TYPE_CLASS_TEXT -> {
                            when (info.inputType and InputType.TYPE_MASK_VARIATION) {
                                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                                -> ".ascii"

                                else -> ""
                            }
                        }

                        else -> ""
                    }
                }
            }
        switchKeyboard(targetKeyboard)
        if (targetKeyboard == ".ascii" || targetKeyboard == "number") {
            service.postRimeJob { forceAsciiMode() }
        } else {
            val resetMode =
                activeKeyboard
                    ?.takeIf { theme.style.resetAsciiModeOnFocusChange && it.resetAsciiMode }
                    ?.asciiMode
            service.postRimeJob {
                // Leaving an editor that forced ASCII puts its saved mode back;
                // otherwise the theme decides what this editor starts with.
                if (!restoreAsciiMode() && resetMode != null && getRuntimeOption("ascii_mode") != resetMode) {
                    setRuntimeOption("ascii_mode", resetMode)
                }
            }
        }
    }

    private fun dispatchCapsState(setShift: (Boolean, Boolean) -> Unit) {
        // Keep the Shift state that hook_shift_arrow preserved while the
        // arrow-key driven selection update is being applied. The flag is
        // consumed by onSelectionUpdate, so it cannot linger past that update.
        if (activeKeyboard?.isShiftHooked == true) return
        val status = rime.run { statusCached }
        if (theme.style.autoCaps == true && status.isAsciiMode && currentKeyboardView?.isCapsOn == false) {
            setShift(false, cursorCapsMode != 0)
        }
    }

    override fun onKeyAppearanceUpdate(composing: Boolean, menu: Boolean, paging: Boolean) {
        if (!rime.run { statusCached }.isAsciiMode) {
            activeKeyboard?.appearanceStateKeys?.forEach { key ->
                currentKeyboardView?.invalidateKeyByIndex(key.index)
            }
        }
    }

    override fun onSelectionUpdate(
        start: Int,
        end: Int,
    ) {
        val keyboard = activeKeyboard
        if (keyboard?.isShiftHooked == true) {
            // The hook exists only for the selection update caused by a
            // Shift+arrow key. Consume it here so later, unrelated cursor
            // moves still get normal auto-capitalization handling.
            keyboard.setShiftHooked(false)
            return
        }
        dispatchCapsState { on, shifted ->
            activeKeyboard?.setShifted(on, shifted)?.let { if (it) currentKeyboardView?.invalidateAllKeys() }
        }
    }

    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        // The lock memory belongs to the previous schema; the new schema's
        // own keyboard (attached by the switch below) re-establishes it if
        // that layout is a lock keyboard.
        lastLockKeyboardId = ""
        lastLockSchemaId = ""
        switchKeyboard(".default")
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        val option = value.option
        when {
            option.startsWith("_keyboard_") -> {
                val target = option.removePrefix("_keyboard_")
                if (target.isNotEmpty()) {
                    switchKeyboard(target)
                }
            }

            option.startsWith("_key_") -> {
                val what = option.removePrefix("_key_")
                if (what.isNotEmpty() && value.value) {
                    commonKeyboardActionListener
                        .listener
                        .onAction(theme.resolveAction(what))
                }
            }

            option == "ascii_mode" && !value.value -> {
                // 回到中文时，释放 Shift 锁定
                activeKeyboard?.resetShift()
            }
        }
        currentKeyboardView?.invalidateAllKeys()
    }

    override fun onHidden() {
        currentKeyboardView?.onDetach()
    }
}

/**
 * Whether a remembered lock keyboard may be returned to: only under the
 * schema that was active when it was remembered. Returns "" otherwise, so
 * the caller falls back to the current schema's own keyboard.
 */
internal fun lockReturnKeyboard(
    lastLockKeyboardId: String,
    lastLockSchemaId: String,
    currentSchemaId: String,
): String = if (lastLockKeyboardId.isNotEmpty() && lastLockSchemaId == currentSchemaId) {
    lastLockKeyboardId
} else {
    ""
}

/**
 * Remembers how a secondary keyboard (emoji, symbols, number, ...) was
 * entered so tapping its entry again toggles back to the main keyboard,
 * the way most IMEs treat their emoji button. Paging inside the secondary
 * keyboard (emoji page 1 -> 2 -> 3) keeps the original entry, so the
 * toolbar button still returns home from any page.
 */
internal class KeyboardToggleTracker {
    private var entryKeyboardId = ""
    private var returnKeyboardId = ""

    fun resolve(
        requested: String,
        current: String,
        main: String,
        allowToggle: Boolean = true,
    ): String {
        if (requested == main) {
            entryKeyboardId = ""
            returnKeyboardId = ""
            return requested
        }
        if (allowToggle && current != main && (requested == current || requested == entryKeyboardId)) {
            val back = returnKeyboardId.ifEmpty { main }
            entryKeyboardId = ""
            returnKeyboardId = ""
            return back
        }
        if (current == main) {
            entryKeyboardId = requested
            returnKeyboardId = current
        }
        return requested
    }
}
