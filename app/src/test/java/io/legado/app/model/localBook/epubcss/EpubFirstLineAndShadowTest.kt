package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-14 的四条新能力：`::first-line` / `text-shadow` / 逐段 `letter-spacing` /
 * 首行样式的缓存往返。
 *
 * 判据都钉在「最容易被写错的那一点」上：伪元素规则**不能**进普通匹配，
 * 否则整段都会变样 —— 这正是 `::first-letter` 当年踩过的坑。
 */
class EpubFirstLineAndShadowTest {

    private val baseSize = 20f

    private fun build(html: String, css: String = ""): List<EpubParagraph> {
        val doc = Jsoup.parse(
            if (css.isBlank()) {
                html
            } else {
                "<html><head><style>$css</style></head><body>$html</body></html>"
            }
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, "")
    }

    // ---------- ::first-line ----------

    @Test
    fun firstLine_fontSize_becomesRelativeScale() {
        val paras = build(
            """<p class="intro">第一章 开始</p>""",
            """.intro::first-line{font-size:1.5em;font-weight:bold}"""
        )
        val style = paras.single().firstLineStyle
        assertNotNull("::first-line 必须留下首行样式", style)
        assertEquals(1.5f, style!!.sizeScale, 0.001f)
        assertTrue(style.bold)
    }

    @Test
    fun firstLine_doesNotLeakToWholeParagraph() {
        /* 🔴 回归点：伪元素规则若进普通匹配，整段（乃至 `body`）都会变成 1.5 倍字号。
         * 段落自身的 sizeScale 必须仍然是 1。 */
        val paras = build(
            """<p class="intro">第一章 开始</p>""",
            """.intro::first-line{font-size:1.5em}"""
        )
        assertEquals(1f, paras.single().sizeScale, 0.001f)
    }

    @Test
    fun firstLine_singleColonLegacySyntax_alsoWorks() {
        val paras = build(
            """<p>正文</p>""",
            """p:first-line{font-style:italic}"""
        )
        assertTrue("CSS2 单冒号写法也要认", paras.single().firstLineStyle?.italic == true)
    }

    @Test
    fun firstLine_noSupportedDeclaration_yieldsNothing() {
        /* 声明不在首行支持集合里（`text-indent`）⇒ 不产出对象。
         * 排版层会为非空的首行样式多断一次行，空的规则不该付这个代价。 */
        val paras = build("""<p>正文</p>""", """p::first-line{text-indent:0}""")
        assertNull(paras.single().firstLineStyle)
        val ok = build("""<p>正文</p>""", """p::first-line{color:#333333}""")
        assertNotNull(ok.single().firstLineStyle)
    }

    @Test
    fun firstLine_letterSpacing_recorded() {
        val paras = build("""<p>正文</p>""", """p::first-line{letter-spacing:2px}""")
        // P4-28：px 按 base/16 缩放（base=20 ⇒ ×1.25）
        assertEquals(2.5f, paras.single().firstLineStyle?.letterSpacingPx ?: 0f, 0.001f)
    }

    @Test
    fun firstLine_roundTripsThroughCache() {
        val paras = build(
            """<p class="intro">正文</p>""",
            """.intro::first-line{font-size:1.5em;font-weight:bold;color:#333333}"""
        )
        val text = EpubStructuredContent.encode(paras, baseSize)
        val back = EpubStructuredContent.decode(text)
        assertEquals(paras.single().firstLineStyle, back!!.paragraphs.single().firstLineStyle)
    }

    // ---------- text-shadow ----------

    @Test
    fun textShadow_parsedAndRoundsTrip() {
        val paras = build("""<p class="t">标题</p>""", """.t{text-shadow:1px 1px 0 #ffffff}""")
        val shadow = paras.single().textShadow
        assertNotNull(shadow)
        assertEquals(1.25f, shadow!!.dxPx, 0.001f)
        assertEquals(1.25f, shadow.dyPx, 0.001f)
        assertEquals(0f, shadow.blurPx, 0.001f)
    }

    @Test
    fun textShadow_colorFirst_alsoParsed() {
        val paras = build("""<p class="t">标题</p>""", """.t{text-shadow:#000000 0 2px 3px}""")
        val shadow = paras.single().textShadow
        assertNotNull("颜色写在最前也要认", shadow)
        assertEquals(2.5f, shadow!!.dyPx, 0.001f)
        assertEquals(3.75f, shadow.blurPx, 0.001f)
    }

    @Test
    fun textShadow_withoutColor_isIgnored() {
        /* 没有颜色时 CSS 语义是 currentColor，我们拿不到 ⇒ 宁缺勿错 */
        val paras = build("""<p class="t">标题</p>""", """.t{text-shadow:1px 1px 2px}""")
        assertNull(paras.single().textShadow)
    }

    @Test
    fun textShadow_roundTripsThroughCache() {
        val paras = build("""<p class="t">标题</p>""", """.t{text-shadow:2px 3px 4px #ff0000}""")
        val text = EpubStructuredContent.encode(paras, baseSize)
        val back = EpubStructuredContent.decode(text)
        assertEquals(paras.single().textShadow, back!!.paragraphs.single().textShadow)
    }

    // ---------- 逐段 letter-spacing ----------

    @Test
    fun letterSpacing_paragraphLevelRecorded() {
        val paras = build("""<p class="wide">拉宽</p>""", """.wide{letter-spacing:3px}""")
        // P4-28：px 按 base/16 缩放（base=20 ⇒ ×1.25）
        assertEquals(3.75f, paras.single().letterSpacingPx, 0.001f)
        val plain = build("""<p>普通</p>""")
        assertEquals("没写必须是 0（0 与「没写」同义，交给阅读器设置）", 0f, plain.single().letterSpacingPx)
    }

    @Test
    fun letterSpacing_roundTripsThroughCache() {
        val paras = build("""<p class="wide">拉宽</p>""", """.wide{letter-spacing:3px}""")
        val text = EpubStructuredContent.encode(paras, baseSize)
        val back = EpubStructuredContent.decode(text)
        assertEquals(3.75f, back!!.paragraphs.single().letterSpacingPx, 0.001f)
    }
}
