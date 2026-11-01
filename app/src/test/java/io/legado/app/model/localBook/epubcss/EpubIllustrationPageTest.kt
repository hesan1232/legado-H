package io.legado.app.model.localBook.epubcss

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 《诡秘之主》制作说明页（`illustration.xhtml`）解析复现（P4-26b 排查）。
 *
 * 真机现象：只显示「制作说明」标题 + 青色边框卡片，后面的正文与分隔线全部消失，
 * 下一章（introduction「蒸汽与机械的浪潮中」+ 古地图）也不显示 —— 像被截断。
 *
 * 页面结构（真实文件的同款写法）：
 *
 * ```html
 * <body class="box-bg">
 *   <div class="box">
 *     <h1 class="box-title">制作说明</h1>
 *     <p class="box-txt">本书仅供个人学习排版之用，…</p>
 *     <hr class="box-line"/>
 *     <p class="box-note"><b>注：</b>为获得最佳阅读效果，…</p>
 *     <p class="box-note"><b>视频：</b>书中所含的视频…</p>
 *   </div>
 * </body>
 * ```
 *
 * ```css
 * .box     { margin: 0em 50% 0em 0em; padding: 3px; border: 2px solid #20F2f0; … }
 * .box-txt { padding: 0px 10px; font-size: 0.8em; color: #92EBA8; line-height: 1.4em; … }
 * .box-line{ padding-bottom: 3px; border: dotted #A2906A; border-width: 1px 0 0 0; }
 * .box-note{ padding: 1.5px 10px; font-size: 0.7em; line-height: 1.35em; … }
 * ```
 *
 * 这里钉解析层的三件事：
 * 1. **一个段都不能少**：标题、正文、分隔线、两条注释都得出来 —— 解析丢段是
 *    「截断」的最直接来源；
 * 2. 容器盒子覆盖整个 `[首段, 末段]` 区间（含 HR 段）；
 * 3. 三个非默认字号段的 `sizeScale` 是相对正文的正确倍数（叠字修复 P4-26b 的数据面）。
 */
class EpubIllustrationPageTest {

    private val html = """
        <html><head><style>
        body { margin: 0; }
        .box-bg { background-color: #fff; }
        .box { margin: 0em 50% 0em 0em; padding: 3px; border: 2px solid #20F2f0;
               border-radius: 10px; background-color: rgba(92,92,73,0.57); }
        .box-title { margin: 6px; padding: 5px 0px; font-size: 1.1em; color: #C1B0CC;
                     text-align: center; text-shadow: 0 1px 1px #111; }
        .box-txt { padding: 0px 10px; font-size: 0.8em; color: #92EBA8;
                   line-height: 1.4em; text-indent: 0em; }
        .box-line { padding-bottom: 3px; border: dotted #A2906A; border-width: 1px 0 0 0; }
        .box-note { padding: 1.5px 10px; font-size: 0.7em; color: #E2DA9A;
                    line-height: 1.35em; text-indent: 0em; }
        </style></head>
        <body class="box-bg">
          <div class="box">
            <h1 class="box-title">制作说明</h1>
            <p class="box-txt">本书仅供个人学习排版之用，请于下载二十四小时内删除，不得用作任何商业用途。</p>
            <hr class="box-line"/>
            <p class="box-note"><b>注：</b>为获得最佳阅读效果，请使用多看阅读app。</p>
            <p class="box-note"><b>视频：</b>书中所含的视频只能在多看播放。</p>
          </div>
        </body>
        </html>
    """.trimIndent()

    private fun build(): List<EpubParagraph> {
        val doc = Jsoup.parse(html)
        val computer = EpubStyleComputer(
            baseTextSizePx = 20f,
            baseTextColor = 0xFF000000.toInt(),
            loadCss = { _, _ -> "" }
        )
        return EpubParagraphBuilder(
            baseTextSizePx = 20f,
            defaultIndentEm = 2f,
            defaultAlign = EpubParaAlign.JUSTIFY
        ).build(doc.body(), computer, "")
    }

    @Test
    fun everyParagraphSurvivesParsing() {
        val paras = build()
        val texts = paras.map { it.text }
        assertTrue(
            "标题段必须在：${texts}",
            paras.any { it.text.contains("制作说明") }
        )
        assertTrue(
            "正文段必须在（旧现象：只显示标题，正文消失）：${texts}",
            paras.any { it.text.contains("本书仅供个人学习排版之用") }
        )
        assertTrue(
            "注释一（含 <b> 的段）必须在：${texts}",
            paras.any { it.text.contains("为获得最佳阅读效果") }
        )
        assertTrue(
            "注释二必须在：${texts}",
            paras.any { it.text.contains("书中所含的视频") }
        )
        assertTrue(
            "分隔线段必须在：${paras.map { it.type }}",
            paras.any { it.type == EpubParaType.HR }
        )
    }

    @Test
    fun containerBoxCoversAllParagraphs() {
        val paras = build()
        val withContainer = paras.filter { it.containerBox != null }
        assertEquals(
            "容器盒子必须覆盖标题+正文+分隔线+注释全部段落（少一段就是面板断开）",
            paras.size,
            withContainer.size
        )
        assertEquals("首段开边框", true, withContainer.first().containerFirst)
        assertEquals("末段闭边框", true, withContainer.last().containerLast)
    }

    @Test
    fun cssFontScales_becomeParaSizeScale() {
        val paras = build()
        fun scaleOf(textPart: String): Float =
            paras.single { it.text.contains(textPart) }.sizeScale
        assertEquals("h1 1.1em → 1.1", 1.1f, scaleOf("制作说明"), 0.01f)
        assertEquals("0.8em 正文 → 0.8", 0.8f, scaleOf("本书仅供"), 0.01f)
        assertEquals("0.7em 注释 → 0.7", 0.7f, scaleOf("为获得最佳阅读效果"), 0.01f)
    }

    @Test
    fun narrowContainer_marginRightRatio_isKeptForLayoutLayer() {
        val paras = build()
        val container = paras.firstNotNullOf { it.containerBox }
        assertEquals(
            "50% 右 margin 必须存比例（P4-20），排版层按版心宽折算成半屏窄卡",
            0.5f, container.marginRatio.right, 0.001f
        )
    }

    @Test
    fun boxTextKeepsColorAndScale() {
        val paras = build()
        val body = paras.single { it.text.contains("本书仅供") }
        assertNotNull("box-txt 的书色必须带下来（否则显示成主题色）", body.color)
        assertTrue(
            "sizeScale < 1 时绘制层必须能拿到（P4-26b 叠字修复的数据前提）",
            body.sizeScale < 1f
        )
    }
}
