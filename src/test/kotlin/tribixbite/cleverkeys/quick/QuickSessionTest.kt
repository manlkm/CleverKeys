package tribixbite.cleverkeys.quick

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import java.io.File

class QuickSessionTest {

    private lateinit var table: QuickTable
    private lateinit var session: QuickSession

    @Before
    fun setUp() {
        table = File("src/main/assets/quick/quick3.bin").inputStream().use { QuickTable.fromStream(it) }
        session = QuickSession(table)
    }

    @Test
    fun `radical and ascii inputs produce identical preedit and candidates`() {
        val a1 = session.onTextInput("日") as QuickSession.Action.UpdatePreedit
        assertThat(a1.preedit).isEqualTo("日")
        assertThat(a1.candidates.first()).isEqualTo("日")

        val a2 = session.onTextInput("月") as QuickSession.Action.UpdatePreedit
        assertThat(a2.preedit).isEqualTo("日月")
        assertThat(a2.candidates.first()).isEqualTo("明")

        // Same flow with ASCII keys (hardware keyboard)
        session.reset()
        session.onTextInput("a")
        val ascii2 = session.onTextInput("b") as QuickSession.Action.UpdatePreedit
        assertThat(ascii2.preedit).isEqualTo("日月")
        assertThat(ascii2.candidates.first()).isEqualTo("明")
    }

    @Test
    fun `third radical auto-commits top candidate and starts composing next character`() {
        session.onTextInput("日")
        session.onTextInput("月") // top candidate: 明

        val action = session.onTextInput("竹") as QuickSession.Action.CommitAndCompose
        assertThat(action.committedText).isEqualTo("明")
        assertThat(action.newPreedit).isEqualTo("竹")
        assertThat(session.rawCodeBuffer).isEqualTo("h")
        assertThat(session.isComposing).isTrue()
    }

    @Test
    fun `space commits top candidate without trailing space and loads associations`() {
        session.onTextInput("日")
        session.onTextInput("月")
        val commit = session.onTextInput(" ") as QuickSession.Action.Commit
        assertThat(commit.committedText).isEqualTo("明")
        assertThat(commit.isAssociation).isTrue()
        assertThat(commit.nextCandidates).isNotEmpty()
        assertThat(session.isComposing).isFalse()
        assertThat(session.isAssociationActive).isTrue()

        // Selecting an association commits it and chains the next associations
        val assocTap = session.onCandidateSelected("天") as QuickSession.Action.Commit
        assertThat(assocTap.committedText).isEqualTo("天")
    }

    @Test
    fun `candidate tap commits chosen homophone and surfaces its associations`() {
        session.onTextInput("竹")
        session.onTextInput("日") // ha -> 白, 香, ...
        val commit = session.onCandidateSelected("香") as QuickSession.Action.Commit
        assertThat(commit.committedText).isEqualTo("香")
        assertThat(commit.nextCandidates.first()).isEqualTo("港")
    }

    @Test
    fun `backspace shrinks buffer before passing through`() {
        session.onTextInput("日")
        session.onTextInput("月")

        val b1 = session.onBackspace() as QuickSession.Action.UpdatePreedit
        assertThat(b1.preedit).isEqualTo("日")
        assertThat(session.isComposing).isTrue()

        val b2 = session.onBackspace() as QuickSession.Action.UpdatePreedit
        assertThat(b2.preedit).isEmpty()
        assertThat(b2.candidates).isEmpty()
        assertThat(session.isComposing).isFalse()

        val b3 = session.onBackspace()
        assertThat(b3).isEqualTo(QuickSession.Action.PassThrough)
    }

    @Test
    fun `enter while composing commits candidate and consumes submit`() {
        session.onTextInput("日")
        session.onTextInput("月")
        val enter = session.onEnterOrAction() as QuickSession.Action.Commit
        assertThat(enter.committedText).isEqualTo("明")
        assertThat(session.isComposing).isFalse()

        // When not composing, enter passes through normally
        assertThat(session.onEnterOrAction()).isEqualTo(QuickSession.Action.PassThrough)
    }

