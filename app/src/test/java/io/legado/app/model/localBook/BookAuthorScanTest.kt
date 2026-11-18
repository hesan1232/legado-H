package io.legado.app.model.localBook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 本地书作者兜底（P4-55）。
 *
 * ## 守的是什么
 *
 * 真机样本《道诡异仙》的 `content.opf` 里**一个作者字段都没有**：
 *
 * ```xml
 * <metadata>
 *     <meta name="duokan-body-font" content="DK-SONGTI"/>
 *     <dc:language>zh-CN</dc:language>
 *     <dc:title>道诡异仙</dc:title>
 * </metadata>
 * ```
 *
 * 于是 `metadata.authors` 为空，`EpubFile.upBookInfo` 只能保留文件名分析出来的作者，
 * 文件名又是 `道诡异仙【完本+番外】 - 27464167` ⇒ 书架只剩书名。
 * 作者其实写在版权页：`<p class="zzsm2">狐尾的笔·著</p>`。
 *
 * 这里锁三件事：
 * 1. `dc:creator` 仍是第一优先（不能因为兜底把好书的作者改坏）；
 * 2. 元数据缺失时能从版权页正文拿到 `狐尾的笔`；
 * 3. 版权页里的「制作排版」「文本校对」「版权声明」不能被当成作者。
 */
class BookAuthorScanTest {

    /** 摘自 `道诡异仙/OEBPS/Text/banquan.xhtml`（保留结构，去掉无关样式链接） */
    private val banquanHtml = """
        <?xml version="1.0" encoding="utf-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
        <head><title></title><style>.zzsm{text-align:center}</style></head>
        <body class="zzsm">
          <div class="zzsm">
            <h2 class="zzsm1"><u>制作说明</u></h2>
            <p class="zzsm1"><b>道诡异仙</b></p>
            <p class="zzsm2">狐尾的笔·著</p>
            <p class="zzsm2">制作排版：如若北音</p>
            <p class="zzsm2">文本校对：阳方十月</p>
            <p class="zzsm2">参考：鬼鬼，云轩阁主等人</p>
            <p class="fg"></p>
            <p class="zzsm3">版权声明：本书仅作个人排版参考学习之用，请勿用于商业用途。</p>
            <p class="fg"></p>
            <p class="zzsm4">注：为获得最佳阅读效果，请在多看设置中将[排版设置为无][背景设置为白色]。</p>
          </div>
        </body>
        </html>
    """.trimIndent()

    // ---- clean ----

    @Test
    fun `epublib 的中文作者尾巴逗号去掉`() {
        // Author.toString() = lastname + ", " + firstname，中文没有 firstname
        assertEquals("江南", BookAuthorScan.clean("江南, "))
        assertEquals("爱潜水的乌贼", BookAuthorScan.clean("爱潜水的乌贼, "))
    }

    @Test
    fun `作者名后面的著字去掉`() {
        assertEquals("狐尾的笔", BookAuthorScan.clean("狐尾的笔·著"))
        assertEquals("忘语", BookAuthorScan.clean("忘语 著"))
        assertEquals("忘语", BookAuthorScan.clean("忘语著"))
        assertEquals("某某", BookAuthorScan.clean("某某 编著"))
    }

    @Test
    fun `作者前缀去掉`() {
        assertEquals("狐尾的笔", BookAuthorScan.clean("作者：狐尾的笔"))
        assertEquals("狐尾的笔", BookAuthorScan.clean("作　者:　狐尾的笔"))
    }

    @Test
    fun `全角空格和 NBSP 不能留在名字里`() {
        assertEquals("狐尾的笔", BookAuthorScan.clean("\u00A0狐尾的笔\u3000"))
        assertEquals("狐尾的笔", BookAuthorScan.clean("\uFEFF狐尾的笔"))
    }

    @Test
    fun `制作校对声明这些不是作者`() {
        assertNull(BookAuthorScan.clean("制作排版：如若北音"))
        assertNull(BookAuthorScan.clean("文本校对：阳方十月"))
        assertNull(BookAuthorScan.clean("版权声明：本书仅作个人排版参考学习之用"))
        assertNull(BookAuthorScan.clean("未知"))
        assertNull(BookAuthorScan.clean("佚名"))
        assertNull(BookAuthorScan.clean(""))
        assertNull(BookAuthorScan.clean(null))
    }

