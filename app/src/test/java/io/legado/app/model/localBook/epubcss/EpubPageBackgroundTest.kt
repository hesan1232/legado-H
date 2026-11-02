package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4-7 验收测试：页面背景 / 容器盒子 / SVG 封面 / 内嵌字体。
 *
 * 这五项在真机上表现为四个互不相干的症状，但根因都在**同一条链**上：
 * 「CSS 算出了样式，却没有任何一层消费它」。
 *
 * | 症状 | 根因 |
 * |---|---|
 * | 制作说明/简介/卷首一片白 | `body` 的背景从来没有落笔的地方 |
 * | 制作说明的圆角卡片没了 | 盒子只挂在段落上，`div` 不是段落 |
 * | 封面页空白 | `<svg><image>` 不是 `<img>`，builder 直接跳过 |
 * | 章首出血图之后强制分页 | 布局层把 `bleed` 当成了「独占页」 |
 * | 正文/标题字体全是宋体 | `@font-face` 被丢弃，内嵌 ttf 从未加载 |
 */
class EpubPageBackgroundTest {

    /* ---------------- ① 页面背景 ---------------- */

    @Test
    fun `body 的背景图与底色变成页面背景`() {
        val result = build(
            """
            <style>
              body { background-color:#030706; background-image:url(bg.jpg); background-size:cover }
            </style>
            <p>正文</p>
            """.trimIndent()
        )
        val bg = result.pageBackground
        assertNotNull("body 的背景必须被提取成页面背景", bg)
        assertEquals(0xFF030706.toInt(), bg!!.color)
        assertEquals("bg.jpg", bg.background.imageHref)
        assertEquals(EpubBackgroundSize.Cover, bg.background.size)
    }

    @Test
    fun `页面背景是章节级的 不挂在段落上`() {
        /* P4-7c：背景曾经挂在首段上。那样做在**空章**上必然失败 —— 详见
         * [整页只有一张底图的空章也要带页面背景]。这里验证段落本身不再带这个字段。 */
        val result = build(
            "<style>body{background-color:#112233}</style><p>一</p><p>二</p>"
        )
        assertNotNull(result.pageBackground)
        assertEquals(2, result.size)
    }

    @Test
    fun `整页只有一张底图的空章也要带页面背景`() {
        /* 🔴 P4-7c 修的就是这个：《道诡异仙》的「内容简介」「第壹卷」整页只有一张
         * `body.qmp00{background-image:url(back4.jpg)}`，正文是
         * `<h1 style="display:none">` + `<p>&nbsp;</p>` ⇒ **段落数为 0**。
         * 背景挂在首段 ⇒ 没有首段可挂 ⇒ 用户看到的是一张白页。
         * 这是「整页底图」最常见的写法，不是边角案例。 */
        val result = build(
            """
            <style>
              body { background-image:url(back4.jpg); background-size:cover }
            </style>
            <h1 style="display:none" title="简介"></h1>
            <p>&#160;</p>
            """.trimIndent()
        )
        assertEquals("隐藏标题与 nbsp 段落都不该产出段落", 0, result.size)
        val bg = result.pageBackground
        assertNotNull("空章的页面背景必须还在 —— 它就是这一页的全部内容", bg)
        assertEquals("back4.jpg", bg!!.background.imageHref)
        assertEquals(EpubBackgroundSize.Cover, bg.background.size)
    }

    @Test
    fun `空章的页面背景能落盘往返`() {
        /* 落盘格式必须允许「0 段 + 有背景」。老口径把 `PGB|` 写在首段的组尾部，
         * 空章一个段落都没有 ⇒ 这行根本写不出去。 */
        val raw = EpubStructuredContent.encodeChapter(
            StructuredChapter(
                emptyList(),
                EpubPageBackground(
                    color = 0xFFFFFFFF.toInt(),
                    background = EpubBackground(
                        imageHref = "OEBPS/Images/back4.jpg",
                        size = EpubBackgroundSize.Cover
                    )
                )
            ),
            20f
        )
        assertTrue(raw.contains("\nPGB|"))
        val back = EpubStructuredContent.decode(raw)
        assertEquals(0, back.size)
        assertNotNull("空章解回来背景还在，否则缓存命中就会被判成未命中", back.pageBackground)
        assertEquals("OEBPS/Images/back4.jpg", back.pageBackground!!.background.imageHref)
    }

