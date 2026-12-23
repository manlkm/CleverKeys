package tribixbite.cleverkeys.quick

import java.util.Locale

/**
 * Supported bundled Chinese Quick (速成 / 簡易) table versions.
 */
enum class QuickVersion(
    val languageCode: String,
    val assetPath: String,
) {
    /** Quick 3 (速成三代 — traditional Hong Kong Windows / macOS codes). */
    QUICK3(languageCode = "zh-hk", assetPath = "quick/quick3.bin"),

    /** Quick 5 (速成五代 — modern Cangjie 5 Quick with expanded HKSCS/BMP coverage). */
    QUICK5(languageCode = "zh-hk-q5", assetPath = "quick/quick5.bin"),
}

/**
 * Cangjie / Quick (速成三代 & 速成五代) radical tables and language-code helpers.
 *
 * Pure JVM (no Android dependencies) so every lookup and conversion runs in `runPureTests`.
 */
object QuickRadicals {
    /** Language code bound by `src/main/layouts/cangjie_quick_hk.xml` (Quick 3). */
    const val QUICK_HK_LANGUAGE = "zh-hk"

    /** Language code bound by `src/main/layouts/cangjie_quick5_hk.xml` (Quick 5). */
    const val QUICK5_HK_LANGUAGE = "zh-hk-q5"

    /** Bundled Quick 3 binary table path inside `src/main/assets/`. */
    const val ASSET_PATH = "quick/quick3.bin"

    /** Bundled Quick 5 binary table path inside `src/main/assets/`. */
    const val ASSET_PATH_V5 = "quick/quick5.bin"

    /**
     * Standard 26-letter Cangjie radical table indexed by `codeChar - 'a'`.
     * a=日, b=月, ..., x=難, y=卜, z=重.
     */
    private const val RADICALS = "日月金木水火土竹戈十大中一弓人心手口尸廿山女田難卜重"

    private val RADICAL_TO_CODE: Map<Char, Char> = buildMap(26) {
        for (i in RADICALS.indices) {
            put(RADICALS[i], ('a'.code + i).toChar())
        }
    }

    /**
     * Full Chinese punctuation + complete English QWERTY ASCII symbol list offered when
     * pressing `重` (z) alone (expandable via the `▾` grid button, with MRU promotion).
     */
    val Z_PUNCTUATION_FALLBACK: List<String> = listOf(
        // Chinese full-width punctuation
        "，", "。", "、", "？", "！", "：", "；",
        "「", "」", "（", "）", "…", "—", "～",
        "《", "》", "『", "』", "【", "】", "·",
        "“", "”", "‘", "’",
        // Complete English QWERTY ASCII symbols
        "~", "`", "!", "@", "#", "$", "%",
        "^", "&", "*", "(", ")", "-", "_",
        "+", "=", "[", "]", "{", "}", "\\",
        "|", ";", ":", "'", "\"", ",", ".",
        "<", ">", "/", "?",
    )

    /** Resolve which Quick table version [language] selects, or `null` for non-Quick languages. */
    fun versionForLanguage(language: String?): QuickVersion? {
        val norm = language?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-') ?: return null
        return when (norm) {
            "zh-hk-q5", "zh-quick5", "zh-hant-q5" -> QuickVersion.QUICK5
            "zh-hk", "zh-quick", "zh-hant-hk" -> QuickVersion.QUICK3
            else -> null
        }
    }

    /** True when [language] activates any bundled Quick (速成三代 or 速成五代) input method. */
    fun isQuickLanguage(language: String?): Boolean = versionForLanguage(language) != null

    /**
     * Convert either a Cangjie radical (`日`..`重`) or a lowercase ASCII letter (`a`..`z`)
     * into its canonical Quick code character (`'a'..'z'`), or `null` if not a Quick radical.
     */
    fun toCodeChar(ch: Char): Char? {
        if (ch in 'a'..'z') return ch
        return RADICAL_TO_CODE[ch]
    }

    /** Convert a single canonical code char (`'a'..'z'`) to its Cangjie radical glyph. */
    fun toRadicalChar(codeChar: Char): Char? {
        val idx = codeChar.code - 'a'.code
        return if (idx in RADICALS.indices) RADICALS[idx] else null
    }

    /** Render an ASCII code buffer (e.g. `"ab"`, `"a*"`) into Cangjie radicals (`"日月"`, `"日*"`). */
    fun formatPreedit(codeBuffer: String): String = buildString(codeBuffer.length) {
        for (ch in codeBuffer) {
            append(toRadicalChar(ch) ?: ch)
        }
    }
}