    @Test
    fun `超长候选直接丢弃`() {
        assertNull(BookAuthorScan.clean("为获得最佳阅读效果请在多看设置中将排版设置为无背景设置为白色"))
    }

    @Test
    fun `无衣这种真笔名不能被无字误杀`() {
        assertEquals("无衣", BookAuthorScan.clean("无衣"))
    }

    // ---- pickAuthor（OPF 元数据优先级） ----

    @Test
    fun `有 dc creator 就用它`() {
        assertEquals("江南", BookAuthorScan.pickAuthor(listOf("江南, ", "懒回顾.")))
        assertEquals("爱潜水的乌贼", BookAuthorScan.pickAuthor(listOf("爱潜水的乌贼, ")))
    }

    @Test
    fun `creator 为空串时落到后面的候选`() {
        assertEquals(
            "狐尾的笔",
            BookAuthorScan.pickAuthor(listOf("", null, "狐尾的笔·著"))
        )
    }

    @Test
    fun `候选全是噪声时返回 null 交给正文兜底`() {
        assertNull(BookAuthorScan.pickAuthor(listOf(null, "", "制作排版：如若北音")))
        assertNull(BookAuthorScan.pickAuthor(emptyList()))
    }

    @Test
    fun `候选等于书名不算作者`() {
        assertNull(BookAuthorScan.pickAuthor(listOf("道诡异仙"), "道诡异仙"))
    }

    // ---- fromLines（正文兜底） ----

    @Test
    fun `道诡异仙版权页能扫出作者`() {
        val lines = listOf(
            "制作说明",
            "道诡异仙",
            "狐尾的笔·著",
            "制作排版：如若北音",
            "文本校对：阳方十月",
            "版权声明：本书仅作个人排版参考学习之用，请勿用于商业用途。"
        )
        assertEquals("狐尾的笔", BookAuthorScan.fromLines(lines, "道诡异仙"))
    }

    @Test
    fun `书名和作者挤在一行也能拆开`() {
        assertEquals("狐尾的笔", BookAuthorScan.fromLines(listOf("道诡异仙 狐尾的笔·著"), "道诡异仙"))
    }

    @Test
    fun `作者冒号写法`() {
        assertEquals("忘语", BookAuthorScan.fromLines(listOf("作者：忘语"), "凡人修仙传"))
        assertEquals("忘语", BookAuthorScan.fromLines(listOf("作 者：忘语"), "凡人修仙传"))
    }

    @Test
    fun `章节标题不会被当成作者`() {
        assertNull(BookAuthorScan.fromLines(listOf("第一章 雨夜", "第二章 敲门声"), "道诡异仙"))
        assertNull(BookAuthorScan.fromLines(listOf("制作说明", "文本校对：阳方十月"), "道诡异仙"))
    }

    @Test
    fun `正文兜底不能返回书名`() {
        // 「道诡异仙 · 著」这种残缺写法不能把书名当作者
        assertNull(BookAuthorScan.fromLines(listOf("道诡异仙 著"), "道诡异仙"))
    }

    // ---- linesFromHtml ----

    @Test
    fun `版权页按行拆开且只取叶子块`() {
        val lines = BookAuthorScan.linesFromHtml(banquanHtml)
        assertEquals("制作说明", lines.first())
        assertEquals("狐尾的笔·著", lines[2])
        // 父容器 div.zzsm 的整块文本不能被当一行（会把作者和说明糊成一串）
        assertEquals(1, lines.count { it.contains("狐尾的笔") })
    }

    @Test
    fun `样式和标题不参与扫描`() {
        val lines = BookAuthorScan.linesFromHtml(banquanHtml)
        assertEquals(0, lines.count { it.contains("text-align") })
    }

    @Test
    fun `从完整版权页直接拿到作者`() {
        assertEquals("狐尾的笔", BookAuthorScan.fromHtml(banquanHtml, "道诡异仙"))
    }

    @Test
    fun `没有作者的正文返回 null`() {
        val html = "<html><body><p>第一章 雨夜</p><p>李火旺睁开眼。</p></body></html>"
        assertNull(BookAuthorScan.fromHtml(html, "道诡异仙"))
    }
}
