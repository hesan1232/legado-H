package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.IdentityHashMap

/**
 * P2-1 验收：级联计算（`!important` 4 例 + 继承 + 标签默认 + 多看兼容）。
 *
 * 全部纯 JVM：jsoup 是普通 jar，`EpubStyleComputer` 已去掉 `android.graphics.Color` 依赖。
 * 这里跑的就是线上那一份级联代码 —— 没有桩、没有降级实现。
 */
class EpubStyleComputerTest {

    private companion object {
        const val BASE_TEXT_SIZE = 20f
        const val BASE_TEXT_COLOR = 0xFF000000.toInt()
    }

    /** 解析 HTML，并从 `body` 起按文档顺序算完所有元素的样式（与 P2-2 的用法一致）。 */
    private class Doc(
        val document: Document,
        val styles: IdentityHashMap<Element, EpubComputedStyle>
    ) {
        fun style(selector: String): EpubComputedStyle {
            val element = document.selectFirst(selector)
                ?: throw AssertionError("测试夹具里没有选择器命中的元素: $selector")
            return styles[element] ?: throw AssertionError("该元素没有被计算: $selector")
        }
    }

    private fun compute(
        html: String,
        css: String = "",
        linkCss: Map<String, String> = emptyMap(),
        baseHref: String = "OEBPS/Text/ch1.xhtml"
    ): Doc {
        val document = Jsoup.parse(html)
        val computer = EpubStyleComputer(
            baseTextSizePx = BASE_TEXT_SIZE,
            baseTextColor = BASE_TEXT_COLOR,
            loadCss = { _, href -> linkCss[href].orEmpty() }
        )
        val rules = EpubCss.parseRules(css)
        val root = document.body()
        val matched = computer.matchRules(root, rules)
        val styles = IdentityHashMap<Element, EpubComputedStyle>()

        fun walk(element: Element, parent: EpubComputedStyle) {
            val style = computer.compute(element, parent, matched[element] ?: emptyList(), baseHref)
            styles[element] = style
            element.children().forEach { walk(it, style) }
        }
        walk(root, EpubComputedStyle())
        return Doc(document, styles)
    }

    /* ---------------- 1. 特异度与层叠 ---------------- */

    @Test
    fun cascade_classBeatsTag() {
        val doc = compute(
            html = "<body><p class=\"note\">x</p></body>",
            css = "p { text-indent: 2em } .note { text-indent: 0em }"
        )
        assertEquals(0f, doc.style(".note").textIndentPx, 0.001f)
    }

    @Test
    fun cascade_laterRuleWinsAtSameSpecificity() {
        val doc = compute(
            html = "<body><p class=\"a b\">x</p></body>",
            css = ".a { text-indent: 1em } .b { text-indent: 2em }"
        )
        assertEquals(40f, doc.style(".a").textIndentPx, 0.001f)
    }

    /* ---------------- 2. !important 四例 ---------------- */

    @Test
    fun important_ruleBeatsInline() {
        val doc = compute(
            html = "<body><p style=\"text-indent: 0em\">x</p></body>",
            css = "p { text-indent: 2em !important }"
        )
        assertEquals(40f, doc.style("p").textIndentPx, 0.001f)
    }

    @Test
    fun important_inlineBeatsRuleImportant() {
        val doc = compute(
            html = "<body><p style=\"text-indent: 1em !important\">x</p></body>",
            css = "p { text-indent: 2em !important }"
        )
        assertEquals(20f, doc.style("p").textIndentPx, 0.001f)
    }

    @Test
    fun important_ruleImportantBeatsLowerSpecificityRule() {
        val doc = compute(
            html = "<body><p class=\"note\" id=\"n\">x</p></body>",
            css = "p { text-indent: 3em !important } #n { text-indent: 1em }"
        )
        assertEquals(60f, doc.style("p").textIndentPx, 0.001f)
    }

    @Test
    fun important_inlineWithoutImportantLosesToRuleImportant() {
        // 与 important_ruleBeatsInline 成对：确认不是「inline 恒胜」
        val doc = compute(
            html = "<body><p style=\"text-indent: 1em\">x</p></body>",
            css = "p { text-indent: 0em !important }"
        )
        assertEquals(0f, doc.style("p").textIndentPx, 0.001f)
    }

    /* ---------------- 3. 继承与相对单位 ---------------- */

