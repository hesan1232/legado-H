package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.jsoup.Jsoup

/**
 * P4-6 脚注的验收测试。
 *
 * ## 这一层要挡住的是什么
 *
 * 改造前 `<a class="duokan-footnote" href="#fn1"><img note.png></a>` 里的小喇叭
 * 只是一个**普通行内图**：`ImageColumn.click = null`，点下去什么也不会发生。
 * 注释文字就躺在章尾的 `<ol class="duokan-footnote-content">` 里，读者得自己翻过去找。
 *
 * ## 判据一律落在「data 层可断言的东西」上
 *
 * 弹窗 UI 不在单测范围（要 instrumentation）；这里锁的是：
 * 1. 内容表采得对（只认脚注条目，不把整章带 id 的正文收进来）
 * 2. 配对规则正确（精确 id、`_start_`/`_end_` 互换、跨文件 href 必须放弃）
 * 3. 锚点图**一定**带上 `footnote:` click，且 `imageClicks` 与 `imageSrcs` 等长同序
 * 4. 落盘往返把空位保住（空位错位 = 点第 2 个脚注弹第 3 个的内容）
 */
class EpubFootnoteTest {

    /* ---------------- ① 内容采集 ---------------- */

    @Test
    fun `采集多看脚注列表`() {
        val doc = Jsoup.parseBodyFragment(
            """
            <ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="ref_1"><p>第一条注释</p></li>
              <li class="duokan-footnote-item" id="ref_2">第二条注释</li>
            </ol>
            """.trimIndent()
        ).body()
        val texts = EpubFootnote.collectTexts(doc)
        assertEquals(2, texts.size)
        assertEquals("第一条注释", texts["ref_1"])
        assertEquals("第二条注释", texts["ref_2"])
    }

    @Test
    fun `采集 epub type footnote`() {
        val doc = Jsoup.parseBodyFragment(
            """<aside epub:type="footnote" id="fn3">标准形态的注释</aside>"""
        ).body()
        assertEquals("标准形态的注释", EpubFootnote.collectTexts(doc)["fn3"])
    }

    @Test
    fun `带 id 的普通正文不会进表`() {
        /* 🔴 这条是防「表被撑爆」的：多数书的每个 <p> 都可能带 id（锚点目标），
         * 一旦无差别收进来，一章几十万字会整份复制进 Map，配对还可能命中错的东西。 */
        val doc = Jsoup.parseBodyFragment(
            """
            <p id="ch1">这是正文</p>
            <p id="ch2">这还是正文</p>
            """.trimIndent()
        ).body()
        assertTrue(EpubFootnote.collectTexts(doc).isEmpty())
    }

    @Test
    fun `回跳引用不进注释文字`() {
        val doc = Jsoup.parseBodyFragment(
            """
            <ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="ref_1">注释正文
                <a class="footnote-backref" href="#ref_1_start">↩</a></li>
            </ol>
            """.trimIndent()
        ).body()
        val text = EpubFootnote.collectTexts(doc)["ref_1"]
        assertEquals("注释正文", text)
    }

    /* ---------------- ② 配对 ---------------- */

    @Test
    fun `精确 id 配对`() {
        val texts = mapOf("fn1" to "注释")
        assertEquals("注释", EpubFootnote.resolveText("#fn1", texts))
    }

    @Test
    fun `start 与 end 命名可互换`() {
        /* 多看制书：锚点 id 带 `_start_`、内容 id 带 `_end_`，而 href 有时写的是自己那个 id。 */
        val texts = mapOf("ref_bookmark_end_1" to "注释")
        assertEquals("注释", EpubFootnote.resolveText("#ref_bookmark_start_1", texts))
    }

    @Test
    fun `跨文件锚点放弃`() {
        /* 本期不做跨文件：href 带文件名说明内容在另一个 XHTML 里，
         * 本章表里查不到，必须返回 null 而不是拿文件名去撞。 */
        val texts = mapOf("fn1" to "注释")
        assertNull(EpubFootnote.resolveText("notes.xhtml#fn1", texts))
    }

    @Test
    fun `空 href 与非片段 href 都放弃`() {
        val texts = mapOf("fn1" to "注释")
        assertNull(EpubFootnote.resolveText(null, texts))
        assertNull(EpubFootnote.resolveText("", texts))
        assertNull(EpubFootnote.resolveText("#", texts))
        assertNull(EpubFootnote.resolveText("http://example.com/#fn1", texts))
    }

    /* ---------------- ③ click 编解码 ---------------- */

    @Test
    fun `click 往返`() {
        val click = EpubFootnote.clickOf("注释 内容\n第二行")
        assertTrue(EpubFootnote.isFootnoteClick(click))
        assertEquals("注释 内容\n第二行", EpubFootnote.textOfClick(click))
    }

    @Test
    fun `书源脚本不是脚注`() {
        /* 同一字段里还住着书源的 `@js:` / `@put:` 动作，绝不能把它们当脚注弹窗。 */
        assertFalse(EpubFootnote.isFootnoteClick("@js:doSomething()"))
        assertNull(EpubFootnote.textOfClick("@js:doSomething()"))
        assertNull(EpubFootnote.textOfClick(null))
        assertNull(EpubFootnote.textOfClick("footnote:"))
    }

