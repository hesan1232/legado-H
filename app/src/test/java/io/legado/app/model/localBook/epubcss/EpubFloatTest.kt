package io.legado.app.model.localBook.epubcss

import io.legado.app.ui.book.read.page.provider.LineBreaker
import io.legado.app.ui.book.read.page.provider.LineMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-3 绕排（`float` / 首字下沉）的验收测试。
 *
 * 分三层，每层都能在 JVM 上单独跑：
 * 1. **CSS 层**：`::first-letter` 必须被保留成「带标记的规则」，且**不得**污染普通匹配；
 * 2. **构建层**：`<img style="float:left">` 不打断段落、首字被摘到 `floats` 里、
 *    落盘往返不丢；
 * 3. **断行层**：逐行宽度真的生效 —— 前 N 行窄、之后恢复全宽。
 */
class EpubFloatTest {

    /* ---------------- ① CSS 层 ---------------- */

    @Test
    fun `first-letter 规则被保留并打标记`() {
        val rules = EpubCss.parseRules(
            """
            p { text-indent: 2em }
            p.dropcap::first-letter { float: left; font-size: 3em }
            p::before { content: "x" }
            """.trimIndent()
        )
        val firstLetter = rules.filter { it.firstLetter }
        assertEquals("只应保留一条 first-letter 规则", 1, firstLetter.size)
        assertEquals("宿主选择器应被剥出", "p.dropcap", firstLetter[0].selector)
        assertTrue(
            "float 必须被解析出来",
            firstLetter[0].declarations.any { it.name == "float" && it.value == "left" }
        )
        assertTrue("::before 仍然整条作废", rules.none { it.selector.contains("p::before") })
    }

    @Test
    fun `first-letter 规则不进普通匹配`() {
        val css = "p{text-indent:2em}\np::first-letter{float:left;font-size:3em}"
        val rules = EpubCss.parseRules(css)
        assertTrue("规则本身要被保留", rules.any { it.firstLetter })

        val doc = org.jsoup.Jsoup.parseBodyFragment("<p>正文内容</p><style>$css</style>").body()
        val result = build(doc)
        assertEquals(1, result.size)
        assertEquals("整段不应被 3em 污染", 1f, result[0].sizeScale, 0.01f)
        // 首字被摘走 ⇒ text 少一个字，floats 里有它
        assertEquals("文内容", result[0].text)
        assertEquals("正", result[0].leadingLetter)
        assertTrue(result[0].hasFloat)
        assertEquals("正文内容", result[0].fullText)
    }

    /* ---------------- ② 构建层 ---------------- */

    @Test
    fun `浮动图片不打断段落`() {
        val html = """
            <p>前面一段文字<img src="pic.png" style="float:left;width:100px">
            后面还要接着排</p>
        """.trimIndent()
        val result = build(html)
        assertEquals("float 不产生新段落", 1, result.size)
        val para = result[0]
        assertTrue("整段都要在", para.text.contains("前面一段文字") && para.text.contains("后面还要接着排"))
        assertEquals(1, para.floats.size)
        val float = para.floats[0]
        assertEquals(EpubFloatSide.Left, float.side)
        assertEquals("pic.png", float.imageSrc)
        // P4-28：CSS px 按 baseTextSizePx/16 缩放（base=20 ⇒ ×1.25）
        assertEquals(125f, float.widthPx, 0.01f)
        // 图片不进正文 ⇒ 守恒靠 fullText，而 fullText 此时等于 text
        assertEquals(para.text, para.fullText)
    }

    @Test
    fun `浮动容器也能绕排`() {
        // 多看模板的主力写法：float 在容器上，图在里面
        val html = """
            <div class="duokan-float-left" style="float:left;width:45%"><img src="a.png"></div>
            <p>后面的正文应该绕排</p>
        """.trimIndent()
        val result = build(html)
        assertEquals("实际: " + result.joinToString(" | ") { "${it.type}[${it.text}] floats=${it.floats.size}" }, 1, result.size)
        val para = result.single()
        assertEquals(1, para.floats.size)
        assertEquals(0.45f, para.floats[0].widthPercent, 0.01f)
        assertEquals("a.png", para.floats[0].imageSrc)
    }

    @Test
    fun `带图注的浮动容器不吞文字`() {
        val html = """
            <div class="duokan-float-left" style="float:left"><img src="a.png"><p>图注</p></div>
            <p>正文</p>
        """.trimIndent()
        val result = build(html)
        assertTrue("图注必须还在", result.any { it.text.contains("图注") })
        assertTrue("正文必须还在", result.any { it.text.contains("正文") })
    }