    @Test
    fun inherit_fontSize() {
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "body { font-size: 24px }"
        )
        /* P4-28：CSS 绝对 px 折算到排版 px（base=20 ⇒ ×20/16 = 1.25）。
         * 语义依据：浏览器里作者写 `24px` 指的是「24/16 = 1.5 个正文」，
         * 读者调大字号时它跟着放大；我们此前当成「24 个排版 px」原样用。 */
        assertEquals(30f, doc.style("p").fontSizePx ?: 0f, 0.001f)
    }

    @Test
    fun inherit_emRelativeToParent() {
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "body { font-size: 24px } p { font-size: 1.5em }"
        )
        // P4-28：30 × 1.5 = 45（只乘一次，见 inheritFontSize）
        assertEquals(45f, doc.style("p").fontSizePx ?: 0f, 0.001f)
    }

    @Test
    fun inherit_textIndentIsNotInherited() {
        // CSS 规定 text-indent 不继承：段首缩进只作用在本元素的第一行
        val doc = compute(
            html = "<body><p>正文<span>行内</span></p></body>",
            css = "p { text-indent: 2em }"
        )
        assertEquals(40f, doc.style("p").textIndentPx, 0.001f)
        assertEquals(0f, doc.style("span").textIndentPx, 0.001f)
    }

    @Test
    fun lengthUnits_pxPtPercentRem() {
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "p { margin-top: 12pt; margin-left: 50%; margin-right: 1rem; margin-bottom: 3px }"
        )
        val style = doc.style("p")
        // P4-28：绝对长度按 base/16 缩放（12pt = 16px ⇒ 20）
        assertEquals(20f, style.margin.topPx, 0.001f)
        /* P4-20：百分比**不在这里折**（CSS 里它相对包含块宽度，解析层不知道版心多宽）。
         * 比例原样带出，由 `EpubBox.resolvedFor(width)` 在排版层折成像素。 */
        assertEquals(0f, style.margin.leftPx, 0.001f)
        assertEquals(0.5f, style.marginRatio.left, 0.001f)
        assertEquals(20f, style.margin.rightPx, 0.001f)    // 1rem = base 20px
        assertEquals(3.75f, style.margin.bottomPx, 0.001f) // 3px ⇒ 3.75
    }

    @Test
    fun lengthUnits_remIsNotParsedAsEm() {
        // 🔴 移植时抓到的原版 bug：`"1rem".endsWith("em")` 恒真，rem 分支永远走不到 ⇒ 长度变 0
        val doc = compute(
            html = "<body><div class=\"a\">x</div><div class=\"b\">y</div></body>",
            css = ".a { font-size: 2rem } .b { font-size: 2em }"
        )
        assertEquals(40f, doc.style(".a").fontSizePx ?: 0f, 0.001f)  // 2 × base 20
        assertEquals(40f, doc.style(".b").fontSizePx ?: 0f, 0.001f)  // 2 × parent 20
    }

    /* ---------------- 4. 标签默认样式 ---------------- */

    @Test
    fun tagDefault_boldAndItalic() {
        val doc = compute("<body><p><b>粗</b><i>斜</i></p></body>")
        assertEquals(700, doc.style("b").fontWeight)
        assertTrue(doc.style("i").italic)
    }

    @Test
    fun tagDefault_headingSize() {
        val doc = compute("<body><h1>标题</h1></body>")
        assertEquals(40f, doc.style("h1").fontSizePx ?: 0f, 0.001f)  // 2em × 20
        assertEquals(700, doc.style("h1").fontWeight)
    }

    @Test
    fun tagDefault_centerAlign() {
        val doc = compute("<body><p align=\"center\">居中</p></body>")
        assertEquals(EpubTextAlign.Center, doc.style("p").textAlign)
    }

    /* ---------------- 5. 多看兼容与降级 ---------------- */

    @Test
    fun duokanTextIndent_overridesStandard() {
        // 真实书源：text-indent: 0em; duokan-text-indent: 0em 是双保险，
        // 也有书只写 duokan- 一家 —— 归一后同 name，后者胜
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "p { text-indent: 0em; duokan-text-indent: 2em }"
        )
        assertEquals(40f, doc.style("p").textIndentPx, 0.001f)
    }

    @Test
    fun duokanBleed_landsInRawDeclarations() {
        // P2-7 消费点：出血边组合不归一，原样留在 rawDeclarations
        val doc = compute(
            html = "<body><div class=\"intro-pic\"><img src=\"a.jpg\"/></div></body>",
            css = ".intro-pic { duokan-bleed: lefttopright; margin: 0 }"
        )
        val raw = doc.style(".intro-pic").rawDeclarations
        assertEquals("lefttopright", raw["duokan-bleed"]?.value)
    }

    @Test
    fun fontFamily_keepsWholeFallbackChain() {
        // 多看模板典型写法：平台内置别名在前、方正/通用族在后。只取第一个 = 丢掉 fallback
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "p { font-family: 'DK-SONGTI', 方正宋三, serif }"
        )
        assertEquals(
            listOf("DK-SONGTI", "方正宋三", "serif"),
            doc.style("p").fontFamilyList
        )
    }

    @Test
    fun verticalAlign_duokanPrivateValueFallsBack() {
        // vertical-align: duokan-middle-line 是多看私有值，按噪音丢弃 → 回退继承值 baseline
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "p { vertical-align: duokan-middle-line }"
        )
        assertEquals(EpubVerticalAlign.Baseline, doc.style("p").verticalAlign)
    }

    @Test
    fun eastAsianProperties_keptForDownstream() {
        // §6.1：着重号/竖排/断页控制的取值不进计算字段，但必须完整保留给 P2-2 / P4
        val doc = compute(
            html = "<body><p>强调</p></body>",
            css = "p { text-emphasis: filled dot; writing-mode: vertical-rl; break-inside: avoid }"
        )
        val raw = doc.style("p").rawDeclarations
        assertEquals("filled dot", raw["text-emphasis"]?.value)
        assertEquals("vertical-rl", raw["writing-mode"]?.value)
        assertEquals("avoid", raw["break-inside"]?.value)
    }

    @Test
    fun displayNone_isHidden() {
        val doc = compute(
            html = "<body><div class=\"hide\">藏</div><p>显</p></body>",
            css = ".hide { display: none }"
        )
        assertTrue(doc.style(".hide").isHidden)
        assertTrue(!doc.style("p").isHidden)
    }

    @Test
    fun position_absoluteDegradedToStatic() {
        val doc = compute(
            html = "<body><p>x</p></body>",
            css = "p { position: absolute }"
        )
        assertEquals(EpubPosition.Static, doc.style("p").position)
    }

    @Test
    fun color_hexRgbNamed() {
        val doc = compute(
            html = "<body><p class=\"a\">x</p><p class=\"b\">y</p><p class=\"c\">z</p></body>",
            css = ".a { color: #ff0000 } .b { color: rgb(0, 0, 255) } .c { color: green }"
        )
        assertEquals(0xFFFF0000.toInt(), doc.style(".a").color)
        assertEquals(0xFF0000FF.toInt(), doc.style(".b").color)
        assertEquals(0xFF008000.toInt(), doc.style(".c").color)
    }

    @Test
    fun backgroundUrl_rewrittenRelativeToBase() {
        val doc = compute(
            html = "<body><div class=\"bg\">x</div></body>",
            css = ".bg { background-image: url(../Images/bg.png) }"
        )
        val value = doc.style(".bg").rawDeclarations["background-image"]?.value
        assertEquals("url('OEBPS/Images/bg.png')", value)
    }

    /* ---------------- 6. 外部样式表收集 ---------------- */

    @Test
    fun collectRules_linkStylesheetLoaded() {
        val document = Jsoup.parse(
            """
            <html><head>
              <link rel="stylesheet" href="../Styles/style.css"/>
            </head><body><p>x</p></body></html>
            """.trimIndent()
        )
        val loaded = arrayListOf<String>()
        val computer = EpubStyleComputer(
            baseTextSizePx = BASE_TEXT_SIZE,
            baseTextColor = BASE_TEXT_COLOR,
            loadCss = { _, href ->
                loaded += href
                "p { text-indent: 2em }"
            }
        )
        val rules = computer.collectRules(document.body(), "OEBPS/Text/ch1.xhtml")
        assertEquals(listOf("../Styles/style.css"), loaded)
        // P2-7 起 collectRules 头部还带一圈多看合成规则（[EpubDuokanCompat]），这里只看作者规则
        val authorRules = rules.filter { it.selector == "p" }
        assertEquals(1, authorRules.size)
    }

    @Test
    fun collectRules_inlineStyleTagParsed() {
        val document = Jsoup.parse(
            """
            <html><head><style>p { text-indent: 1em }</style></head>
            <body><p>x</p></body></html>
            """.trimIndent()
        )
        val computer = EpubStyleComputer(BASE_TEXT_SIZE, BASE_TEXT_COLOR, { _, _ -> "" })
        val rules = computer.collectRules(document.body(), "OEBPS/Text/ch1.xhtml")
        assertEquals(1, rules.count { it.selector == "p" })
    }

    @Test
    fun collectRules_syntheticDuokanRulesComeFirst() {
        // P2-7：合成规则必须排在作者规则**之前**，同特异度时作者才赢；
        // 反过来（作者在前）会让书里对图注的一切定制失效。
        val document = Jsoup.parse(
            "<html><head><style>.duokan-image-subtitle { text-indent: 1em }</style></head>" +
                "<body><p class='duokan-image-subtitle'>x</p></body></html>"
        )
        val computer = EpubStyleComputer(BASE_TEXT_SIZE, BASE_TEXT_COLOR, { _, _ -> "" })
        val rules = computer.collectRules(document.body(), "OEBPS/Text/ch1.xhtml")
        val synthetic = rules.filter { it.selector == ".duokan-image-subtitle" }
        assertEquals(2, synthetic.size)
        val author = synthetic.first { it.declarations.any { d -> d.name == "text-indent" && d.value == "1em" } }
        val compat = synthetic.first { it !== author }
        assertTrue(author.order > compat.order)
    }

    @Test
    fun collectRules_orderIsGlobal() {
        val document = Jsoup.parse(
            """
            <html><head><style>p { color: red }</style></head>
            <body><style>p { color: blue }</style><p>x</p></body></html>
            """.trimIndent()
        )
        val computer = EpubStyleComputer(BASE_TEXT_SIZE, BASE_TEXT_COLOR, { _, _ -> "" })
        val rules = computer.collectRules(document.body(), "OEBPS/Text/ch1.xhtml")
            .filter { it.selector == "p" }
        assertEquals(2, rules.size)
        // 后者（body 内的 style）order 更大 ⇒ 后者胜
        assertTrue(rules[1].order > rules[0].order)
    }

    @Test
    fun parsedCssLoader_takesPrecedenceOverRawLoader() {
        // P2-10：给了解析好的规则就不必再读原文 + 重新 parseRules。
        // 这条同时也是「缓存接错线」的守卫：一旦有人把 loadCss 又直接拿去解析，
        // rawCalls 会变成 1，书里的样式会被走另一条路覆盖。
        var rawCalls = 0
        var parsedCalls = 0
        val document = Jsoup.parse(
            "<html><head><link href='a.css' rel='stylesheet'/></head><body><p>x</p></body></html>"
        )
        val parsed = EpubCss.parseRules("p{text-indent:1em}")
        val computer = EpubStyleComputer(
            baseTextSizePx = BASE_TEXT_SIZE,
            baseTextColor = BASE_TEXT_COLOR,
            loadCss = { _, _ -> rawCalls++; "p{text-indent:9em}" },
            loadParsedCss = { _, _ -> parsedCalls++; parsed }
        )
        val rules = computer.collectRules(document.body(), "OEBPS/Text/ch1.xhtml")
            .filter { it.selector == "p" }
        assertEquals(1, parsedCalls)
        assertEquals(0, rawCalls)
        assertEquals(
            "1em",
            rules.single().declarations.first { it.name == "text-indent" }.value
        )
    }

    /* ---------------- P4-54：border-style 才是「画不画」的开关 ---------------- */

    @Test
    fun borderStyleNone_zerosThatSideWidth() {
        /* 制书模板的分隔线写法（《道诡异仙》`p.fg`）：只给上边 style，
         * `border-width` 却是统一值。浏览器里只有上边有线，其余三边算 0。 */
        val doc = compute(
            "<p class='fg'></p>",
            ".fg{border-width:1px;border-color:#000;border-top-style:solid}"
        )
        val border = doc.style(".fg").border
        assertTrue("上边应有线", border.topWidthPx > 0f)
        assertEquals("左边不该有线", 0f, border.leftWidthPx, 0.01f)
        assertEquals("右边不该有线", 0f, border.rightWidthPx, 0.01f)
        assertEquals("下边不该有线", 0f, border.bottomWidthPx, 0.01f)
        /* 显式 0 宽而不是 null：null 会回退到统一宽度，等于没关掉 */
        assertTrue(border.left != null && border.bottom != null)
    }

    @Test
    fun borderShorthand_stillDrawsFourSides() {
        /* 回归守卫：`border: 1px solid` 展开后四边都有 style，不能被上一条规则误伤 */
        val doc = compute("<div class='box'></div>", ".box{border:1px solid #123456}")
        val border = doc.style(".box").border
        val w = border.topWidthPx
        assertTrue(w > 0f)
        assertEquals(w, border.leftWidthPx, 0.01f)
        assertEquals(w, border.rightWidthPx, 0.01f)
        assertEquals(w, border.bottomWidthPx, 0.01f)
    }

    @Test
    fun borderLeftNoneOnCard_killsThatSideOnly() {
        val doc = compute(
            "<div class='card'></div>",
            ".card{border:2px solid #000;border-left:none}"
        )
        val border = doc.style(".card").border
        assertTrue(border.topWidthPx > 0f)
        assertEquals(0f, border.leftWidthPx, 0.01f)
    }

    @Test
    fun borderWidthWithoutAnyStyle_keepsLegacyBehaviour() {
        /* 全书一个 style 都没写：保持 P2 起的宽容口径（有宽度就画）。
         * 在浏览器里这是「什么都不画」，但书里这么写的作者本意基本都是要一条线，
         * 收紧会凭空让一批线消失。 */
        val doc = compute("<div class='x'></div>", ".x{border-width:2px;border-color:#000}")
        val border = doc.style(".x").border
        assertTrue(border.leftWidthPx > 0f)
        assertEquals(border.leftWidthPx, border.topWidthPx, 0.01f)
    }

}
