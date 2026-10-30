package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-2 分块层的判据集合。
 *
 * 每条用例对应一个**真实的坏结果**，不是为覆盖率写的：
 * 分块错了不会抛异常，只会让正文变成「一行一段」或「全段不缩进」，只能靠这里钉住。
 */
class EpubParagraphBuilderTest {

    private val baseSize = 20f

    private fun build(
        html: String,
        css: String = "",
        defaultIndentEm: Float = 2f,
        defaultAlign: EpubParaAlign = EpubParaAlign.JUSTIFY
    ): List<EpubParagraph> {
        val doc = Jsoup.parse(
            if (css.isBlank()) html else "<html><head><style>$css</style></head><body>$html</body></html>"
        )
        val computer = EpubStyleComputer(
            baseTextSizePx = baseSize,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = baseSize,
            defaultIndentEm = defaultIndentEm,
            defaultAlign = defaultAlign
        ).build(doc.body(), computer, "")
    }

    // ---------- 块级分类 ----------

    @Test
    fun typicalChapter_splitsByBlockElement() {
        val paras = build(
            """
            <h1>第一章</h1>
            <p>第一段正文。</p>
            <p>第二段正文。</p>
            <div class="duokan-center">居中说明</div>
            """.trimIndent(),
            css = "p{text-indent:2em;margin:0}"
        )
        assertEquals(4, paras.size)
        assertEquals(EpubParaType.HEADING, paras[0].type)
        assertEquals(1, paras[0].level)
        assertEquals("第一章", paras[0].text)
        assertEquals(EpubParaType.BODY, paras[1].type)
        assertEquals("第一段正文。", paras[1].text)
        assertEquals(EpubParaType.BODY, paras[3].type)
        assertEquals("duokan-center", paras[3].className)
    }

    @Test
    fun inlineElements_doNotSplitParagraph() {
        // 🔴 这条防的是：`toDisplay()` 兜底 Block 导致 span/b/i 全被切成独立段
        val paras = build("<p>甲<span>乙</span><b>丙</b><i>丁</i>戊</p>")
        assertEquals(1, paras.size)
        assertEquals("甲乙丙丁戊", paras[0].text)
    }

    @Test
    fun nestedDiv_splitsAtInnerBlock() {
        val paras = build("<div>外<p>内</p>尾</div>")
        assertEquals(3, paras.size)
        assertEquals("外", paras[0].text)
        assertEquals("内", paras[1].text)
        assertEquals("尾", paras[2].text)
    }

    @Test
    fun emptyBlocks_produceNoParagraph() {
        val paras = build("<div></div><p></p><p>有</p><div>  </div>")
        assertEquals(1, paras.size)
        assertEquals("有", paras[0].text)
    }

    @Test
    fun displayNone_subtreeSkipped() {
        val paras = build(
            "<p style=\"display:none\">隐藏</p><p class=\"x\">可见</p>",
            css = ".x{display:none}"
        )
        assertEquals(0, paras.size)
    }

    @Test
    fun displayNone_viaCss_only() {
        val paras = build("<p class=\"hid\">隐藏</p><p>可见</p>", css = ".hid{display:none}")
        assertEquals(1, paras.size)
        assertEquals("可见", paras[0].text)
    }

    // ---------- 空白 ----------

    @Test
    fun rawNewlineInsideParagraph_collapsesToNothing() {
        // 🔴 这条防的是：源码缩进换行被当段界（现状 formatKeepImg 会多切一段）
        val paras = build("<p>一句\n    话</p>")
        assertEquals(1, paras.size)
        assertEquals("一句话", paras[0].text)
    }

    @Test
    fun latinWords_keepSingleSpace() {
        val paras = build("<p>hello   world</p>")
        assertEquals("hello world", paras[0].text)
    }

    @Test
    fun leadingAndTrailingSpace_trimmed() {
        val paras = build("<p>  前后有空格  </p>")
        assertEquals("前后有空格", paras[0].text)
    }

    @Test
    fun spaceBetweenCjkAndLatin_kept() {
        val paras = build("<p>用了 3 天</p>")
        assertEquals("用了 3 天", paras[0].text)
    }

    // ---------- br / hr / img ----------

    @Test
    fun br_splitsParagraph_andSuppressesSpaceAfter() {
        val paras = build("<p>第一行<br/>第二行</p>", css = "p{margin:0 0 0.5em 0}")
        assertEquals(2, paras.size)
        assertEquals("第一行", paras[0].text)
        assertTrue(paras[0].hardBreak)
        assertEquals(0f, paras[0].spaceAfterEm, 0.001f)
        assertEquals("第二行", paras[1].text)
        assertFalse(paras[1].hardBreak)
    }