    @Test
    fun `非浮动图片仍然自成一段`() {
        val html = "<p>文字</p><p><img src='pic.png'></p>"
        val result = build(html)
        val images = result.filter { it.type == EpubParaType.IMAGE }
        assertEquals("普通图片还是独立图片段", 1, images.size)
        assertTrue(images[0].floats.isEmpty())
    }

    @Test
    fun `多看首字下沉属性生成两行首字`() {
        val html = """
            <p style="duokan-drop-caps-style:duokan-two-line-caps">天地玄黄宇宙洪荒</p>
        """.trimIndent()
        val result = build(html)
        assertEquals(1, result.size)
        val para = result[0]
        assertEquals("天", para.leadingLetter)
        assertEquals("地玄黄宇宙洪荒", para.text)
        assertEquals(2, para.floats[0].letterRows)
        assertEquals(EpubFloatSide.Left, para.floats[0].side)
        assertEquals(0f, para.indentEm, 0.01f) // 首字下沉段强制零缩进
    }

    @Test
    fun `单字段落不摘首字`() {
        val html = "<p style='duokan-drop-caps-style:duokan-two-line-caps'>甲</p>"
        val para = build(html).single()
        assertEquals("摘完就没正文了，放弃下沉", "甲", para.text)
        assertTrue(para.floats.isEmpty())
    }

    /* ---------------- ③ 落盘往返 ---------------- */

    @Test
    fun `绕排字段可以落盘往返`() {
        val original = EpubParagraph(
            type = EpubParaType.BODY,
            text = "地玄黄",
            floats = listOf(
                EpubFloat(
                    side = EpubFloatSide.Left,
                    letter = "天",
                    letterSizePx = 48f,
                    letterRows = 2
                ),
                EpubFloat(
                    side = EpubFloatSide.Right,
                    imageSrc = "img/a b.png",
                    widthPx = 120f,
                    heightPx = 80f,
                    widthPercent = 0.4f
                )
            )
        )
        val encoded = EpubStructuredContent.encode(listOf(original), 20f)
        assertTrue(
            "版本必须是最新（老缓存才会重算）",
            encoded.startsWith(EpubStructuredContent.HEADER)
        )
        assertTrue("缓存里能 grep 到 F 行", encoded.contains("F|Left|"))
        val decoded = EpubStructuredContent.decode(encoded).single()
        assertEquals(2, decoded.floats.size)
        assertEquals("天", decoded.floats[0].letter)
        assertEquals(2, decoded.floats[0].letterRows)
        assertEquals(EpubFloatSide.Right, decoded.floats[1].side)
        assertEquals("img/a b.png", decoded.floats[1].imageSrc)
        assertEquals(0.4f, decoded.floats[1].widthPercent, 0.001f)
        assertEquals("天", decoded.leadingLetter)
        assertEquals("天地玄黄", decoded.fullText)
    }

    @Test
    fun `F 行损坏时只丢绕排不丢正文`() {
        val good = EpubStructuredContent.encode(
            listOf(EpubParagraph(type = EpubParaType.BODY, text = "正文")),
            20f
        )
        val broken = good + "F|LEFT\n"
        val decoded = EpubStructuredContent.decode(broken)
        assertEquals("正文必须还在", 1, decoded.size)
        assertEquals("正文", decoded[0].text)
        assertTrue("坏 F 行不产生绕排", decoded[0].floats.isEmpty())
    }

    /* ---------------- ④ 断行层：逐行宽度 ---------------- */

    @Test
    fun `绕排区内的行更窄`() {
        // 20 个等宽簇，每簇 10px；版心 100px ⇒ 10 簇/行
        val metrics = FixedMetrics(20, 10f)
        // 前 2 行只有 50px（障碍占半幅）⇒ 每行 5 簇
        val boxes = LineBreaker(
            metrics = metrics,
            maxWidth = 100f,
            widthAt = { line -> if (line < 2) 50f else 100f }
        ).breakAll()
        assertEquals("2 行窄 + 1 行满", 3, boxes.size)
        assertEquals(5, boxes[0].clusterEnd - boxes[0].clusterStart)
        assertEquals(5, boxes[1].clusterEnd - boxes[1].clusterStart)
        assertEquals(10, boxes[2].clusterEnd - boxes[2].clusterStart)
        assertTrue("窄行宽度不超 50", boxes[0].naturalWidth <= 50f + 0.01f)
        assertEquals(100f, boxes[2].naturalWidth, 0.01f)
    }

