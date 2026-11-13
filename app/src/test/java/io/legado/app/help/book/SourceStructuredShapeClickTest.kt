package io.legado.app.help.book

import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 书源正文的**块形态**覆盖（P4-37）：段评气泡的 `click` 不能因为「有没有 `<p>` 包裹」
 * 而时有时无。
 *
 * ## 为什么要专门测这个
 *
 * 番茄书源的正文是「一整串文本 + `\n` + 行内 `<img>`」拼出来的，不同书源/不同净化
 * 规则产出的包裹层不一样：有的整章一个 `<div>`、有的每行 `<p>`、有的干脆裸文本。
 * 解析层只要有一个分支把 `<img>` 当成「块级图片」而不是「行内图」，`imageClicks`
 * 就会被写进另一条通道（`imageClicks` 字段还在，但排版层拿不到行内那一路），
 * 症状正是「气泡看得见、点了没反应」。
 *
 * 六种形态来自真机原文与常见书源写法，任何一种丢 click 都算回归。
 */
class SourceStructuredShapeClickTest {

    private val base = "https://fanqienovel.com/page/7439623579173407768"
    private val svg = "PHN2Zz48L3N2Zz4="
    private val click =
        """fqTap(java,cache,source,book,chapter,"para","7443794004249936408","1","72")"""
    private val img =
        """<img src="data:image/svg+xml;base64,$svg,{'click':'$click','style':'text'}">"""

    private fun assertKeepsClick(tag: String, raw: String) {
        val chapter = SourceStructuredLoader.buildFromHtml(
            raw = raw,
            css = null,
            baseHref = base,
            baseTextSizePx = 20f,
            baseTextColor = 0xFF000000.toInt(),
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY,
            layoutSource = EpubLayoutSource.BOOK
        )
        assertNotNull("$tag：解析层返回 null", chapter)
        val withImages = chapter!!.paragraphs.filter { it.imageSrcs.isNotEmpty() }
        assertEquals("$tag：应恰好一段带图", 1, withImages.size)
        val p = withImages.first()
        assertEquals("$tag：src 与 click 必须等长", p.imageSrcs.size, p.imageClicks.size)
        assertEquals("$tag：click 内容被改写", listOf(click), p.imageClicks)
    }

    @Test
    fun bodyLevelTextWithNewlines() {
        assertKeepsClick(
            "无包裹纯文本",
            "第一段文字。\n第二段文字，八个男模。$img\n第三段文字。"
        )
    }

    @Test
    fun wrappedInDiv() {
        assertKeepsClick(
            "div 包裹",
            """<div class="qtext">第一段文字。\n第二段文字，八个男模。$img\n第三段文字。</div>"""
        )
    }

    @Test
    fun wrappedInParagraphs() {
        assertKeepsClick(
            "p 包裹",
            "<p>第一段文字。</p><p>第二段文字，八个男模。$img</p><p>第三段文字。</p>"
        )
    }

    @Test
    fun separatedByBr() {
        assertKeepsClick(
            "br 分隔",
            "第一段文字。<br>第二段文字，八个男模。$img<br>第三段文字。"
        )
    }

    @Test
    fun imageAloneOnLine() {
        assertKeepsClick("img 独占一行", "第一段文字。\n$img\n第三段文字。")
    }

    @Test
    fun imageAtParagraphEnd() {
        assertKeepsClick("img 紧跟段末", "<p>第一段文字。$img</p>")
    }
}
