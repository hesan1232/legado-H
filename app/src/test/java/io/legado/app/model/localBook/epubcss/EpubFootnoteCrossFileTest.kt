package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-08 验收：跨文件脚注 + 「纯脚注章不摘内容」。
 *
 * ## 取不到真书样本的部分
 *
 * 四本样书里脚注都是**章内**的（`#id` 纯片段），没有一本用 `notes.xhtml#n1` 这种跨文件形态，
 * 所以跨文件这条路只能靠合成样张验：loader 在这里就是一个 `Map<String, String>`，
 * 正是生产环境 `EpubFile.loadTextResource` 的替身（结构一致：路径 → xhtml 文本）。
 */
class EpubFootnoteCrossFileTest {

    /** 一个「独立脚注文件」：整章只有注释条目 */
    private val notesHtml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
        <head><title>注释</title></head>
        <body>
          <h2>注释</h2>
          <ol class="duokan-footnote-content">
            <li class="duokan-footnote-item" id="n1">第一条：占卜家的仪式需要银质匕首。</li>
            <li class="duokan-footnote-item" id="n2">第二条：序列九的魔药配方见《占卜家手册》。</li>
            <li id="ref_x_end_3">第三条：成对命名形态（锚点在正文里叫 _start_）。</li>
          </ol>
        </body>
        </html>
    """.trimIndent()

    private fun resolver(loader: ((String) -> String?)? = null) =
        EpubFootnoteResolver(loader, "OEBPS/Text/ch1.xhtml")

    /* ---------------- 1. 本章锚点（回归） ---------------- */

    @Test
    fun sameChapterAnchor_stillWorks() {
        val text = resolver().resolve("#n1", mapOf("n1" to "本章注释"))
        assertEquals("本章注释", text)
    }

    @Test
    fun startEndPairs_bothDirections() {
        val texts = mapOf("ref_x_end_1" to "落库注释")
        assertEquals("落库注释", EpubFootnote.resolveText("#ref_x_start_1", texts))
    }

    /* ---------------- 2. 跨文件 ---------------- */

    @Test
    fun crossFileAnchor_resolvesFromNotesFile() {
        var loadedPath: String? = null
        val loader: (String) -> String? = { path ->
            loadedPath = path
            notesHtml
        }
        val text = resolver(loader).resolve("notes.xhtml#n2", emptyMap())
        assertEquals("第二条：序列九的魔药配方见《占卜家手册》。", text)
        // 路径必须是「相对当前章节目录」解析出的 zip 内绝对路径
        assertEquals("OEBPS/Text/notes.xhtml", loadedPath)
    }

    @Test
    fun crossFileAnchor_startEndPair() {
        val text = resolver { notesHtml }.resolve("notes.xhtml#ref_x_start_3", emptyMap())
        assertEquals("第三条：成对命名形态（锚点在正文里叫 _start_）。", text)
    }

    @Test
    fun crossFileAnchor_fileLoadedOnlyOnce() {
        var loads = 0
        val resolver = resolver { loads++; notesHtml }
        resolver.resolve("notes.xhtml#n1", emptyMap())
        resolver.resolve("notes.xhtml#n2", emptyMap())
        resolver.resolve("notes.xhtml#n1", emptyMap())
        assertEquals("同一章的多个锚点只该解压/解析目标文件一次", 1, loads)
    }

    @Test
    fun ordinaryChapterLink_doesNotOpenAnyFile() {
        var loads = 0
        val text = resolver { loads++; notesHtml }.resolve("ch3.xhtml#top", emptyMap())
        assertNull(text)
        /* 🔴 这是 D-08 的性能红线：一章里几十个跨章内链，每个都解压解析一整章
         * XHTML 会让翻章卡 200ms 以上。判据是「目标像不像脚注引用」。 */
        assertEquals(0, loads)
    }

    @Test
    fun chapterLinkToNotesFileNamedFile_isOpened() {
        // 文件名里带 note ⇒ 认为是脚注文件（`Notes.xhtml#top` 这种写法也存在）
        val text = resolver { notesHtml }.resolve("Notes.xhtml#n1", emptyMap())
        assertEquals("第一条：占卜家的仪式需要银质匕首。", text)
    }

    @Test
    fun missingFile_returnsNull() {
        val text = resolver { null }.resolve("notes.xhtml#n1", emptyMap())
        assertNull(text)
    }

    @Test
    fun noLoader_returnsNull() {
        // 生产环境的降级形态：没注入 loader（或非 EPUB）时，跨文件锚点安静地不加点击
        assertNull(resolver(null).resolve("notes.xhtml#n1", emptyMap()))
    }

    @Test
    fun alreadyEncodedClick_isResolved() {
        // builder 给文字锚点写的是 `footnote:文字`，图片锚点要能从同一 link 取回文字
        val encoded = EpubFootnote.clickOf("注释文字")
        assertEquals("注释文字", resolver().resolve(encoded, emptyMap()))
    }

    /* ---------------- 3. 纯脚注章不摘内容 ---------------- */

    @Test
    fun pureFootnoteFile_isDetected() {
        val doc = Jsoup.parse(notesHtml, "", Parser.xmlParser())
        assertTrue(EpubFootnote.isPureFootnoteFile(doc))
    }

    @Test
    fun normalChapter_isNotPureFootnoteFile() {
        val body = StringBuilder()
        repeat(30) { body.append("<p>正文第 ${it} 段，讲的是占卜家序列的仪式与魔药。</p>\n") }
        val html = """
            <html><body>
            $body
            <ol class="duokan-footnote-content">
              <li id="n1">一条很短的注释。</li>
            </ol>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "", Parser.xmlParser())
        assertFalse(EpubFootnote.isPureFootnoteFile(doc))
    }

    @Test
    fun stripContent_keepsPureFootnoteFileContent() {
        val doc = Jsoup.parse(notesHtml, "", Parser.xmlParser())
        EpubFootnote.stripContent(doc)
        val text = doc.text()
        assertTrue("独立注释文件不能被摘空（否则那一章变成白页）", text.contains("银质匕首"))
        assertTrue(text.contains("第二条"))
    }

    /* ---------------- 3b. 短「版权页」不能被误判成纯脚注章 ---------------- */

    /**
     * 真书形态：《诡秘之主》插图版 `OEBPS/Text/copyright.xhtml`。
     *
     * 全章 179 字，其中制作说明（长注释）157 字 = 88% ⇒ 只按 75% 判据会当成
     * 「纯脚注章」不摘，那段注释正文就印在版权页上（用户 2026-11-01 报的正是这个）。
     * 这一页有自己的内容（书名/作者/制作/链接），只是太短，所以必须判成普通章节。
     */
    @Test
    fun copyrightPageWithLongNote_isNotPureFootnoteFile() {
        val html = """
            <html><head><title></title></head><body>
              <h1 class="book-title">诡秘之主</h1>
              <p class="book-author"><span>爱潜水的乌贼</span> 著</p>
              <hr class="book-line"/>
              <p class="book-creator">制作丨阿明<sup>
                <a class="duokan-footnote" href="#ref_footnotebookmark_end_1">♪</a>
              </sup></p>
              <p class="book-link"><a href="https://m.qidian.com/book/1010868264">官方在线阅读</a></p>
              <ol class="duokan-footnote-content">
                <li class="duokan-footnote-item" id="ref_footnotebookmark_end_1">
                  <p>网文现象级作品，优书网屠版文，待看~</p>
                  <p>PS：本书文本来源于知轩藏书，番外文本来源于乌贼公众号，视频来自于b站，</p>
                  <p>22全途径魔药徽章图来自于站酷，封面图来自于公众号涅槃茶馆，其他图片搜集自网络，</p>
                  <p>css样式参考诸位大佬，七哥和赤霓的排版教程也让我学到了很多，在此对他们表示真诚的感谢，鞠躬。</p>
                </li>
              </ol>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "", Parser.xmlParser())
        assertFalse(
            "版权页有自己的内容，注释占比再高也不是纯脚注章",
            EpubFootnote.isPureFootnoteFile(doc)
        )
        EpubFootnote.stripContent(doc)
        assertFalse("版权页上的制作说明必须摘掉", doc.text().contains("网文现象级作品"))
    }

    /**
     * 真正的注释页带一行前言（除注释外 20 字以上）也不能被误判。
     *
     * 判据靠标题「注释」兜住 —— 这是 [EpubFootnote.isPureFootnoteFile] 第三层
     * 的另一半：没有标题可用时才看「除注释外还剩几个字」。
     */
    @Test
    fun notesPageWithPreface_stillPureFootnoteFile() {
        val html = """
            <html><head><title>注释</title></head><body>
              <h2>注释</h2>
              <p>本页按章节顺序排列全书注释，点击正文中的小喇叭可回到对应条目。</p>
              <ol class="duokan-footnote-content">
                <li class="duokan-footnote-item" id="n1">第一条：占卜家的仪式需要银质匕首与纯净的火焰。</li>
                <li class="duokan-footnote-item" id="n2">第二条：序列九的魔药配方见《占卜家手册》第三卷。</li>
                <li class="duokan-footnote-item" id="n3">第三条：灰雾之上的聚会固定在每周一下午三点。</li>
                <li class="duokan-footnote-item" id="n4">第四条：封印物编号规则由教会内部统一制定并维护。</li>
                <li class="duokan-footnote-item" id="n5">第五条：灵界信使的契约一旦签订便不可单方面解除。</li>
                <li id="ref_x_end_3">第六条：成对命名形态（锚点在正文里叫 _start_）。</li>
              </ol>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "", Parser.xmlParser())
        assertTrue(EpubFootnote.isPureFootnoteFile(doc))
        EpubFootnote.stripContent(doc)
        assertTrue(doc.text().contains("银质匕首"))
    }

    @Test
    fun stripContent_removesChapterEndNotesInNormalChapter() {
        val passage = StringBuilder()
        repeat(30) { passage.append("<p>正文第 ${it} 段，讲的是占卜家序列的仪式与魔药。</p>\n") }
        val html = """
            <html><body>
            $passage
            <ol class="duokan-footnote-content">
              <li id="n1">一条很短的注释。</li>
            </ol>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "", Parser.xmlParser())
        EpubFootnote.stripContent(doc)
        assertFalse("P4-10 的语义要保持：正文里不显示章尾注释", doc.text().contains("一条很短的注释"))
        assertTrue(doc.text().contains("正文第 0 段"))
    }

    @Test
    fun collectTexts_findsAllNotes() {
        val doc = Jsoup.parse(notesHtml, "", Parser.xmlParser())
        val texts = EpubFootnote.collectTexts(doc)
        assertEquals(3, texts.size)
        assertNotNull(texts["n1"])
        assertNotNull(texts["ref_x_end_3"])
    }
}
