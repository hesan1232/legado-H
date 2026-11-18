package io.legado.app.model.localBook.epubcss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结构化章节落盘编码的判据。
 *
 * 这层的失败方式是**静默**的：编码错了会得到「能读但样式全丢」的段落，
 * 阅读器照常显示，只是没有精排 —— 所以必须有往返用例钉住每个字段。
 */
class EpubStructuredContentTest {

    private fun sample(): List<EpubParagraph> = listOf(
        EpubParagraph(
            type = EpubParaType.BODY,
            text = "第一段正文，含粗体。",
            indentEm = 2f,
            align = EpubParaAlign.JUSTIFY,
            spaceBeforeEm = 0f,
            spaceAfterEm = 0.5f,
            sizeScale = 1f,
            className = "duokan-note",
            runs = listOf(EpubRun(start = 3, end = 6, bold = true))
        ),
        EpubParagraph(
            type = EpubParaType.HEADING,
            text = "第一章",
            level = 1,
            indentEm = 0f,
            align = EpubParaAlign.CENTER,
            spaceBeforeEm = 0.8f,
            spaceAfterEm = 0.4f,
            sizeScale = 2f,
            color = 0xFFFF0000.toInt()
        ),
        EpubParagraph(
            type = EpubParaType.IMAGE,
            text = "",
            align = EpubParaAlign.CENTER,
            spaceBeforeEm = 0.3f,
            spaceAfterEm = 0.3f,
            imageSrc = "OEBPS/Images/pic 1.jpg",
            className = "duokan-image-single",
            imageKind = EpubImageKind.SINGLE,
            bleedEdges = EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_TOP,
            widthPercent = 100f,
            role = EpubParaRole.IMAGE_SUBTITLE
        )
    )

    /**
     * P4-52：分隔线段（`<p class="fg"></p>`）的 `text` 为空，全部内容都在盒子上。
     * 落盘必须保住这条段 —— 否则「第一次打开有线、第二次打开线没了」
     * （内存里有段落，缓存还原后段落消失）。
     */
    @Test
    fun emptyTextBox_roundTripKeepsBox() {
        val rule = EpubParagraph(
            type = EpubParaType.BODY,
            text = "",
            align = EpubParaAlign.START,
            spaceBeforeEm = 1f,
            spaceAfterEm = 0.5f,
            box = EpubBox(
                border = EpubBorderValue(
                    widthPx = 1f,
                    top = EpubBorderSide(widthPx = 1f, color = 0xFF000000.toInt())
                )
            )
        )
        val back = EpubStructuredContent.decode(
            EpubStructuredContent.encode(listOf(rule), 20f)
        )
        assertEquals(1, back.size)
        assertEquals("", back[0].text)
        assertEquals(1f, back[0].spaceBeforeEm, 0.001f)
        assertEquals(0.5f, back[0].spaceAfterEm, 0.001f)
        val box = back[0].box
        assertTrue("空盒子段必须保住自己的盒子", box != null && box.isVisible)
        assertEquals(1f, box!!.border.topWidthPx, 0.001f)
    }

    @Test
    fun roundTrip_keepsEveryField() {        val raw = EpubStructuredContent.encode(sample(), 20f)
        val back = EpubStructuredContent.decode(raw)
        assertEquals(3, back.size)

        val p0 = back[0]
        assertEquals(EpubParaType.BODY, p0.type)
        assertEquals("第一段正文，含粗体。", p0.text)
        assertEquals(2f, p0.indentEm, 0.001f)
        assertEquals(EpubParaAlign.JUSTIFY, p0.align)
        assertEquals(0.5f, p0.spaceAfterEm, 0.001f)
        assertEquals("duokan-note", p0.className)
        assertEquals(1, p0.runs.size)
        assertEquals(3, p0.runs[0].start)
        assertEquals(6, p0.runs[0].end)
        assertTrue(p0.runs[0].bold)

        val p1 = back[1]
        assertEquals(EpubParaType.HEADING, p1.type)
        assertEquals(1, p1.level)
        assertEquals(EpubParaAlign.CENTER, p1.align)
        assertEquals(2f, p1.sizeScale, 0.001f)
        assertEquals(0xFFFF0000.toInt(), p1.color!!)

        val p2 = back[2]
        assertEquals(EpubParaType.IMAGE, p2.type)
        assertEquals("OEBPS/Images/pic 1.jpg", p2.imageSrc)
        assertEquals("duokan-image-single", p2.className)
        assertEquals("", p2.text)
        // P2-7 四字段：漏一个就是「图集/出血/图注在真机上不生效」
        assertEquals(EpubImageKind.SINGLE, p2.imageKind)
        assertEquals(
            EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_TOP,
            p2.bleedEdges
        )
        assertEquals(100f, p2.widthPercent, 0.01f)
        assertEquals(EpubParaRole.IMAGE_SUBTITLE, p2.role)
    }

