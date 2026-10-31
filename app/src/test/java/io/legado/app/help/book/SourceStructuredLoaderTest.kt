package io.legado.app.help.book

import io.legado.app.model.localBook.epubcss.EpubImageKind
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-0b 判据：书源 `raw HTML + 书源 css` → 段落。
 *
 * 这些用例定的不是「代码能跑」，而是**层叠顺序**和**块语义**：
 * 它们错了不会抛异常，只会让书源 css 静默失效（用户以为写了没生效），
 * 或者让多看类名识别退化（插图不再独占页 / 不出血）。
 */
class SourceStructuredLoaderTest {

    private val baseSize = 20f
    private val textColor = 0xFF000000.toInt()

    private fun build(
        raw: String,
        css: String? = null,
        baseHref: String = "https://m.example.com/ch/1.html",
        defaultIndentEm: Float = 2f,
        layoutSource: EpubLayoutSource = EpubLayoutSource.BOOK
    ) = SourceStructuredLoader.buildFromHtml(
        raw = raw,
        css = css,
        baseHref = baseHref,
        baseTextSizePx = baseSize,
        baseTextColor = textColor,
        defaultIndentEm = defaultIndentEm,
        defaultAlign = EpubParaAlign.JUSTIFY,
        layoutSource = layoutSource
    )

    // ---------- 基本通路 ----------

    @Test
    fun plainHtml_splitsByBlock() {
        val paras = build("<p>第一段</p><p>第二段</p>")
        assertEquals(2, paras!!.size)
        assertEquals("第一段", paras[0].text)
        assertEquals("第二段", paras[1].text)
    }

    @Test
    fun blankRaw_returnsNull() {
        assertNull(build("   "))
    }

    @Test
    fun onlyText_noBlockTag_stillBuildsOneParagraph() {
        // 理论上 `looksLikeHtml` 会拦住纯文本，但这里不该崩，也不该丢字
        val paras = build("一整段没有标签的正文")
        assertEquals(1, paras!!.size)
        assertEquals("一整段没有标签的正文", paras[0].text)
    }

    // ---------- 站点内联 <style> ----------

    @Test
    fun siteStyle_applies() {
        val paras = build(
            """
            <style>.content p{text-indent:0}</style>
            <div class="content"><p>不缩进的段落</p></div>
            """.trimIndent()
        )
        assertEquals(0f, paras!!.single().indentEm, 0.001f)
    }

    // ---------- 书源 css 的层叠位置（核心） ----------

    @Test
    fun sourceCss_sameSpecificity_winsOverSiteStyle() {
        /* 层叠顺序：多看合成 → 站点 <style> → 书源 css。
         * 书源 css 追加在 body 末尾 ⇒ 同特异度时它赢。
         * 这条是「书源作者能改排版」的唯一保证，错了这个功能就等于没有。 */
        val paras = build(
            raw = """
                <style>.content p{text-indent:2em}</style>
                <div class="content"><p>正文</p></div>
            """.trimIndent(),
            css = ".content p{text-indent:0}"
        )
        assertEquals(0f, paras!!.single().indentEm, 0.001f)
    }

    @Test
    fun sourceCss_lowerSpecificity_losesToSiteStyle() {
        /* 反过来也要成立：书源写 `p{...}` 压不过站点的 `.content p{...}`。
         * 如果这条挂了，说明 css 被无条件追加到最高优先级，书源随手一条标签规则
         * 就会把整本书的排版改掉。 */
        val paras = build(
            raw = """
                <style>.content p{text-indent:2em}</style>
                <div class="content"><p>正文</p></div>
            """.trimIndent(),
            css = "p{text-indent:0}"
        )
        assertEquals(2f, paras!!.single().indentEm, 0.001f)
    }

    @Test
    fun sourceCss_withoutAnySiteStyle_works() {
        // 站点完全没写 CSS（纯结构 HTML）时，书源 css 就是唯一的样式来源
        val paras = build("<p>正文</p>", css = "p{text-indent:0}")
        assertEquals(0f, paras!!.single().indentEm, 0.001f)
    }

    @Test
    fun blankCss_behavesLikeNoCss() {
        val withBlank = build("<p>正文</p>", css = "   ")
        assertTrue(withBlank!!.single().indentEm > 0f)
    }

    // ---------- 多看类名 -- 书源同样要认 ----------

    @Test
    fun duokanSingleImage_mapsToOwnPageKind() {
        val paras = build(
            """
            <div class="duokan-image-single"><img src="https://m.example.com/i/a.jpg"/></div>
            """.trimIndent()
        )
        val img = paras!!.single()
        assertEquals(EpubParaType.IMAGE, img.type)
        assertEquals(EpubImageKind.SINGLE, img.imageKind)
        assertTrue(img.needsOwnPage)
    }

