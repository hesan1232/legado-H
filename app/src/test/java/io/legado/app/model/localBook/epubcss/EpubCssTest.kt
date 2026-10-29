package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-1 验收：书籍 CSS 解析层（纯 JVM，无 Android 依赖、无 Robolectric）。
 *
 * 覆盖四组：
 * 1. 特异度 12 例（`Rule.specificity` 是级联的唯一排序依据，算错就全乱）
 * 2. 简写展开 9 例（书里 90% 的排版声明是简写形式）
 * 3. 多看私有属性 / 伪类规整（本移植相对 Archive 原版的 2 处改动）
 * 4. at-rule 与容错（`@media` 展开、`@font-face` 丢弃、坏 CSS 不抛）
 */
class EpubCssTest {

    /* ---------------- 1. 特异度 ---------------- */

    private fun specificity(selector: String): Int {
        val rules = EpubCss.parseRules("$selector { color: red }")
        assertEquals("选择器应被接受: $selector", 1, rules.size)
        return rules[0].specificity
    }

    @Test
    fun specificity_tag() {
        assertEquals(1, specificity("p"))
    }

    @Test
    fun specificity_class() {
        assertEquals(10, specificity(".calibre1"))
    }

    @Test
    fun specificity_id() {
        assertEquals(100, specificity("#chapter1"))
    }

    @Test
    fun specificity_tagAndClass() {
        assertEquals(11, specificity("p.calibre1"))
    }

    @Test
    fun specificity_tagAndId() {
        assertEquals(101, specificity("p#chapter1"))
    }

    @Test
    fun specificity_descendant() {
        assertEquals(2, specificity("div p"))
    }

    @Test
    fun specificity_childCombinator() {
        assertEquals(2, specificity("div > p"))
    }

    @Test
    fun specificity_descendantWithClass() {
        // div(1) + p(1) + .a(10)
        assertEquals(12, specificity("div p.a"))
    }

    @Test
    fun specificity_universal() {
        assertEquals(0, specificity("*"))
    }

    @Test
    fun specificity_attribute() {
        assertEquals(10, specificity("[class]"))
    }

    @Test
    fun specificity_twoClasses() {
        assertEquals(20, specificity(".a.b"))
    }

    @Test
    fun specificity_twoIds() {
        assertEquals(200, specificity("#a #b"))
    }

    /* ---------------- 2. 简写展开 ---------------- */

    private fun declarations(style: String) = EpubCss.parseDeclarations(style)

    /** 取「后者胜」语义下的最终值：同一 name 出现多次时取最后一条（与级联的 declarationOrder 一致）。 */
    private fun value(style: String, name: String): String? =
        declarations(style).lastOrNull { it.name == name }?.value

    @Test
    fun shorthand_marginTwoValues() {
        val style = "margin: 1em 2em"
        assertEquals("1em", value(style, "margin-top"))
        assertEquals("2em", value(style, "margin-right"))
        assertEquals("1em", value(style, "margin-bottom"))
        assertEquals("2em", value(style, "margin-left"))
    }

    @Test
    fun shorthand_marginThreeValues() {
        // 缺第四值 → left 取 right
        val style = "margin: 1em 2em 3em"
        assertEquals("3em", value(style, "margin-bottom"))
        assertEquals("2em", value(style, "margin-left"))
    }

    @Test
    fun shorthand_paddingSingleValue() {
        val style = "padding: 4px"
        listOf("top", "right", "bottom", "left").forEach {
            assertEquals("4px", value(style, "padding-$it"))
        }
    }

    @Test
    fun shorthand_border() {
        val style = "border: 1px solid #000"
        assertEquals("1px", value(style, "border-top-width"))
        assertEquals("solid", value(style, "border-top-style"))
        assertEquals("#000", value(style, "border-top-color"))
        assertEquals("1px", value(style, "border-left-width"))
    }