    @Test
    fun hardBreakSurvivesRoundTrip() {
        val paras = listOf(
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "第一行",
                hardBreak = true,
                spaceAfterEm = 0f
            )
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertTrue(back[0].hardBreak)
    }

    @Test
    fun textWithPipeAndSpaces_survives() {
        // 正文里出现 `|` 不能破坏行式结构（正文行是按位置读的，不靠分隔符）
        val paras = listOf(EpubParagraph(type = EpubParaType.BODY, text = "a|b  c|d"))
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertEquals("a|b  c|d", back[0].text)
    }

    @Test
    fun classNameWithSemicolon_survives() {
        // 自由文本字段走 URL 编码
        val paras = listOf(
            EpubParagraph(type = EpubParaType.BODY, text = "x", className = "a|b;c")
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertEquals("a|b;c", back[0].className)
    }

    @Test
    fun textStartingWithRunPrefix_isNotMisparsed() {
        // 正文行是按位置读的：即使正文以 "R|" 开头也不会被当 run 行
        val paras = listOf(EpubParagraph(type = EpubParaType.BODY, text = "R|1|2"))
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertEquals(1, back.size)
        assertEquals("R|1|2", back[0].text)
    }

    @Test
    fun joinText_concatenatesWithoutSeparator() {
        val text = EpubStructuredContent.joinText(sample())
        assertEquals("第一段正文，含粗体。第一章", text)
    }

    @Test
    fun missingHeader_yieldsEmpty() {
        assertTrue(EpubStructuredContent.decode("P|BODY|0|2.0|J|0|0|1||0||\n正文").isEmpty())
    }

    @Test
    fun truncatedFile_keepsLeadingParagraphs() {
        // 写到一半被 kill：已经完整的段落要能读出来，不能整章打不开
        val raw = EpubStructuredContent.encode(sample(), 20f)
        // 在第二个段落的元数据行中间截断 → 第一段完整、第二段残缺
        val cut = raw.indexOf("P|HEADING") + 6
        assertTrue(cut > 0)
        val back = EpubStructuredContent.decode(raw.substring(0, cut))
        assertEquals(1, back.size)
        assertEquals("第一段正文，含粗体。", back[0].text)
    }

    @Test
    fun garbageLines_skipped() {
        val raw = buildString {
            append(EpubStructuredContent.HEADER).append('\n')
            append("#base=20.0\n")
            append("这不是元数据行\n")
            append("P|BODY|0|2.0|JUSTIFY|0|0.5|1.0||0|||PLAIN|0|0.0|BODY_TEXT\n")
            append("正文\n")
            append("P|BROKEN\n")
            append("脏数据\n")
        }
        val back = EpubStructuredContent.decode(raw)
        assertEquals(1, back.size)
        assertEquals("正文", back[0].text)
    }

    @Test
    fun unknownAlign_fallsBackInsteadOfDroppingParagraph() {
        /* 枚举名改名/加值后，老缓存里的 align 会失效。
         * 那种情况必须退化成默认对齐**继续显示** —— 丢整段等于丢正文（守恒破坏），
         * 而这一段在正文里是可见的缺口。 */
        val raw = buildString {
            append(EpubStructuredContent.HEADER).append('\n')
            append("P|BODY|0|2.0|NO_SUCH_ALIGN|0|0.5|1.0||0|||PLAIN|0|0.0|BODY_TEXT\n")
            append("正文\n")
        }
        val back = EpubStructuredContent.decode(raw)
        assertEquals(1, back.size)
        assertEquals("正文", back[0].text)
        assertEquals(EpubParaAlign.JUSTIFY, back[0].align)
    }

    @Test
    fun unknownType_isDropped() {
        val raw = buildString {
            append(EpubStructuredContent.HEADER).append('\n')
            append("P|NOT_A_TYPE|0|2.0|JUSTIFY|0|0.5|1.0||0|||PLAIN|0|0.0|BODY_TEXT\n")
            append("正文\n")
        }
        assertTrue(EpubStructuredContent.decode(raw).isEmpty())
    }

    @Test
    fun cacheSuffix_bucketsBySize() {
        assertEquals("s20bi2J", EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.BOOK))
        assertEquals("s20bi2J", EpubStructuredContent.cacheSuffix(20.4f, EpubLayoutSource.BOOK))
        assertEquals("s24bi2J", EpubStructuredContent.cacheSuffix(24f, EpubLayoutSource.BOOK))
    }