    @Test
    fun `body 的底色不会继承成每个段落的盒子`() {
        /* 🔴 这是 P4-7 抓到的一个真 bug：`background-color` 曾经写成
         * `?: parent.backgroundColor`（CSS 里它**不继承**）。`body{background:#030706}`
         * 于是让每一段都长出一个深色盒子，整章变成黑块上的黑字。 */
        val result = build(
            "<style>body{background-color:#030706}</style><p>正文</p><p>第二段</p>"
        )
        result.forEach { para ->
            assertNull("段落不该继承 body 的底色", para.box)
        }
        assertNotNull("底色应该走页面背景", result.pageBackground)
    }

    @Test
    fun `没有背景的书不产生页面背景`() {
        val result = build("<p>正文</p>")
        assertNull(result.pageBackground)
    }

    @Test
    fun `body 的 bgcolor 属性兜底成页面底色`() {
        /* 🔴 P4-8：`<body bgcolor="#CC9966">` 是 HTML **表现属性**，不进 CSS 计算样式。
         * 只读 style 会整个漏掉 —— 《诡秘之主》简介页（`introduction.xhtml`，
         * 也就是「蒸汽与机械的浪潮中」那一页）的唯一背景就是这个属性，
         * 漏了之后整页纯白，连同页的 `intro-pic.jpg` 都像贴在白纸上。
         *
         * 🔴 这里必须用 [Jsoup.parse] 而不是 `parseBodyFragment`：后者在 body 上下文里
         * 解析，遇到 `<body>` 开始标签会**丢掉属性**（属性只保留在真正的 body 元素上），
         * 于是测试永远绿/永远红都与真实路径无关。真实路径见 `EpubFile.getBody`，
         * 用的正是 `Jsoup.parse(...).body()`。 */
        val result = buildDocument(
            """<html><body bgcolor="#CC9966"><p class="intro-txt">蒸汽与机械的浪潮中</p></body></html>"""
        )
        val bg = result.pageBackground
        assertNotNull("bgcolor 属性必须被当成页面底色", bg)
        assertEquals(0xFFCC9966.toInt(), bg!!.color)
    }

    @Test
    fun `CSS 底色优先于 bgcolor 属性`() {
        /* 属性只作兜底：两处都写时以 CSS 为准（作者改样式表时属性往往是忘了删的残渣） */
        val result = buildDocument(
            """
            <html><body bgcolor="#CC9966"><style>body{background-color:#112233}</style><p>正文</p></body></html>
            """.trimIndent()
        )
        assertEquals(0xFF112233.toInt(), result.pageBackground!!.color)
    }

    /* ---------------- ② 容器盒子 ---------------- */

    @Test
    fun `div 的圆角卡片下放到它覆盖的每一段`() {
        val result = build(
            """
            <style>
              .card { background-color:#f7faf9; border:1px solid #000; border-radius:28px; padding:1em }
            </style>
            <div class="card"><h2>制作说明</h2><p>道诡异仙</p><p>狐尾的笔·著</p></div>
            """.trimIndent()
        )
        assertEquals(3, result.size)
        result.forEach { para ->
            val box = para.containerBox
            assertNotNull("每一段都要带上容器盒子（否则只有首段有底色）", box)
            assertEquals(0xFFF7FAF9.toInt(), box!!.backgroundColor)
            // P4-28：CSS px 按 baseTextSizePx/16 缩放（base=20 ⇒ ×1.25）
            assertEquals(1.25f, box.border.widthPx, 0.01f)
            assertEquals(35f, box.borderRadius.topLeftPx, 0.01f)
        }
        assertTrue("首段画上边框", result[0].containerFirst)
        assertFalse("中间段不画上下边框", result[1].containerFirst || result[1].containerLast)
        assertTrue("末段画下边框", result[2].containerLast)
    }

    @Test
    fun `容器 padding 折算成首末段的段距`() {
        val result = build(
            "<style>.card{background-color:#fff;padding:1em}</style>" +
                "<div class='card'><p>一</p><p>二</p></div>"
        )
        assertTrue("首段要有容器上内边距", result[0].spaceBeforeEm > 0f)
        assertTrue("末段要有容器下内边距", result[1].spaceAfterEm > 0f)
    }