    @Test
    fun `punctuation while composing commits top candidate plus punctuation`() {
        session.onTextInput("日")
        session.onTextInput("月")
        val action = session.onTextInput("，") as QuickSession.Action.Commit
        assertThat(action.committedText).isEqualTo("明，")
        assertThat(session.isComposing).isFalse()
    }

    @Test
    fun `wildcard after first radical searches all matching two-code characters`() {
        session.onTextInput("日")
        val wild = session.onTextInput("*") as QuickSession.Action.UpdatePreedit
        assertThat(wild.preedit).isEqualTo("日*")
        assertThat(wild.candidates).contains("明")
    }

    @Test
    fun `z radical alone offers both Chinese punctuation and English QWERTY symbols`() {
        val z = session.onTextInput("重") as QuickSession.Action.UpdatePreedit
        assertThat(z.preedit).isEqualTo("重")
        assertThat(z.candidates).containsNoDuplicates()
        assertThat(z.candidates).containsAtLeast(
            "，", "。", "、", "？", "！", "「", "」", "（", "）", "～",
            "~", "`", "!", "@", "#", "$", "%", "^", "&", "*",
            "(", ")", "-", "_", "+", "=", "[", "]", "{", "}",
            "\\", "|", ";", ":", "'", "\"", ",", ".", "<", ">", "/", "?",
        )
    }

    @Test
    fun `mru promotes recently selected character and association to front`() {
        val mru = QuickMruStore(storageFile = null, asyncPersist = false)
        var learningAllowed = true
        val mruSession = QuickSession(table, mruStore = mru, mruEnabled = { learningAllowed })

        // First lookup of `ha` puts 白 ahead of 香
        mruSession.onTextInput("竹")
        val initial = mruSession.onTextInput("日") as QuickSession.Action.UpdatePreedit
        assertThat(initial.candidates.first()).isEqualTo("白")
        assertThat(initial.candidates).contains("香")

        // Selecting 香 promotes 香 to #1 for `ha`
        val commit = mruSession.onCandidateSelected("香") as QuickSession.Action.Commit
        assertThat(commit.nextCandidates.first()).isEqualTo("港")

        // Selecting 蕉 from 香's associations promotes 蕉 ahead of 港 next time
        mruSession.onCandidateSelected("蕉")

        // Re-typing `ha` now ranks 香 first!
        mruSession.onTextInput("竹")
        val second = mruSession.onTextInput("日") as QuickSession.Action.UpdatePreedit
        assertThat(second.candidates.first()).isEqualTo("香")

        val secondCommit = mruSession.onCandidateSelected("香") as QuickSession.Action.Commit
        assertThat(secondCommit.nextCandidates.first()).isEqualTo("蕉")

        // Disabling learning (incognito / privacy toggle) stops both reading AND writing MRU
        learningAllowed = false
        mruSession.onTextInput("竹")
        val incognito = mruSession.onTextInput("日") as QuickSession.Action.UpdatePreedit
        assertThat(incognito.candidates.first()).isEqualTo("白")
        mruSession.onCandidateSelected("昏")

        // Re-enabling learning confirms incognito pick (昏) was never recorded
        learningAllowed = true
        mruSession.onTextInput("竹")
        val afterIncognito = mruSession.onTextInput("日") as QuickSession.Action.UpdatePreedit
        assertThat(afterIncognito.candidates.first()).isEqualTo("香")
    }