    @Test
    fun duokanBleedOnContainer_propagatesToImage() {
        // 出血声明在容器上（`.intro-pic{duokan-bleed:lefttopright}`），img 自身查不到
        val paras = build(
            """
            <style>.intro-pic{duokan-bleed:lefttopright}</style>
            <div class="intro-pic"><img src="https://m.example.com/i/b.jpg"/></div>
            """.trimIndent()
        )
        val img = paras!!.single()
        assertEquals(EpubImageKind.BLEED, img.imageKind)
        assertTrue(img.bleedEdges != 0)
        assertTrue(img.isBleed)
    }

    // ---------- 宽度百分比 ----------

    @Test
    fun imageWidthPercent_isRelativeToContentWidth() {
        val paras = build(
            """
            <style>.pic img{width:60%}</style>
            <div class="pic"><img src="https://m.example.com/i/c.jpg"/></div>
            """.trimIndent()
        )
        assertEquals(60f, paras!!.single().widthPercent, 0.5f)
    }

    // ---------- 缓存指纹 ----------

    @Test
    fun cssCacheTag_changesWhenCssChanges() {
        // 用户改了书源 css 却命中旧 `.st` 桶 = 「改了没反应」
        val a = SourceStructuredLoader.cssCacheTag("p{text-indent:0}")
        val b = SourceStructuredLoader.cssCacheTag("p{text-indent:2em}")
        assertTrue(a != b)
        assertEquals("", SourceStructuredLoader.cssCacheTag(null))
        assertEquals("", SourceStructuredLoader.cssCacheTag("  "))
    }

    // ---------- 书源 css 里的 url() 绝对化 ----------

    @Test
    fun absolutizeCssUrls_handlesFourCases() {
        val base = "https://m.example.com/ch/1.html"
        val css = """
            .a{background:url(bg.jpg)}
            .b{background:url('https://cdn.x.com/a.png')}
            .c{background:url("//cdn.x.com/b.png")}
            .d{background:url(data:image/png;base64,AAA)}
            .e{background:url(/img/c.png)}
        """.trimIndent()
        val out = SourceStructuredLoader.absolutizeCssUrls(css, base)!!
        assertTrue("相对路径要按章节 URL 解析", out.contains("url(https://m.example.com/ch/bg.jpg)"))
        assertTrue("绝对地址不动", out.contains("url(https://cdn.x.com/a.png)"))
        assertTrue("协议相对补 https", out.contains("url(https://cdn.x.com/b.png)"))
        assertTrue("data URL 不动", out.contains("url(data:image/png;base64,AAA)"))
        assertTrue("根路径补 origin", out.contains("url(https://m.example.com/img/c.png)"))
    }

    @Test
    fun absolutizeCssUrls_survivesBadBase() {
        val css = ".a{background:url(bg.jpg)}"
        // 章节 URL 坏掉时不能把整条 css 丢了（那会让书源作者写的所有样式失效）
        assertEquals(css, SourceStructuredLoader.absolutizeCssUrls(css, "not a url"))
        assertNull(SourceStructuredLoader.absolutizeCssUrls(null, "https://a.com/x.html"))
    }

    @Test
    fun cssUrl_actuallyReachesParagraphBox() {
        val paras = build(
            raw = """<p class="bg">有背景的正文</p>""",
            css = """.bg{background-image:url(bg.jpg);background-color:#ffeecc}"""
        )
        val para = paras!!.single()
        assertEquals(
            "背景图 href 必须是绝对地址，否则 ImageProvider 找不到",
            "https://m.example.com/ch/bg.jpg",
            para.box?.background?.imageHref
        )
    }

    /* ---------------- P4-13：动态 css 判定 ---------------- */

    @Test
    fun isDynamicCss_recognizesJsForms() {
        assertTrue(SourceStructuredLoader.isDynamicCss("@js: book.name"))
        assertTrue("前导空白也算", SourceStructuredLoader.isDynamicCss("  \n@js: 1"))
        assertTrue(SourceStructuredLoader.isDynamicCss("<js>return ''</js>"))
        assertTrue("大小写不敏感", SourceStructuredLoader.isDynamicCss("@JS: 1"))
    }

    @Test
    fun isDynamicCss_plainCssStaysStatic() {
        // 普通样式表必须原样走，不能被当成规则去求值（求值失败 = 全书没样式）
        assertFalse(SourceStructuredLoader.isDynamicCss(".zw{text-indent:2em}"))
        assertFalse(SourceStructuredLoader.isDynamicCss("@css: .zw{color:red}"))
        assertFalse(SourceStructuredLoader.isDynamicCss(""))
        assertFalse("注释里出现 @js: 不算", SourceStructuredLoader.isDynamicCss("/* @js: x */ .a{}"))
    }
}