    /* ---------------- ④ 与 builder 的接缝 ---------------- */

    @Test
    fun `锚点图带上脚注动作`() {
        val result = build(
            """
            <p>正文<a class="duokan-footnote" href="#ref_1"><img src="note.png"></a>结束</p>
            <ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="ref_1">这是注释</li>
            </ol>
            """.trimIndent()
        )
        val body = result.first { it.type == EpubParaType.BODY && it.text.contains("正文") }
        assertEquals(listOf("note.png"), body.imageSrcs)
        assertEquals(1, body.imageClicks.size)
        assertEquals("footnote:这是注释", body.imageClicks[0])
    }

    @Test
    fun `段尾的脚注图标仍是行内图`() {
        /* 🔴 这条挡的是「小喇叭独占一行」：`<p>正文<a><img></a></p>` 里 img 位于
         * 段尾、后面没有文字，[EpubParagraphBuilder.isInlineImage] 会判成独立块。
         * 脚注锚点必须绕过那个判据 —— 它是句末的一个标记，不是插图。 */
        val result = build(
            """
            <p>正文内容<a class="duokan-footnote" href="#ref_1"><img src="note.png"></a></p>
            <ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="ref_1">这是注释</li>
            </ol>
            """.trimIndent()
        )
        assertFalse(
            "脚注图标不能变成独立图片段：${result.map { it.type }}",
            result.any { it.type == EpubParaType.IMAGE }
        )
        val body = result.first { it.type == EpubParaType.BODY }
        assertEquals(1, body.imageSrcs.size)
        assertEquals(1, body.imageClicks.size)
    }

    @Test
    fun `跨文件锚点不加动作但图还在`() {
        val result = build(
            """<p>正文<a class="duokan-footnote" href="notes.xhtml#fn1"><img src="note.png"></a>结束</p>"""
        )
        val body = result.first()
        assertEquals("图不能丢", listOf("note.png"), body.imageSrcs)
        assertTrue("查不到内容就不该有动作", body.imageClicks.isEmpty())
    }

    @Test
    fun `多张图只有脚注那张带动作`() {
        /* 空位必须留在原位：`imageClicks` 与 `imageSrcs` 等长同序，
         * 这样排版层「遇到占位符就取一个」的队头语义才对得上。 */
        val result = build(
            """
            <p>前<img src="a.png">中<a href="#ref_1"><img src="note.png"></a>后</p>
            <ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="ref_1">注释</li>
            </ol>
            """.trimIndent()
        )
        val body = result.first()
        assertEquals(listOf("a.png", "note.png"), body.imageSrcs)
        assertEquals(2, body.imageClicks.size)
        assertEquals("", body.imageClicks[0])
        assertEquals("footnote:注释", body.imageClicks[1])
    }

    /* ---------------- ⑤ 落盘往返 ---------------- */

    @Test
    fun `落盘保住空位与动作`() {
        val original = listOf(
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "${EpubParagraph.INLINE_IMAGE_PLACEHOLDER}x${EpubParagraph.INLINE_IMAGE_PLACEHOLDER}",
                imageSrcs = listOf("a.png", "note.png"),
                imageClicks = listOf("", "footnote:注释|带竖线")
            )
        )
        val encoded = EpubStructuredContent.encode(original, 20f)
        assertTrue(
            "版本必须是最新（老缓存才会重算）",
            encoded.startsWith(EpubStructuredContent.HEADER)
        )
        assertTrue("C 行必须在", encoded.contains("\nC|"))

        val decoded = EpubStructuredContent.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals(listOf("a.png", "note.png"), decoded[0].imageSrcs)
        assertEquals(
            "空位必须留在原位，否则点第 1 张会弹第 2 张的注释",
            listOf("", "footnote:注释|带竖线"),
            decoded[0].imageClicks
        )
    }

    @Test
    fun `没有动作时不写 C 行`() {
        val encoded = EpubStructuredContent.encode(
            listOf(
                EpubParagraph(
                    type = EpubParaType.BODY,
                    text = EpubParagraph.INLINE_IMAGE_PLACEHOLDER,
                    imageSrcs = listOf("a.png"),
                    imageClicks = listOf("")
                )
            ),
            20f
        )
        assertFalse("全空位不必占一行", encoded.contains("\nC|"))
        val decoded = EpubStructuredContent.decode(encoded)
        assertTrue("解码后也应该是空表", decoded[0].imageClicks.isEmpty())
    }

    @Test
    fun `图片段的动作也能往返`() {
        /* 独立 IMAGE 段（`<p><img></p>` 形态）的 click 走同一个字段，只有一个元素。 */
        val encoded = EpubStructuredContent.encode(
            listOf(
                EpubParagraph(
                    type = EpubParaType.IMAGE,
                    text = "",
                    imageSrc = "note.png",
                    imageClicks = listOf("footnote:注释")
                )
            ),
            20f
        )
        val decoded = EpubStructuredContent.decode(encoded)
        assertEquals(1, decoded.size)
        assertNotNull(decoded[0].imageSrc)
        assertEquals(listOf("footnote:注释"), decoded[0].imageClicks)
    }

    private fun build(html: String): List<EpubParagraph> =
        EpubParagraphBuilder(baseTextSizePx = 20f).build(
            Jsoup.parseBodyFragment(html).body(),
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )
}