    @Test
    fun `swipe code pair immediately commits top candidate and supports one-tap homophone replacement with MRU`() {
        val mru = QuickMruStore(storageFile = null, asyncPersist = false)
        val mruSession = QuickSession(table, mruStore = mru)

        // Swipe 竹 -> 日 (ha): immediately commits #1 (白) while offering homophones in bar
        val swipe = mruSession.onSwipeCodePair('竹', '日') as QuickSession.Action.Commit
        assertThat(swipe.committedText).isEqualTo("白")
        assertThat(swipe.preeditBadge).isEqualTo("竹日")
        assertThat(swipe.isAssociation).isFalse()
        assertThat(swipe.nextCandidates).containsAtLeast("白", "香")
        assertThat(mruSession.isComposing).isFalse()
        assertThat(mruSession.isSwipeReplaceActive).isTrue()
        assertThat(mruSession.barPreedit).isEqualTo("竹日")

        // Tapping alternative candidate 香 replaces 白 atomically and loads 香's associations
        val replace = mruSession.onCandidateSelected("香") as QuickSession.Action.ReplaceCommitted
        assertThat(replace.deleteLength).isEqualTo(1)
        assertThat(replace.replacementText).isEqualTo("香")
        assertThat(replace.isAssociation).isTrue()
        assertThat(replace.nextCandidates.first()).isEqualTo("港")
        assertThat(mruSession.isSwipeReplaceActive).isFalse()
        assertThat(mruSession.isAssociationActive).isTrue()

        // Next swipe of 竹 -> 日 now immediately commits 香 thanks to MRU promotion
        val secondSwipe = mruSession.onSwipeCodePair('竹', '日') as QuickSession.Action.Commit
        assertThat(secondSwipe.committedText).isEqualTo("香")
        assertThat(secondSwipe.nextCandidates.first()).isEqualTo("香")

        // Tapping the already-committed #1 candidate does a no-op edit and switches to associations
        val confirmSame = mruSession.onCandidateSelected("香") as QuickSession.Action.ReplaceCommitted
        assertThat(confirmSame.deleteLength).isEqualTo(0)
        assertThat(confirmSame.replacementText).isEmpty()
        assertThat(confirmSame.isAssociation).isTrue()
        assertThat(confirmSame.nextCandidates.first()).isEqualTo("港")
    }

    @Test
    fun `swipe replacement clears cleanly on backspace, space, tap, or next swipe, and supports non-instant mode`() {
        // Backspace after swipe clears replacement state and passes through to delete committed char
        val swipe1 = session.onSwipeCodePair('日', '月') as QuickSession.Action.Commit
        assertThat(swipe1.committedText).isEqualTo("明")
        assertThat(session.isSwipeReplaceActive).isTrue()
        assertThat(session.onBackspace()).isEqualTo(QuickSession.Action.PassThrough)
        assertThat(session.isSwipeReplaceActive).isFalse()

        // Space after swipe clears replacement state and passes through
        session.onSwipeCodePair('日', '月')
        assertThat(session.onSpace()).isEqualTo(QuickSession.Action.PassThrough)
        assertThat(session.isSwipeReplaceActive).isFalse()

        // Half-typed single tap followed by swipe commits both, and replacement only deletes the swiped char
        session.onTextInput("日")
        val combined = session.onSwipeCodePair('竹', '日') as QuickSession.Action.Commit
        assertThat(combined.committedText).isEqualTo("日白")
        val replaceOnlySwiped = session.onCandidateSelected("香") as QuickSession.Action.ReplaceCommitted
        assertThat(replaceOnlySwiped.deleteLength).isEqualTo(1)
        assertThat(replaceOnlySwiped.replacementText).isEqualTo("香")

        // Non-instant mode (blind fields like Termux) shows preedit & candidates without committing yet
        val blindSwipe = session.onSwipeCodePair('日', '月', instantCommit = false) as QuickSession.Action.UpdatePreedit
        assertThat(blindSwipe.preedit).isEqualTo("日月")
        assertThat(blindSwipe.candidates.first()).isEqualTo("明")
        assertThat(session.isComposing).isTrue()
        assertThat(session.isSwipeReplaceActive).isFalse()
    }
}
