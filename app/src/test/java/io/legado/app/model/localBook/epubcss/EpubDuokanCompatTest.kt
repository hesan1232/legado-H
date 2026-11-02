package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2-7 多看标记识别层（[EpubDuokanCompat]）。
 *
 * 用例全部取自《多看兼容机制规格与迁移映射.md》里的**真实标记形态**
 * （§2.1 出血图、§2.2 图集、§1.1/1.2 类名表）—— 这里判错的后果是
 * 「插图出边 / 图注缩进两个字 / 图集被当普通图」，静态看不出来，只能靠用例钉住。
 */
class EpubDuokanCompatTest {

    // ---------- 出血边解析 ----------

    @Test
    fun bleed_leftTopRight_matchesSpecSample() {
        // §2.1：`.intro-pic { duokan-bleed: lefttopright; }`
        val edges = EpubDuokanCompat.bleedEdgesOf("lefttopright")
        assertEquals(
            EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_TOP or EpubDuokanCompat.EDGE_RIGHT,
            edges
        )
        // 底部不出血：卷首图顶到页眉、左右到边，下方留给图注/正文
        assertEquals(0, edges and EpubDuokanCompat.EDGE_BOTTOM)
    }

    @Test
    fun bleed_leftTop_variant() {
        assertEquals(
            EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_TOP,
            EpubDuokanCompat.bleedEdgesOf("lefttop")
        )
    }

    @Test
    fun bleed_allMeansFourEdges() {
        assertEquals(EpubDuokanCompat.EDGE_ALL, EpubDuokanCompat.bleedEdgesOf("all"))
    }

    @Test
    fun bleed_toleratesSpacesCommasAndCase() {
        val expected = EpubDuokanCompat.EDGE_LEFT or EpubDuokanCompat.EDGE_BOTTOM
        assertEquals(expected, EpubDuokanCompat.bleedEdgesOf("Left Bottom"))
        assertEquals(expected, EpubDuokanCompat.bleedEdgesOf("left,bottom"))
        assertEquals(expected, EpubDuokanCompat.bleedEdgesOf("left-bottom"))
    }

    @Test
    fun bleed_unknownValue_fallsBackToPlain() {
        // §3.5 第 4 步：认不出来必须退化成普通图片块，不能把整张图弄丢
        assertEquals(0, EpubDuokanCompat.bleedEdgesOf(null as String?))
        assertEquals(0, EpubDuokanCompat.bleedEdgesOf(""))
        assertEquals(0, EpubDuokanCompat.bleedEdgesOf("none"))
        assertEquals(0, EpubDuokanCompat.bleedEdgesOf("inset"))
    }

    @Test
    fun bleed_picksNearestAncestor_withValue() {
        val own = style("")
        val outer = style("duokan-bleed: left")
        val inner = style("duokan-bleed: top")
        assertEquals(EpubDuokanCompat.EDGE_TOP, EpubDuokanCompat.bleedEdgesOfStyles(own, inner, outer))
        assertEquals(EpubDuokanCompat.EDGE_LEFT, EpubDuokanCompat.bleedEdgesOfStyles(own, outer))
        assertEquals(0, EpubDuokanCompat.bleedEdgesOfStyles(own))
    }

    // ---------- 图片块语义 ----------

    @Test
    fun imageKind_bleedWins() {
        assertEquals(
            EpubImageKind.BLEED,
            EpubDuokanCompat.imageKindOf("duokan-image-single", EpubDuokanCompat.EDGE_LEFT)
        )
    }

    @Test
    fun imageKind_fullscreenVariants() {
        assertEquals(
            EpubImageKind.FULLSCREEN,
            EpubDuokanCompat.imageKindOf("duokan-page-fullscreen", 0)
        )
        // 跨页 spread 是 v3 清单漏掉的，多看把宽图拆成 left/right 两个半页
        assertEquals(
            EpubImageKind.FULLSCREEN,
            EpubDuokanCompat.imageKindOf("duokan-page-fullscreen-spread-left", 0)
        )
        assertEquals(
            EpubImageKind.FULLSCREEN,
            EpubDuokanCompat.imageKindOf("legado-page-fullscreen", 0)
        )
    }

    @Test
    fun imageKind_galleryCellBeatsSingle() {
        // 图集单元自己就是 SINGLE 语义，但类名同时含 gallery-cell ⇒ 必须先命中更具体的那个
        assertEquals(
            EpubImageKind.GALLERY_CELL,
            EpubDuokanCompat.imageKindOf("duokan-image-gallery-cell", 0)
        )
        assertEquals(
            EpubImageKind.SINGLE,
            EpubDuokanCompat.imageKindOf("duokan-image-single", 0)
        )
        assertEquals(EpubImageKind.PLAIN, EpubDuokanCompat.imageKindOf(null, 0))
        assertEquals(EpubImageKind.PLAIN, EpubDuokanCompat.imageKindOf("img-full", 0))
    }

    // ---------- 段落角色 ----------

