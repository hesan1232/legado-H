package io.legado.app.help.book

import io.legado.app.model.localBook.epubcss.EpubImageKind
import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParaType
import io.legado.app.model.localBook.epubcss.EpubParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书源图片的 `click` 不能丢（P4-35）。
 *
 * ## 真机现象
 *
 * 用户报「更新完，阅读界面的图片没办法点击了」，配的是一张段评气泡：
 *
 * ```html
 * <img src="data:image/svg+xml;base64,PHN2Zy…,{'click':'fqTap(java,cache,source,book,
 *      chapter,"para","7471635971717480984","25","26")','style':'text'}">
 * ```
 *
 * 气泡**看得见**（`AnalyzeUrl` 会按同一规则把 `,{…}` 切开，图照样下载），但点了没反应。
 *
 * ## 根因
 *
 * 「`src` 后面挂 JSON」是**压平路径**的历史约定，结构化路径复用的是 EPUB 的
 * [io.legado.app.model.localBook.epubcss.EpubParagraphBuilder] —— 那套只认
 * 纯 `src` + `<a href>`，`click` 从来没被读过。精排（结构化）打开后书源正文全走这条路
 * ⇒ 段评气泡、书架卡、翻页按钮这些「点图跑脚本」的入口**整类失效**。
 *
 * 这里钉的是入口处的搬家：[SourceStructuredLoader.buildFromHtml] 必须把选项串拆成
 * `data-legado-click` + 干净 `src`，builder 再把它读进 `imageClicks`。
 */
class SourceStructuredImgClickTest {

    private fun build(html: String): List<EpubParagraph> {
        val chapter = SourceStructuredLoader.buildFromHtml(
            raw = html,
            css = null,
            baseHref = "https://api5-normal-sinfonlinec.fqnovel.com/reader/1",
            baseTextSizePx = 20f,
            baseTextColor = 0xFF000000.toInt(),
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY,
            layoutSource = EpubLayoutSource.BOOK
        )
        assertNotNull("解析层不该返回 null", chapter)
        return chapter!!.paragraphs
    }

    @Test
    fun inlineImg_clickOption_becomesImageClick() {
        val paras = build(
            """<p>这一句后面挂了个段评气泡<img src="https://a.com/b.png,{'click':'fqTap(java,1)','style':'text'}">，后面还有字。</p>"""
        )
        val p = paras.first { it.imageSrcs.isNotEmpty() }
        assertEquals("src 必须只剩地址，不能带 JSON 尾巴", listOf("https://a.com/b.png"), p.imageSrcs)
        assertEquals("click 必须落到 imageClicks", listOf("fqTap(java,1)"), p.imageClicks)
    }

    /**
     * 真机那条：`data:` URI 自己就带一个逗号（`data:image/svg+xml;base64,`）。
     * 切分必须认「逗号后面紧跟 `{`」，不能见逗号就切 —— 否则 base64 会被从中间砍断。
     */
    @Test
    fun dataUriImg_splitsAtOptionsNotAtDataComma() {
        val svg = "PHN2ZyB4bWxucz0naHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmcnPjwvc3ZnPg=="
        val click = """fqTap(java,cache,source,book,chapter,"para","7471635971717480984","25","26")"""
        val paras = build(
            """<p>前<img src="data:image/svg+xml;base64,$svg,{'click':'$click','style':'text'}">后</p>"""
        )
        val p = paras.first { it.imageSrcs.isNotEmpty() }
        assertEquals(
            "base64 必须完整保留，只切掉选项串",
            listOf("data:image/svg+xml;base64,$svg"),
            p.imageSrcs
        )
        assertEquals(listOf(click), p.imageClicks)
    }

    @Test
    fun blockImg_carriesClickAndWidth() {
        val paras = build(
            """<div><img src="https://a.com/big.jpg,{'click':'java.toast(1)','width':'120'}"></div>"""
        )
        val img = paras.first { it.type == EpubParaType.IMAGE }
        assertEquals("https://a.com/big.jpg", img.imageSrc)
        assertEquals(listOf("java.toast(1)"), img.imageClicks)
        assertEquals("width 选项要落到 attrWidthPx（否则卡片按原图尺寸铺满屏）", 120f, img.attrWidthPx)
        assertEquals(EpubImageKind.PLAIN, img.imageKind)
    }

    @Test
    fun plainImg_hasNoClick() {
        val paras = build("""<p>前<img src="https://a.com/b.png">后</p>""")
        val p = paras.first { it.imageSrcs.isNotEmpty() }
        assertEquals(listOf("https://a.com/b.png"), p.imageSrcs)
        assertTrue("没有 click 就不能凭空造一个：${p.imageClicks}", p.imageClicks.all { it.isEmpty() })
    }

    /**
     * 失败要**保守**：坏 JSON 不动这个 `img`。
     *
     * 现状（带尾巴）是「能显示、不能点」，比「地址被砍成半截、图直接没了」好。
     */
    @Test
    fun brokenOptions_leaveSrcUntouched() {
        val paras = build("""<p>前<img src="https://a.com/b.png,{这不是json}">后</p>""")
        val p = paras.first { it.imageSrcs.isNotEmpty() }
        assertTrue(
            "坏选项串时地址必须原样保留，不能切半截：${p.imageSrcs}",
            p.imageSrcs.single().startsWith("https://a.com/b.png")
        )
    }
}
