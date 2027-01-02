/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.core

import com.osfans.trime.BuildConfig
import com.osfans.trime.core.data.DataManager
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.data.opencc.OpenCCDictManager
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ime.core.InlinePreeditMode
import com.osfans.trime.util.DeployNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

/**
 * Rime JNI and instance methods
 *
 * @see [librime](https://github.com/rime/librime)
 */
class Rime :
    RimeApi,
    RimeLifecycleOwner {
    private val lifecycleRegistry = RimeLifecycleRegistry()
    override val lifecycle get() = lifecycleRegistry

    override val messageFlow = messageFlow_.asSharedFlow()

    override val isReady: Boolean
        get() = lifecycle.currentState == RimeLifecycle.State.READY

    override val isDeploying: Boolean
        get() = deploying.get()

    override var schemaCached = RimeSchema(".default")
        private set

    override var statusCached = StatusProto()
        private set

    override var compositionCached = CompositionProto()
        private set

    override var hasMenu: Boolean = false
        private set

    override var paging: Boolean = false
        private set

    private val sharedInputState by AppPrefs.defaultInstance().general.sharedInputState

    /** Input context requested by the IME, kept across maintenance for restoration. */
    private var requestedContext = InputContextRequest(pkgName = null, privateMode = false)

    /**
     * Session active in the native pool, or null when the native sessions were
     * dropped. A null [ActiveSession.target] is the shared session.
     */
    @Volatile
    private var activeSession: ActiveSession? = null

    /** ASCII mode to put back when the forced one is released. */
    private var asciiBeforeForce: Boolean? = null

    /** `app_options` of the deployed `default` config, loaded on first use. */
    private var appOptions: Map<String, Map<String, Boolean>>? = null

    private val dispatcher =
        RimeDispatcher(
            object : RimeDispatcher.RimeController {
                override fun nativeStartup() {
                    startRime(false)
                    lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_READY)
                }

                override fun nativeFinalize() {
                    exitRimeAndDropSessions()
                }
            },
        )

    private val lock = Mutex()

    /**
     * Deployment failures already accounted for by [deployWithAttempts]: its
     * handler runs synchronously before the message reaches the daemon's
     * collector, so the daemon can consume one token per such failure instead
     * of notifying (or scheduling another retry) for an attempt that the
     * deploy loop is already handling.
     */
    private val suppressedDeployFailures = AtomicInteger(0)

    /**
     * A deployment that timed out may still report Failure afterwards; that
     * late message belongs to the timed-out attempt (already reported, and
     * deliberately not retried), so it is suppressed until this deadline.
     */
    @Volatile
    private var deployTimeoutSuppressionUntil = 0L

    /** Returns true when a Failure message is one [deployWithAttempts] owns. */
    internal fun consumeSuppressedDeployFailure(): Boolean {
        while (true) {
            val count = suppressedDeployFailures.get()
            if (count <= 0) break
            if (suppressedDeployFailures.compareAndSet(count, count - 1)) return true
        }
        if (System.currentTimeMillis() < deployTimeoutSuppressionUntil) {
            deployTimeoutSuppressionUntil = 0L
            return true
        }
        return false
    }

    private val inlinePreeditMode by AppPrefs.defaultInstance().general.inlinePreeditMode
    private val showAsciiSwitchTips by AppPrefs.defaultInstance().general.asciiSwitchTips
    private val forceDelimiterConfirm by AppPrefs.defaultInstance().general.forceDelimiterConfirm

    private var asciiSwitchTipsJob: Job? = null
    private var isNullInputType = true
    private var lastAsciiTipsText = ""
    private var pagingMode = false
    private var rawInputBeforeKey = ""

    init {
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            throw IllegalStateException("Rime has already been created!")
        }
    }

    private suspend inline fun <T> withRimeContext(crossinline block: suspend () -> T): T = withContext(dispatcher) {
        block()
    }

    /**
     * Runs [block] on the rime thread with an active session, recreating the
     * requested one if a maintenance round dropped it. Returns [default] when
     * activation fails.
     */
    private suspend inline fun <T> withInputSession(default: T, crossinline block: suspend () -> T): T = withRimeContext {
        if (ensureInputSession()) {
            // The app's private-mode decision (vocabulary learning switch,
            // password/private fields) outranks user configuration: schema
            // switches, key bindings, app_options and Lua can all set the
            // private_mode option inside the session, so re-assert it before
            // every operation instead of only when the session activates.
            applyPrivateMode()
            block()
        } else {
            default
        }
    }

    override suspend fun isEmpty(): Boolean = withInputSession(true) {
        getCurrentRimeSchema() == ".default" // 無方案
    }

    override suspend fun deploy(): Boolean = deployWithAttempts(MAX_DEPLOY_ATTEMPTS)

    /**
     * Deploys, retrying a failed attempt after re-syncing (see
     * [DeployRetryPolicy]). The failure notification is shown only when the
     * last attempt fails; intermediate failures are suppressed for the daemon
     * through [consumeSuppressedDeployFailure]. A timeout counts as failure
     * without retrying and without letting the timeout exception escape.
     */
    internal suspend fun deployWithAttempts(maxAttempts: Int): Boolean = lock.withLock {
        var engineRunning = false
        var deploySucceeded = false
        var staleRemovedAny = false
        try {
            for (attempt in 1..maxAttempts) {
                UserDataManager.sync()
                // A schema file deleted by hand must not fail the whole deployment:
                // drop dead schema_list entries before librime reads them.
                val staleRemoved = UserDataManager.cleanupStaleSchemas()
                if (staleRemoved.isNotEmpty()) {
                    staleRemovedAny = true
                    Timber.w("Cleaned stale schemas before deploy: %s", staleRemoved)
                }
                val deployFinished = CompletableDeferred<Boolean>()
                val deployHandler: (RimeMessage<*>) -> Unit = { message ->
                    if (message is RimeMessage.DeployMessage) {
                        when (message.data) {
                            RimeMessage.DeployMessage.State.Start -> Unit

                            RimeMessage.DeployMessage.State.Success -> {
                                deployFinished.complete(true)
                            }

                            RimeMessage.DeployMessage.State.Failure -> {
                                suppressedDeployFailures.incrementAndGet()
                                deployFinished.complete(false)
                            }
                        }
                    }
                }
                registerRimeMessageHandler(deployHandler)
                val outcome =
                    try {
                        withRimeContext {
                            exitRimeAndDropSessions()
                            startRime(true)
                            engineRunning = true
                        }
                        when (
                            withContext(Dispatchers.IO) {
                                withTimeoutOrNull(5.minutes) {
                                    deployFinished.await()
                                }
                            }
                        ) {
                            true -> DeployOutcome.SUCCESS
                            false -> DeployOutcome.FAILURE
                            null -> DeployOutcome.TIMEOUT
                        }
                    } finally {
                        unregisterRimeMessageHandler(deployHandler)
                    }
                deploySucceeded = outcome == DeployOutcome.SUCCESS
                if (deploySucceeded) break
                if (outcome == DeployOutcome.TIMEOUT) {
                    deployTimeoutSuppressionUntil =
                        System.currentTimeMillis() + DEPLOY_TIMEOUT_SUPPRESSION_MS
                    Timber.e("Rime deploy timed out; not retrying")
                    break
                }
                Timber.e("Rime deploy failed (attempt %d of %d)", attempt, maxAttempts)
                if (DeployRetryPolicy.shouldRetry(outcome, attempt, maxAttempts)) {
                    Timber.w("Retrying deploy after re-sync")
                }
            }
            writeDeployDiagnostic(deploySucceeded)
            // Push the cleaned schema list back to the external tree so the
            // dead entries do not return on the next sync.
            if (staleRemovedAny) UserDataManager.sync()
        } finally {
            if (engineRunning) withRimeContext { restoreRequestedSession() }
        }
        // A failed deploy is reported through the deploy notification (which
        // opens the log page); it must not crash the app.
        if (!deploySucceeded) {
            runCatching { DeployNotification.showFailureWithLog() }
                .onFailure { Timber.w(it, "Failed to show deploy failure notification") }
        }
        deploySucceeded
    }

    /**
     * Records what deployment actually produced, in plain text next to the
     * librime logs. A schema can be enabled and selectable yet never compile
     * (no build/<schema>.schema.yaml), and without this record that failure
     * is invisible from outside the app.
     */
    private fun writeDeployDiagnostic(success: Boolean) {
        runCatching {
            val userDir = UserDataManager.userDataDir
            val logsDir = File(userDir, "logs").apply { mkdirs() }
            fun listing(dir: File, suffix: String): List<String> = dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(suffix) }
                ?.sortedBy { it.name }
                ?.map { "${it.name} ${it.length()} ${it.lastModified()}" }
                .orEmpty()
            val text = buildString {
                appendLine("deploy success=$success time=${System.currentTimeMillis()}")
                appendLine("userDataDir=${userDir.absolutePath}")
                appendLine("-- schema sources --")
                listing(userDir, ".schema.yaml").forEach { appendLine(it) }
                appendLine("-- build outputs --")
                listing(File(userDir, "build"), "").forEach { appendLine(it) }
                appendLine("-- logs --")
                listing(logsDir, "").forEach { appendLine(it) }
            }
            File(logsDir, "deploy-diagnostic.txt").writeText(text)
            Timber.i("Deploy diagnostic written: success=%s", success)
        }.onFailure { Timber.w(it, "Failed to write deploy diagnostic") }
    }

    override suspend fun updateConfig() = withRimeContext {
        exitRimeAndDropSessions()
        startRime(false)
        restoreRequestedSession()
    }

    override suspend fun syncUserData(): Boolean = lock.withLock {
        UserDataManager.sync()
        // RimeSyncUserData schedules maintenance asynchronously and returns once the
        // worker is started. Wait for DeployMessage so callers (e.g. export) only
        // proceed after sync/<installation_id>/ has been written.
        val syncFinished = CompletableDeferred<Boolean>()
        val syncHandler: (RimeMessage<*>) -> Unit = { message ->
            if (message is RimeMessage.DeployMessage) {
                when (message.data) {
                    RimeMessage.DeployMessage.State.Success -> syncFinished.complete(true)
                    RimeMessage.DeployMessage.State.Failure -> syncFinished.complete(false)
                    else -> {}
                }
            }
        }
        registerRimeMessageHandler(syncHandler)
        val syncOk =
            try {
                deploying.set(true)
                val started = withRimeContext { syncAndDropSessions() }
                started && withContext(Dispatchers.IO) {
                    withTimeout(5.minutes) {
                        syncFinished.await()
                    }
                }
            } finally {
                unregisterRimeMessageHandler(syncHandler)
                withRimeContext { restoreRequestedSession() }
            }
        // Mirror the local user data dir back to the external tree, so the
        // userdb dumps written by the maintenance above are pushed out.
        return syncOk && UserDataManager.sync()
    }

    override suspend fun processKey(
        value: Int,
        modifiers: UInt,
        isVirtual: Boolean,
    ): Boolean = withInputSession(false) {
        processKeyInner(value, modifiers.toInt(), isVirtual)
    }

    override suspend fun processKey(
        value: KeyValue,
        modifiers: KeyModifiers,
        isVirtual: Boolean,
    ): Boolean = withInputSession(false) {
        processKeyInner(value.value, modifiers.toInt(), isVirtual)
    }

    override suspend fun simulateKeySequence(sequence: String): Boolean = withInputSession(false) {
        Timber.d("simulateKeySequence: $sequence")
        if (simulateRimeKeySequence(sequence)) {
            val commit = getRimeCommit()
            val input = getRimeRawInput()
            if (!commit.text.isNullOrEmpty() || input.isNotEmpty()) {
                emitResponse(commit)
                true
            } else {
                emitResponse(CommitProto(sequence))
                false
            }
        } else {
            false
        }.also { Timber.d("simulateKeySequence ${if (it) "success" else "failed"}") }
    }

    override suspend fun selectCandidate(idx: Int, global: Boolean): Boolean = withInputSession(false) {
        selectRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun confirmDelimiter(): Boolean = withInputSession(false) {
        val apostrophe = '\''.code
        val rawInput = getRimeRawInput()
        // 分词 with nothing composing is a no-op: sending the apostrophe
        // would commit a literal ′ (big-key layouts have a dedicated
        // delimiter key that must only delimit).
        if (rawInput.isEmpty() && !getRimeResponse(pagingMode).status.isAsciiMode) {
            return@withInputSession true
        }
        val response = getRimeResponse(pagingMode)
        val candidates = response.candidates
        val highlighted = candidates.highlighted
        val candidate = candidates.candidates.getOrNull(highlighted)
        val lock = !response.status.isAsciiMode &&
            getRimeCaretPos() == rawInput.length &&
            DelimiterConfirmPolicy.decide(forceDelimiterConfirm, highlighted, candidate?.text) ==
            DelimiterConfirmPolicy.Action.LOCK
        if (!lock) {
            // Already delimiter-terminated with nothing left to lock
            // (e.g. pressing 分词 again right after locking): a plain
            // apostrophe here would commit the composition plus "'".
            if (candidate == null && rawInput.endsWith('\'')) {
                return@withInputSession true
            }
            processKeyInner(apostrophe, 0, true)
            return@withInputSession true
        }
        // Append the delimiter first so the candidate ends before the end
        // of the input; then confirm it with auto-commit temporarily off,
        // otherwise express_editor would commit the whole composition
        // instead of leaving a locked segment to continue composing after.
        if (!rawInput.endsWith('\'')) {
            processRimeKey(apostrophe, 0)
        }
        val autoCommit = getRimeOption(AUTO_COMMIT)
        val selected = try {
            if (autoCommit) setRimeOption(AUTO_COMMIT, false)
            selectRimeCandidate(highlighted, candidates is Candidates.Bulk)
        } finally {
            if (autoCommit) setRimeOption(AUTO_COMMIT, true)
        }
        emitResponse()
        selected
    }

    override suspend fun deleteCandidate(idx: Int, global: Boolean): Boolean = withInputSession(false) {
        deleteRimeCandidate(idx, global).also { emitResponse() }
    }

    override suspend fun changeCandidatePage(backward: Boolean): Boolean = withInputSession(false) {
        changeRimeCandidatePage(backward).also { emitResponse() }
    }

    override suspend fun moveCursorPos(position: Int) = withInputSession(Unit) {
        setRimeCaretPos(position)
        emitResponse()
    }

    override suspend fun availableSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getAvailableRimeSchemaList()
    }

    override suspend fun enabledSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getSelectedRimeSchemaList()
    }

    override suspend fun setEnabledSchemata(schemaIds: Array<String>) = withInputSession(false) {
        selectRimeSchemas(schemaIds)
    }

    override suspend fun selectedSchemata(): Array<SchemaItem> = withInputSession(emptyArray()) {
        getRimeSchemaList()
    }

    override suspend fun selectedSchemaId(): String = withInputSession("") {
        getCurrentRimeSchema()
    }

    override suspend fun selectSchema(schemaId: String) = withInputSession(false) {
        selectRimeSchema(schemaId).also { applyPrivateMode() }
    }

    override suspend fun currentSchema(): RimeSchema = withInputSession(RimeSchema(".default")) {
        RimeSchema(getCurrentRimeSchema())
    }

    override suspend fun commitComposition(): Boolean = withInputSession(false) {
        commitRimeComposition().also { if (it) emitResponse() }
    }

    override suspend fun clearComposition() = withInputSession(Unit) {
        clearRimeComposition()
        emitResponse()
    }

    override suspend fun getRawInput(): String = withInputSession("") {
        getRimeRawInput()
    }

    override suspend fun setRuntimeOption(
        option: String,
        value: Boolean,
    ): Unit = withInputSession(Unit) {
        // private_mode is owned by the app (see withInputSession); generic
        // runtime-option callers such as theme key toggles must not flip it.
        if (option != PRIVATE_MODE) setRimeOption(option, value)
    }

    override suspend fun getRuntimeOption(option: String): Boolean = withInputSession(false) {
        getRimeOption(option)
    }

    override suspend fun activateSession(request: InputContextRequest) {
        withRimeContext { activateSessionInternal(request) }
    }

    override fun isSessionPending(pkgName: String?): Boolean {
        val active = activeSession
        return active == null || active.target != targetSessionOf(pkgName)
    }

    override suspend fun forceAsciiMode() = withInputSession(Unit) {
        if (asciiBeforeForce == null) asciiBeforeForce = getRimeOption(ASCII_MODE)
        if (!getRimeOption(ASCII_MODE)) setRimeOption(ASCII_MODE, true)
    }

    override suspend fun restoreAsciiMode(): Boolean = withInputSession(false) { restoreAsciiModeInternal() }

    override suspend fun setNullInputType(value: Boolean) = withRimeContext {
        isNullInputType = value
    }

    override suspend fun getCandidates(
        startIndex: Int,
        limit: Int,
    ): Array<CandidateProto> = withInputSession(emptyArray()) {
        getRimeCandidates(startIndex, limit)
    }

    override suspend fun setCandidatePagingMode(enabled: Boolean) = withInputSession(Unit) {
        pagingMode = enabled
        emitResponse()
    }

    // client app sessions

    private data class ActiveSession(val target: String?)

    /** Only per-app mode tells apps apart; otherwise every app shares a session. */
    private fun targetSessionOf(pkgName: String?): String? = if (sharedInputState.isPerApp()) pkgName else null

    private fun activateSessionInternal(request: InputContextRequest): Boolean {
        requestedContext = request
        val target = targetSessionOf(request.pkgName)
        val active = activeSession
        if (active != null && active.target == target) {
            applyPrivateMode()
            return true
        }

        // The mode was forced for an editor of the session being left; undo it
        // there, before that session stops being the active one.
        restoreAsciiModeInternal()

        val label = target ?: "shared state"
        val result = activateRimeSession(target)
        if (result < 0) {
            // The previous session stays active, so the next focus tries again.
            Timber.w("Failed to activate session for $label")
            return false
        }
        activeSession = ActiveSession(target)
        if (result == SESSION_CREATED && target != null) {
            // A new session starts from what librime restored (user.yaml), so
            // the app's static overrides are all that is left to apply.
            setRimeProperty("client_app", target)
            appOptionsOf(target).forEach { (name, value) -> setRimeOption(name, value) }
        }
        applyPrivateMode()
        val action = if (result == SESSION_CREATED) "created" else "reused"
        Timber.d("Session for $label $action, pool=${rimeSessionCount()}")
        // Refresh the cached status the UI reads, and keep the mode-switch tip
        // from firing for something the user did not do.
        asciiSwitchTipsJob?.cancel()
        lastAsciiTipsText = asciiTipsText(getRimeStatus())
        emitResponse()
        return true
    }

    /**
     * Reads all of `app_options` once, when the first session needs it. A
     * deployed config is only rewritten while no session is alive, so it can be
     * kept until the sessions are dropped; a live session also pins librime's
     * own copy of the config anyway.
     */
    private fun appOptionsOf(pkgName: String): Map<String, Boolean> {
        val all = appOptions ?: loadAppOptions().also { appOptions = it }
        return all[pkgName].orEmpty()
    }

    private fun loadAppOptions(): Map<String, Map<String, Boolean>> = RimeConfig.openConfig("default").use { config ->
        config.getMap("app_options") { appPath ->
            config.getMap(appPath) { optionPath -> getBool(optionPath) }
        }
    }

    private fun restoreAsciiModeInternal(): Boolean {
        val restore = asciiBeforeForce ?: return false
        asciiBeforeForce = null
        if (getRimeOption(ASCII_MODE) != restore) setRimeOption(ASCII_MODE, restore)
        return true
    }

    private fun applyPrivateMode() {
        if (getRimeOption(PRIVATE_MODE) != requestedContext.privateMode) {
            setRimeOption(PRIVATE_MODE, requestedContext.privateMode)
        }
    }

    private fun exitRimeAndDropSessions() {
        deploying.set(false)
        exitRime()
        onSessionsDropped()
    }

    private fun syncAndDropSessions(): Boolean = try {
        syncRimeUserData()
    } finally {
        onSessionsDropped()
    }

    private fun onSessionsDropped() {
        activeSession = null
        // The sessions are gone, so there is nothing left to restore into; the
        // deployed configuration may have changed with them.
        asciiBeforeForce = null
        appOptions = null
    }

    private fun restoreRequestedSession() {
        activateSessionInternal(requestedContext)
    }

    private fun ensureInputSession(): Boolean {
        val active = activeSession
        if (active != null && active.target == targetSessionOf(requestedContext.pkgName)) return true
        return activateSessionInternal(requestedContext)
    }

    private fun startRime(fullCheck: Boolean) {
        deploying.set(true)
        DataManager.sync()
        UserDataManager.ensureDefaultCustomConfig()
        val sharedDataDir = DataManager.sharedDataDir.absolutePath
        val userDataDir = UserDataManager.userDataDir.absolutePath
        Timber.d(
            """
            Starting rime with:
            sharedDataDir: $sharedDataDir
            userDataDir: $userDataDir
            fullCheck: $fullCheck
            """.trimIndent(),
        )
        startupRime(
            sharedDataDir,
            userDataDir,
            BuildConfig.BUILD_VERSION_NAME,
            fullCheck,
        )
    }

    private fun processKeyInner(value: Int, modifiers: Int, isVirtual: Boolean): Boolean {
        lastAsciiTipsText = asciiTipsText(getRimeStatus())
        rawInputBeforeKey = runCatching { getRimeRawInput() }.getOrDefault("")
        val handled = processRimeKey(value, modifiers)
        emitResponse()
        if (!handled) {
            handleRimeMessage(
                10, // RimeMessage.MessageType.Key,
                arrayOf(value, modifiers, isVirtual),
            )
        }
        return handled
    }

    private fun asciiTipsText(status: StatusProto): String = when {
        status.isAsciiMode -> "En"

        status.schemaName.isNotEmpty() && !status.schemaName.startsWith('.') ->
            status.schemaName.take(2)

        else -> ""
    }

    private fun emitResponse(commit: CommitProto? = null) {
        val response = getRimeResponse(pagingMode)
        val rawCommit = commit ?: response.commit
        val commitText = PreeditDelimiter.stripRawCommit(rawCommit.text, rawInputBeforeKey)
        rawInputBeforeKey = ""
        handleRimeMessage(4, arrayOf(CommitProto(commitText)))
        handlePreedit(response.composition)
        if (response.composition.length <= 0 && lastAsciiTipsText != asciiTipsText(response.status)) {
            showAsciiSwitchTips(response.status)
        }
        when (val candidates = response.candidates) {
            is Candidates.Paged -> handleRimeMessage(7, arrayOf(candidates))
            is Candidates.Bulk -> handleRimeMessage(9, arrayOf(candidates))
        }
        handleRimeMessage(8, arrayOf(response.status))
    }

    private fun handlePreedit(originalComposition: CompositionProto) {
        val rawInput = runCatching { getRimeRawInput() }.getOrDefault("")
        val displayPreedit = PreeditDelimiter.displayPreedit(originalComposition.preedit, rawInput)
        val delta = (displayPreedit?.length ?: 0) - (originalComposition.preedit?.length ?: 0)
        val composition = if (delta == 0) {
            originalComposition
        } else {
            originalComposition.copy(
                length = originalComposition.length + delta,
                cursorPos = originalComposition.cursorPos + delta,
                selEnd = originalComposition.selEnd + delta,
                preedit = displayPreedit,
            )
        }
        val mode = if (isNullInputType) {
            InlinePreeditMode.DISABLE
        } else {
            inlinePreeditMode
        }
        val inlinePreedit = when (mode) {
            InlinePreeditMode.DISABLE -> ""
            InlinePreeditMode.COMPOSING_TEXT -> composition.preedit ?: ""
            InlinePreeditMode.COMMIT_TEXT_PREVIEW -> composition.commitTextPreview ?: ""
        }
        val shownComposition = if (mode == InlinePreeditMode.COMPOSING_TEXT) {
            CompositionProto()
        } else {
            composition
        }
        handleRimeMessage(5, arrayOf(inlinePreedit))
        handleRimeMessage(6, arrayOf(shownComposition))
    }

    private fun handleRimeMessage(it: RimeMessage<*>) {
        when (it) {
            is RimeMessage.SchemaMessage -> {
                statusCached = getRimeStatus()
                schemaCached = RimeSchema(it.data.id)
            }

            is RimeMessage.OptionMessage -> {
                // Option change won't trigger response update
                val status = getRimeStatus()
                statusCached = status
                updateSchemaCached(status)
                if (it.data.option == "ascii_mode") {
                    showAsciiSwitchTips(status)
                }
            }

            is RimeMessage.DeployMessage -> {
                if (it.data == RimeMessage.DeployMessage.State.Start) {
                    OpenCCDictManager.buildOpenCCDict()
                }
            }

            is RimeMessage.CompositionMessage -> {
                val composition = it.data
                compositionCached = composition
            }

            is RimeMessage.PagedCandidatesMessage -> {
                val paged = it.data
                paging = paged.hasPrevPage
                hasMenu = paged.candidates.isNotEmpty()
            }

            is RimeMessage.BulkCandidatesMessage -> {
                hasMenu = it.data.candidates.isNotEmpty()
            }

            is RimeMessage.StatusMessage -> {
                statusCached = it.data
                updateSchemaCached(it.data)
            }

            else -> {}
        }
    }

    private fun updateSchemaCached(status: StatusProto) {
        val (schemaId, schemaName) = status
        // Engine response update won't send SchemaMessage, but usually update RimeStatus
        if (schemaId != schemaCached.schemaId) {
            schemaCached = RimeSchema(schemaId)
            // notify downstream consumers that schema has changed
            messageFlow_.tryEmit(
                RimeMessage.SchemaMessage(
                    SchemaItem(schemaId, schemaName),
                ),
            )
        }
    }

    private fun showAsciiSwitchTips(status: StatusProto) {
        if (!showAsciiSwitchTips) return
        val tipsText = asciiTipsText(status)
        if (tipsText.isEmpty()) return

        lastAsciiTipsText = tipsText

        val tips = CompositionProto(tipsText)
        messageFlow_.tryEmit(RimeMessage.CompositionMessage(tips))
        compositionCached = tips
        asciiSwitchTipsJob?.cancel()
        asciiSwitchTipsJob = lifecycleScope.launch {
            delay(1000L)
            // composition must be read on the rime thread, never on Default
            val composition = runCatching { withRimeContext { getRimeContext().composition } }
                .getOrNull() ?: return@launch
            handleRimeMessage(6, arrayOf(composition))
        }
    }

    /**
     * Start the native Rime dispatcher when storage is ready and the lifecycle is stopped.
     *
     * @return true when startup was accepted; false when storage is unavailable or the
     * lifecycle was not stopped.
     */
    fun startup(): Boolean {
        if (!UserDataManager.isStorageAvailable()) {
            Timber.w(
                "Skip starting rime: storage not available! (${UserDataManager.storageStateDescription()})",
            )
            return false
        }
        if (lifecycle.currentState != RimeLifecycle.State.STOPPED) {
            Timber.w("Skip starting rime: not at stopped state!")
            return false
        }
        registerRimeMessageHandler(::handleRimeMessage)
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_START)
        dispatcher.start()
        return true
    }

    fun finalize() {
        if (lifecycle.currentState != RimeLifecycle.State.READY) {
            Timber.w("Skip stopping rime: not at ready state!")
            return
        }
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOP)
        Timber.i("Rime finalize()")
        dispatcher.stop().let {
            if (it.isNotEmpty()) {
                Timber.w("${it.size} job(s) didn't get a chance to run!")
            }
        }
        lifecycleRegistry.emitEvent(RimeLifecycle.Event.ON_STOPPED)
        unregisterRimeMessageHandler(::handleRimeMessage)
    }

    companion object {
        /** `SessionPool::kActivateCreated` */
        private const val SESSION_CREATED = 2

        /** One initial deployment plus one retry after re-syncing. */
        private const val MAX_DEPLOY_ATTEMPTS = 2

        private const val DEPLOY_TIMEOUT_SUPPRESSION_MS = 10 * 60 * 1000L

        private const val ASCII_MODE = "ascii_mode"

        /** Set by librime's express_editor; selecting a candidate that
         * reaches the end of the input commits it while this is on. */
        private const val AUTO_COMMIT = "_auto_commit"

        /** Runtime option checked by librime's memory gear to skip learning. */
        private const val PRIVATE_MODE = "private_mode"

        private val messageFlow_ =
            MutableSharedFlow<RimeMessage<*>>(
                extraBufferCapacity = 15,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )

        private val rimeMessageHandlers = CopyOnWriteArrayList<(RimeMessage<*>) -> Unit>()

        /**
         * Set when maintenance/deployment starts (see startRime) and cleared
         * by its terminal DeployMessage. Startup maintenance emits no Start
         * message, so the flag cannot be driven by messages alone. The
         * schema list uses it to wait out a first deployment instead of
         * showing an empty page that never refreshes.
         */
        private val deploying = AtomicBoolean(false)

        init {
            System.loadLibrary("rime_jni")
        }

        // init
        @JvmStatic
        external fun startupRime(
            sharedDir: String,
            userDir: String,
            versionName: String,
            fullCheck: Boolean,
        )

        @JvmStatic
        external fun exitRime()

        @JvmStatic
        external fun deployRimeSchemaFile(schemaFile: String): Boolean

        @JvmStatic
        external fun deployRimeConfigFile(
            fileName: String,
            versionKey: String,
        ): Boolean

        @JvmStatic
        external fun syncRimeUserData(): Boolean

        // session pool
        @JvmStatic
        external fun activateRimeSession(packageName: String?): Int

        @JvmStatic
        external fun rimeSessionCount(): Int

        // input
        @JvmStatic
        external fun processRimeKey(
            keycode: Int,
            mask: Int,
        ): Boolean

        @JvmStatic
        external fun commitRimeComposition(): Boolean

        @JvmStatic
        external fun clearRimeComposition()

        // output
        @JvmStatic
        external fun getRimeCommit(): CommitProto

        @JvmStatic
        external fun getRimeContext(): ContextProto

        @JvmStatic
        external fun getRimeStatus(): StatusProto

        // runtime options
        @JvmStatic
        external fun setRimeOption(
            option: String,
            value: Boolean,
        )

        @JvmStatic
        external fun getRimeOption(option: String): Boolean

        @JvmStatic
        external fun setRimeProperty(
            name: String,
            value: String,
        )

        @JvmStatic
        external fun getRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun getCurrentRimeSchema(): String

        @JvmStatic
        external fun selectRimeSchema(schemaId: String): Boolean

        // testing
        @JvmStatic
        external fun simulateRimeKeySequence(keySequence: String): Boolean

        @JvmStatic
        external fun getRimeRawInput(): String

        @JvmStatic
        external fun getRimeCaretPos(): Int

        @JvmStatic
        external fun setRimeCaretPos(caretPos: Int)

        @JvmStatic
        external fun selectRimeCandidate(index: Int, global: Boolean): Boolean

        @JvmStatic
        external fun deleteRimeCandidate(index: Int, global: Boolean): Boolean

        @JvmStatic
        external fun changeRimeCandidatePage(backward: Boolean): Boolean

        @JvmStatic
        external fun getAvailableRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun getSelectedRimeSchemaList(): Array<SchemaItem>

        @JvmStatic
        external fun selectRimeSchemas(schemaIds: Array<String>): Boolean

        @JvmStatic
        external fun getRimeCandidates(
            startIndex: Int,
            limit: Int,
        ): Array<CandidateProto>

        @JvmStatic
        external fun getRimeResponse(pagingMode: Boolean): RimeResponse

        @JvmStatic
        fun handleRimeMessage(
            type: Int,
            params: Array<Any>,
        ) {
            val message = RimeMessage.nativeCreate(type, params)
            if (message is RimeMessage.DeployMessage &&
                message.data != RimeMessage.DeployMessage.State.Start
            ) {
                deploying.set(false)
            }
            Timber.d("Handling $message")
            rimeMessageHandlers.forEach { it.invoke(message) }
            messageFlow_.tryEmit(message)
        }

        private fun registerRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            if (rimeMessageHandlers.contains(handler)) return
            rimeMessageHandlers.add(handler)
        }

        private fun unregisterRimeMessageHandler(handler: (RimeMessage<*>) -> Unit) {
            rimeMessageHandlers.remove(handler)
        }
    }
}