    @Test
    fun cacheSuffix_bucketsByLayoutSource() {
        // 🔴 三态共用缓存会「切了开关但排版不变」：同一字号下三个桶必须互不相同
        val book = EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.BOOK)
        val settings = EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.SETTINGS)
        val mixed = EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.MIXED)
        assertEquals(3, setOf(book, settings, mixed).size)
    }

    @Test
    fun cacheSuffix_bucketsByIndentAndAlign() {
        // 🔴 SETTINGS 态缩进/对齐来自阅读器设置，不进 key = 改设置读到旧缓存。
        // BOOK/MIXED 态运行时这两值恒为书籍常量，key 里多这两个维度不会多出桶。
        val base = EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.SETTINGS)
        assertNotEquals(
            base,
            EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.SETTINGS, 4f)
        )
        assertNotEquals(
            base,
            EpubStructuredContent.cacheSuffix(20f, EpubLayoutSource.SETTINGS, 2f, EpubParaAlign.START)
        )
    }

    @Test
    fun headerIsVersioned() {
        /* 改段落语义必须升版本，否则老缓存会被新代码按新语义解读。
         *
         * P4-26b 改了**出参的值**（不是格式）：
         * - 图片宽度多了一条来源（HTML 属性 `width="120"` 这类无单位 px 展示宽），
         *   老缓存里《龙族》序幕 logo 那张图存的是 0；
         * 不会被新代码反推出来 ⇒ `#EPUBP15` → `#EPUBP16`。
         *
         * P4-30 新增 `PG2|` 行（一章内按段落区间的页面背景）⇒ `#EPUBP17` → `#EPUBP18`。
         * 不升版的后果：老缓存里只有第一个文件的背景，《诡秘之主》「制作说明」章中
         * `introduction.xhtml` 的 `bgcolor` 土黄永远不会出现，而 decode 会成功 ⇒ 永不重算。
         *
         * P4-31 封面页不再被 `<img src="cover.jpeg">` 兜底顶替 ⇒ `#EPUBP18` → `#EPUBP19`。
         * 不升版的后果：老缓存里封面还是那张没有尺寸声明的 `<img>`（`imageKind=PLAIN`），
         * 永远不会重算成 `FULLSCREEN`，真机「封面还是不全屏」不会自愈。
         *
         * P4-31b 图片 src 按 `EpubPath.resolve` 绝对化 ⇒ `#EPUBP19` → `#EPUBP20`。
         * 不升版的后果：老缓存里 imageSrc 还是相对路径（`../Images/x.jpg`），
         * 加载时 `getByHref` 匹配不到 → 感叹号占位图永不消失。
         *
         * P4-31c 图片 src 改为幂等解析 ⇒ `#EPUBP20` → `#EPUBP21`。
         * 不升版的后果：老缓存里的 imageSrc 是 P4-31b 拼出的双前缀坏路径
         * （`OEBPS/Text/OEBPS/Images/...`），decode 成功、永不重算，
         * 真机「正文插图整片感叹号」不会自愈。
         *
         * 🔴 这条断言是刻意的「升版闸门」：改了段落出参就必须回来改这里，
         * 顺带逼自己确认一次「老缓存要不要失效」。
         *
         * P4-33 图集段开始消费容器 `margin-top`（`spaceBeforeEm` 0 → `8em`）
         * ⇒ `#EPUBP21` → `#EPUBP22`。字段本来就在落盘格式里，只是老缓存里全是 0。
         *
         * P4-35 书源图片的 `click` 写进 `C|` 行（此前书源这条路永远是空）
         * ⇒ `#EPUBP22` → `#EPUBP23`。不升版 = 段评气泡「看得见、点不动」不自愈。
         *
         * P4-36 采集层搬家顺序 + 旧 `.rh` 抢救（P4-35 只修读侧，老 `.rh` 早就坏了）
         * ⇒ `#EPUBP23` → `#EPUBP24`。
         *
         * P4-43 `K|` 的 `first|last` 改认「真正被认领的段」（格式没变、语义变了）
         * ⇒ `#EPUBP24` → `#EPUBP25`。不升版 = 老缓存里那些「整章没有端点标记」
         * 的卡片永远开口（有底色、没上下边框与容器留白）。
         *
         * P4-49 容器内「自带可见盒子」的段落把容器外沿折进自己的 margin
         * （`B|` 里的左右 margin 变了）⇒ `#EPUBP25` → `#EPUBP26`。
         * 不升版 = 老缓存里分隔线伸出卡片、宽度与容器行不一致。
         *
         * P4-52 空元素但自带可见盒子的段落（`<p class="fg"></p>`）开始产段
         * ⇒ `#EPUBP26` → `#EPUBP27`。段落**集合**变了：不升版 = 老缓存里
         * 根本没有这些段，分隔线永远不出现。 */
        assertEquals("#EPUBP28", EpubStructuredContent.HEADER)
    }

    @Test
    fun emptyInput_roundTripsToEmpty() {
        val raw = EpubStructuredContent.encode(emptyList(), 20f)
        assertTrue(EpubStructuredContent.decode(raw).isEmpty())
    }

    @Test
    fun nullLink_staysNull() {
        val paras = listOf(
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "链接",
                runs = listOf(EpubRun(0, 2, underline = true, link = null))
            )
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertNull(back[0].runs[0].link)
        assertTrue(back[0].runs[0].underline)
    }

    @Test
    fun headerBumpedToP2_oldCacheIsIgnored() {
        // 🔴 段落语义变了（新增图片块语义/出血/角色），老缓存必须读不出来 ——
        // 否则「改了代码但真机没变」，最容易被误判成没编译进去。
        // （版本号本身由 `headerIsVersioned` 那条钉，这里只管「老版本不被误读」，
        //  于是升版不必连改两处。）
        val legacy = """
            #EPUBP1
            #base=20.0
            P|BODY|0|2.0|J|0.0|0.5|1.0|0|||
            旧缓存正文
        """.trimIndent()
        assertTrue(EpubStructuredContent.decode(legacy).isEmpty())
    }

    @Test
    fun pageBreakAndScript_roundTrip() {
        // P4-12：两个新字段都是**追加在行尾**的，老缓存读不到要按 0 退化（不升 HEADER）
        val paras = listOf(
            EpubParagraph(
                type = EpubParaType.BODY,
                text = "上标1正文",
                runs = listOf(
                    EpubRun(0, 2, script = EpubRun.SCRIPT_SUPER),
                    EpubRun(2, 3, bold = true)
                ),
                pageBreak = EpubParagraph.BREAK_BEFORE or EpubParagraph.KEEP_TOGETHER
            )
        )
        val back = EpubStructuredContent.decode(EpubStructuredContent.encode(paras, 20f))
        assertEquals(EpubRun.SCRIPT_SUPER, back[0].runs[0].script)
        assertEquals(EpubRun.SCRIPT_NONE, back[0].runs[1].script)
        assertEquals(
            EpubParagraph.BREAK_BEFORE or EpubParagraph.KEEP_TOGETHER,
            back[0].pageBreak
        )
    }

    @Test
    fun oldParagraphLineWithoutNewFields_stillDecodes() {
        // 9 段/17 段的旧行：pageBreak 缺字段 ⇒ 0（不控制分页），段落不能丢。
        // 这里的「旧」是**行字段少**，不是版本号旧 —— 所以用当前 HEADER 构造，
        // 免得每次升版都要跟着改一遍（版本号由 `headerIsVersioned` 那条钉住）。
        val raw = buildString {
            append("${EpubStructuredContent.HEADER}\n#base=20.0\n")
            append("P|BODY|0|2.0|J|0.0|0.5|1.0|0|0|||PLAIN|0|0.0|BODY_TEXT\n")
            append("旧行正文\n")
            append("R|0|1|1|0|1.0||0|\n")
            append("\n")
        }
        val back = EpubStructuredContent.decode(raw)
        assertEquals(1, back.size)
        assertEquals(0, back[0].pageBreak)
        assertEquals(EpubRun.SCRIPT_NONE, back[0].runs[0].script)
    }

    @Test
    fun badImageKind_degradesToPlainButKeepsParagraph() {
        // 枚举改名后老缓存不该整章少一张图：kind/role 无效就退化，只有 type 严格
        val raw = buildString {
            append("${EpubStructuredContent.HEADER}\n#base=20.0\n")
            append("P|IMAGE|0|0.0|C|0.3|0.3|1.0|0|0||a.jpg|NOT_A_KIND|0|0.0|NOT_A_ROLE\n")
            append("\n")
        }
        val back = EpubStructuredContent.decode(raw)
        assertEquals(1, back.size)
        assertEquals(EpubImageKind.PLAIN, back[0].imageKind)
        assertEquals(EpubParaRole.BODY_TEXT, back[0].role)
        assertEquals("a.jpg", back[0].imageSrc)
    }


    @Test
    fun cacheSuffix_bucketsByRubyFlag() {
        // 「删除注音」改的是 builder 的输入（<rt>/<rp> 删不删），产出文本不同 ⇒ 必须进桶。
        // 但不删时**不改变老桶名**：老缓存是同一个语义，继续命中才不必全量重算。
        val off = EpubStructuredContent.cacheSuffix(
            20f, EpubLayoutSource.BOOK, 2f, EpubParaAlign.JUSTIFY, delRuby = false
        )
        val on = EpubStructuredContent.cacheSuffix(
            20f, EpubLayoutSource.BOOK, 2f, EpubParaAlign.JUSTIFY, delRuby = true
        )
        assertEquals("s20bi2J", off)
        assertNotEquals(off, on)
    }

}