    @Test
    fun `没有绕排时逐行宽度不改变断行结果`() {
        val metrics = FixedMetrics(30, 10f)
        val plain = LineBreaker(metrics, 100f).breakAll()
        val same = LineBreaker(metrics, 100f, widthAt = { 100f }).breakAll()
        assertEquals(plain.size, same.size)
        plain.indices.forEach { i ->
            assertEquals(plain[i].clusterStart, same[i].clusterStart)
            assertEquals(plain[i].clusterEnd, same[i].clusterEnd)
        }
    }


    /**
     * 回归：源码缩进不能把浮动图提前吃成独立图片段。
     *
     * 曾经的 bug：`flush()` 的空白分支无条件 `flushFloatsAsImage()`，而 `</div>\n<p>`
     * 之间的那个 `\n` 会先在 `walk(<p>)` 开头触发一次 flush ⇒ 图片被当场落成 IMAGE 段，
     * 后面的正文再也绕不到它。表现为「css 在、class 在，就是不绕排」，而且
     * **只在多行 HTML 里复现**（单行写法没有那个文本节点，反而测不出来）。
     */
    @Test
    fun `源码缩进不吞掉浮动图`() {
        val html = "<div style=\"float:left\"><img src=\"a.png\"></div>\n\n<p>正文</p>"
        val result = build(html)
        assertEquals(
            "实际: " + result.joinToString(" | ") { "${it.type}[${it.text}] floats=${it.floats.size}" },
            1,
            result.size
        )
        assertEquals(1, result[0].floats.size)
        assertEquals("a.png", result[0].floats[0].imageSrc)
    }

    /**
     * 浮动图之后整章再没有正文 ⇒ 必须退化成普通图片段，不能丢图。
     *
     * 这是 `float` 唯一「允许变成 IMAGE 段」的场景，退化点放在 `build()` 收尾，
     * 而不是任何一个中途的空白 flush。
     */
    @Test
    fun `章末孤立浮动图退化成图片段`() {
        val result = build("<p>正文</p>\n<div style=\"float:left;width:30%\"><img src=\"b.png\"></div>")
        assertEquals(2, result.size)
        assertEquals("正文", result[0].text)
        val image = result[1]
        assertEquals(EpubParaType.IMAGE, image.type)
        assertEquals("b.png", image.imageSrc)
        assertEquals("绕排比例要转成 1..100 口径", 30f, image.widthPercent, 0.01f)
    }

    /* ---------------- ⑤ 几何：首字 frame 的字号/行数 ---------------- */

    @Test
    fun `首字 frame 的行数与宽度口径`() {
        val frame = EpubFloatFrame(
            float = EpubFloat(side = EpubFloatSide.Left, letter = "天", letterRows = 2),
            side = EpubFloatSide.Left,
            left = 0f,
            width = 40f,
            height = 60f,
            rows = 2,
            letterSizePx = 52f
        )
        assertEquals(2, frame.rows)
        assertEquals(40f, frame.right, 0.01f)
        assertEquals(52f, frame.letterSizePx, 0.01f)
        assertNull(frame.float.imageSrc)
        assertTrue(frame.float.isLetter)
        assertNotNull(frame.float.letter)
        assertFalse(frame.float.side.isRight)
    }

    /* ---------------- 工具 ---------------- */

    private fun build(html: String): List<EpubParagraph> =
        build(org.jsoup.Jsoup.parseBodyFragment(html).body())

    private fun build(doc: org.jsoup.nodes.Element): List<EpubParagraph> =
        EpubParagraphBuilder(baseTextSizePx = 20f).build(
            doc,
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )

    /** 极简度量：每个簇等宽、无墨迹收进、无标点分类 */
    private class FixedMetrics(
        override val clusterCount: Int,
        private val advance: Float,
    ) : LineMetrics {
        override val em: Float get() = advance
        override fun advance(cluster: Int): Float = advance
        override fun tailReclaim(cluster: Int): Float = 0f
        override fun tailFlush(cluster: Int): Float = 0f
        override fun gapBetween(left: Int, right: Int): Float = 0f
        override fun isPostPanc(cluster: Int): Boolean = false
        override fun isPrePanc(cluster: Int): Boolean = false
        override fun isWordChar(cluster: Int): Boolean = false
        override fun charStart(cluster: Int): Int = cluster
        override fun charEnd(cluster: Int): Int = cluster + 1
    }
}