    @Test
    fun shorthand_borderRadius() {
        // 四值顺序：左上 右上 右下 左下
        val style = "border-radius: 2px 4px"
        assertEquals("2px", value(style, "border-top-left-radius"))
        assertEquals("4px", value(style, "border-top-right-radius"))
        assertEquals("2px", value(style, "border-bottom-right-radius"))
        assertEquals("4px", value(style, "border-bottom-left-radius"))
    }

    @Test
    fun shorthand_font() {
        val style = "font: italic bold 12px/1.5 serif"
        assertEquals("italic", value(style, "font-style"))
        assertEquals("bold", value(style, "font-weight"))
        assertEquals("12px", value(style, "font-size"))
        assertEquals("1.5", value(style, "line-height"))
        assertEquals("serif", value(style, "font-family"))
    }

    @Test
    fun shorthand_textDecoration() {
        assertEquals("underline", value("text-decoration: underline", "text-decoration-line"))
    }

    @Test
    fun shorthand_background() {
        val style = "background: #fff url(../Images/bg.png) no-repeat"
        assertEquals("#fff", value(style, "background-color"))
        assertEquals("url('../Images/bg.png')", value(style, "background-image"))
        assertEquals("no-repeat", value(style, "background-repeat"))
    }

    @Test
    fun shorthand_background_colorAfterUrl() {
        // 颜色可以写在简写的任意位置（此处 url 在前、颜色在后）
        assertEquals("#ffffff", value("background: url(x.png) no-repeat #ffffff", "background-color"))
    }

    @Test
    fun shorthand_background_rgbFunction() {
        // 值列表切分要尊重括号：rgb(1, 2, 3) 里的空格不能切开
        assertEquals("rgb(1, 2, 3)", value("background: rgb(1, 2, 3) url(x.png)", "background-color"))
    }

    @Test
    fun shorthand_listStyle() {
        val style = "list-style: disc inside"
        assertEquals("disc", value(style, "list-style-type"))
        assertEquals("inside", value(style, "list-style-position"))
    }

    /* ---------------- 3. 多看私有属性与伪类规整 ---------------- */

    @Test
    fun duokanTextIndent_aliasToTextIndent() {
        // 真实书源写法：标准 + 多看双保险，多看的写在后面 ⇒ 归一后两条同名，后者胜
        val all = declarations("text-indent: 0em; duokan-text-indent: 2em")
        val textIndents = all.filter { it.name == "text-indent" }
        assertEquals(2, textIndents.size)
        assertEquals("0em", textIndents[0].value)
        assertEquals("2em", textIndents[1].value)
        assertTrue(
            "多看属性必须排在后面（declarationOrder 更大）才能覆盖标准属性",
            textIndents[1].order > textIndents[0].order
        )
    }

    @Test
    fun duokanDecorationColor_alias() {
        assertEquals(
            "#ff0000",
            value("duokan-text-decoration-color: #ff0000", "text-decoration-color")
        )
    }

    @Test
    fun duokanBleed_keptAsIs() {
        // 不归一：出血边组合在标准属性里没有等价物，P2-7 直接读 rawDeclarations
        val rules = EpubCss.parseRules(".intro-pic { duokan-bleed: lefttopright; }")
        assertEquals(1, rules.size)
        assertNotNull(rules[0].declarations.firstOrNull { it.name == "duokan-bleed" })
    }

    @Test
    fun pseudoClass_structuralKept() {
        // p:first-child{text-indent:0} 只该命中首段；剥成 p 会让全段不缩进
        val rules = EpubCss.parseRules("p:first-child { text-indent: 0 }")
        assertEquals("p:first-child", rules[0].selector)
    }

    @Test
    fun pseudoClass_dynamicDropped() {
        val rules = EpubCss.parseRules("a:hover { color: red }")
        assertEquals("a", rules[0].selector)
    }

    @Test
    fun pseudoElement_wholeSelectorDropped() {
        // .note::before 的装饰规则不能退化成 .note 套到正文
        val rules = EpubCss.parseRules(".note::before { color: red }")
        assertTrue(rules.isEmpty())
    }

    /* ---------------- 4. at-rule 与容错 ---------------- */

