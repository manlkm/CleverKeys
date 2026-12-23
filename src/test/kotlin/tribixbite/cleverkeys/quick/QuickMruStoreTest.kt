package tribixbite.cleverkeys.quick

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickMruStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `promotes most recently selected candidates to front while keeping remaining order`() {
        val store = QuickMruStore(storageFile = null, asyncPersist = false)
        val base = listOf("白", "香", "昏", "簡", "籍")

        assertThat(store.promote("ha", base)).isEqualTo(base)

        store.record("ha", "簡")
        assertThat(store.promote("ha", base)).isEqualTo(listOf("簡", "白", "香", "昏", "籍"))

        store.record("ha", "香")
        assertThat(store.promote("ha", base)).isEqualTo(listOf("香", "簡", "白", "昏", "籍"))

        // Re-selecting an earlier entry moves it back to #1 without duplicating
        store.record("ha", "簡")
        assertThat(store.promote("ha", base)).isEqualTo(listOf("簡", "香", "白", "昏", "籍"))
    }

    @Test
    fun `never injects candidates absent from the current table`() {
        val store = QuickMruStore(storageFile = null, asyncPersist = false)
        store.record("yn", "贏") // valid in Quick 3, absent from a Quick 5 bucket
        val quick5Bucket = listOf("玄", "放", "衣")
        assertThat(store.promote("yn", quick5Bucket)).isEqualTo(quick5Bucket)
    }

    @Test
    fun `persists to disk and reloads cleanly across instances`() {
        val file = File(tempFolder.root, "quick_mru.tsv")
        val writer = QuickMruStore(storageFile = file, asyncPersist = false)
        writer.record("ha", "香")
        writer.record("ru", "嘅")
        writer.record("${QuickMruStore.ASSOC_PREFIX}香", "蕉")

        val reader = QuickMruStore(storageFile = file, asyncPersist = false)
        assertThat(reader.promote("ha", listOf("白", "香", "昏")).first()).isEqualTo("香")
        assertThat(reader.promote("ru", listOf("吧", "號", "嘅")).first()).isEqualTo("嘅")
        assertThat(reader.promote("${QuickMruStore.ASSOC_PREFIX}香", listOf("港", "味", "蕉")).first()).isEqualTo("蕉")

        reader.clear()
        assertThat(file.exists()).isFalse()
        assertThat(reader.promote("ha", listOf("白", "香", "昏")).first()).isEqualTo("白")
    }

    @Test
    fun `respects per-key and total-key capacity caps`() {
        val store = QuickMruStore(storageFile = null, maxCandidatesPerKey = 2, maxKeys = 2, asyncPersist = false)
        store.record("k1", "甲")
        store.record("k1", "乙")
        store.record("k1", "丙") // evicts 甲
        assertThat(store.promote("k1", listOf("甲", "乙", "丙", "丁")))
            .isEqualTo(listOf("丙", "乙", "甲", "丁"))

        store.record("k2", "戊")
        store.record("k3", "己") // evicts k1
        assertThat(store.promote("k1", listOf("甲", "乙", "丙"))).isEqualTo(listOf("甲", "乙", "丙"))
    }
}