    @Test
    fun `body 自己不会被当成容器盒子`() {
        /* 一旦 body 也下放，`background-size:cover` 会被按「每段的宽高」重复缩放，
         * 正文每一段下面都糊着一张底图。 */
        val result = build(
            "<style>body{background-image:url(bg.jpg)}</style><p>一</p><p>二</p>"
        )
        result.forEach { para -> assertNull(para.containerBox) }
        assertNotNull(result.pageBackground)
    }

    /* ---------------- ③ SVG 封面 ---------------- */

    @Test
    fun `svg 里的 image 会被当成全屏图`() {
        val result = build(
            """
            <div><svg width="100%" height="100%" viewBox="0 0 600 806">
              <image width="600" height="806" xlink:href="../Images/cover.jpg"/>
            </svg></div>
            """.trimIndent()
        )
        assertEquals("svg 必须产出一个图片段（否则封面页整页空白）", 1, result.size)
        assertEquals(EpubParaType.IMAGE, result[0].type)
        assertEquals("../Images/cover.jpg", result[0].imageSrc)
        assertEquals(EpubImageKind.FULLSCREEN, result[0].imageKind)
    }

    @Test
    fun `普通 img 不受 svg 通路影响`() {
        val result = build("<div><img src=\"a.jpg\"></div>")
        assertEquals(EpubParaType.IMAGE, result[0].type)
        assertEquals("a.jpg", result[0].imageSrc)
        assertEquals(EpubImageKind.PLAIN, result[0].imageKind)
    }

    /* ---------------- ④ 内嵌字体 ---------------- */

    @Test
    fun `font-face 能解析出族名与文件`() {
        val faces = EpubCss.parseFontFaces(
            """
            @font-face { font-family:"zdy1"; src:url("../Fonts/zdy1.ttf") format("truetype") }
            @font-face { font-family:kt; src:local("楷体"),url(../Fonts/kt.ttf) }
            """.trimIndent()
        )
        assertEquals(2, faces.size)
        assertEquals("zdy1", faces[0].family)
        assertEquals(listOf("../Fonts/zdy1.ttf"), faces[0].urls)
        assertEquals("kt", faces[1].family)
        assertEquals(listOf("../Fonts/kt.ttf"), faces[1].urls)
        assertEquals(listOf("楷体"), faces[1].locals)
    }

    @Test
    fun `段落按 font-family 回退链命中内嵌字体`() {
        val result = build(
            "<style>p{font-family:'zdy7','宋体',serif}</style><p>正文</p>",
            fontFaces = mapOf("zdy7" to "OEBPS/Fonts/zdy7.ttf")
        )
        assertEquals("/cache/zdy7.ttf", result[0].fontPath)
    }

    @Test
    fun `字体列表里没有内嵌字体时回退系统字体`() {
        val result = build(
            "<style>p{font-family:'宋体',serif}</style><p>正文</p>",
            fontFaces = mapOf("zdy7" to "OEBPS/Fonts/zdy7.ttf")
        )
        assertNull(result[0].fontPath)
    }

    @Test
    fun `字体落地失败时不影响段落产出`() {
        /* loader 抛异常（zip 损坏 / 磁盘满）不能把整章结构化解析带崩 */
        val result = build(
            "<style>p{font-family:'zdy7'}</style><p>正文</p>",
            fontFaces = mapOf("zdy7" to "OEBPS/Fonts/zdy7.ttf"),
            loader = { error("磁盘满") }
        )
        assertEquals(1, result.size)
        assertNull(result[0].fontPath)
        assertEquals("正文", result[0].text)
    }

    /* ---------------- ⑤ 落盘往返 ---------------- */

