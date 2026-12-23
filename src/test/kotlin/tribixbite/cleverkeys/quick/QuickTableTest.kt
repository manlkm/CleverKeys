package tribixbite.cleverkeys.quick

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class QuickTableTest {

    private fun loadBundledTable(): QuickTable {
        val file = File("src/main/assets/quick/quick3.bin")
        assertThat(file.isFile).isTrue()
        return file.inputStream().use { QuickTable.fromStream(it) }
    }

    @Test
    fun `bundled quick3 table loads cleanly and answers core Hong Kong codes`() {
        val table = loadBundledTable()
        assertThat(table.codeEntryCount()).isAtLeast(600)
        assertThat(table.assocEntryCount()).isAtLeast(5000)

        // Core Traditional & Hong Kong Quick 3 mappings
        assertThat(table.lookupCode("a")).contains("日")
        assertThat(table.lookupCode("ab").first()).isEqualTo("明")
        assertThat(table.lookupCode("ha")).contains("香")
        assertThat(table.lookupCode("eu")).contains("港")
        assertThat(table.lookupCode("of")).contains("係")
        assertThat(table.lookupCode("rr")).contains("唔")
        assertThat(table.lookupCode("rf")).contains("喺")
        assertThat(table.lookupCode("rm")).contains("咗")
        assertThat(table.lookupCode("ru")).contains("嘅")
        assertThat(table.lookupCode("ri")).contains("啲")
        assertThat(table.lookupCode("kb")).contains("冇")
        assertThat(table.lookupCode("rn")).contains("嘢")

        // z-key punctuation codes
        assertThat(table.lookupCode("zb")).contains("，")
        assertThat(table.lookupCode("zd")).contains("。")
    }

    @Test
    fun `hong kong everyday characters rank on the first page`() {
        val table = loadBundledTable()
        // All of these should appear in the first 6 candidates (single-bar view)
        assertThat(table.lookupCode("ru").take(6)).contains("嘅")
        assertThat(table.lookupCode("ri").take(6)).contains("啲")
        assertThat(table.lookupCode("rf").take(6)).contains("喺")
        assertThat(table.lookupCode("rm").take(6)).contains("咗")
        assertThat(table.lookupCode("kb").take(6)).contains("冇")
        assertThat(table.lookupCode("rn").take(6)).contains("嘢")
        assertThat(table.lookupCode("of").take(6)).contains("係")
        assertThat(table.lookupCode("rr").take(6)).contains("唔")
    }

    @Test
    fun `wildcard lookup returns exact 1-char matches first followed by 2-char matches`() {
        val table = loadBundledTable()
        val matches = table.lookupWildcard('a', limit = 30)
        assertThat(matches).isNotEmpty()
        assertThat(matches.first()).isEqualTo("日")
        assertThat(matches).contains("明")
    }

    @Test
    fun `associations provide Hong Kong and Traditional next characters`() {
        val table = loadBundledTable()
        assertThat(table.lookupAssociations("香").first()).isEqualTo("港")
        assertThat(table.lookupAssociations("我").take(4)).contains("哋")
        assertThat(table.lookupAssociations("點").first()).isEqualTo("解")
        assertThat(table.lookupAssociations("唔").first()).isEqualTo("係")
        assertThat(table.lookupAssociations("喺").take(3)).contains("度")
    }

    @Test
    fun `bundled quick5 table loads cleanly and reflects Quick 5 code differences`() {
        val q3 = loadBundledTable()
        val q5File = File("src/main/assets/quick/quick5.bin")
        assertThat(q5File.isFile).isTrue()
        val q5 = q5File.inputStream().use { QuickTable.fromStream(it) }

        assertThat(q5.codeEntryCount()).isAtLeast(650)
        assertThat(q5.assocEntryCount()).isAtLeast(5000)

        // Core shared mappings
        assertThat(q5.lookupCode("ab").first()).isEqualTo("明")
        assertThat(q5.lookupCode("ru").take(6)).contains("嘅")
        assertThat(q5.lookupCode("of").take(6)).contains("係")

        // Authentic Quick 3 vs Quick 5 difference: 贏 is `yn` in Quick 3 and `yc` in Quick 5
        assertThat(q3.lookupCode("yn")).contains("贏")
        assertThat(q5.lookupCode("yc")).contains("贏")
        // Quick 5 supports alternative code `xr` for 唔 and `je` for 窗
        assertThat(q5.lookupCode("xr")).contains("唔")
        assertThat(q5.lookupCode("je")).contains("窗")
    }

    @Test
    fun `malformed tables are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            QuickTable.fromBytes(ByteArray(4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            QuickTable.fromBytes("BAD!000000000000".toByteArray())
        }
    }
}
