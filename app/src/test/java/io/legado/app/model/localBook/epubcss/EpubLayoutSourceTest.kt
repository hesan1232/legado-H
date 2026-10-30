package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-6 三态样式来源的判据。
 *
 * 这一层出错的表现是「开关点了没用」或「点了以后书塌了」—— 都不抛异常，
 * 只能靠三态对照钉住。每个用例都是同一份 CSS 在三种来源下的**差异**，
 * 单看某一种态是对不出错的。
 */
class EpubLayoutSourceTest {

    private val baseSize = 20f

    private fun build(
        html: String,
        css: String,
        source: EpubLayoutSource,
        defaultIndentEm: Float = 2f,
        defaultAlign: EpubParaAlign = EpubParaAlign.JUSTIFY
    ): List<EpubParagraph> {
        val doc = Jsoup.parse(
            "<html><head><style>$css</style></head><body>$html</body></html>"
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = defaultIndentEm,
            defaultAlign = defaultAlign,
            layoutSource = source
        ).build(doc.body(), computer, "")
    }

    private val css = """
        p { text-indent: 1em; text-align: justify; margin: 0.5em 0; }
        h1 { font-size: 2em; text-indent: 0; text-align: right; margin: 0; }
    """.trimIndent()

    private val html = "<h1>第一章</h1><p>正文第一段。</p>"

    // ---------- 三态的差异矩阵 ----------

    @Test
    fun book_followsBookEverything() {
        val paras = build(html, css, EpubLayoutSource.BOOK)
        val h1 = paras[0]
        val p = paras[1]
        assertEquals(1f, p.indentEm, 0.01f)
        assertEquals(EpubParaAlign.JUSTIFY, p.align)
        assertEquals(0.5f, p.spaceBeforeEm, 0.01f)   // 0.5em 相对本段字号（20px）= 10px
        assertEquals(0.5f, p.spaceAfterEm, 0.01f)
        // 标题字号取书籍
        assertEquals(2f, h1.sizeScale, 0.01f)
        assertEquals(0f, h1.indentEm, 0.01f)
        assertEquals(EpubParaAlign.END, h1.align)
    }

    @Test
    fun settings_overridesBookEverything() {
        val paras = build(html, css, EpubLayoutSource.SETTINGS)
        val h1 = paras[0]
        val p = paras[1]
        // 缩进/对齐取阅读器
        assertEquals(2f, p.indentEm, 0.01f)
        assertEquals(EpubParaAlign.JUSTIFY, p.align)
        // 段距归零，交给全局 paragraphSpacing
        assertEquals(0f, p.spaceBeforeEm, 0.01f)
        assertEquals(0f, p.spaceAfterEm, 0.01f)
        // 字号取阅读器：标题不再放大
        assertEquals(1f, h1.sizeScale, 0.01f)
        assertEquals(1f, p.sizeScale, 0.01f)
        // 缩进也不再是书里的 0
        assertEquals(2f, h1.indentEm, 0.01f)
    }

    @Test
    fun mixed_bookFlowButReaderFontSize() {
        val paras = build(html, css, EpubLayoutSource.MIXED)
        val h1 = paras[0]
        val p = paras[1]
        // 版式跟书
        assertEquals(1f, p.indentEm, 0.01f)
        assertEquals(EpubParaAlign.JUSTIFY, p.align)
        assertEquals(0.5f, p.spaceBeforeEm, 0.01f)
        assertEquals(0f, h1.indentEm, 0.01f)
        // 字号跟设置
        assertEquals(1f, h1.sizeScale, 0.01f)
    }

    @Test
    fun book_centeredParagraph_dropsIndent() {
        // 🔴 居中段必须零缩进：缩进空格参与 (visible-desired)/2 的居中计算，
        // 文字会整体右移 1 字。`body{text-indent:2em}` 会被题记/署名继承到。
        val paras = build(
            "<div class=\"c\">题记</div>",
            "body{text-indent:2em} .c{text-align:center}",
            EpubLayoutSource.BOOK
        )
        assertEquals(EpubParaAlign.CENTER, paras[0].align)
        assertEquals(0f, paras[0].indentEm, 0.01f)
    }

    // ---------- 三态各自的边界 ----------

    @Test
    fun book_withoutAnyCss_usesReaderDefaults() {
        // 网文转 EPUB 的典型：一个样式都没有
        val paras = build("<p>正文。</p>", "", EpubLayoutSource.BOOK)
        assertEquals(2f, paras[0].indentEm, 0.01f)
        assertEquals(EpubParaAlign.JUSTIFY, paras[0].align)
        assertEquals(1f, paras[0].sizeScale, 0.01f)
    }

