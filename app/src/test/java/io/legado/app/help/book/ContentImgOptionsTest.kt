package io.legado.app.help.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

/**
 * P0-2：正文 `<img>` 的选项串从 `src` 搬到 `data-img-*`。
 *
 * 现场（番茄书源段评角标）：
 * ```html
 * <img src="data:image/svg+xml;base64,PHN2Zy…,{'click':'fqTap(java,cache,source,book,
 *   chapter,"para","7600123","1","1")','style':'text'}">
 * ```
 * 浏览器把 `data:` URI 解析到第一个逗号就停，整条 `<img>` 变成一段 base64 明文铺在正文里
 * —— Web 端「段评角标完全没出」就是这个。`src` 里还带**内嵌双引号**，不是合法属性值，
 * 光把逗号后半截删掉只会从「显示乱码」变成「图裂」，选项必须搬出来。
 */
class ContentImgOptionsTest {

    private val chip =
        "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=" +
                ",{'click':'fqTap(java,cache,source,book,chapter,\"para\",\"7600123\",\"1\",\"1\")'" +
                ",'style':'text'}"

    @Test
    fun doubleQuoted_chipSrc_splitsOptionsIntoAttrs() {
        val html = "大梁末年，东宁州。<img src=\"$chip\">"
        val out = ContentImgOptions.normalize(html)
        assertEquals(
            "大梁末年，东宁州。<img src=\"data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=\"" +
                    " data-img-click=\"fqTap(java,cache,source,book,chapter,&quot;para&quot;," +
                    "&quot;7600123&quot;,&quot;1&quot;,&quot;1&quot;)\"" +
                    " data-img-style=\"text\">",
            out
        )
    }

    @Test
    fun chip_base64NoLongerCarriesComma() {
        val out = ContentImgOptions.normalize("<img src=\"$chip\">")
        // 第一个逗号就是分界，src 里不能再有 ',{' 这类尾巴
        assertFalse(out.contains(",{'"))
        val src = Regex("src=\"([^\"]*)\"").find(out)!!.groupValues[1]
        assertTrue(src.startsWith("data:image/svg+xml;base64,"))
        assertFalse(src.contains("{"))
    }

    @Test
    fun plainImg_untouched() {
        val html = "<img src=\"https://p6.fq.com/a.jpg\">"
        assertEquals(html, ContentImgOptions.normalize(html))
    }

    @Test
    fun textWithoutImg_untouched() {
        val html = "第一段\n第二段"
        assertEquals(html, ContentImgOptions.normalize(html))
    }

    @Test
    fun urlWithBracesButNoComma_untouched() {
        // `paramPattern` 是 `,` + `{`，URL 里的 `?b={c}` 不能被当成选项
        val html = "<img src=\"https://x.com/a?b={c}\">"
        assertEquals(html, ContentImgOptions.normalize(html))
    }

    @Test
    fun singleQuotedSrc_alsoSplit() {
        val html = "<img src='https://x.com/a.jpg,{\"click\":\"tap()\"}'>"
        val out = ContentImgOptions.normalize(html)
        assertEquals("<img src='https://x.com/a.jpg' data-img-click=\"tap()\">", out)
    }

    @Test
    fun widthOption_becomesAttr() {
        val html = "<img src=\"https://x.com/a.jpg,{'width':'120','style':'text'}\">"
        val out = ContentImgOptions.normalize(html)
        // 属性顺序跟选项串里的键序一致（GSON 的 LinkedTreeMap 保序）
        assertEquals(
            "<img src=\"https://x.com/a.jpg\" data-img-width=\"120\" data-img-style=\"text\">",
            out
        )
    }

    @Test
    fun otherAttributes_kept() {
        val html = "<img class=\"pic\" src=\"https://x.com/a.jpg,{'style':'FULL'}\">"
        val out = ContentImgOptions.normalize(html)
        assertEquals(
            "<img class=\"pic\" src=\"https://x.com/a.jpg\" data-img-style=\"FULL\">",
            out
        )
    }

    @Test
    fun unknownOptionKeys_dropped() {
        val html = "<img src=\"https://x.com/a.jpg,{'zoom':'1'}\">"
        assertEquals(html, ContentImgOptions.normalize(html))
    }

    @Test
    fun twoImgsBothSplit() {
        val html = "<img src=\"https://x.com/a.jpg,{'style':'text'}\">中间<img src=\"$chip\">"
        val out = ContentImgOptions.normalize(html)
        assertEquals(2, Regex("data-img-style=").findAll(out).count())
        assertTrue(out.contains("中间"))
    }

    @Test
    fun proxyImages_absUrlGoesThroughImageApi() {
        val bookUrl = "https://fanqienovel.com/page/123"
        val html = "<html><body><img class=\"av\" src=\"https://p6.fq.com/a.jpg\"></body></html>"
        val out = ContentImgOptions.proxyImages(html, bookUrl)
        val expected = "/image?path=" +
                URLEncoder.encode("https://p6.fq.com/a.jpg", "UTF-8") +
                "&url=" + URLEncoder.encode(bookUrl, "UTF-8") + "&width=640"
        assertTrue(out.contains("src=\"$expected\""))
    }

    @Test
    fun proxyImages_leavesDataUriAlone() {
        val html = "<img src=\"data:image/png;base64,AAAA\">"
        assertEquals(html, ContentImgOptions.proxyImages(html, "https://a.com/b"))
    }
}