    @Test
    fun img_becomesOwnParagraph() {
        val paras = build("<p>前<img src=\"a.jpg\"/>后</p>")
        assertEquals(3, paras.size)
        assertEquals("前", paras[0].text)
        assertEquals(EpubParaType.IMAGE, paras[1].type)
        assertEquals("a.jpg", paras[1].imageSrc)
        assertEquals("后", paras[2].text)
    }

    @Test
    fun hr_becomesSeparatorParagraph() {
        val paras = build("<p>上</p><hr/><p>下</p>")
        assertEquals(3, paras.size)
        assertEquals(EpubParaType.HR, paras[1].type)
    }

    // ---------- 缩进 / 对齐 / 段距 ----------

    @Test
    fun noTextIndentDecl_defaultIndentApplied() {
        val paras = build("<p>正文</p>", defaultIndentEm = 2f)
        assertEquals(2f, paras[0].indentEm, 0.001f)
    }

    @Test
    fun explicitZeroIndent_wins() {
        // `p:first-child{text-indent:0}` 是最常见的多看模板写法
        val paras = build(
            "<p>首段</p><p>次段</p>",
            css = "p{text-indent:2em} p:first-child{text-indent:0}"
        )
        // 注意：这里的 first-child 是 body 的首个元素
        assertEquals(0f, paras[0].indentEm, 0.001f)
        assertEquals(2f, paras[1].indentEm, 0.001f)
    }

    @Test
    fun indentInPx_convertedToEm() {
        val paras = build("<p>正文</p>", css = "p{text-indent:40px}")
        assertEquals(2f, paras[0].indentEm, 0.001f) // 40px / 20px
    }

    @Test
    fun textIndentNotInherited() {
        // CSS 规定 text-indent 不继承：容器给了缩进，子段不该继承
        val paras = build(
            "<div>外<p>内</p></div>",
            css = "div{text-indent:3em}"
        )
        assertEquals("外", paras[0].text)
        assertEquals(3f, paras[0].indentEm, 0.001f)
        // 内层 p 没声明 ⇒ 落回 defaultIndentEm，而不是父级的 3em
        assertEquals(2f, paras[1].indentEm, 0.001f)
    }

    @Test
    fun centerAlign_fromClass() {
        val paras = build(
            "<div class=\"duokan-center\">居中</div>",
            css = ".duokan-center{text-align:center;text-indent:0}"
        )
        assertEquals(EpubParaAlign.CENTER, paras[0].align)
        assertEquals(0f, paras[0].indentEm, 0.001f)
    }

    @Test
    fun centerAlign_inheritedIndent_isDropped() {
        // 🔴 body{text-indent:2em} 会被居中的题记/署名继承；缩进空格参与居中计算
        // 会让文字整体右移 1 字 —— 居中段必须零缩进，哪怕作者显式写了 text-indent
        val paras = build(
            "<div class=\"center\">题记</div><p>正文</p>",
            css = "body{text-indent:2em}.center{text-align:center}"
        )
        assertEquals(EpubParaAlign.CENTER, paras[0].align)
        assertEquals(0f, paras[0].indentEm, 0.001f)
        assertEquals(2f, paras[1].indentEm, 0.001f)
    }

    @Test
    fun missingTextAlign_fallsBackToDefaultAlign() {
        val paras = build("<p>正文</p>", defaultAlign = EpubParaAlign.JUSTIFY)
        assertEquals(EpubParaAlign.JUSTIFY, paras[0].align)
    }

    @Test
    fun headingSizeScale_andFallbackSpacing() {
        val paras = build("<h2>标题</h2>", css = "h2{font-size:1.5em}")
        assertEquals(EpubParaType.HEADING, paras[0].type)
        assertEquals(2, paras[0].level)
        assertEquals(1.5f, paras[0].sizeScale, 0.001f)
        // 没写 margin ⇒ 兜底 0.8/0.4，否则标题会贴住正文
        assertEquals(0.8f, paras[0].spaceBeforeEm, 0.001f)
        assertEquals(0.4f, paras[0].spaceAfterEm, 0.001f)
    }

    @Test
    fun explicitMargin_overridesHeadingFallback() {
        val paras = build("<h1>标题</h1>", css = "h1{margin:1em 0 0.2em 0}")
        assertEquals(1f, paras[0].spaceBeforeEm, 0.001f)
        assertEquals(0.2f, paras[0].spaceAfterEm, 0.001f)
    }

    @Test
    fun hugeMargin_capped() {
        val paras = build("<h1>标题</h1>", css = "h1{margin:10em 0}")
        assertEquals(3f, paras[0].spaceBeforeEm, 0.001f)
    }