    @Test
    fun `页面背景 容器盒子 字体 全都能往返`() {
        val paragraphs = listOf(
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "一",
                containerBox = EpubBox(
                    backgroundColor = 0xFFF7FAF9.toInt(),
                    border = EpubBorderValue(0xFF000000.toInt(), 1f),
                    borderRadius = EpubBorderRadius(28f, 28f, 28f, 28f),
                    padding = EpubEdgeValue(10f, 10f, 10f, 10f)
                ),
                containerFirst = true,
                fontPath = "/data/cache/epub_fonts/abc.ttf"
            ),
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "二",
                containerBox = EpubBox(backgroundColor = 0xFFF7FAF9.toInt()),
                containerLast = true
            )
        )
        val pageBackground = EpubPageBackground(
            color = 0xFF030706.toInt(),
            background = EpubBackground(
                imageHref = "OEBPS/Images/back2.jpg",
                size = EpubBackgroundSize.Cover
            )
        )
        val raw = EpubStructuredContent.encodeChapter(
            StructuredChapter(paragraphs, pageBackground), 20f
        )
        assertTrue("容器盒子必须落盘", raw.contains("\nK|"))
        assertTrue("页面背景必须落盘", raw.contains("\nPGB|"))
        assertTrue("字体路径必须落盘", raw.contains("\nFN|"))

        val back = EpubStructuredContent.decode(raw)
        assertEquals(2, back.size)
        val box = back[0].containerBox
        assertNotNull(box)
        assertEquals(0xFFF7FAF9.toInt(), box!!.backgroundColor)
        assertEquals(28f, box.borderRadius.topLeftPx, 0.01f)
        assertTrue(back[0].containerFirst)
        assertFalse(back[0].containerLast)
        assertFalse(back[1].containerFirst)
        assertTrue(back[1].containerLast)
        assertEquals(0xFF030706.toInt(), back.pageBackground?.color)
        assertEquals("OEBPS/Images/back2.jpg", back.pageBackground?.background?.imageHref)
        assertEquals("/data/cache/epub_fonts/abc.ttf", back[0].fontPath)
    }

    @Test
    fun `坏掉的容器盒子只丢盒子不丢段落`() {
        val raw = buildString {
            append(EpubStructuredContent.HEADER).append('\n')
            append("#base=20.0\n")
            append("P|BODY|0|2.0|J|0.0|0.0|1.0|0|0||||PLAIN|0|0.0|BODY_TEXT\n")
            append("正文\n")
            append("K|1|0|坏数据\n")
        }
        val back = EpubStructuredContent.decode(raw)
        assertEquals("丢盒子可以，丢文字不行", 1, back.size)
        assertEquals("正文", back[0].text)
        assertNull(back[0].containerBox)
    }

    /* ---------------- 工具 ---------------- */

    @Test
    fun `一章多文件的背景能落盘往返`() {
        /* P4-30：《诡秘之主》「制作说明」章 = illustration.xhtml（`.box-bg` 白底）+
         * introduction.xhtml（`bgcolor="#CC9966"` 土黄底）。两段背景都要能落盘，
         * 否则缓存一命中就只剩第一个 ⇒ 简介页回到纯白。 */
        val chapter = StructuredChapter(
            listOf(
                EpubParagraph(EpubParaType.BODY, "制作说明"),
                EpubParagraph(EpubParaType.BODY, "蒸汽与机械的浪潮中")
            ),
            pageBackground = EpubPageBackground(color = 0xFFFFFFFF.toInt()),
            backgrounds = listOf(
                EpubChapterBackground(0, EpubPageBackground(color = 0xFFFFFFFF.toInt())),
                EpubChapterBackground(1, EpubPageBackground(color = 0xFFCC9966.toInt()))
            )
        )
        val raw = EpubStructuredContent.encodeChapter(chapter, 20f)
        assertTrue("分区间背景要有自己的行", raw.contains("\nPG2|1|"))
        val back = EpubStructuredContent.decode(raw)
        assertEquals(2, back.size)
        assertEquals(2, back.backgrounds.size)
        assertEquals(0, back.backgrounds[0].startParagraph)
        assertEquals(0xFFFFFFFF.toInt(), back.backgrounds[0].background.color)
        assertEquals(1, back.backgrounds[1].startParagraph)
        assertEquals(
            "简介页的土黄必须原样回来",
            0xFFCC9966.toInt(), back.backgrounds[1].background.color
        )
    }

    @Test
    fun `没有分区间背景的章回退成单个背景`() {
        /* 绝大多数正文章只有一个背景 —— `PG2|` 一行都不该写，解回来 backgrounds 为空，
         * 绘制层退回 `pageBackground`。 */
        val chapter = StructuredChapter(
            listOf(EpubParagraph(EpubParaType.BODY, "正文")),
            pageBackground = EpubPageBackground(color = 0xFF030706.toInt())
        )
        val raw = EpubStructuredContent.encodeChapter(chapter, 20f)
        assertFalse(raw.contains("\nPG2|"))
        val back = EpubStructuredContent.decode(raw)
        assertTrue(back.backgrounds.isEmpty())
        assertEquals(0xFF030706.toInt(), back.pageBackground!!.color)
    }

    @Test
    fun `按页首段号选中对应的分区间背景`() {
        /* P4-30 的绘制判据。章 = 白底（0~1 段）+ 土黄底（从第 2 段起，0-based 起点 1）。 */
        val white = EpubPageBackground(color = 0xFFFFFFFF.toInt())
        val tan = EpubPageBackground(color = 0xFFCC9966.toInt())
        val segs = listOf(EpubChapterBackground(0, white), EpubChapterBackground(1, tan))
        // 页首段号 1-based：第 1 段 → 白，第 2 段起 → 土黄
        assertEquals(white, EpubChapterBackground.pick(segs, white, 1))
        assertEquals(tan, EpubChapterBackground.pick(segs, white, 2))
        assertEquals(tan, EpubChapterBackground.pick(segs, white, 7))
        // 段号 0（章标题行 / 空页）退回默认背景，不能因为「0 < 起点」就画出空背景
        assertEquals(white, EpubChapterBackground.pick(segs, white, 0))
        // 没有区间表就是单背景
        assertEquals(white, EpubChapterBackground.pick(emptyList(), white, 9))
        assertNull(EpubChapterBackground.pick(emptyList(), null, 9))
    }

    @Test
    fun `第一个文件没有背景时不能借用后面文件的背景`() {
        /* 章 = A（`<body>` 干净，无背景）+ B（土黄，从第 4 段起）。
         * `fallback`（= 第一个**有**背景的文件）此时是土黄，前缀页不能拿它兜底，
         * 否则 A 那几页会被涂成土黄。 */
        val tan = EpubPageBackground(color = 0xFFCC9966.toInt())
        val segs = listOf(EpubChapterBackground(3, tan))
        assertNull("区间起点之前的页没有任何页面背景", EpubChapterBackground.pick(segs, tan, 1))
        assertEquals(tan, EpubChapterBackground.pick(segs, tan, 4))
    }

    private fun build(
        html: String,
        fontFaces: Map<String, String> = emptyMap(),
        loader: ((String) -> String?)? = null
    ): StructuredChapter {
        val builder = EpubParagraphBuilder(
            baseTextSizePx = 20f,
            fontFaces = fontFaces,
            /* 测试里不真的解压字体：只要命中族名就返回一个假路径，
             * 用来验证「回退链 + 命中 + 失败降级」三段逻辑。 */
            fontLoader = loader ?: { "/cache/${it.substringAfterLast('/')}" }
        )
        val paragraphs = builder.build(
            Jsoup.parseBodyFragment(html).body(),
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )
        return StructuredChapter(paragraphs, builder.pageBackground)
    }

    /**
     * 与 [build] 相同，但走**完整文档**解析 —— 给需要读 `<body>` **属性**的用例用。
     *
     * `parseBodyFragment` 在 body 上下文里解析片段，`<body …>` 开始标签的属性和
     * 已有 body 合并的行为不保证，实测直接丢；真实路径（`EpubFile.getBody`）是
     * `Jsoup.parse(全文).body()`，属性完整。测试必须复刻真实形态，否则测的不是同一条路。
     */
    private fun buildDocument(html: String): StructuredChapter {
        val builder = EpubParagraphBuilder(
            baseTextSizePx = 20f,
            fontLoader = { "/cache/${it.substringAfterLast('/')}" }
        )
        val paragraphs = builder.build(
            Jsoup.parse(html).body(),
            EpubStyleComputer(20f, 0xFF000000.toInt(), { _, _ -> "" }),
            ""
        )
        return StructuredChapter(paragraphs, builder.pageBackground)
    }
}