    @Test
    fun paraRole_captionSpellings() {
        assertEquals(
            EpubParaRole.IMAGE_SUBTITLE,
            EpubDuokanCompat.paraRoleOf("duokan-image-subtitle")
        )
        assertEquals(
            EpubParaRole.IMAGE_MAINTITLE,
            EpubDuokanCompat.paraRoleOf("duokan-image-maintitle")
        )
        // legado 侧是 main-title（带连字符），多看模板是 maintitle —— 两种都要认
        assertEquals(
            EpubParaRole.IMAGE_MAINTITLE,
            EpubDuokanCompat.paraRoleOf("legado-image-main-title")
        )
        assertEquals(EpubParaRole.BODY_TEXT, EpubDuokanCompat.paraRoleOf("duokan-note"))
        assertEquals(EpubParaRole.BODY_TEXT, EpubDuokanCompat.paraRoleOf(null))
    }

    // ---------- 宽度比例 ----------

    @Test
    fun widthPercent_onlyPercentAccepted() {
        assertEquals(60f, EpubDuokanCompat.widthPercentOf(style("width: 60%")), 0.01f)
        // 绝对 px 不收：小屏上会把版心撑破，交给排版层按「不超过版心」处理
        assertEquals(0f, EpubDuokanCompat.widthPercentOf(style("width: 300px")), 0.01f)
        assertEquals(0f, EpubDuokanCompat.widthPercentOf(style("")), 0.01f)
        assertEquals(0f, EpubDuokanCompat.widthPercentOf(null), 0.01f)
    }

    // ---------- 合成样式层的级联位置（本层最容易错的地方） ----------

    @Test
    fun syntheticCss_centersCaptionAndKillsIndent() {
        // 书里通常有 `p{text-indent:2em}` —— 图注必须压过它，否则居中的注文整体右移 2 字
        val doc = Jsoup.parse(
            """<html><head><style>
               p { text-indent: 2em; text-align: justify; }
               </style></head><body>
               <p class="duokan-image-subtitle">半个象征隐秘的无瞳之眼</p>
               <p>正文</p>
               </body></html>"""
        )
        val computer = computer()
        val body = doc.body()
        val rules = computer.collectRules(body, "")
        val matched = computer.matchRules(body, rules)
        val root = computer.compute(body, EpubComputedStyle(fontSizePx = 20f), emptyList(), "")
        val caption = computer.compute(
            body.selectFirst("p.duokan-image-subtitle")!!, root, matched[body.selectFirst("p.duokan-image-subtitle")] ?: emptyList(), ""
        )
        assertEquals(0f, caption.textIndentPx, 0.001f)
        assertEquals(EpubTextAlign.Center, caption.textAlign)
        // 0.9em 图注字号：比正文小但不至于糊
        assertTrue((caption.fontSizePx ?: 0f) < 20f)
    }

    @Test
    fun bookRule_beatsSyntheticRule_ofSameSpecificity() {
        // 同特异度（类选择器 10）时后写的作者规则必须赢，否则用户书里对图注的定制全部失效
        val doc = Jsoup.parse(
            """<html><head><style>
               .duokan-image-subtitle { text-indent: 1em; font-size: 10px; }
               </style></head><body>
               <p class="duokan-image-subtitle">注</p>
               </body></html>"""
        )
        val computer = computer()
        val body = doc.body()
        val rules = computer.collectRules(body, "")
        val matched = computer.matchRules(body, rules)
        val root = computer.compute(body, EpubComputedStyle(fontSizePx = 20f), emptyList(), "")
        val el = body.selectFirst("p.duokan-image-subtitle")!!
        val caption = computer.compute(el, root, matched[el] ?: emptyList(), "")
        // P4-28：CSS px 按 baseTextSizePx/16 缩放（base=20 ⇒ ×1.25）
        assertEquals(12.5f, caption.fontSizePx ?: 0f, 0.01f)
        assertEquals(12.5f, caption.textIndentPx, 0.01f)
    }

    @Test
    fun tagRule_losesToSyntheticRule() {
        // 反向：标签规则（特异度 1）不能压过合成规则（10），否则「图注不缩进」形同虚设
        val doc = Jsoup.parse(
            """<html><head><style>p { text-align: justify; text-indent: 2em; }</style></head>
               <body><p class="duokan-image-subtitle">注</p></body></html>"""
        )
        val computer = computer()
        val body = doc.body()
        val rules = computer.collectRules(body, "")
        val matched = computer.matchRules(body, rules)
        val root = computer.compute(body, EpubComputedStyle(fontSizePx = 20f), emptyList(), "")
        val el = body.selectFirst("p")!!
        val style = computer.compute(el, root, matched[el] ?: emptyList(), "")
        assertEquals(0f, style.textIndentPx, 0.001f)
    }

    // ---------- 辅助 ----------

    private fun computer() = EpubStyleComputer(
        baseTextSizePx = 20f,
        baseTextColor = 0xFF000000.toInt(),
        loadCss = { _, _ -> "" }
    )

    /** 造一个只含指定声明的计算样式（走真实的解析/计算链路，不手搓数据结构） */
    private fun style(declarations: String): EpubComputedStyle {
        val computer = computer()
        val doc = Jsoup.parse("<html><head></head><body><p>x</p></body></html>")
        val body = doc.body()
        val el = body.selectFirst("p")!!
        return computer.compute(
            el,
            EpubComputedStyle(fontSizePx = 20f),
            EpubCss.parseRules("p { $declarations }"),
            ""
        )
    }
}