    @Test
    fun atRule_mediaInlined() {
        val rules = EpubCss.parseRules("@media screen { p { text-indent: 2em } }")
        assertEquals(1, rules.size)
        assertEquals("p", rules[0].selector)
    }

    @Test
    fun atRule_fontFaceDropped() {
        // @font-face 由 font 层单独解析，不能当普通规则混进来
        val rules = EpubCss.parseRules(
            "@font-face { font-family: 'F'; src: url(a.ttf) } p { color: red }"
        )
        assertEquals(1, rules.size)
        assertEquals("p", rules[0].selector)
    }

    @Test
    fun comments_stripped() {
        val rules = EpubCss.parseRules("/* 中文注释 { 带括号 } */ p { color: red }")
        assertEquals("p", rules[0].selector)
        assertEquals("red", rules[0].declarations.first { it.name == "color" }.value)
    }

    @Test
    fun selectorList_splitsIntoMultipleRules() {
        val rules = EpubCss.parseRules("h1, h2, .title { font-weight: bold }")
        assertEquals(3, rules.size)
        assertEquals(listOf("h1", "h2", ".title"), rules.map { it.selector })
    }

    @Test
    fun malformed_noCrash() {
        // 真实书里常见：少一个 `}`、空值、只有分号
        assertTrue(EpubCss.parseRules("p { color: ").isEmpty())
        assertTrue(EpubCss.parseRules("p { color: ; }").isEmpty())
        assertTrue(EpubCss.parseRules("").isEmpty())
        assertTrue(EpubCss.parseRules(";;;").isEmpty())
    }

    @Test
    fun importantFlag_parsed() {
        val decls = declarations("color: red !important; margin-left: 0")
        assertEquals(true, decls.first { it.name == "color" }.important)
        assertEquals(false, decls.first { it.name == "margin-left" }.important)
    }

    @Test
    fun splitValueList_respectsParenAndQuote() {
        assertEquals(listOf("url(a b.png)", "center"), EpubCss.splitValueList("url(a b.png) center"))
        assertEquals(listOf("'x y'", "z"), EpubCss.splitValueList("'x y' z"))
    }

    @Test
    fun unknownProperty_filteredOut() {
        val rules = EpubCss.parseRules("p { -webkit-font-smoothing: antialiased; color: red }")
        assertEquals(1, rules[0].declarations.size)
        assertEquals("color", rules[0].declarations[0].name)
    }

    /* ---------------- 5. 白名单支持面（《多看兼容机制规格与迁移映射.md》§5.2/§6.1） ---------------- */

    @Test
    fun whitelist_eastAsianTypographyKept() {
        // 多看制书模板的惯例类全靠标准 CSS 生效；白名单漏一条，那批书就塌一块
        val rules = EpubCss.parseRules(
            "p { text-emphasis: filled dot; writing-mode: vertical-rl; " +
                "break-before: page; orphans: 2; widows: 2; text-align-last: justify }"
        )
        val names = rules[0].declarations.map { it.name }.toSet()
        listOf(
            "text-emphasis", "writing-mode", "break-before", "orphans", "widows", "text-align-last"
        ).forEach { assertTrue("白名单缺 $it", it in names) }
    }

    @Test
    fun whitelist_reedenPrivateAlias() {
        assertEquals("page", value("reeden-page-break-after: page", "page-break-after"))
    }

    @Test
    fun whitelist_duokanDropCapsDropped() {
        // 多看私有首字下沉：Reeden 也不识别，按噪音丢弃（首字下沉走标准 float:left）
        val rules = EpubCss.parseRules("p { duokan-drop-caps-style: duokan-two-line-caps; color: red }")
        assertEquals(1, rules[0].declarations.size)
        assertEquals("color", rules[0].declarations[0].name)
    }

    @Test
    fun whitelist_floatKept() {
        // 第二档制书惯例类（duokan-float-left 等）的样式本质是标准 float
        assertEquals("left", value("float: left", "float"))
    }

    @Test
    fun blankValue_ignored() {
        assertNull(value("color: ", "color"))
    }
}
