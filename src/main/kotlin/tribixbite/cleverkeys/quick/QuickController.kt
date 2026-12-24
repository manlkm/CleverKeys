package tribixbite.cleverkeys.quick

import android.content.Context
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.SuggestionBar
import tribixbite.cleverkeys.SuggestionOrigin
import tribixbite.cleverkeys.TerminalUtils
import java.io.File
import java.util.EnumMap

/**
 * Android IME controller owning Quick 3 / Quick 5 (速成三代 / 速成五代) composing state,
 * on-device MRU candidate promotion, InputConnection updates, `onUpdateSelection` ownership,
 * and SuggestionBar rendering.
 *
 * Design guards (per `docs/audit/2026-12-18-pinyin-pr183-integration-audit.md`):
 * 1. Explicit per-field mode (`EDITOR_SPAN`, `KEYBOARD_PREEDIT`, `OFF`) chosen upfront from
 *    `EditorInfo` and `TerminalUtils.editorKind` — never inferred from `setComposingText` return.
 * 2. Blind fields (`TERMINAL` / `REMOTE` such as Termux & RustDesk) use `KEYBOARD_PREEDIT`:
 *    zero `setComposingText` calls; preedit is shown in the bar and only the final character
 *    is committed atomically.
 * 3. `onUpdateSelection` ownership: absorbs selection echoes produced by our own
 *    `setComposingText` / `commitText` so CleverKeys' 100 ms cursor-sync path never wipes
 *    the candidate or association bar; reconciles cleanly on foreign caret moves.
 * 4. `onFinishInputView` never sends `setComposingText("", 1)` across field transitions.
 * 5. Privacy-gated MRU: respects both `IME_FLAG_NO_PERSONALIZED_LEARNING` (incognito) and
 *    CleverKeys' `personalized_learning_enabled` toggle.
 */