    @Test
    fun book_firstParagraphIndentZero_stillWins() {
        // `p:first-child{text-indent:0}` 是书籍常见的「首段不缩进」写法
        val paras = build(
            "<p>首段不缩进。</p><p>第二段。</p>",
            "p{text-indent:2em} p:first-child{text-indent:0}",
            EpubLayoutSource.BOOK
        )
        assertEquals(0f, paras[0].indentEm, 0.01f)
        assertEquals(2f, paras[1].indentEm, 0.01f)
    }

    @Test
    fun settings_ignoresFirstParagraphZeroIndent() {
        // 「跟设置」意味着统一缩进，作者的首段例外也要被覆盖
        val paras = build(
            "<p>首段不缩进。</p><p>第二段。</p>",
            "p{text-indent:2em} p:first-child{text-indent:0}",
            EpubLayoutSource.SETTINGS
        )
        assertEquals(2f, paras[0].indentEm, 0.01f)
        assertEquals(2f, paras[1].indentEm, 0.01f)
    }

    @Test
    fun book_headingWithoutMargin_getsFallbackSpacing() {
        val paras = build("<h1>第一章</h1>", "h1{font-size:2em}", EpubLayoutSource.BOOK)
        assertEquals(0.8f, paras[0].spaceBeforeEm, 0.01f)
        assertEquals(0.4f, paras[0].spaceAfterEm, 0.01f)
    }

    @Test
    fun settings_headingFallbackSpacingIsZeroed() {
        // 标题的 UA 兜底留白也是「书籍版式」，跟设置时一并归零
        val paras = build("<h1>第一章</h1>", "h1{font-size:2em}", EpubLayoutSource.SETTINGS)
        assertEquals(0f, paras[0].spaceBeforeEm, 0.01f)
        assertEquals(0f, paras[0].spaceAfterEm, 0.01f)
    }

    @Test
    fun book_hardBreak_hasNoSpaceAfter() {
        val paras = build("<p>第一行<br/>第二行</p>", "p{margin-bottom:1em}", EpubLayoutSource.BOOK)
        assertEquals(2, paras.size)
        assertTrue(paras[0].hardBreak)
        assertEquals(0f, paras[0].spaceAfterEm, 0.01f)
        assertEquals(1f, paras[1].spaceAfterEm, 0.01f)
    }

    // ---------- 枚举本身 ----------

    @Test
    fun flags_matchTheMatrix() {
        assertTrue(EpubLayoutSource.BOOK.useBookFontSize)
        assertTrue(EpubLayoutSource.BOOK.useBookFlow)
        assertTrue(EpubLayoutSource.BOOK.useBookSpacing)

        assertFalse(EpubLayoutSource.SETTINGS.useBookFontSize)
        assertFalse(EpubLayoutSource.SETTINGS.useBookFlow)
        assertFalse(EpubLayoutSource.SETTINGS.useBookSpacing)

        assertFalse(EpubLayoutSource.MIXED.useBookFontSize)
        assertTrue(EpubLayoutSource.MIXED.useBookFlow)
        assertTrue(EpubLayoutSource.MIXED.useBookSpacing)
    }

    @Test
    fun cacheTagsAreDistinct() {
        val tags = EpubLayoutSource.values().map { it.cacheTag }.toSet()
        assertEquals(EpubLayoutSource.values().size, tags.size)
    }

    @Test
    fun of_outOfRange_fallsBackToBook() {
        // SharedPreferences 里的值可能来自旧版本/别的分支，越界不能崩在排版协程里
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.of(0))
        assertEquals(EpubLayoutSource.SETTINGS, EpubLayoutSource.of(1))
        assertEquals(EpubLayoutSource.MIXED, EpubLayoutSource.of(2))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.of(99))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.of(-1))
    }

    @Test
    fun fromPref_readsEnumNameCaseInsensitively() {
        // 设置界面存的是枚举名（NameListPreference 只能存字符串）
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.fromPref("BOOK"))
        assertEquals(EpubLayoutSource.SETTINGS, EpubLayoutSource.fromPref("settings"))
        assertEquals(EpubLayoutSource.MIXED, EpubLayoutSource.fromPref("Mixed"))
    }

    @Test
    fun fromPref_acceptsLegacyOrdinalAndGarbage() {
        // 兼容早期按序号写进 prefs 的版本，以及「用户手改 / 未知值」
        assertEquals(EpubLayoutSource.SETTINGS, EpubLayoutSource.fromPref("1"))
        assertEquals(EpubLayoutSource.MIXED, EpubLayoutSource.fromPref(" 2 "))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.fromPref(null))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.fromPref(""))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.fromPref("whatever"))
        assertEquals(EpubLayoutSource.BOOK, EpubLayoutSource.fromPref("42"))
    }

}
