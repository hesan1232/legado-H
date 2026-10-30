package io.legado.app.help.book

import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraphBuilder
import io.legado.app.model.localBook.epubcss.EpubStyleComputer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3-0a 采集层的判据集合。
 *
 * 每条用例都对应一个**真机上会看到的具体坏结果**，而不是为覆盖率写的 ——
 * 采集层的失败全是静默的（没有异常、没有日志），只能靠这里钉住：
 * 纯文本塌成一段、图片 404、占位串出现在正文里。
 */
class RawContentStoreTest {

    private val base = "https://m.example.com/book/123/456.html"

    // ---------------- gate：什么样的正文才值得采 ----------------

    @Test
    fun `纯文本正文不算 HTML`() {
        // 20% 的书源用 @text/@textNodes，24% 是 $.data.content 这类 JSON API
        assertFalse(RawContentStore.looksLikeHtml("第一段内容\n\n第二段内容\n第三段"))
        // `<` 出现在文本里但不是标签：不能因此误采
        assertFalse(RawContentStore.looksLikeHtml("他说<什么>？然后走了"))
    }

    @Test
    fun `有块级标签就算 HTML`() {
        assertTrue(RawContentStore.looksLikeHtml("<div class=\"content\">正文</div>"))
        // 「纯文本 + <br>」是常见形态：压平路径把 br 当段界，builder 也把它当段界，一致
        assertTrue(RawContentStore.looksLikeHtml("第一行<br>第二行"))
        assertTrue(RawContentStore.looksLikeHtml("<P>大写标签也要认</P>"))
    }

    @Test
    fun `超过单页上限直接放弃`() {
        val huge = "<p>" + "字".repeat(RawContentStore.MAX_PAGE_CHARS) + "</p>"
        assertFalse(RawContentStore.looksLikeHtml(huge))
        assertNull(RawContentStore.normalize(huge, base))
    }

    // ---------------- 净化：raw 拿去渲染必须是可用的 ----------------

    @Test
    fun `图片相对路径转绝对`() {
        val raw = RawContentStore.normalize("<div><img src=\"/img/a.jpg\"></div>", base)!!
        assertTrue(raw.contains("src=\"https://m.example.com/img/a.jpg\""))
    }

    @Test
    fun `懒加载图优先取 data-src`() {
        // 站点常见写法：src 是占位图，真地址在 data-src。取 src 会显示一张灰色占位
        val html = "<div><img src=\"/static/loading.png\" data-src=\"/img/real.jpg\"></div>"
        val raw = RawContentStore.normalize(html, base)!!
        assertTrue(raw.contains("https://m.example.com/img/real.jpg"))
        // src 被真地址覆盖，占位图不该再出现在 raw 里
        assertFalse(raw.contains("loading.png"))
    }

    @Test
    fun `链接绝对化但保留页内锚点`() {
        val html = "<div><a href=\"../other.html\">下一章</a><a href=\"#fn1\">[1]</a></div>"
        val raw = RawContentStore.normalize(html, base)!!
        assertTrue(raw.contains("href=\"https://m.example.com/book/other.html\""))
        // 脚注锚点动不得：P3 的点击跳转就靠它
        assertTrue(raw.contains("href=\"#fn1\""))
    }

    @Test
    fun `script 删掉 style 与 class 必须留着`() {
        val html = "<div class=\"content\"><style>.content p{color:#c00}</style>" +
            "<script>var ad=1</script><p class=\"first\">正文</p></div>"
        val raw = RawContentStore.normalize(html, base)!!
        assertFalse(raw.contains("var ad"))
        // 这两样正是整个 P3-0 的输入，丢了就白干
        assertTrue(raw.contains(".content p{color:#c00}"))
        assertTrue(raw.contains("class=\"first\""))
    }

    @Test
    fun `不像 HTML 的页返回 null`() {
        assertNull(RawContentStore.normalize("纯文本正文\n第二行", base))
    }

    // ---------------- 拼接 ----------------

    @Test
    fun `多页拼接按顺序`() {
        val joined = RawContentStore.join(listOf("<p>一</p>", "<p>二</p>", "<p>三</p>"))
        assertEquals("<p>一</p>\n<p>二</p>\n<p>三</p>", joined)
    }

    @Test
    fun `全空返回 null 而不是空串`() {
        assertNull(RawContentStore.join(emptyList()))
        assertNull(RawContentStore.join(listOf("", "  ")))
    }

    // ---------------- 端到端：采到的 raw 真能被排版层消费 ----------------

    @Test
    fun `采集结果带着站点 CSS 直达段落构建器`() {
        val html = """
            <div class="content">
              <style>.content p{text-indent:2em;color:#333}</style>
              <p>第一段正文</p>
              <p>第二段正文</p>
            </div>
        """.trimIndent()
        val raw = RawContentStore.normalize(html, base)!!

        val doc = Jsoup.parseBodyFragment(raw)
        val computer = EpubStyleComputer(
            baseTextSizePx = 20f,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        val paragraphs = EpubParagraphBuilder(
            baseTextSizePx = 20f,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, "")

        assertEquals(2, paragraphs.size)
        assertEquals("第一段正文", paragraphs[0].text)
        // 站点的 text-indent 生效了 —— 这条过了，说明「书源 CSS 能影响排版」这条路是通的
        assertEquals(2f, paragraphs[0].indentEm, 0.001f)
    }
}