class QuickController(
    private val tableLoader: (QuickVersion) -> QuickTable?,
    private val mruStore: QuickMruStore? = null,
) {

    enum class FieldMode {
        /** Normal editable text field: composing span shown underlined in editor. */
        EDITOR_SPAN,

        /** Blind field (Termux / RustDesk / TYPE_NULL): preedit shown in keyboard bar only. */
        KEYBOARD_PREEDIT,

        /** Password, PIN, number, phone, or date/time field: Quick disabled. */
        OFF,
    }

    private val cachedTables = EnumMap<QuickVersion, QuickTable>(QuickVersion::class.java)
    private val attemptedLoads = mutableSetOf<QuickVersion>()
    private var sessionVersion: QuickVersion? = null
    private var session: QuickSession? = null

    private var activeLanguage: String = "en"
    private var fieldMode: FieldMode = FieldMode.OFF
    private var fieldLearningAllowed: Boolean = true
    private var userLearningEnabled: Boolean = true
    private var suggestionBar: SuggestionBar? = null
    private var onCandidatesChanged: ((preedit: String, candidates: List<String>, isAssociation: Boolean) -> Unit)? = null

    /**
     * Count of pending `onUpdateSelection` callbacks expected from our own `setComposingText` /
     * `commitText` calls, plus timestamp for expiry if an editor suppresses the callback.
     */
    private var ownedEchoBudget = 0
    private var ownedEchoDeadlineMs = 0L

    /** Whether we currently believe the editor holds an active composing span we created. */
    private var editorSpanActive = false

    val activeVersion: QuickVersion?
        get() = QuickRadicals.versionForLanguage(activeLanguage)

    val isEnabled: Boolean
        get() = activeVersion != null && fieldMode != FieldMode.OFF

    val isComposing: Boolean
        get() = session?.isComposing == true

    val hasActiveBarContent: Boolean
        get() = session?.let { it.isComposing || it.isAssociationActive || it.isSwipeReplaceActive } == true

    val isMruAllowed: Boolean
        get() = fieldMode != FieldMode.OFF && fieldLearningAllowed && userLearningEnabled

    fun attachSuggestionBar(bar: SuggestionBar?) {
        suggestionBar = bar
        if (isEnabled && hasActiveBarContent) {
            refreshBar()
        }
    }

    fun setUserLearningEnabled(enabled: Boolean) {
        userLearningEnabled = enabled
    }

    fun setOnCandidatesChangedListener(
        listener: ((preedit: String, candidates: List<String>, isAssociation: Boolean) -> Unit)?
    ) {
        onCandidatesChanged = listener
    }

    fun onLanguageChanged(language: String, ic: InputConnection?) {
        val wasEnabled = isEnabled
        val prevLang = activeLanguage
        activeLanguage = language
        if (prevLang != language && wasEnabled) {
            finishSpanAndReset(ic)
        }
        val newVersion = activeVersion
        if (newVersion != sessionVersion) {
            session = null
            sessionVersion = null
        }
        if (isEnabled) {
            ensureSession()
        }
    }

    fun onStartInputView(
        editorInfo: EditorInfo?,
        isPasswordField: Boolean,
        customTerminalPackages: Set<String>?,
        fieldAllowsPersonalizedLearning: Boolean = true,
        userPersonalizedLearningEnabled: Boolean = userLearningEnabled,
    ) {
        fieldMode = classifyField(editorInfo, isPasswordField, customTerminalPackages)
        fieldLearningAllowed = fieldAllowsPersonalizedLearning && !isPasswordField
        userLearningEnabled = userPersonalizedLearningEnabled
        // Fresh field: never carry over a prior field's composing buffer or echoes.
        resetInternalState()
        if (isEnabled) {
            ensureSession()
        }
    }

    /**
     * Called from `CleverKeysService.onFinishInputView`.
     * Never emits `setComposingText("", 1)` — a late IPC could delete text in the next field.
     */
    fun onFinishInputView() {
        resetInternalState()
    }

    /** Release background I/O resources on service destroy. */
    fun release() {
        resetInternalState()
        mruStore?.shutdown()
    }

    /**
     * Intercept `CleverKeysService.onUpdateSelection` BEFORE `_inputCoordinator.onCursorMoved`.
     *
     * @return true if this selection callback is owned by Quick (caller must skip cursor sync
     *   and unowned-edit handling); false to let CleverKeys process it normally.
     */
    fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        ic: InputConnection?,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isEnabled) return false
        val sess = session ?: return false

        // 1. Absorb our own setComposingText / commitText / deleteSurroundingText selection echoes
        //    so the 100 ms cursor sync doesn't clear Quick candidates, swipe homophones, or associations.
        if (ownedEchoBudget > 0 && nowMs <= ownedEchoDeadlineMs) {
            ownedEchoBudget--
            if (sess.isComposing || sess.isAssociationActive || sess.isSwipeReplaceActive) {
                if (fieldMode == FieldMode.EDITOR_SPAN && sess.isComposing) {
                    editorSpanActive = candidatesStart >= 0 && candidatesEnd > candidatesStart
                }
                return true
            }
        } else {
            ownedEchoBudget = 0
        }

        // 2. If we have an active EDITOR_SPAN composing session and the editor still reports
        //    the composing span with caret at its end, keep owning it.
        if (fieldMode == FieldMode.EDITOR_SPAN && sess.isComposing) {
            val expectedLen = sess.displayPreedit.length
            val spanMatches = candidatesStart >= 0 &&
                (candidatesEnd - candidatesStart) == expectedLen &&
                newSelStart == candidatesEnd &&
                newSelEnd == candidatesEnd
            if (spanMatches) {
                editorSpanActive = true
                return true
            }

            // Foreign caret jump or foreign finishComposingText(): reconcile cleanly so the next
            // keystroke never overwrites unrelated text or duplicates the buffer.
            if (candidatesStart >= 0 && candidatesEnd > candidatesStart) {
                ic?.finishComposingText()
            }
            resetInternalState()
            clearBar()
            return false
        }

        // 3. If user moved the caret while showing associations or swipe-replace homophones,
        //    drop them immediately so tapping a stale candidate can never edit the wrong location.
        if ((sess.isAssociationActive || sess.isSwipeReplaceActive) &&
            (newSelStart != oldSelStart || newSelEnd != oldSelEnd)
        ) {
            resetInternalState()
            clearBar()
        }
        return false
    }

    /** Handle a typed text key (Cangjie radical, ASCII a-z, space, punctuation). */
    fun handleTextInput(text: String, ic: InputConnection?): Boolean {
        if (!isEnabled) return false
        val sess = ensureSession() ?: return false
        val action = sess.onTextInput(text)
        return applyAction(action, ic)
    }

    /**
     * Handle a single-stroke Quick swipe from [firstRadicalOrCode] to [secondRadicalOrCode].
     * In normal editable fields ([FieldMode.EDITOR_SPAN]), commits the #1 candidate immediately
     * and leaves homophones in the candidate bar for one-tap replacement.
     */
    fun handleSwipeCodePair(
        firstRadicalOrCode: Char,
        secondRadicalOrCode: Char,
        ic: InputConnection?,
    ): Boolean {
        if (!isEnabled) return false
        val sess = ensureSession() ?: return false
        val instantCommit = (fieldMode == FieldMode.EDITOR_SPAN)
        val action = sess.onSwipeCodePair(
            firstRadicalOrCode = firstRadicalOrCode,
            secondRadicalOrCode = secondRadicalOrCode,
            instantCommit = instantCommit,
        )
        return applyAction(action, ic)
    }

    /** Handle Backspace while Quick is active. Returns true if consumed. */
    fun handleBackspace(ic: InputConnection?): Boolean {
        if (!isEnabled) return false
        val sess = session ?: return false
        val action = sess.onBackspace()
        return applyAction(action, ic)
    }

    /** Handle Enter or IME Action key while Quick is composing. Returns true if consumed. */
    fun handleEnterOrAction(ic: InputConnection?): Boolean {
        if (!isEnabled) return false
        val sess = session ?: return false
        val action = sess.onEnterOrAction()
        return applyAction(action, ic)
    }

    /** Handle candidate tap from SuggestionBar or expanded candidate grid. Returns true if consumed. */
    fun handleCandidateSelected(candidate: String, ic: InputConnection?): Boolean {
        if (!isEnabled) return false
        val sess = session ?: return false
        if (!sess.isComposing && !sess.isAssociationActive && !sess.isSwipeReplaceActive) return false
        val action = sess.onCandidateSelected(candidate)
        return applyAction(action, ic)
    }

    /** End any live composing span before a foreign edit (paste, emoji, voice, template, etc.). */
    fun onForeignCommit(ic: InputConnection?) {
        if (!hasActiveBarContent && !editorSpanActive) return
        finishSpanAndReset(ic)
    }

    private fun applyAction(action: QuickSession.Action, ic: InputConnection?): Boolean {
        return when (action) {
            QuickSession.Action.PassThrough -> {
                clearBar()
                false
            }
            is QuickSession.Action.UpdatePreedit -> {
                if (fieldMode == FieldMode.EDITOR_SPAN && ic != null) {
                    armOwnedEcho(1)
                    if (action.preedit.isEmpty()) {
                        ic.setComposingText("", 1)
                        ic.finishComposingText()
                        editorSpanActive = false
                    } else {
                        ic.setComposingText(action.preedit, 1)
                        editorSpanActive = true
                    }
                }
                renderCandidates(action.preedit, action.candidates, action.isAssociation)
                true
            }
            is QuickSession.Action.Commit -> {
                if (ic != null) {
                    armOwnedEcho(1)
                    ic.commitText(action.committedText, 1)
                    editorSpanActive = false
                }
                renderCandidates(action.preeditBadge, action.nextCandidates, action.isAssociation)
                true
            }
            is QuickSession.Action.ReplaceCommitted -> {
                if (ic != null && (action.deleteLength > 0 || action.replacementText.isNotEmpty())) {
                    armOwnedEcho(2)
                    ic.beginBatchEdit()
                    if (action.deleteLength > 0) {
                        ic.deleteSurroundingText(action.deleteLength, 0)
                    }
                    if (action.replacementText.isNotEmpty()) {
                        ic.commitText(action.replacementText, 1)
                    }
                    ic.endBatchEdit()
                    editorSpanActive = false
                }
                renderCandidates("", action.nextCandidates, action.isAssociation)
                true
            }
            is QuickSession.Action.CommitAndCompose -> {
                if (ic != null) {
                    if (fieldMode == FieldMode.EDITOR_SPAN) {
                        armOwnedEcho(2)
                        ic.beginBatchEdit()
                        ic.commitText(action.committedText, 1)
                        ic.setComposingText(action.newPreedit, 1)
                        ic.endBatchEdit()
                        editorSpanActive = true
                    } else {
                        // KEYBOARD_PREEDIT (blind field): commit only the finished Chinese char
                        armOwnedEcho(1)
                        ic.commitText(action.committedText, 1)
                        editorSpanActive = false
                    }
                }
                renderCandidates(action.newPreedit, action.newCandidates, isAssociation = false)
                true
            }
        }
    }

    private fun renderCandidates(preedit: String, candidates: List<String>, isAssociation: Boolean) {
        onCandidatesChanged?.invoke(preedit, candidates, isAssociation)
        val bar = suggestionBar ?: return
        val origin = if (isAssociation) SuggestionOrigin.NEXT_WORD else SuggestionOrigin.QUICK
        val showPreeditChip = preedit.isNotEmpty()
        bar.setQuickCandidates(
            preedit = if (showPreeditChip) preedit else null,
            candidates = candidates,
            origin = origin,
            highlightFirst = !isAssociation && candidates.isNotEmpty(),
        )
    }

    private fun refreshBar() {
        val sess = session ?: return
        renderCandidates(sess.barPreedit, sess.candidates, sess.isAssociationActive)
    }

    private fun clearBar() {
        onCandidatesChanged?.invoke("", emptyList(), false)
        suggestionBar?.setQuickCandidates(preedit = null, candidates = emptyList(), origin = SuggestionOrigin.QUICK, highlightFirst = false)
    }

    private fun finishSpanAndReset(ic: InputConnection?) {
        if (fieldMode == FieldMode.EDITOR_SPAN && editorSpanActive) {
            ic?.finishComposingText()
        }
        resetInternalState()
        clearBar()
    }

    private fun resetInternalState() {
        session?.reset()
        editorSpanActive = false
        ownedEchoBudget = 0
        ownedEchoDeadlineMs = 0L
    }

    private fun armOwnedEcho(count: Int) {
        ownedEchoBudget = (ownedEchoBudget + count).coerceAtMost(4)
        ownedEchoDeadlineMs = System.currentTimeMillis() + OWNED_ECHO_WINDOW_MS
    }

    private fun ensureSession(): QuickSession? {
        val version = activeVersion ?: return null
        if (session != null && sessionVersion == version) return session
        val table = cachedTables[version] ?: run {
            if (version !in attemptedLoads) {
                attemptedLoads.add(version)
                try {
                    tableLoader(version)?.also { cachedTables[version] = it }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load Quick table ($version)", e)
                    null
                }
            } else null
        } ?: return null
        sessionVersion = version
        return QuickSession(table, mruStore = mruStore, mruEnabled = { isMruAllowed }).also { session = it }
    }

    companion object {
        private const val TAG = "QuickController"
        private const val OWNED_ECHO_WINDOW_MS = 600L
        private const val MRU_FILE_NAME = "quick_mru.tsv"

        fun createFromAssets(context: Context): QuickController {
            val appCtx = context.applicationContext
            val mruFile = try {
                File(appCtx.filesDir, MRU_FILE_NAME)
            } catch (_: Exception) {
                null
            }
            val mruStore = QuickMruStore(storageFile = mruFile)
            return QuickController(
                tableLoader = { version ->
                    appCtx.assets.open(version.assetPath).use { stream ->
                        QuickTable.fromStream(stream)
                    }
                },
                mruStore = mruStore,
            )
        }

        fun classifyField(
            editorInfo: EditorInfo?,
            isPasswordField: Boolean,
            customTerminalPackages: Set<String>?,
        ): FieldMode {
            if (isPasswordField) return FieldMode.OFF
            if (editorInfo == null) return FieldMode.EDITOR_SPAN

            val inputClass = editorInfo.inputType and InputType.TYPE_MASK_CLASS
            if (inputClass == InputType.TYPE_CLASS_NUMBER ||
                inputClass == InputType.TYPE_CLASS_PHONE ||
                inputClass == InputType.TYPE_CLASS_DATETIME
            ) {
                return FieldMode.OFF
            }

            return if (TerminalUtils.isTerminalApp(editorInfo, customTerminalPackages)) {
                FieldMode.KEYBOARD_PREEDIT
            } else {
                FieldMode.EDITOR_SPAN
            }
        }
    }
}
