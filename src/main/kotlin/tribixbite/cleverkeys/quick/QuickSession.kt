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

        /** Commit [committedText], clear composing span, and show [nextCandidates] (associations or empty). */
        data class Commit(
            val committedText: String,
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

    val isComposing: Boolean get() = buffer.isNotEmpty()
    val isAssociationActive: Boolean get() = associationMode && currentCandidates.isNotEmpty()
    val rawCodeBuffer: String get() = buffer.toString()
    val displayPreedit: String get() = QuickRadicals.formatPreedit(buffer.toString())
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
                associationMode = false
                associationHead = ""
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

        // Not composing: clear any lingering association strip and let the text go through normally
        if (associationMode) {
            reset()
        }
        return Action.PassThrough
    }

    private fun onRadical(codeChar: Char): Action {
        associationMode = false
        associationHead = ""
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
            if (associationMode) reset()
            return Action.PassThrough
        }
        val committed = topCandidateOrPreedit()
        recordCodeSelection(buffer.toString(), committed)
        return finishCommitAndLoadAssociations(committed)
    }

    fun onBackspace(): Action {
        if (buffer.isNotEmpty()) {
            buffer.deleteCharAt(buffer.length - 1)
            associationMode = false
            associationHead = ""
            currentCandidates = if (buffer.isEmpty()) emptyList() else lookupForBuffer()
            return Action.UpdatePreedit(displayPreedit, currentCandidates, isAssociation = false)
        }
        if (associationMode) {
            reset()
        }
        return Action.PassThrough
    }

    fun onEnterOrAction(): Action {
        if (buffer.isEmpty()) {
            if (associationMode) reset()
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
        associationMode = false
        associationHead = ""
    }

    private fun finishCommitAndLoadAssociations(committed: String): Action {
        buffer.setLength(0)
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
        return Action.Commit(
            committedText = committed,
            nextCandidates = rankedAssocs,
            isAssociation = associationMode,
        )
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

    private fun lookupForBuffer(): List<String> {
        val code = buffer.toString()
        if (code.isEmpty()) return emptyList()
        if (code.length == 2 && code[1] == '*') {
            return table.lookupWildcard(code[0])
        }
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

    companion object {
        const val MAX_CODE_LEN = 2
    }
}
