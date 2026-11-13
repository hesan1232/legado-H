package io.legado.app.help.book

import io.legado.app.model.localBook.epubcss.EpubLayoutSource
import io.legado.app.model.localBook.epubcss.EpubParaAlign
import io.legado.app.model.localBook.epubcss.EpubParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 段评气泡点不动的**真正根因**（P4-36）：损坏发生在采集层，不在读侧。
 *
 * ## 真机证据链
 *
 * P4-35 给读侧加了 `data-legado-click` 搬运，用户装包后实测**仍然点不动**。
 * 把真机那章的 HTML 过一遍采集层就看清了：
 *
 * ```
 * 进：<img src="data:image/svg+xml;base64,PHN2…,{'click':'fqTap(java,cache,source,book,
 *              chapter,"para","7443794004249936408","1","72")','style':'text'}">
 * 出（.rh 落盘）：<img src="data:…,{'click':'fqTap(java,cache,source,book,chapter," para,
 *              7443794004249936408,1,72),style:text}>
 * ```
 *
 * `"para"` 的引号被吞、`",` 变成 `,` —— `RawContentStore.normalize` 在写入 `.rh`
 * **之前**就跑了 `Jsoup.parse`，HTML 规范里属性值到第一个 `"` 就结束，剩下的
 * `para",…` 被当成后续属性。JSON 从此不合法，读侧怎么 normalize 都拆不出来。
 *
 * 两条断言缺一不可：
 * 1. 采集层必须**先搬家再解析**（以后不再产生坏 `.rh`）；
 * 2. 已经坏掉的 `.rh` 必须能抢救（用户书架上已缓存的章节不会重新下载）。
 */
class SourceStructuredClickSalvageTest {

    private val base = "https://fanqienovel.com/page/7439623579173407768"
    private val svg = "PHN2Zz48L3N2Zz4="

    /** 真机那章的原样写法（base64 只留壳，交互部分一字不改） */
    private fun bubbleHtml(click: String) =
        """<p>当秦薇赶到包厢时，不仅点好了酒还点了六个男模，各个一米八。<img src="data:image/svg+xml;base64,$svg,{'click':'$click','style':'text'}"></p>"""

    private val paraClick =
        """fqTap(java,cache,source,book,chapter,"para","7443794004249936408","1","72")"""

    private fun build(raw: String): List<EpubParagraph> {
        val chapter = SourceStructuredLoader.buildFromHtml(
            raw = raw,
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

    // ---------------- ① 采集层：不再产生坏 raw ----------------

    @Test
    fun capture_keepsClickOption_andLeavesCleanSrc() {
        val stored = RawContentStore.normalize(bubbleHtml(paraClick), base)
        assertNotNull("正文里有 <p>，必须判定为可采集", stored)
        val raw = stored!!
        assertTrue(
            "选项串必须在采集时搬成属性，而不是被 jsoup 吞掉",
            raw.contains(EpubParagraph.IMG_CLICK_ATTR)
        )
        assertTrue("click 内容必须完整", raw.contains("fqTap(java,cache,source,book,chapter,"))
        assertTrue("参数里的引号必须保住（否则 fqTap 跑不起来）", raw.contains("&quot;para&quot;"))
        // 地址必须是干净 data URI：一旦还带 `,{`，说明又走回「先解析」那条老路
        val srcStart = raw.indexOf("src=\"") + 5
        val srcEnd = raw.indexOf('"', srcStart)
        val src = raw.substring(srcStart, srcEnd)
        assertEquals("data:image/svg+xml;base64,$svg", src)
    }

    // ---------------- ② 读侧：抢救已经坏掉的 .rh ----------------

    /**
     * 这条字符串就是旧版本真机落盘的形态（从 `RawContentStore.normalize` 的输出里
     * 原样抄下来的）：引号被吞、逗号变空格，JSON 已经不合法。
     */
    @Test
    fun damagedRaw_stillProducesClick() {
        val damaged =
            """<p>秦薇赶到包厢。<img src="data:image/svg+xml;base64,$svg,{'click':'fqTap(java,cache,source,book,chapter," para,7443794004249936408,1,72),style:text}"></p>"""
        val p = build(damaged).first { it.imageSrcs.isNotEmpty() }
        assertEquals(
            "地址必须只剩干净的 data URI（坏 tag 里剩下的半截选项串不能混进来）",
            listOf("data:image/svg+xml;base64,$svg"),
            p.imageSrcs
        )
        assertEquals(
            "被吞掉的引号要按 fqTap 的参数表重建回来，否则 JS 侧参数全错",
            listOf(paraClick),
            p.imageClicks
        )
    }

    /** 书架卡/菜单那种短参数形态：`fqTap(java,cache,source,book,chapter,"menu")` */
    @Test
    fun damagedRaw_menuCall_rebuiltWithSixArgs() {
        val damaged =
            """<p>前<img src="data:image/svg+xml;base64,$svg,{'click':'fqTap(java,cache,source,book,chapter," menu),style:text}">后</p>"""
        val p = build(damaged).first { it.imageClicks.isNotEmpty() }
        assertEquals(listOf("""fqTap(java,cache,source,book,chapter,"menu")"""), p.imageClicks)
    }

    // ---------------- ③ 幂等：正常的 .rh 不许被二次加工 ----------------

    @Test
    fun healthyRaw_isUntouchedByRepair() {
        val healthy =
            """<p>前<img src="data:image/svg+xml;base64,$svg" ${EpubParagraph.IMG_CLICK_ATTR}="fqTap(java,cache,source,book,chapter,&quot;para&quot;,&quot;1&quot;,&quot;2&quot;,&quot;3&quot;)">后</p>"""
        assertEquals("已搬家的 raw 不能再动（重复调用必须幂等）", healthy, ContentImgOptions.repairMangledFqTap(healthy))
    }

    @Test
    fun repair_leavesOrdinaryImgAlone() {
        val html = """<p>正文<img src="https://a.com/b.png">没有选项串</p>"""
        assertFalse(ContentImgOptions.repairMangledFqTap(html) != html)
        assertEquals(html, ContentImgOptions.repairMangledFqTap(html))
    }
}
