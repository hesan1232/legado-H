package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-5 行内图的验收测试。
 *
 * ## 这一层要挡住的到底是什么
 *
 * 改动前，`<p>她说<img src="note.png">然后走了</p>` 会被切成**三段**
 * （文字段 → IMAGE 段 → 文字段），句子里多出一整行图片。
 * 改动后它必须仍是**一段**，图片占一个字符位随文字断行。
 *
 * ## 四类必须区分的输入（判错任何一类都会立刻显形）
 *
 * | 输入 | 期望 |
 * |---|---|
 * | `<p>文字<img>文字</p>` | 行内：1 段、含占位符、`imageSrcs` 有值 |
 * | `<p><img>文字</p>` | 行内（图在段首，但后面有正文） |
 * | `<p><img></p>` | 独立 `IMAGE` 段（没有可绕的文字） |
 * | `<figure><img><figcaption>说明</figcaption></figure>` | 独立 `IMAGE` 段 + 图注段 |
 *
 * 再加三条不变式：占位符与 `imageSrcs` **等长同序**、守恒对账不把占位符算成字、
 * 首字下沉不会把占位符当字摘走。
 */
class EpubInlineImageTest {

    /* ---------------- ① 判定：行内 vs 独立 ---------------- */

    @Test
    fun `句中的图片不打断段落`() {
        val result = build("<p>她说<img src=\"note.png\">然后走了</p>")
        assertEquals("必须仍然是一段", 1, result.size)
        val p = result[0]
        assertEquals(EpubParaType.BODY, p.type)
        assertEquals(listOf("note.png"), p.imageSrcs)
        assertEquals("她说${PH}然后走了", p.text)
        assertTrue(p.hasInlineImage)
    }

    @Test
    fun `段首的图片后面有正文也算行内`() {
        val result = build("<p><img src=\"icon.png\">然后走了</p>")
        assertEquals(1, result.size)
        assertEquals(listOf("icon.png"), result[0].imageSrcs)
        assertEquals("${PH}然后走了", result[0].text)
    }

    @Test
    fun `独占一段的图片仍然是图片块`() {
        val result = build("<p><img src=\"big.png\"></p>")
        assertEquals(1, result.size)
        assertEquals(EpubParaType.IMAGE, result[0].type)
        assertEquals("big.png", result[0].imageSrc)
        assertFalse("独立图不该带行内 src", result[0].hasInlineImage)
    }

    @Test
    fun `图片后面是块级元素时不判成行内`() {
        val result = build(
            "<div><img src=\"fig.png\"><p>下一段正文</p></div>"
        )
        assertEquals("图 + 下一段", 2, result.size)
        assertEquals(EpubParaType.IMAGE, result[0].type)
        assertEquals(EpubParaType.BODY, result[1].type)
        assertFalse(result[0].hasInlineImage)
    }

    @Test
    fun `显式 display block 的图即使夹在文字里也走独立图`() {
        val result = build(
            "<p>前<img src=\"x.png\" style=\"display:block\">后</p>"
        )
        assertEquals("作者要求另起一块", 3, result.size)
        assertEquals(EpubParaType.BODY, result[0].type)
        assertEquals(EpubParaType.IMAGE, result[1].type)
        assertEquals(EpubParaType.BODY, result[2].type)
    }

    /* ---------------- ② 不变式：占位符与 src 等长同序 ---------------- */

    @Test
    fun `多张行内图按出现顺序配对`() {
        val result = build(
            "<p>甲<img src=\"a.png\">乙<img src=\"b.png\">丙</p>"
        )
        assertEquals(1, result.size)
        val p = result[0]
        assertEquals(listOf("a.png", "b.png"), p.imageSrcs)
        assertEquals("甲${PH}乙${PH}丙", p.text)
        assertEquals(
            "占位符数量必须与 src 数量相等",
            p.imageSrcs.size,
            p.text.count { it == PH[0] }
        )
    }

    @Test
    fun `占位符常量必须与排版层一致`() {
        /* 🔴 这条是整套方案的接线检查：builder 写进正文的字符，排版层必须认得出。
         * 两边各自定义常量、谁改了一边都不会报错，只会「图片变成一个汉字」——
         * 那是最难从日志里看出来的故障之一。 */
        assertEquals(
            "EpubParagraph 的占位符必须与 ChapterProvider.srcReplaceStr 相同",
            io.legado.app.ui.book.read.page.provider.ChapterProvider.srcReplaceStr,
            EpubParagraph.INLINE_IMAGE_PLACEHOLDER
        )
    }

    /* ---------------- ③ 与守恒 / 首字下沉的交互 ---------------- */

    @Test
    fun `守恒对账不吃占位符`() {
        val paragraphs = build("<p>她说<img src=\"note.png\">然后走了</p>")
        /* 压平侧：图片保留成标签，由 compare() 内部剥掉 */
        val report = EpubConservation.compare(
            paragraphs,
            "　　她说<img src=\"note.png\">然后走了"
        )
        assertTrue("行内图不该造成丢字：${report.firstDiff}", report.textEqual)
    }

