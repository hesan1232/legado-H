package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        /* P4-5 改变了这条断言：夹在**文字中间**的图不再断成三段。
         *
         * 原实现（`前` / IMAGE / `后`）在多看书里表现为「句子里凭空多一整行图片」，
         * 而这类 `<p>文字<img>文字</p>` 的图标本来就是行内的。现在它占一个占位字符
         * 随文字断行，`src` 记进 `imageSrcs`。
         *
         * 「独立成段」仍然存在，判据是**没有相邻文字** —— 见
         * [imageParagraph_hasNoText]（裸 `<img>`）与 [plainImage_noDuokanClasses_staysPlain]
         * （`<div><img></div>`）。 */
        val paras = build("<p>前<img src=\"a.jpg\"/>后</p>")
        assertEquals(1, paras.size)
        assertEquals(
            "前${EpubParagraph.INLINE_IMAGE_PLACEHOLDER}后",
            paras[0].text
        )
        assertEquals(listOf("a.jpg"), paras[0].imageSrcs)
        assertEquals(EpubParaType.BODY, paras[0].type)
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
        // P4-28：`40px` 先按 base/16 缩放成 50px，再折算成 em ⇒ 50 / 20
        assertEquals(2.5f, paras[0].indentEm, 0.001f) // 40px → 50px / 20px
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

    // ---------- P2-7：多看标记 → 图片块语义 / 图注角色 ----------

    @Test
    fun gallery_sampleFromSpec_becomesSinglePageBlock() {
        /* 《诡秘之主》插图版 gallery.xhtml 原文（§2.2），一字不改地喂进来。
         *
         * 🔴 P4-11 行为变更：本用例原来断言「2 个图片段 + 3 个图题段」。
         * 那正是真机上「一处 23 帧插图集 = 23 屏长卷」的成因 —— 图集被拆成逐帧图片段，
         * 每张图都带独占页语义，图题被排到下一张图后面。现在整块收成**一段**
         * [EpubParaType.GALLERY]，帧信息进 `gallery.frames`，由排版层开一页、
         * 绘制层按帧画（多看的「一帧一屏 + 圆点」）。 */
        val paras = build(
            """
            <h3 class="gallery-title">画廊图</h3>
            <div class="duokan-image-gallery gallery-pic">
              <div class="duokan-image-gallery-cell">
                <img alt="" src="../Images/00.jpg"/>
                <p class="duokan-image-maintitle">22全途径魔药徽章UI设计</p>
              </div>
              <div class="duokan-image-gallery-cell">
                <img alt="" src="../Images/01.jpg"/>
                <p class="duokan-image-maintitle">占卜家</p>
                <p class="duokan-image-subtitle">“半个象征隐秘的无瞳之眼…”</p>
              </div>
            </div>
            """.trimIndent(),
            css = "p{text-indent:2em;text-align:justify}"
        )
        val gallery = paras.filter { it.type == EpubParaType.GALLERY }
        assertEquals("整个图集只能是一段", 1, gallery.size)
        val frames = gallery[0].gallery!!.frames
        assertEquals(2, frames.size)
        assertEquals("Images/00.jpg", frames[0].src)
        assertEquals("22全途径魔药徽章UI设计", frames[0].title)
        assertEquals("占卜家", frames[1].title)
        assertEquals("“半个象征隐秘的无瞳之眼…”", frames[1].subtitle)
        assertTrue("图集内不能再逐张出图片段", paras.none { it.type == EpubParaType.IMAGE })
        assertTrue("图题/图注不能再作为独立段落", paras.none { it.isCaption })
        // 普通标题（h3.gallery-title）不受影响，仍按正文缩进规则走
        assertEquals(EpubParaType.HEADING, paras[0].type)
        assertEquals(EpubParaRole.BODY_TEXT, paras[0].role)
    }

    @Test
    fun bleedImage_inheritsEdgesFromContainer() {
        // §2.1 原文：出血声明在容器上，`<img>` 自身查不到 —— 这条防的正是「图片出边」
        val paras = build(
            """
            <div class="intro-pic"><img src="../Images/intro.jpg"/></div>
            """.trimIndent(),
            css = ".intro-pic{duokan-bleed:lefttopright}.intro-pic img{width:100%}"
        )
        val img = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals(EpubImageKind.BLEED, img.imageKind)
        assertEquals(
            EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_TOP or EpubDuokanCompat.EDGE_RIGHT,
            img.bleedEdges
        )
        assertEquals(100f, img.widthPercent, 0.01f)
        // 出血图自己不加段距：它要到版面边缘，上下留白由页边距而不是段距决定
        assertEquals(0f, img.spaceBeforeEm, 0.001f)
        assertEquals(0f, img.spaceAfterEm, 0.001f)
    }

    @Test
    fun fullscreenPage_imageNeedsOwnPage() {
        val paras = build("<div class='duokan-page-fullscreen'><img src='a.jpg'/></div>")
        val img = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals(EpubImageKind.FULLSCREEN, img.imageKind)
        assertTrue(img.needsOwnPage)
    }

    @Test
    fun plainImage_noDuokanClasses_staysPlain() {
        val paras = build("<p>正文</p><div><img src='a.jpg'/></div>")
        val img = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals(EpubImageKind.PLAIN, img.imageKind)
        assertEquals(0, img.bleedEdges)
        assertEquals(0f, img.widthPercent, 0.001f)
        // 图片默认居中（压平路径同样处理）
        assertEquals(EpubParaAlign.CENTER, img.align)
    }

    @Test
    fun captionWithoutBookMargin_getsTightSpacingTowardsImage() {
        // 图题在上：段后 0.1em 紧贴图片；图注在下：段前 0.1em 紧贴图片
        val paras = build(
            """
            <p class="duokan-image-maintitle">图题</p>
            <div><img src="a.jpg"/></div>
            <p class="duokan-image-subtitle">图注</p>
            """.trimIndent()
        )
        val maintitle = paras.first { it.role == EpubParaRole.IMAGE_MAINTITLE }
        val subtitle = paras.first { it.role == EpubParaRole.IMAGE_SUBTITLE }
        assertEquals(0.1f, maintitle.spaceAfterEm, 0.001f)
        assertEquals(0.1f, subtitle.spaceBeforeEm, 0.001f)
    }


    // ---------- P2-10：竖排检测（只降级提示，不试图排版） ----------

    @Test
    fun verticalWriting_detectedFromStylesheet() {
        // 竖排书写（日文/繁体纸书）用 writing-mode 声明，写在 body/html 上；
        // 排版器只支持横排 ⇒ 必须能被检出并提示，否则用户以为渲染坏了
        val doc = Jsoup.parse(
            "<html><head><style>body{writing-mode:vertical-rl}</style></head>" +
                "<body><p>竖排正文</p></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val builder = EpubParagraphBuilder(baseTextSizePx = baseSize)
        builder.build(doc.body(), computer, "")
        assertTrue(builder.verticalWriting)
    }

    @Test
    fun verticalWriting_detectedFromPrefixedProperty() {
        // `-epub-writing-mode` 是老 EPUB2 的写法，同样是竖排
        val doc = Jsoup.parse(
            "<html><head><style>html{-epub-writing-mode:vertical-rl}</style></head>" +
                "<body><p>x</p></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val builder = EpubParagraphBuilder(baseTextSizePx = baseSize)
        builder.build(doc.body(), computer, "")
        assertTrue(builder.verticalWriting)
    }

    @Test
    fun horizontalWriting_notFlagged() {
        val doc = Jsoup.parse(
            "<html><head><style>body{writing-mode:horizontal-tb}</style></head>" +
                "<body><p>x</p></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val builder = EpubParagraphBuilder(baseTextSizePx = baseSize)
        builder.build(doc.body(), computer, "")
        assertFalse(builder.verticalWriting)
    }

    /* ---------------- P4-12：分页控制 / 上下标 ---------------- */

    @Test
    fun pageBreak_declarations_becomeBitmask() {
        val doc = Jsoup.parse(
            """
            <html><head><style>
              .before{page-break-before:always}
              .after{page-break-after:always}
              .keep{page-break-inside:avoid}
            </style></head><body>
              <p class="before">甲</p>
              <p class="after">乙</p>
              <p class="keep">丙</p>
              <p>丁</p>
            </body></html>
            """.trimIndent()
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize).build(doc.body(), computer, "")
        assertEquals(EpubParagraph.BREAK_BEFORE, paras.first { it.text == "甲" }.pageBreak)
        assertEquals(EpubParagraph.BREAK_AFTER, paras.first { it.text == "乙" }.pageBreak)
        assertEquals(EpubParagraph.KEEP_TOGETHER, paras.first { it.text == "丙" }.pageBreak)
        /* 🔴 没写 `page-break-*` 的段落必须是 0：否则「整本书每段都另起一页」 */
        assertEquals(0, paras.first { it.text == "丁" }.pageBreak)
    }

    @Test
    fun superscript_getsSuperScriptAndSmallerSize() {
        val doc = Jsoup.parse(
            "<html><body><p>正文<sup>1</sup>继续</p></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize).build(doc.body(), computer, "")
        assertEquals(1, paras.size)
        val run = paras[0].runs.firstOrNull { it.script == EpubRun.SCRIPT_SUPER }
        assertNotNull("`<sup>` 必须产出上标 run（UA 默认 vertical-align:super）", run)
        // UA 默认 `font-size:0.75em` ⇒ 字号也该跟着缩小（浏览器语义）
        assertTrue("上标字号应小于正文，实际 ${run!!.sizeScale}", run.sizeScale < 0.9f)
    }

    @Test
    fun subscript_detected() {
        val doc = Jsoup.parse("<html><body><p>H<sub>2</sub>O</p></body></html>")
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize).build(doc.body(), computer, "")
        assertTrue(paras[0].runs.any { it.script == EpubRun.SCRIPT_SUB })
    }

    @Test
    fun plainText_hasNoSuperscriptRun() {
        // 不能因为 sup 的 UA 默认让**所有**段落都带上标
        val doc = Jsoup.parse("<html><body><p>普通正文</p></body></html>")
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize).build(doc.body(), computer, "")
        assertTrue(paras[0].runs.none { it.script != EpubRun.SCRIPT_NONE })
    }

    // ---------- P4-31c：图片 src 幂等解析（真机「封面好了、正文图感叹号」回归） ----------

    @Test
    fun imageSrc_alreadyAbsolute_fromGetBody_isNotDoublePrefixed() {
        /* 🔴 行为级守护：EpubFile.getBody（压平/结构化共用）已对每个 `<img src>`
         * 做过 `URI(res.href).resolve(src)`，结构化侧拿到的就是 zip 内绝对路径。
         * 若 builder 再无条件 resolve 一次，会得到
         * `OEBPS/Text/OEBPS/Images/volume-pic.jpg` 双前缀 → `getByHref` 找不到
         * → 正文插图整片落成感叹号占位图（P4-31b 的真实事故）。 */
        val doc = Jsoup.parse(
            "<html><body><div class=\"volume-pic\">" +
                "<img src=\"OEBPS/Images/volume-pic.jpg\"></div></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize)
            .build(doc.body(), computer, "OEBPS/Text/chapter1_0.xhtml")
        val image = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals("OEBPS/Images/volume-pic.jpg", image.imageSrc)
    }

    @Test
    fun imageSrc_relativeHref_stillResolvedAgainstBase() {
        /* 对照组：仍是相对形态的 src（SVG 封面的 xlink:href 之类，getBody 没动过）
         * 必须照常按 baseHref 解析，否则封面又会退回感叹号。 */
        val doc = Jsoup.parse(
            "<html><body><div class=\"volume-pic\">" +
                "<img src=\"../Images/cover.jpg\"></div></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize)
            .build(doc.body(), computer, "OEBPS/Text/cover.xhtml")
        val image = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals("OEBPS/Images/cover.jpg", image.imageSrc)
    }

    @Test
    fun svgCover_withSrcOnly_stillProducesFullscreenImage() {
        /* P4-47：`EpubFile.getBody` 会把 `<svg><image xlink:href>` 归一成
         * `<img src>`（压平路径只放行 `<img>` 标签）。归一之后 `svgImageHref`
         * 若只认 `href`/`xlink:href`，就会一个都取不到 ⇒ 封面段落整段消失 ⇒
         * 真机「封面页只有『封面』两个字」。
         *
         * 这里钉住的是：**`src` 形态在 `<svg>` 里也必须被认**。 */
        val doc = Jsoup.parse(
            "<html><body><div style=\"text-align:center\">" +
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"100%\" height=\"100%\" " +
                "viewBox=\"0 0 600 806\">" +
                "<img src=\"OEBPS/Images/cover.jpg\" width=\"600\" height=\"806\"/>" +
                "</svg></div></body></html>"
        )
        val computer = EpubStyleComputer(baseSize, 0xFF000000.toInt(), { _, _ -> "" })
        val paras = EpubParagraphBuilder(baseTextSizePx = baseSize)
            .build(doc.body(), computer, "OEBPS/Text/cover.xhtml")
        val image = paras.firstOrNull { it.type == EpubParaType.IMAGE }
        assertNotNull("svg 里的 <img src> 必须产出图段", image)
        assertEquals("OEBPS/Images/cover.jpg", image!!.imageSrc)
        /* 整页图语义：封面必须占满一屏，否则会被按自然尺寸贴在页顶 */
        assertTrue(image.imageKind.needsOwnPage)
    }
}