    // ---------- 行内样式 ----------

    @Test
    fun boldRun_hasCorrectRange() {
        val paras = build("<p>第一段<b>加粗</b>正文。</p>")
        val runs = paras[0].runs
        assertEquals(1, runs.size)
        assertEquals(3, runs[0].start)
        assertEquals(5, runs[0].end)
        assertTrue(runs[0].bold)
        assertEquals("加粗", paras[0].text.substring(runs[0].start, runs[0].end))
    }

    @Test
    fun relativeFontSize_becomesRunScale() {
        val paras = build("<p>前<span style=\"font-size:1.2em\">放大</span>后</p>")
        val run = paras[0].runs.single()
        assertEquals(1.2f, run.sizeScale, 0.001f)
        assertEquals("放大", paras[0].text.substring(run.start, run.end))
    }

    @Test
    fun colorRun_onlyWhenDiffersFromParagraphColor() {
        // 正文色由主题给，不该给每个字符都生成一个 color run
        val paras = build("<p>普通<span style=\"color:#ff0000\">红</span></p>")
        val run = paras[0].runs.single()
        assertEquals(0xFFFF0000.toInt(), run.color)
    }

    @Test
    fun runs_indicesStayAlignedAfterWhitespaceCollapse() {
        // 🔴 折叠会改下标：run 必须落在折叠后的 text 上
        val paras = build("<p>  a  <b>b</b>   c  </p>")
        assertEquals("a b c", paras[0].text)
        val run = paras[0].runs.single()
        assertEquals("b", paras[0].text.substring(run.start, run.end))
    }

    @Test
    fun adjacentSameStyle_runsMerged() {
        val paras = build("<p><b>甲</b><b>乙</b></p>")
        assertEquals(1, paras[0].runs.size)
        assertEquals(2, paras[0].runs[0].length)
    }

    @Test
    fun plainText_hasNoRuns() {
        val paras = build("<p>全是正文</p>")
        assertTrue(paras[0].runs.isEmpty())
    }

    // ---------- 纯文本约定（守恒前提） ----------

    @Test
    fun text_containsNoIndentSpaces() {
        // 🔴 P0-4：缩进是排版产物，绝不能进 text，否则搜索/TTS 偏移全错
        val paras = build("<p>正文内容</p>", defaultIndentEm = 2f)
        assertEquals("正文内容", paras[0].text)
        assertEquals(2f, paras[0].indentEm, 0.001f)
    }

    @Test
    fun concatenatedText_matchesSourceCharacters() {
        val paras = build("<p>甲乙丙</p><p>丁戊</p>")
        assertEquals("甲乙丙丁戊", paras.joinToString("") { it.text })
    }

    @Test
    fun imageParagraph_hasNoText() {
        val paras = build("<img src=\"b.png\"/>")
        assertEquals(1, paras.size)
        assertEquals("", paras[0].text)
        assertEquals("b.png", paras[0].imageSrc)
        assertTrue(paras[0].isImage)
        assertFalse(paras[0].isBlank)
    }

    @Test
    fun classNamePassthrough_forP27() {
        val paras = build("<p class=\"duokan-note\">注</p>")
        assertEquals("duokan-note", paras[0].className)
    }

    @Test
    fun noClass_yieldsNull() {
        val paras = build("<p>正文</p>")
        assertNull(paras[0].className)
    }

    @Test
    fun quoteAndListItem_types() {
        val paras = build("<blockquote>引文</blockquote><ul><li>项一</li><li>项二</li></ul>")
        assertEquals(EpubParaType.QUOTE, paras[0].type)
        assertEquals(EpubParaType.LIST_ITEM, paras[1].type)
        assertEquals(EpubParaType.LIST_ITEM, paras[2].type)
        // 列表项目前不缩进（无项目符号，缩进会像普通正文）
        assertEquals(0f, paras[1].indentEm, 0.001f)
    }

    @Test
    fun rubyText_keptInline() {
        // 注音必须留在同一段里（P3 才做注音排版），不能被切成独立段
        val paras = build("<p>汉<ruby>字<rp>(</rp><rt>zi</rt><rp>)</rp></ruby>词</p>")
        assertEquals(1, paras.size)
        assertTrue(paras[0].text.startsWith("汉"))
        assertTrue(paras[0].text.contains("字"))
        assertTrue(paras[0].text.endsWith("词"))
    }

    @Test
    fun baseFontSizeInheritedByBodyParagraph() {
        val paras = build("<p>正文</p>")
        assertEquals(1f, paras[0].sizeScale, 0.001f)
    }
}
