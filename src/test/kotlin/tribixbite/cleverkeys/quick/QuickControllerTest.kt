package tribixbite.cleverkeys.quick

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.Test
import java.io.File

class QuickControllerTest {

    private lateinit var table: QuickTable
    private lateinit var controller: QuickController
    private lateinit var ic: InputConnection

    @Before
    fun setUp() {
        table = File("src/main/assets/quick/quick3.bin").inputStream().use { QuickTable.fromStream(it) }
        controller = QuickController(tableLoader = { table })
        ic = mockk(relaxed = true)
    }

    private fun normalEditor(): EditorInfo = EditorInfo().apply {
        packageName = "com.example.notes"
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun terminalEditor(): EditorInfo = EditorInfo().apply {
        packageName = "com.termux"
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun numberEditor(): EditorInfo = EditorInfo().apply {
        packageName = "com.example.dialer"
        inputType = InputType.TYPE_CLASS_NUMBER
    }

    @Test
    fun `normal text field uses EDITOR_SPAN composing and batch-edits on 3rd radical`() {
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(normalEditor(), isPasswordField = false, customTerminalPackages = emptySet())

        assertThat(controller.handleTextInput("日", ic)).isTrue()
        verify { ic.setComposingText("日", 1) }

        assertThat(controller.handleTextInput("月", ic)).isTrue()
        verify { ic.setComposingText("日月", 1) }

        // 3rd radical auto-commits 明 and begins composing 竹 in one batch
        assertThat(controller.handleTextInput("竹", ic)).isTrue()
        verify { ic.beginBatchEdit() }
        verify { ic.commitText("明", 1) }
        verify { ic.setComposingText("竹", 1) }
        verify { ic.endBatchEdit() }
    }

    @Test
    fun `blind terminal field never calls setComposingText and commits atomically`() {
        var lastPreedit = ""
        var lastCandidates: List<String> = emptyList()
        controller.setOnCandidatesChangedListener { p, c, _ ->
            lastPreedit = p
            lastCandidates = c
        }
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(terminalEditor(), isPasswordField = false, customTerminalPackages = emptySet())

        assertThat(controller.handleTextInput("日", ic)).isTrue()
        assertThat(controller.handleTextInput("月", ic)).isTrue()
        assertThat(lastPreedit).isEqualTo("日月")
        assertThat(lastCandidates.first()).isEqualTo("明")
        verify(exactly = 0) { ic.setComposingText(any(), any()) }

        assertThat(controller.handleTextInput(" ", ic)).isTrue()
        verify(exactly = 1) { ic.commitText("明", 1) }
        verify(exactly = 0) { ic.setComposingText(any(), any()) }
    }

    @Test
    fun `password and number fields disable Quick completely`() {
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(normalEditor(), isPasswordField = true, customTerminalPackages = emptySet())
        assertThat(controller.isEnabled).isFalse()
        assertThat(controller.handleTextInput("a", ic)).isFalse()

        controller.onStartInputView(numberEditor(), isPasswordField = false, customTerminalPackages = emptySet())
        assertThat(controller.isEnabled).isFalse()
        assertThat(controller.handleTextInput("a", ic)).isFalse()
    }

    @Test
    fun `onUpdateSelection absorbs owned composing and commit echoes then reconciles foreign moves`() {
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(normalEditor(), isPasswordField = false, customTerminalPackages = emptySet())

        controller.handleTextInput("日", ic)
        // Own setComposingText echo is absorbed so cursor sync cannot clear the candidate bar
        val owned1 = controller.onUpdateSelection(0, 0, 1, 1, 0, 1, ic)
        assertThat(owned1).isTrue()
        assertThat(controller.isComposing).isTrue()

        // Foreign caret jump far away ends the composing span cleanly
        val foreign = controller.onUpdateSelection(1, 1, 10, 10, 0, 1, ic)
        assertThat(foreign).isFalse()
        assertThat(controller.isComposing).isFalse()
        verify { ic.finishComposingText() }
    }

    @Test
    fun `onFinishInputView resets state without sending setComposingText across fields`() {
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(normalEditor(), isPasswordField = false, customTerminalPackages = emptySet())
        controller.handleTextInput("日", ic)

        controller.onFinishInputView()
        assertThat(controller.isComposing).isFalse()
        verify(exactly = 0) { ic.setComposingText("", any()) }
    }

    @Test
    fun `switching language away from Quick finishes active composing span`() {
        controller.onLanguageChanged("zh-hk", ic)
        controller.onStartInputView(normalEditor(), isPasswordField = false, customTerminalPackages = emptySet())
        controller.handleTextInput("日", ic)

        controller.onLanguageChanged("en", ic)
        assertThat(controller.isEnabled).isFalse()
        assertThat(controller.isComposing).isFalse()
        verify { ic.finishComposingText() }
    }

    @Test
    fun `switching between Quick 3 and Quick 5 loads each version table and respects MRU gate`() {
        val q3 = table
        val q5 = File("src/main/assets/quick/quick5.bin").inputStream().use { QuickTable.fromStream(it) }
        val mru = QuickMruStore(storageFile = null, asyncPersist = false)
        val dualController = QuickController(
            tableLoader = { version -> if (version == QuickVersion.QUICK5) q5 else q3 },
            mruStore = mru,
        )
        var lastCandidates: List<String> = emptyList()
        dualController.setOnCandidatesChangedListener { _, cands, _ -> lastCandidates = cands }

        // Quick 3: yn -> contains 贏
        dualController.onLanguageChanged(QuickRadicals.QUICK_HK_LANGUAGE, ic)
        dualController.onStartInputView(normalEditor(), isPasswordField = false, customTerminalPackages = emptySet())
        assertThat(dualController.activeVersion).isEqualTo(QuickVersion.QUICK3)
        dualController.handleTextInput("y", ic)
        dualController.handleTextInput("n", ic)
        assertThat(lastCandidates).contains("贏")

        // Switch to Quick 5: yc -> contains 贏
        dualController.onLanguageChanged(QuickRadicals.QUICK5_HK_LANGUAGE, ic)
        assertThat(dualController.activeVersion).isEqualTo(QuickVersion.QUICK5)
        dualController.handleTextInput("y", ic)
        dualController.handleTextInput("c", ic)
        assertThat(lastCandidates).contains("贏")

        // Incognito field disables MRU completely
        dualController.onStartInputView(
            normalEditor(),
            isPasswordField = false,
            customTerminalPackages = emptySet(),
            fieldAllowsPersonalizedLearning = false,
            userPersonalizedLearningEnabled = true,
        )
        assertThat(dualController.isMruAllowed).isFalse()
    }
}