    @Test
    fun `首字下沉不会把占位符当字摘走`() {
        val css = "p.dropcap::first-letter{float:left;font-size:3em}"
        val result = build(
            "<style>$css</style><p class=\"dropcap\"><img src=\"icon.png\">正文内容</p>"
        )
        assertEquals(1, result.size)
        val p = result[0]
        assertFalse("占位符不能被当成首字放大", p.hasFloat)
        assertEquals("${PH}正文内容", p.text)
        assertEquals(listOf("icon.png"), p.imageSrcs)
    }

    @Test
    fun `首字下沉与行内图共存时首字仍被摘出`() {
        val css = "p.dropcap::first-letter{float:left;font-size:3em}"
        val result = build(
            "<style>$css</style><p class=\"dropcap\">正文<img src=\"icon.png\">结束</p>"
        )
        assertEquals(1, result.size)
        val p = result[0]
        assertEquals("正", p.leadingLetter)
        assertEquals("文${PH}结束", p.text)
        assertEquals(listOf("icon.png"), p.imageSrcs)
        assertEquals("正文${PH}结束", p.fullText)
    }

    /* ---------------- ③.5 落盘往返（否则升级后读到旧缓存 = 图消失） ---------------- */

    @Test
    fun `落盘往返保留行内图`() {
        val paragraphs = build("<p>甲<img src=\"a.png\">乙<img src=\"sub/b.png\">丙</p>")
        val encoded = EpubStructuredContent.encode(paragraphs, 20f)
        assertTrue(
            "版本必须是最新（老缓存才会重算）",
            encoded.startsWith(EpubStructuredContent.HEADER)
        )
        assertTrue("缓存里要能 grep 到 I 行", encoded.contains("\nI|"))

        val decoded = EpubStructuredContent.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals(
            "顺序错位会让两张图标互换（且不会报错）",
            listOf("a.png", "sub/b.png"),
            decoded[0].imageSrcs
        )
        assertEquals(paragraphs[0].text, decoded[0].text)
    }

    @Test
    fun `没有行内图的段落不写 I 行`() {
        val paragraphs = build("<p>纯正文</p>")
        val encoded = EpubStructuredContent.encode(paragraphs, 20f)
        assertFalse("空 I 行会让每段多 2 字节", encoded.contains("\nI|"))
    }

    /* ---------------- ④ 空 src 不能留下孤儿占位符 ---------------- */
    @Test
    fun `没有 src 的图不产生占位符`() {
        val result = build("<p>前<img>后</p>")
        assertEquals(1, result.size)
        assertEquals("前后", result[0].text)
        assertTrue(result[0].imageSrcs.isEmpty())
        assertNull("不该凭空多出图片段", result.firstOrNull { it.type == EpubParaType.IMAGE })
    }

    /* ---------------- ③.6 脚注标记不吃 `<sup>` 的缩字号（P4-23b） ---------------- */

    @Test
    fun `脚注标记图片按正文字号排而不是 sup 的 0_75`() {
        val result = build(
            """
            <p class="book-creator">制作丨阿明<sup><a class="duokan-footnote" href="#n1"><img src="note.png"/></a></sup></p>
            <ol class="duokan-footnote-content"><li id="n1">注释文字</li></ol>
            """.trimIndent()
        )
        val p = result[0]
        assertEquals("仍然是一段", 1, result.size)
        assertEquals(listOf("note.png"), p.imageSrcs)
        val index = p.text.indexOf(PH)
        assertTrue("必须有占位符", index >= 0)
        val run = p.runs.first { index >= it.start && index < it.end }
        assertEquals("徽标直径要等于一个汉字高", 1f, run.sizeScale, 0.001f)
        assertEquals("上标语义保留", EpubRun.SCRIPT_SUPER, run.script)
    }

    @Test
    fun `普通行内图仍按 sup 的字号排`() {
        val result = build("<p>正文<sup><img src=\"x.png\"/></sup>结尾</p>")
        val p = result[0]
        val index = p.text.indexOf(PH)
        assertTrue("必须有占位符", index >= 0)
        val run = p.runs.firstOrNull { index >= it.start && index < it.end }
        assertEquals("没有脚注动作就不补偿 text=${p.text} runs=${p.runs}", 0.75f, run?.sizeScale ?: 1f, 0.001f)
    }

    /* ---------------- helpers ---------------- */

    private fun build(html: String): List<EpubParagraph> =
        EpubParagraphBuilder(baseTextSizePx = 20f).build(
            org.jsoup.Jsoup.parseBodyFragment(html).body(),
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )

    private companion object {
        /** 占位符（测试里用短名，断言消息才看得清） */
        const val PH = EpubParagraph.INLINE_IMAGE_PLACEHOLDER
    }
}
