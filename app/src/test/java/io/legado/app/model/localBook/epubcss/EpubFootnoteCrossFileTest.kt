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
