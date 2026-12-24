package tribixbite.cleverkeys.quick

/**
 * Pure state machine for Hong Kong Quick 3 (速成三代) composing input.
 *
 * Rules:
 * - Maximum 2 radical codes per character.
 * - Pressing a 3rd radical while 2 codes are buffered auto-commits the 1st candidate
 *   and immediately starts composing the next character with that 3rd radical.
 * - Pressing `*` after 1 radical triggers wildcard search (`<radical>*`).
 * - Pressing `Space` while composing commits the 1st candidate without a trailing space
 *   and surfaces post-commit association candidates (e.g. 香 → 港、味、氣...).
 * - Pressing `Enter` / IME Action while composing commits the 1st candidate and consumes
 *   the submit event so an unfinished character isn't accidentally submitted.
 * - Pressing punctuation / non-radical text while composing commits the 1st candidate
 *   followed immediately by that text.
 *
 * Pure JVM (no Android dependencies).
 */
class QuickSession(
    private val table: QuickTable,
    private val mruStore: QuickMruStore? = null,
    private val mruEnabled: () -> Boolean = { true },
) {

    sealed interface Action {
        /** Key was not handled by Quick; caller should pass it to normal IME routing. */
        data object PassThrough : Action

        /** Update composing preedit and displayed candidate list (no commit). */
        data class UpdatePreedit(
            val preedit: String,
            val candidates: List<String>,
            val isAssociation: Boolean = false,
        ) : Action

        /** Commit [committedText], clear composing span, and show [nextCandidates] (associations, swipe homophones, or empty). */
        data class Commit(
            val committedText: String,
            val nextCandidates: List<String>,
            val isAssociation: Boolean,
            val preeditBadge: String = "",
        ) : Action

        /**
         * Replace a just-committed swipe candidate (deleting [deleteLength] UTF-16 code units
         * before the cursor and committing [replacementText]) and load [nextCandidates].
         */
        data class ReplaceCommitted(
            val deleteLength: Int,
            val replacementText: String,
            val nextCandidates: List<String>,
            val isAssociation: Boolean,
        ) : Action

        /**
         * Auto-commit [committedText] (e.g. on 3rd radical key) and immediately open a new
         * composing span [newPreedit] with [newCandidates].
         */
        data class CommitAndCompose(
            val committedText: String,
            val newPreedit: String,
            val newCandidates: List<String>,
        ) : Action
    }

    private val buffer = StringBuilder(2)
    private var currentCandidates: List<String> = emptyList()
    private var associationMode: Boolean = false
    private var associationHead: String = ""
    private var swipeReplaceCode: String = ""
    private var swipeReplaceText: String = ""

    val isComposing: Boolean get() = buffer.isNotEmpty()
    val isAssociationActive: Boolean get() = associationMode && currentCandidates.isNotEmpty()
    val isSwipeReplaceActive: Boolean get() = swipeReplaceText.isNotEmpty() && currentCandidates.isNotEmpty()
    val rawCodeBuffer: String get() = buffer.toString()
    val displayPreedit: String get() = QuickRadicals.formatPreedit(buffer.toString())
    val barPreedit: String
        get() = when {
            buffer.isNotEmpty() -> displayPreedit
            swipeReplaceCode.isNotEmpty() -> QuickRadicals.formatPreedit(swipeReplaceCode)
            else -> ""
        }
    val candidates: List<String> get() = currentCandidates

    /** Handle a single character typed on the keyboard (Cangjie radical, ASCII a-z, `*`, space, punctuation). */
    fun onTextInput(text: String): Action {
        if (text.isEmpty()) return Action.PassThrough

        // Space commits top candidate while composing (without inserting an ASCII space)
        if (text == " ") {
            return onSpace()
        }

        // Single-character radical or wildcard check
        if (text.length == 1) {
            val ch = text[0]
            val codeChar = QuickRadicals.toCodeChar(ch)
            if (codeChar != null) {
                return onRadical(codeChar)
            }
            if (ch == '*' && buffer.length == 1 && buffer[0] != '*') {
                buffer.append('*')
                clearPostCommitModes()
                currentCandidates = table.lookupWildcard(buffer[0])
                return Action.UpdatePreedit(displayPreedit, currentCandidates, isAssociation = false)
            }
        }

        // Any other text (punctuation, digits, emoji, etc.)
        if (buffer.isNotEmpty()) {
            val committedChar = topCandidateOrPreedit()
            recordCodeSelection(buffer.toString(), committedChar)
            val committed = committedChar + text
            reset()
            return Action.Commit(committed, emptyList(), isAssociation = false)
        }

        // Not composing: clear any lingering association or swipe-replace strip and pass text through
        if (associationMode || isSwipeReplaceActive) {
            reset()
        }
        return Action.PassThrough
    }

    /**
     * Handle a single-stroke Quick swipe from [firstRadicalOrCode] to [secondRadicalOrCode].
     *
     * When [instantCommit] is true (normal editable fields), immediately commits the #1 candidate
     * and keeps the remaining homophones in the candidate bar for one-tap replacement (or loads
     * post-commit associations immediately when the code maps to a single unique character).
     * When [instantCommit] is false (blind fields such as Termux/RustDesk where surrounding delete
     * is unavailable), populates the 2-code preedit and candidates for safe confirmation.
     */
    fun onSwipeCodePair(
        firstRadicalOrCode: Char,
        secondRadicalOrCode: Char,
        instantCommit: Boolean = true,
    ): Action {
        val c1 = QuickRadicals.toCodeChar(firstRadicalOrCode) ?: return Action.PassThrough
        val c2 = QuickRadicals.toCodeChar(secondRadicalOrCode) ?: return Action.PassThrough
        val code = "$c1$c2"

        if (!instantCommit) {
            val prevCommitted = if (buffer.isNotEmpty()) {
                val c = topCandidateOrPreedit()
                recordCodeSelection(buffer.toString(), c)
                c
            } else {
                ""
            }
            clearPostCommitModes()
            buffer.setLength(0)
            buffer.append(c1).append(c2)
            currentCandidates = lookupCodeWithMru(code)
            return if (prevCommitted.isNotEmpty()) {
                Action.CommitAndCompose(
                    committedText = prevCommitted,
                    newPreedit = displayPreedit,
                    newCandidates = currentCandidates,
                )
            } else {
                Action.UpdatePreedit(
                    preedit = displayPreedit,
                    candidates = currentCandidates,
                    isAssociation = false,
                )
            }
        }

        val prevCommitted = if (buffer.isNotEmpty()) {
            val c = topCandidateOrPreedit()
            recordCodeSelection(buffer.toString(), c)
            c
        } else {
            ""
        }
        reset()

        val cands = lookupCodeWithMru(code)
        if (cands.isEmpty()) {
            return if (prevCommitted.isNotEmpty()) {
                Action.Commit(prevCommitted, emptyList(), isAssociation = false)
            } else {
                Action.PassThrough
            }
        }

        val top = cands.first()
        if (cands.size == 1) {
            // Unique character: commit immediately and surface post-commit associations
            val commitAction = finishCommitAndLoadAssociations(top) as Action.Commit
            return commitAction.copy(committedText = prevCommitted + top)
        }

        // Multiple homophones: commit #1 immediately and arm one-tap replacement in the bar
        swipeReplaceCode = code
        swipeReplaceText = top
        currentCandidates = cands
        return Action.Commit(
            committedText = prevCommitted + top,
            nextCandidates = cands,
            isAssociation = false,
            preeditBadge = QuickRadicals.formatPreedit(code),
        )
    }

    private fun onRadical(codeChar: Char): Action {
        clearPostCommitModes()
        return if (buffer.length >= MAX_CODE_LEN) {
            // 3rd radical key: auto-commit top candidate, then begin composing the new character
            val committed = topCandidateOrPreedit()
            recordCodeSelection(buffer.toString(), committed)
            buffer.setLength(0)
            buffer.append(codeChar)
            currentCandidates = lookupForBuffer()
            Action.CommitAndCompose(
                committedText = committed,
                newPreedit = displayPreedit,
                newCandidates = currentCandidates,
            )
        } else {
            buffer.append(codeChar)
            currentCandidates = lookupForBuffer()
            Action.UpdatePreedit(displayPreedit, currentCandidates, isAssociation = false)
        }
    }

    fun onSpace(): Action {
        if (buffer.isEmpty()) {
            if (associationMode || isSwipeReplaceActive) reset()
            return Action.PassThrough
        }
        val committed = topCandidateOrPreedit()
        recordCodeSelection(buffer.toString(), committed)
        return finishCommitAndLoadAssociations(committed)
    }

    fun onBackspace(): Action {
        if (buffer.isNotEmpty()) {
            buffer.deleteCharAt(buffer.length - 1)
            clearPostCommitModes()
            currentCandidates = if (buffer.isEmpty()) emptyList() else lookupForBuffer()
            return Action.UpdatePreedit(displayPreedit, currentCandidates, isAssociation = false)
        }
        if (associationMode || isSwipeReplaceActive) {
            reset()
        }
        return Action.PassThrough
    }

    fun onEnterOrAction(): Action {
        if (buffer.isEmpty()) {
            if (associationMode || isSwipeReplaceActive) reset()
            return Action.PassThrough
        }
        val committed = topCandidateOrPreedit()
        recordCodeSelection(buffer.toString(), committed)
        reset()
        return Action.Commit(committed, emptyList(), isAssociation = false)
    }

    /** User tapped a candidate in the suggestion bar or expanded candidate grid. */
    fun onCandidateSelected(candidate: String): Action {
        if (buffer.isNotEmpty()) {
            recordCodeSelection(buffer.toString(), candidate)
            return finishCommitAndLoadAssociations(candidate)
        }
        if (isSwipeReplaceActive) {
            val prevText = swipeReplaceText
            val code = swipeReplaceCode
            recordCodeSelection(code, candidate)
            clearPostCommitModes()
            val assocs = loadAssociationsFor(candidate)
            return if (candidate == prevText) {
                Action.ReplaceCommitted(
                    deleteLength = 0,
                    replacementText = "",
                    nextCandidates = assocs,
                    isAssociation = associationMode,
                )
            } else {
                Action.ReplaceCommitted(
                    deleteLength = prevText.length,
                    replacementText = candidate,
                    nextCandidates = assocs,
                    isAssociation = associationMode,
                )
            }
        }
        if (isAssociationActive) {
            if (associationHead.isNotEmpty()) {
                recordAssocSelection(associationHead, candidate)
            }
            return finishCommitAndLoadAssociations(candidate)
        }
        return Action.PassThrough
    }

    fun reset() {
        buffer.setLength(0)
        currentCandidates = emptyList()
        clearPostCommitModes()
    }

    private fun clearPostCommitModes() {
        associationMode = false
        associationHead = ""
        swipeReplaceCode = ""
        swipeReplaceText = ""
    }

    private fun finishCommitAndLoadAssociations(committed: String): Action {
        buffer.setLength(0)
        clearPostCommitModes()
        val rankedAssocs = loadAssociationsFor(committed)
        return Action.Commit(
            committedText = committed,
            nextCandidates = rankedAssocs,
            isAssociation = associationMode,
        )
    }

    private fun loadAssociationsFor(committed: String): List<String> {
        val rawAssocs = table.lookupAssociations(committed)
        val head = if (committed.isNotEmpty()) {
            val cp = committed.codePointBefore(committed.length)
            String(Character.toChars(cp))
        } else ""
        val rankedAssocs = if (head.isNotEmpty() && mruStore != null && mruEnabled()) {
            mruStore.promote(QuickMruStore.ASSOC_PREFIX + head, rawAssocs)
        } else {
            rawAssocs
        }
        currentCandidates = rankedAssocs
        associationMode = rankedAssocs.isNotEmpty()
        associationHead = if (associationMode) head else ""
        return rankedAssocs
    }

    private fun recordCodeSelection(code: String, candidate: String) {
        if (code.isEmpty() || code.endsWith("*") || candidate.isEmpty()) return
        if (mruStore != null && mruEnabled()) {
            mruStore.record(code, candidate)
        }
    }

    private fun recordAssocSelection(head: String, candidate: String) {
        if (head.isEmpty() || candidate.isEmpty()) return
        if (mruStore != null && mruEnabled()) {
            mruStore.record(QuickMruStore.ASSOC_PREFIX + head, candidate)
        }
    }

    private fun topCandidateOrPreedit(): String =
        currentCandidates.firstOrNull() ?: displayPreedit

    private fun lookupCodeWithMru(code: String): List<String> {
        val base = if (code == "z") {
            QuickRadicals.Z_PUNCTUATION_FALLBACK
        } else {
            table.lookupCode(code)
        }
        return if (mruStore != null && mruEnabled()) {
            mruStore.promote(code, base)
        } else {
            base
        }
    }

    private fun lookupForBuffer(): List<String> {
        val code = buffer.toString()
        if (code.isEmpty()) return emptyList()
        if (code.length == 2 && code[1] == '*') {
            return table.lookupWildcard(code[0])
        }
        return lookupCodeWithMru(code)
    }

    companion object {
        const val MAX_CODE_LEN = 2
    }
}
